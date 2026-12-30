package com.flectos.data.local

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.flectos.domain.crypto.KeystoreSecretCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal val Context.legacySettingsDataStore: DataStore<Preferences>
    by preferencesDataStore(name = RelayRepository.LEGACY_STORE_NAME)

// Fix SEC-8: URL relay valido = wss: + hostname + porta nel range legale.
// Usa java.net.URI (disponibile su tutti gli API level Android) invece di URL,
// perché URL risolve il DNS nel costruttore su alcune versioni VM.
private fun isValidRelayUrlImpl(url: String): Boolean {
    return try {
        val uri = java.net.URI(url)
        uri.scheme == "wss" &&
            !uri.host.isNullOrEmpty() &&
            (uri.port == -1 || uri.port in 1..65534)
    } catch (_: Exception) {
        false
    }
}

private fun isValidUploadServerUrlImpl(url: String): Boolean {
    return try {
        val uri = java.net.URI(url)
        uri.scheme == "https" &&
            !uri.host.isNullOrEmpty() &&
            (uri.port == -1 || uri.port in 1..65534)
    } catch (_: Exception) {
        false
    }
}

/**
 * Preferenze applicative cifrate via [SecurePreferences] (AES-256-GCM su AndroidKeyStore,
 * PRIV-11): nasconde anche le mappe per-identità (`pinned_chats_*`, `muted_chats_*`,
 * `archived_chats_*`, `verified_contacts_*`, `inbox_enabled_*`). Eventuali dati legacy
 * in `files/datastore/flectos_settings.preferences_pb` vengono migrati una tantum e
 * rimossi solo dopo il `commit()` cifrato.
 */
@Singleton
class RelayRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
) {
    companion object {
        private const val TAG = "RelayRepository"
        internal const val PREFS_NAME_ENC = "flectos_settings_enc"
        internal const val LEGACY_STORE_NAME = "flectos_settings"
        internal const val PAYLOAD_KEY = "payload"

        fun isValidRelayUrl(url: String): Boolean = isValidRelayUrlImpl(url)
        fun isValidUploadServerUrl(url: String): Boolean = isValidUploadServerUrlImpl(url)

        // Allineata al sito (src/store/relayStore.ts).
        val DEFAULT_RELAYS = listOf(
            "wss://nos.lol",
            "wss://relay.primal.net",
            "wss://relay.damus.io",
            "wss://nostr.mom"
        )

        private val DEPRECATED_RELAYS = setOf(
            "wss://nostr.wine",
            "wss://nostr.bans",
            "wss://relay.nostr.band",
            "wss://relay.snort.social",
            "wss://relay.0xchat.com"
        )

        private val REPLACED_RELAYS = mapOf(
            "wss://relay.0xchat.com" to "wss://nostr.mom"
        )

        const val RELAY_LIST_VERSION = 1

        fun sanitizeRelays(stored: Collection<String>?): List<String> =
            stored.orEmpty().filter { isValidRelayUrl(it) }.distinct().sorted()
                .ifEmpty { DEFAULT_RELAYS }

        fun migrateStoredRelays(stored: Collection<String>?): List<String> =
            sanitizeRelays(stored.orEmpty()
                .map { REPLACED_RELAYS[it] ?: it }
                .filter { it !in DEPRECATED_RELAYS })

        fun effectiveRelays(stored: Collection<String>?, version: Int?): List<String> =
            if ((version ?: 0) < RELAY_LIST_VERSION) migrateStoredRelays(stored) else sanitizeRelays(stored)

        const val DEFAULT_UPLOAD_SERVER = "https://nostr.build/api/v2/upload/files"
        const val DEFAULT_BLOSSOM_SERVER = "https://flectos.com/blossom"
        const val DEFAULT_INBOX_HOST = "wss://inbox.flectos.com"
        fun inboxRelayUrl(host: String, pubkeyHex: String) = "$host/$pubkeyHex"

        private const val RELAY_KEY = "relay_list"
        private const val RELAY_VERSION_KEY = "relay_list_version"
        private const val UPLOAD_SERVER_KEY = "nip96_upload_server"
        private const val BLOSSOM_SERVER_KEY = "blossom_server"
        private const val SHOW_EXTERNAL_AVATARS_KEY = "show_external_avatars"
        private const val SHOW_CONVERSATION_PREVIEW_KEY = "show_conversation_preview"
        private const val BLOCK_SCREENSHOTS_KEY = "block_screenshots"
        private const val RELAY_DISCOVERY_KEY = "relay_discovery"
        private const val AUTO_BACKUP_ON_KEY = "auto_backup_on"
        private const val SYNC_BLOCKS_KEY = "sync_blocks"
        private const val SYNC_CONTACTS_KEY = "sync_contacts"
        private const val SYNC_NICKNAMES_KEY = "sync_nicknames"
        private const val ATTACHMENT_RETENTION_KEY = "attachment_retention_days"
        private const val COMPRESS_PHOTOS_KEY = "compress_photos"
        private const val INBOX_HOST_KEY = "inbox_host"
        private const val LEGACY_INBOX_ENABLED_KEY = "inbox_enabled"

        internal fun etichettaIdentita(pubkeyHex: String): String {
            val d = java.security.MessageDigest.getInstance("SHA-256")
                .digest(pubkeyHex.lowercase().toByteArray(Charsets.UTF_8))
            return d.take(16).joinToString("") { "%02x".format(it) }
        }

        private fun inboxEnabledKey(pubkeyHex: String) = "inbox_enabled_${etichettaIdentita(pubkeyHex)}"
        private fun inboxEnabledKeyLegacy(pubkeyHex: String) = "inbox_enabled_${pubkeyHex.lowercase()}"
        private fun inboxOptOutKey(pubkeyHex: String) = "inbox_opt_out_${etichettaIdentita(pubkeyHex)}"
        private fun inboxDmRelayListAtKey(pubkeyHex: String) = "inbox_10050_at_${etichettaIdentita(pubkeyHex)}"
        private fun inboxDmRelayListAtKeyLegacy(pubkeyHex: String) = "inbox_10050_at_${pubkeyHex.lowercase()}"
        private fun knownDmRelaysKey(pubkeyHex: String) = "dm_relays_seen_${etichettaIdentita(pubkeyHex)}"
        private fun knownDmRelaysKeyLegacy(pubkeyHex: String) = "dm_relays_seen_${pubkeyHex.lowercase()}"
        private fun backupPromptShaKey(pubkeyHex: String) = "backup_prompt_sha_${etichettaIdentita(pubkeyHex)}"
        private fun pinnedConversationsKey(pubkeyHex: String) = "pinned_chats_${etichettaIdentita(pubkeyHex)}"
        private fun mutedConversationsKey(pubkeyHex: String) = "muted_chats_${etichettaIdentita(pubkeyHex)}"
        private fun manualUnreadConversationsKey(pubkeyHex: String) = "manual_unread_chats_${etichettaIdentita(pubkeyHex)}"
        private fun archivedConversationsKey(pubkeyHex: String) = "archived_chats_${etichettaIdentita(pubkeyHex)}"
        private fun verifiedContactsKey(pubkeyHex: String) = "verified_contacts_${etichettaIdentita(pubkeyHex)}"

        /** Stable sort: pinned items stay first while preserving existing relative order. */
        fun <T> sortPinnedFirst(items: List<T>, pinnedIds: Set<String>, idOf: (T) -> String): List<T> {
            if (pinnedIds.isEmpty() || items.size <= 1) return items
            val (top, rest) = items.partition { idOf(it) in pinnedIds }
            return top + rest
        }

        internal fun legacyDataStoreFile(context: Context): File =
            File(context.filesDir, "datastore/$LEGACY_STORE_NAME.preferences_pb")

        internal fun deleteLegacyDataStoreFiles(context: Context) {
            val dir = File(context.filesDir, "datastore")
            dir.listFiles { _, name -> name.startsWith("$LEGACY_STORE_NAME.preferences_pb") }
                ?.forEach { runCatching { it.delete() } }
        }
    }

    private data class SettingsData(
        val strings: Map<String, String> = emptyMap(),
        val booleans: Map<String, Boolean> = emptyMap(),
        val ints: Map<String, Int> = emptyMap(),
        val longs: Map<String, Long> = emptyMap(),
        val stringSets: Map<String, Set<String>> = emptyMap(),
    )

    private class MutableSettingsData(base: SettingsData) {
        val strings = LinkedHashMap(base.strings)
        val booleans = LinkedHashMap(base.booleans)
        val ints = LinkedHashMap(base.ints)
        val longs = LinkedHashMap(base.longs)
        val stringSets = LinkedHashMap(base.stringSets)
        fun toImmutable() = SettingsData(strings, booleans, ints, longs, stringSets)
    }

    private val secure = SecurePreferences(context, PREFS_NAME_ENC, keystoreCrypto)
    private val mutex = Mutex()
    private val _data = MutableStateFlow(SettingsData())
    @Volatile private var loaded = false
    private val mutedCache = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    private val dataFlow: Flow<SettingsData> = flow {
        ensureLoaded()
        emitAll(_data)
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            val resolved = withContext(Dispatchers.IO) { loadOrMigrate() }
            _data.value = resolved
            loaded = true
        }
    }

    private suspend fun loadOrMigrate(): SettingsData {
        val existing = secure.getString(PAYLOAD_KEY, null)
        if (existing != null) {
            if (legacyDataStoreFile(context).exists()) {
                deleteLegacyDataStoreFiles(context)
            }
            return runCatching { fromJson(JSONObject(existing)) }.getOrDefault(SettingsData())
        }
        val legacyFile = legacyDataStoreFile(context)
        if (!legacyFile.exists()) return SettingsData()
        val migrated = runCatching {
            val prefs = context.legacySettingsDataStore.data.first()
            val strings = LinkedHashMap<String, String>()
            val booleans = LinkedHashMap<String, Boolean>()
            val ints = LinkedHashMap<String, Int>()
            val longs = LinkedHashMap<String, Long>()
            val stringSets = LinkedHashMap<String, Set<String>>()
            for ((key, value) in prefs.asMap()) {
                when (value) {
                    is String -> strings[key.name] = value
                    is Boolean -> booleans[key.name] = value
                    is Int -> ints[key.name] = value
                    is Long -> longs[key.name] = value
                    is Set<*> -> stringSets[key.name] = value.filterIsInstance<String>().toSet()
                }
            }
            SettingsData(strings, booleans, ints, longs, stringSets)
        }.onFailure {
            Log.w(TAG, "Failed to read legacy flectos_settings", it)
        }.getOrDefault(SettingsData())
        val committed = runCatching {
            secure.edit().putString(PAYLOAD_KEY, toJson(migrated).toString()).commit()
        }.getOrDefault(false)
        if (committed) {
            deleteLegacyDataStoreFiles(context)
        }
        return migrated
    }

    private suspend fun edit(block: (MutableSettingsData) -> Unit) {
        mutex.withLock {
            if (!loaded) {
                val resolved = withContext(Dispatchers.IO) { loadOrMigrate() }
                _data.value = resolved
                loaded = true
            }
            val draft = MutableSettingsData(_data.value)
            block(draft)
            val next = draft.toImmutable()
            withContext(Dispatchers.IO) {
                secure.edit().putString(PAYLOAD_KEY, toJson(next).toString()).commit()
            }
            _data.value = next
        }
    }

    private fun toJson(data: SettingsData): JSONObject = JSONObject().apply {
        put("strings", JSONObject().apply { data.strings.forEach { (k, v) -> put(k, v) } })
        put("booleans", JSONObject().apply { data.booleans.forEach { (k, v) -> put(k, v) } })
        put("ints", JSONObject().apply { data.ints.forEach { (k, v) -> put(k, v) } })
        put("longs", JSONObject().apply { data.longs.forEach { (k, v) -> put(k, v) } })
        put("stringSets", JSONObject().apply {
            data.stringSets.forEach { (k, v) ->
                put(k, JSONArray().apply { v.forEach { put(it) } })
            }
        })
    }

    private fun fromJson(j: JSONObject): SettingsData {
        val strings = LinkedHashMap<String, String>()
        j.optJSONObject("strings")?.let { obj ->
            obj.keys().forEach { k -> strings[k] = obj.optString(k) }
        }
        val booleans = LinkedHashMap<String, Boolean>()
        j.optJSONObject("booleans")?.let { obj ->
            obj.keys().forEach { k -> booleans[k] = obj.optBoolean(k) }
        }
        val ints = LinkedHashMap<String, Int>()
        j.optJSONObject("ints")?.let { obj ->
            obj.keys().forEach { k -> ints[k] = obj.optInt(k) }
        }
        val longs = LinkedHashMap<String, Long>()
        j.optJSONObject("longs")?.let { obj ->
            obj.keys().forEach { k -> longs[k] = obj.optLong(k) }
        }
        val stringSets = LinkedHashMap<String, Set<String>>()
        j.optJSONObject("stringSets")?.let { obj ->
            obj.keys().forEach { k ->
                val arr = obj.optJSONArray(k)
                val set = LinkedHashSet<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, null)
                        if (item != null) set.add(item)
                    }
                }
                stringSets[k] = set
            }
        }
        return SettingsData(strings, booleans, ints, longs, stringSets)
    }

    val relays: Flow<List<String>> = dataFlow.map { prefs ->
        effectiveRelays(prefs.stringSets[RELAY_KEY], prefs.ints[RELAY_VERSION_KEY])
    }

    private suspend fun editRelays(change: (List<String>) -> List<String>) {
        edit { prefs ->
            val current = effectiveRelays(prefs.stringSets[RELAY_KEY], prefs.ints[RELAY_VERSION_KEY])
            prefs.stringSets[RELAY_KEY] = change(current).toSet().ifEmpty { DEFAULT_RELAYS.toSet() }
            prefs.ints[RELAY_VERSION_KEY] = RELAY_LIST_VERSION
        }
    }

    suspend fun addRelay(url: String) {
        if (!isValidRelayUrl(url)) throw IllegalArgumentException("URL relay non valido: richiesto wss://<hostname>")
        editRelays { it + url }
    }

    suspend fun removeRelay(url: String) = editRelays { it - url }

    suspend fun resetToDefaults() = editRelays { DEFAULT_RELAYS }

    val uploadServer: Flow<String> = dataFlow.map { prefs ->
        prefs.strings[UPLOAD_SERVER_KEY] ?: DEFAULT_UPLOAD_SERVER
    }

    suspend fun setUploadServer(url: String) {
        require(url.startsWith("https://")) { "Il server NIP-96 deve usare https://" }
        edit { prefs -> prefs.strings[UPLOAD_SERVER_KEY] = url }
    }

    val blossomServer: Flow<String> = dataFlow.map { prefs ->
        prefs.strings[BLOSSOM_SERVER_KEY] ?: DEFAULT_BLOSSOM_SERVER
    }

    suspend fun setBlossomServer(url: String) {
        require(url.startsWith("https://")) { "Il server Blossom deve usare https://" }
        edit { prefs -> prefs.strings[BLOSSOM_SERVER_KEY] = url }
    }

    suspend fun resetUploadServer() {
        edit { prefs -> prefs.strings.remove(UPLOAD_SERVER_KEY) }
    }

    val showExternalAvatars: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[SHOW_EXTERNAL_AVATARS_KEY] ?: false
    }

    suspend fun setShowExternalAvatars(enabled: Boolean) {
        edit { prefs -> prefs.booleans[SHOW_EXTERNAL_AVATARS_KEY] = enabled }
    }

    val showConversationPreview: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[SHOW_CONVERSATION_PREVIEW_KEY] ?: true
    }

    suspend fun setShowConversationPreview(enabled: Boolean) {
        edit { prefs -> prefs.booleans[SHOW_CONVERSATION_PREVIEW_KEY] = enabled }
    }

    val blockScreenshots: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[BLOCK_SCREENSHOTS_KEY] ?: true
    }

    suspend fun setBlockScreenshots(enabled: Boolean) {
        edit { prefs -> prefs.booleans[BLOCK_SCREENSHOTS_KEY] = enabled }
    }

    val relayDiscovery: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[RELAY_DISCOVERY_KEY] ?: false
    }

    suspend fun setRelayDiscovery(enabled: Boolean) {
        edit { prefs -> prefs.booleans[RELAY_DISCOVERY_KEY] = enabled }
    }

    val autoBackupOn: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[AUTO_BACKUP_ON_KEY] ?: true
    }

    suspend fun setAutoBackupOn(enabled: Boolean) {
        edit { prefs -> prefs.booleans[AUTO_BACKUP_ON_KEY] = enabled }
    }

    val syncBlocks: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[SYNC_BLOCKS_KEY] ?: false
    }

    suspend fun setSyncBlocks(enabled: Boolean) {
        edit { prefs -> prefs.booleans[SYNC_BLOCKS_KEY] = enabled }
    }

    val syncContacts: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[SYNC_CONTACTS_KEY] ?: false
    }

    suspend fun setSyncContacts(enabled: Boolean) {
        edit { prefs -> prefs.booleans[SYNC_CONTACTS_KEY] = enabled }
    }

    val syncNicknames: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[SYNC_NICKNAMES_KEY] ?: false
    }

    suspend fun setSyncNicknames(enabled: Boolean) {
        edit { prefs -> prefs.booleans[SYNC_NICKNAMES_KEY] = enabled }
    }

    val attachmentRetentionDays: Flow<Int> = dataFlow.map { prefs ->
        prefs.ints[ATTACHMENT_RETENTION_KEY] ?: 360
    }

    suspend fun setAttachmentRetentionDays(days: Int) {
        edit { prefs -> prefs.ints[ATTACHMENT_RETENTION_KEY] = days.coerceAtLeast(0) }
    }

    val compressPhotos: Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[COMPRESS_PHOTOS_KEY] ?: true
    }

    suspend fun setCompressPhotos(enabled: Boolean) {
        edit { prefs -> prefs.booleans[COMPRESS_PHOTOS_KEY] = enabled }
    }

    fun inboxEnabled(pubkeyHex: String): Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[inboxEnabledKey(pubkeyHex)] ?: prefs.booleans[inboxEnabledKeyLegacy(pubkeyHex)] ?: false
    }

    val inboxHost: Flow<String> = dataFlow.map { prefs ->
        prefs.strings[INBOX_HOST_KEY] ?: DEFAULT_INBOX_HOST
    }

    suspend fun setInboxEnabled(pubkeyHex: String, enabled: Boolean) {
        edit { prefs ->
            prefs.booleans[inboxEnabledKey(pubkeyHex)] = enabled
            prefs.booleans.remove(inboxEnabledKeyLegacy(pubkeyHex))
        }
    }

    fun inboxOptOut(pubkeyHex: String): Flow<Boolean> = dataFlow.map { prefs ->
        prefs.booleans[inboxOptOutKey(pubkeyHex)] ?: false
    }

    suspend fun setInboxOptOut(pubkeyHex: String, optOut: Boolean) {
        edit { prefs -> prefs.booleans[inboxOptOutKey(pubkeyHex)] = optOut }
    }

    suspend fun inboxDmRelayListAt(pubkeyHex: String): Long = dataFlow.map {
        it.longs[inboxDmRelayListAtKey(pubkeyHex)] ?: it.longs[inboxDmRelayListAtKeyLegacy(pubkeyHex)] ?: 0L
    }.first()

    suspend fun knownDmRelays(pubkeyHex: String): Set<String> = dataFlow.map {
        it.stringSets[knownDmRelaysKey(pubkeyHex)] ?: it.stringSets[knownDmRelaysKeyLegacy(pubkeyHex)] ?: emptySet()
    }.first()

    suspend fun setKnownDmRelays(pubkeyHex: String, urls: Set<String>) {
        edit { prefs ->
            prefs.stringSets[knownDmRelaysKey(pubkeyHex)] = urls
            prefs.stringSets.remove(knownDmRelaysKeyLegacy(pubkeyHex))
        }
    }

    suspend fun setInboxDmRelayListAt(pubkeyHex: String, createdAt: Long) {
        edit { prefs ->
            val prev = prefs.longs[inboxDmRelayListAtKey(pubkeyHex)]
                ?: prefs.longs[inboxDmRelayListAtKeyLegacy(pubkeyHex)] ?: 0L
            if (createdAt > prev) prefs.longs[inboxDmRelayListAtKey(pubkeyHex)] = createdAt
            prefs.longs.remove(inboxDmRelayListAtKeyLegacy(pubkeyHex))
        }
    }

    suspend fun pruneLegacyInboxFlag() {
        edit { prefs -> prefs.booleans.remove(LEGACY_INBOX_ENABLED_KEY) }
    }

    suspend fun backupPromptHandledSha(pubkeyHex: String): String? =
        dataFlow.map { it.strings[backupPromptShaKey(pubkeyHex)] }.first()

    suspend fun setBackupPromptHandledSha(pubkeyHex: String, sha256Hex: String) {
        edit { prefs -> prefs.strings[backupPromptShaKey(pubkeyHex)] = sha256Hex.lowercase() }
    }

    fun pinnedConversations(pubkeyHex: String): Flow<Set<String>> =
        dataFlow.map { it.stringSets[pinnedConversationsKey(pubkeyHex)] ?: emptySet() }

    fun mutedConversations(pubkeyHex: String): Flow<Set<String>> = dataFlow.map { prefs ->
        val set = prefs.stringSets[mutedConversationsKey(pubkeyHex)] ?: emptySet()
        mutedCache[pubkeyHex.lowercase()] = set
        set
    }

    suspend fun togglePinnedConversation(pubkeyHex: String, conversationId: String) {
        if (conversationId.isBlank()) return
        edit { prefs ->
            val key = pinnedConversationsKey(pubkeyHex)
            val current = prefs.stringSets[key] ?: emptySet()
            prefs.stringSets[key] = if (conversationId in current) current - conversationId else current + conversationId
        }
    }

    suspend fun toggleMutedConversation(pubkeyHex: String, conversationId: String) {
        if (conversationId.isBlank()) return
        var updated: Set<String> = emptySet()
        edit { prefs ->
            val key = mutedConversationsKey(pubkeyHex)
            val current = prefs.stringSets[key] ?: emptySet()
            updated = if (conversationId in current) current - conversationId else current + conversationId
            prefs.stringSets[key] = updated
        }
        mutedCache[pubkeyHex.lowercase()] = updated
    }

    fun manualUnreadConversations(pubkeyHex: String): Flow<Set<String>> =
        dataFlow.map { it.stringSets[manualUnreadConversationsKey(pubkeyHex)] ?: emptySet() }

    suspend fun setManualUnreadConversation(pubkeyHex: String, conversationId: String, unread: Boolean) {
        if (conversationId.isBlank()) return
        edit { prefs ->
            val key = manualUnreadConversationsKey(pubkeyHex)
            val current = prefs.stringSets[key] ?: emptySet()
            val next = if (unread) current + conversationId else current - conversationId
            if (next != current) prefs.stringSets[key] = next
        }
    }

    suspend fun clearManualUnreadConversation(pubkeyHex: String, conversationId: String) {
        setManualUnreadConversation(pubkeyHex, conversationId, false)
    }

    fun archivedConversations(pubkeyHex: String): Flow<Set<String>> =
        dataFlow.map { it.stringSets[archivedConversationsKey(pubkeyHex)] ?: emptySet() }

    suspend fun toggleArchivedConversation(pubkeyHex: String, conversationId: String) {
        if (conversationId.isBlank()) return
        edit { prefs ->
            val key = archivedConversationsKey(pubkeyHex)
            val current = prefs.stringSets[key] ?: emptySet()
            prefs.stringSets[key] = if (conversationId in current) current - conversationId else current + conversationId
        }
    }

    suspend fun setArchivedConversation(pubkeyHex: String, conversationId: String, archived: Boolean) {
        if (conversationId.isBlank()) return
        edit { prefs ->
            val key = archivedConversationsKey(pubkeyHex)
            val current = prefs.stringSets[key] ?: emptySet()
            val next = if (archived) current + conversationId else current - conversationId
            if (next != current) prefs.stringSets[key] = next
        }
    }

    /** Fast mute check safe from background notification threads (cold-start loads encrypted prefs once). */
    fun isMutedBlocking(pubkeyHex: String, conversationId: String): Boolean {
        val norm = pubkeyHex.lowercase()
        val cached = mutedCache[norm]
        if (cached != null) return conversationId in cached
        val loadedSet = runCatching {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(2_000L) { mutedConversations(norm).first() }
            }
        }.getOrNull()
        if (loadedSet != null) {
            mutedCache[norm] = loadedSet
            return conversationId in loadedSet
        }
        return false
    }

    fun verifiedContacts(pubkeyHex: String): Flow<Set<String>> =
        dataFlow.map { it.stringSets[verifiedContactsKey(pubkeyHex)] ?: emptySet() }

    suspend fun toggleVerifiedContact(pubkeyHex: String, peerPubkey: String) {
        val norm = peerPubkey.trim().lowercase()
        if (norm.isEmpty()) return
        edit { prefs ->
            val key = verifiedContactsKey(pubkeyHex)
            val current = prefs.stringSets[key] ?: emptySet()
            prefs.stringSets[key] = if (norm in current) current - norm else current + norm
        }
    }
}
