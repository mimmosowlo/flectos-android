package com.flectos.data.repository

import android.content.Context
import android.util.Log
import com.flectos.data.local.BlockedDao
import com.flectos.data.local.CallHistoryDao
import com.flectos.data.local.CallSettingsRepository
import com.flectos.data.local.CallsAllowFrom
import com.flectos.data.local.ContactDao
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.ProfileDao
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.SavedContactDao
import com.flectos.data.local.SecurePreferences
import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.notifications.CallNotifier
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.calls.CallHistorySyncPolicy
import com.flectos.domain.calls.NipAC
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "CallHistorySync"
private const val PUSH_DEBOUNCE_MS = 1_500L
private const val REPUSH_DEBOUNCE_MS = 2_500L

/**
 * Sync cross-device dello storico chiamate via NIP-78 (`kind:30078`,
 * `d="flectos/calls"`) cifrato NIP-44 verso sé, più invio/ricezione della
 * traccia di chiamata persa offline (rumor `kind:25056` dentro `kind:1059`).
 *
 * Tutti i DAO sono `dagger.Lazy` e sorvegliati da `databaseHolder.isReady()`,
 * perché questo singleton può nascere prima dello sblocco biometrico.
 */
@Singleton
class CallHistorySyncRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val databaseHolder: DatabaseHolder,
    private val callHistoryDao: dagger.Lazy<CallHistoryDao>,
    private val blockedDao: dagger.Lazy<BlockedDao>,
    private val savedContactDao: dagger.Lazy<SavedContactDao>,
    private val callSettings: CallSettingsRepository,
    private val dmRelayRepository: DmRelayRepository,
    private val callNotifier: CallNotifier,
    private val profileDao: dagger.Lazy<ProfileDao>,
    private val contactDao: dagger.Lazy<ContactDao>,
    private val appState: AppStateTracker,
    private val keystoreCrypto: KeystoreSecretCrypto,
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pushMutex = Mutex()
    private val hex64 = Regex("^[0-9a-f]{64}$", RegexOption.IGNORE_CASE)

    @Volatile private var subscribedPubkey: String? = null
    @Volatile private var lastSeenRemoteCreatedAt: Long = 0L
    @Volatile private var lastPublishedDigest: String? = null
    @Volatile private var pushJob: Job? = null

    init {
        wsClient.events
            .filter { it.kind == CallHistorySyncPolicy.KIND_CALL_HISTORY }
            .onEach { ev ->
                runCatching { handleRemoteEvent(ev) }
                    .onFailure { Log.d(TAG, "evento flectos/calls ignorato: ${it.message}") }
            }
            .launchIn(scope)
    }

    fun subscribe(publicKey: String) {
        val prev = subscribedPubkey
        if (prev != null && prev != publicKey) {
            wsClient.unsubscribe(subId(prev))
            lastSeenRemoteCreatedAt = 0L
            lastPublishedDigest = null
        }
        subscribedPubkey = publicKey
        wsClient.subscribe(
            subId(publicKey),
            mapOf(
                "kinds" to listOf(CallHistorySyncPolicy.KIND_CALL_HISTORY),
                "authors" to listOf(publicKey),
                "#d" to listOf(CallHistorySyncPolicy.CALL_HISTORY_D),
                "limit" to 1,
            ),
        )
    }

    fun unsubscribe(publicKey: String) {
        if (subscribedPubkey == publicKey) subscribedPubkey = null
        pushJob?.cancel()
        pushJob = null
        lastSeenRemoteCreatedAt = 0L
        lastPublishedDigest = null
        wsClient.unsubscribe(subId(publicKey))
    }

    private fun subId(publicKey: String): String = "call-history-${publicKey.take(16)}"

    private fun readClearedMap(pubkey: String, migrateLegacy: Boolean = false): Map<String, Long> {
        val raw = readEncryptedCallsClearedJson(context, keystoreCrypto, pubkey, migrateOnRead = migrateLegacy)
            ?: return emptyMap()
        val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return emptyMap()
        val out = mutableMapOf<String, Long>()
        obj.entrySet().forEach { (k, v) ->
            if (hex64.matches(k) && v.isJsonPrimitive && v.asJsonPrimitive.isNumber) {
                val ts = runCatching { v.asLong }.getOrNull()
                if (ts != null && ts > 0L) out[k.lowercase()] = ts
            }
        }
        return out
    }

    private fun writeClearedMap(pubkey: String, map: Map<String, Long>) {
        val obj = JsonObject().apply {
            map.forEach { (peer, ts) -> addProperty(peer.lowercase(), ts) }
        }
        writeEncryptedCallsClearedJson(context, keystoreCrypto, pubkey, obj.toString())
    }

    suspend fun recordLocalCall(record: CallRecordEntity) {
        if (!databaseHolder.isReady()) return
        val dao = callHistoryDao.get()
        val existing = dao.getById(record.callId)
        val merged = if (existing != null) CallHistorySyncPolicy.mergeCallRecord(existing, record) else record
        dao.upsert(merged)
        schedulePush()
    }

    fun markConversationCleared(peerPubkey: String) {
        val myPub = keyManager.getPublicKeyHex() ?: return
        if (!hex64.matches(peerPubkey)) return
        val key = peerPubkey.lowercase()
        val nowSec = System.currentTimeMillis() / 1000L
        val current = readClearedMap(myPub).toMutableMap()
        current[key] = maxOf(current[key] ?: 0L, nowSec)
        writeClearedMap(myPub, current)
        schedulePush()
    }

    fun schedulePush(delayMs: Long = PUSH_DEBOUNCE_MS) {
        if (keyManager.getPublicKeyHex() == null || !databaseHolder.isReady()) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(delayMs)
            flushPush()
        }
    }

    private suspend fun flushPush() = pushMutex.withLock {
        val myPub = keyManager.getPublicKeyHex() ?: return@withLock
        if (!databaseHolder.isReady()) return@withLock
        val calls = callHistoryDao.get().getAll()
        val cleared = readClearedMap(myPub, migrateLegacy = true)
        // Mai sovrascrivere lo storico remoto con uno snapshot completamente vuoto.
        if (calls.isEmpty() && cleared.isEmpty()) return@withLock
        val payload = CallHistorySyncPolicy.serializePayload(calls, cleared)
        if (payload == lastPublishedDigest) return@withLock

        val encrypted = runCatching { nip17.nip44EncryptSelfAny(payload) }.getOrNull() ?: return@withLock
        val nowSec = System.currentTimeMillis() / 1000L
        val createdAt = maxOf(nowSec, lastSeenRemoteCreatedAt + 1L)
        val event = runCatching {
            nip17.signEventAny(
                kind = CallHistorySyncPolicy.KIND_CALL_HISTORY,
                content = encrypted,
                tags = listOf(listOf("d", CallHistorySyncPolicy.CALL_HISTORY_D)),
                createdAt = createdAt,
            )
        }.getOrNull() ?: return@withLock

        wsClient.publish(event)
        lastSeenRemoteCreatedAt = maxOf(lastSeenRemoteCreatedAt, event.createdAt)
        lastPublishedDigest = payload
        Log.d(TAG, "flectos/calls pubblicato (${calls.size} chiamate)")
    }

    private suspend fun handleRemoteEvent(event: NostrEvent) {
        if (!databaseHolder.isReady()) return
        val myPub = keyManager.getPublicKeyHex() ?: return
        if (event.pubkey != myPub) return
        val dTag = event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1)
        if (dTag != CallHistorySyncPolicy.CALL_HISTORY_D) return
        if (event.content.isBlank() || event.content.contains("?iv=")) return

        val plaintext = runCatching { nip17.nip44DecryptSelfAny(event.content) }.getOrNull() ?: return
        val parsed = CallHistorySyncPolicy.parsePayload(plaintext) ?: return

        if (event.createdAt > lastSeenRemoteCreatedAt) {
            lastSeenRemoteCreatedAt = event.createdAt
        }

        // Merge monotonico dei tombstone `cleared`.
        val localCleared = readClearedMap(myPub, migrateLegacy = true)
        val mergedCleared = localCleared.toMutableMap()
        var clearedChanged = false
        for ((peer, ts) in parsed.cleared) {
            if (ts > (mergedCleared[peer] ?: 0L)) {
                mergedCleared[peer] = ts
                clearedChanged = true
            }
        }
        if (clearedChanged) writeClearedMap(myPub, mergedCleared)

        val dao = callHistoryDao.get()
        for ((peer, ts) in mergedCleared) {
            dao.deleteOlderThan(peer, ts)
        }

        val toMerge = parsed.calls.filter { it.startedAt > (mergedCleared[it.peerPubkey] ?: 0L) }
        val updated = mutableListOf<CallRecordEntity>()
        for (remote in toMerge) {
            val local = dao.getById(remote.callId)
            val merged = if (local != null) CallHistorySyncPolicy.mergeCallRecord(local, remote) else remote
            if (local == null || local != merged) {
                updated.add(merged)
            }
        }
        if (updated.isNotEmpty()) {
            dao.upsertAll(updated)
        }

        val localAfter = dao.getAll()
        val mergedDigest = CallHistorySyncPolicy.serializePayload(localAfter, mergedCleared)
        val remoteDigest = CallHistorySyncPolicy.serializePayload(parsed.calls, parsed.cleared)
        if (mergedDigest == remoteDigest) {
            lastPublishedDigest = mergedDigest
            return
        }

        val clearedAhead = mergedCleared.any { (peer, ts) -> ts > (parsed.cleared[peer] ?: 0L) }
        val callsAhead = CallHistorySyncPolicy.serializePayload(
            CallHistorySyncPolicy.mergeCallLists(localAfter, parsed.calls, mergedCleared),
            mergedCleared,
        ) != remoteDigest

        if ((clearedAhead || callsAhead) && mergedDigest != lastPublishedDigest) {
            schedulePush(REPUSH_DEBOUNCE_MS)
        }
    }

    /**
     * Invia una singola copia `toRecipient` (rumor `kind:25056` in `kind:1059`) al
     * destinatario quando una chiamata in uscita non riceve risposta.
     */
    suspend fun sendMissedCallTrace(
        peerPubkeyHex: String,
        callId: String,
        media: String,
        startedAt: Long,
    ) {
        val content = CallHistorySyncPolicy.buildMissedCallTraceContent(callId, media, startedAt)
        val wrap = runCatching {
            nip17.createRecipientOnlyControlGiftWrapAny(
                kind = CallHistorySyncPolicy.KIND_CALL_MISSED_TRACE,
                content = content,
                extraRumorTags = listOf(listOf("call-id", callId), listOf("call-type", media)),
                recipientPubkeyHex = peerPubkeyHex,
                rumorCreatedAt = startedAt,
            )
        }.getOrElse {
            Log.d(TAG, "creazione traccia chiamata persa fallita: ${it.message}")
            return
        }
        wsClient.publish(wrap, skipOwnInbox = true)
        val cached = dmRelayRepository.cachedRelaysOrEmpty(peerPubkeyHex)
        if (cached.isNotEmpty()) {
            scope.launch { wsClient.publishTo(wrap, cached, skipAlreadyInPool = true) }
        } else {
            scope.launch {
                val discovered = runCatching { dmRelayRepository.fetchDmRelays(peerPubkeyHex) }.getOrDefault(emptyList())
                if (discovered.isNotEmpty()) {
                    wsClient.publishTo(wrap, discovered, skipAlreadyInPool = true)
                }
            }
        }
    }

    /**
     * Gestisce una traccia di chiamata persa offline ricevuta via NIP-59 (`kind:25056`).
     * Rispetta blocchi, `callsAllowFrom`, `cleared` e non declassa mai una chiamata risposta.
     */
    suspend fun handleMissedCallTrace(senderPubkey: String, content: String, createdAt: Long) {
        if (!databaseHolder.isReady()) return
        val myPub = keyManager.getPublicKeyHex() ?: return
        if (senderPubkey == myPub) return
        if (runCatching { blockedDao.get().isBlocked(senderPubkey) }.getOrDefault(true)) return
        val settings = callSettings.current()
        if (settings.allowFrom == CallsAllowFrom.CONTACTS &&
            !runCatching { savedContactDao.get().isSaved(senderPubkey) }.getOrDefault(false)
        ) {
            return
        }
        val trace = CallHistorySyncPolicy.parseMissedCallTrace(content, createdAt) ?: return
        val peer = senderPubkey.lowercase()
        val clearedAt = readClearedMap(myPub)[peer] ?: 0L
        if (trace.startedAt <= clearedAt) return

        val incoming = CallRecordEntity(
            callId = trace.callId,
            conversationId = peer,
            peerPubkey = peer,
            direction = CallRecordEntity.DIR_IN,
            outcome = CallRecordEntity.OUTCOME_MISSED,
            media = if (trace.media == NipAC.CallType.VIDEO.wire) CallRecordEntity.MEDIA_VIDEO else CallRecordEntity.MEDIA_VOICE,
            startedAt = trace.startedAt,
            durationSec = 0L,
            relayUsed = false,
            addressExposed = false,
        )
        val dao = callHistoryDao.get()
        val existing = dao.getById(incoming.callId)
        val merged = if (existing != null) CallHistorySyncPolicy.mergeCallRecord(existing, incoming) else incoming
        if (existing == null || existing != merged) {
            dao.upsert(merged)
            schedulePush()
        }

        val nowSec = System.currentTimeMillis() / 1000L
        if (existing == null && !appState.isForeground && (nowSec - trace.startedAt) <= CallHistorySyncPolicy.MISSED_TRACE_NOTIFY_MAX_AGE_SEC) {
            val nickname = runCatching { contactDao.get().getContactOnce(peer)?.nickname }.getOrNull()
            val profile = runCatching { profileDao.get().getProfileOnce(peer) }.getOrNull()
            val name = DisplayNameResolver.resolve(nickname, profile, peer)
            callNotifier.showMissed(name, peer)
        }
    }
}

/**
 * Legge i marker `flectos_calls_cleared` dallo store cifrato `SecurePreferences`,
 * migrando in modo retrocompatibile eventuali file legacy in chiaro quando
 * [migrateOnRead] è true (da chiamare su `Dispatchers.IO`, PRIV-11).
 */
internal fun readEncryptedCallsClearedJson(
    context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
    pubkey: String,
    migrateOnRead: Boolean = false,
): String? {
    val suffix = pubkey.take(16).lowercase()
    val secureName = "flectos_calls_cleared_enc_$suffix"
    val legacyName = "flectos_calls_cleared_$suffix"
    val secure = SecurePreferences(context, secureName, keystoreCrypto)
    val existing = secure.getString("map", null)
    val legacy = context.getSharedPreferences(legacyName, Context.MODE_PRIVATE).getString("map", null)
    if (existing != null) {
        if (migrateOnRead && legacy != null) context.deleteSharedPreferences(legacyName)
        return existing
    }
    if (legacy != null && migrateOnRead) {
        if (secure.edit().putString("map", legacy).commit()) {
            context.deleteSharedPreferences(legacyName)
        }
    }
    return legacy
}

/** Scrive i marker `flectos_calls_cleared` esclusivamente nello store cifrato (PRIV-11). */
internal fun writeEncryptedCallsClearedJson(
    context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
    pubkey: String,
    json: String,
) {
    val suffix = pubkey.take(16).lowercase()
    val secure = SecurePreferences(context, "flectos_calls_cleared_enc_$suffix", keystoreCrypto)
    secure.edit().putString("map", json).apply()
}
