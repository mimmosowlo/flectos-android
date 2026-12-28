package com.flectos.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "flectos_settings")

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

@Singleton
class RelayRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        fun isValidRelayUrl(url: String): Boolean = isValidRelayUrlImpl(url)
        fun isValidUploadServerUrl(url: String): Boolean = isValidUploadServerUrlImpl(url)
        // Allineata al sito (src/store/relayStore.ts). Due client Flectos devono
        // pubblicare i gift wrap sullo stesso insieme di relay: prima l'app ne aveva
        // uno che il sito considera dannoso e le mancavano i due che il sito ha in
        // più. Il 2026-11-21 relay.0xchat.com (NXDOMAIN) è stato sostituito da
        // nostr.mom, verificato: serve kind:1059 recenti senza AUTH.
        val DEFAULT_RELAYS = listOf(
            "wss://nos.lol",
            "wss://relay.primal.net",
            "wss://relay.damus.io",
            "wss://nostr.mom"
        )

        // Relay da ritirare anche a chi ha già una lista salvata: fonti di errori
        // AUTH/timeout senza beneficio. Cambiare solo DEFAULT_RELAYS non basterebbe,
        // perché vale unicamente per le nuove installazioni — chi ha l'app da prima
        // resterebbe sul relay guasto per sempre. Il ritiro vale UNA VOLTA per le
        // liste salvate prima di RELAY_LIST_VERSION: se l'utente poi lo riaggiunge
        // a mano, resta (prima spariva in silenzio a ogni lettura).
        private val DEPRECATED_RELAYS = setOf(
            "wss://nostr.wine",
            "wss://nostr.bans",
            "wss://relay.nostr.band",
            // 503 continuativo, verificato il 2026-08-27 con una richiesta diretta e
            // da due sessioni di test indipendenti. Aggiunto ai default il giorno
            // prima proprio per allinearsi al sito: era un relay guasto, propagato.
            "wss://relay.snort.social",
            // NXDOMAIN, verificato il 2026-11-21 sui resolver pubblici.
            "wss://relay.0xchat.com"
        )

        // Un relay ritirato che era un DEFAULT ha un sostituto: chi lo aveva in
        // lista riceve il rimpiazzo, altrimenti la sola rimozione lascerebbe gli
        // utenti esistenti con un relay in meno dei nuovi. Parità col sito
        // (REPLACED_RELAYS in src/store/relayStore.ts).
        private val REPLACED_RELAYS = mapOf(
            "wss://relay.0xchat.com" to "wss://nostr.mom"
        )

        /**
         * Versione della lista salvata, parità con RELAY_STORE_VERSION del sito.
         * Si incrementa quando si ritira un relay (DEPRECATED_RELAYS o
         * REPLACED_RELAYS): il ritiro gira una volta per chi ha la lista vecchia.
         * Assente = 0, cioè salvata prima di questa regola.
         */
        const val RELAY_LIST_VERSION = 1

        /**
         * Controllo a ogni lettura (fix SEC-12): solo URL validi, niente doppioni,
         * ordinata. Vuota → default. NON tocca i relay ritirati.
         */
        fun sanitizeRelays(stored: Collection<String>?): List<String> =
            stored.orEmpty().filter { isValidRelayUrl(it) }.distinct().sorted()
                .ifEmpty { DEFAULT_RELAYS }

        /**
         * Ritiro una tantum: sostituisce i relay ritirati che hanno un rimpiazzo,
         * scarta i deprecati, poi `sanitizeRelays`.
         */
        fun migrateStoredRelays(stored: Collection<String>?): List<String> =
            sanitizeRelays(stored.orEmpty()
                .map { REPLACED_RELAYS[it] ?: it }
                .filter { it !in DEPRECATED_RELAYS })

        /** La lista in uso, dato quanto salvato e con quale versione. */
        fun effectiveRelays(stored: Collection<String>?, version: Int?): List<String> =
            if ((version ?: 0) < RELAY_LIST_VERSION) migrateStoredRelays(stored) else sanitizeRelays(stored)
        const val DEFAULT_UPLOAD_SERVER = "https://nostr.build/api/v2/upload/files"
        // Server Blossom per i MEDIA CIFRATI E2E: i server NIP-96 rifiutano il
        // ciphertext octet-stream, Blossom lo accetta (store di blob per SHA-256).
        //
        // Il default è il Blossom di FLECTOS, lo stesso del sito. Prima qui c'era
        // blossom.primal.net: un server di terzi, che non conosce l'utente e rifiuta
        // l'upload — voce e immagini fallivano con un generico "controlla la
        // connessione". Non si notava finché il valore salvato sopravviveva; bastava
        // reinstallare o cancellare i dati per ritrovarsi sul default sbagliato.
        // Chi ha già un valore salvato lo mantiene: cambia solo il default.
        const val DEFAULT_BLOSSOM_SERVER = "https://flectos.com/blossom"
        // Fase 4 — Inbox relay personale (paid-only, gating lato server). URL per-pubkey:
        // "<host>/<pubkeyHex>". host di default = produzione.
        const val DEFAULT_INBOX_HOST = "wss://inbox.flectos.com"
        fun inboxRelayUrl(host: String, pubkeyHex: String) = "$host/$pubkeyHex"
        private val RELAY_KEY = stringSetPreferencesKey("relay_list")
        private val RELAY_VERSION_KEY = intPreferencesKey("relay_list_version")
        private val UPLOAD_SERVER_KEY = stringPreferencesKey("nip96_upload_server")
        private val BLOSSOM_SERVER_KEY = stringPreferencesKey("blossom_server")
        private val SHOW_EXTERNAL_AVATARS_KEY = booleanPreferencesKey("show_external_avatars")
        // Parità col web (settingsStore.ts): di default TRUE — il preview
        // nell'elenco chat è il comportamento normale; chi vuole più privacy
        // (es. chat che si condividono in pubblico) lo disattiva.
        private val SHOW_CONVERSATION_PREVIEW_KEY = booleanPreferencesKey("show_conversation_preview")
        private val RELAY_DISCOVERY_KEY = booleanPreferencesKey("relay_discovery")
        private val AUTO_BACKUP_ON_KEY = booleanPreferencesKey("auto_backup_on")
        private val SYNC_BLOCKS_KEY = booleanPreferencesKey("sync_blocks")
        private val SYNC_CONTACTS_KEY = booleanPreferencesKey("sync_contacts")
        private val SYNC_NICKNAMES_KEY = booleanPreferencesKey("sync_nicknames")
        private val ATTACHMENT_RETENTION_KEY = intPreferencesKey("attachment_retention_days")
        private val COMPRESS_PHOTOS_KEY = booleanPreferencesKey("compress_photos")
        private val INBOX_HOST_KEY = stringPreferencesKey("inbox_host")
        // Chiave storica GLOBALE dell'attivazione inbox. Non più letta: sostituita da
        // una chiave per-pubkey (vedi inboxEnabledKey). Resta qui solo per poterla
        // cancellare — vedi pruneLegacyInboxFlag.
        private val LEGACY_INBOX_ENABLED_KEY = booleanPreferencesKey("inbox_enabled")

        /**
         * L'attivazione dell'inbox è PER IDENTITÀ, non globale: questo DataStore è
         * condiviso da tutti gli account (a differenza del DB, che è per-account —
         * vedi AccountsRepository.activeDbName). Con una chiave unica, uno switch di
         * account portava il flag della vecchia identità in quella nuova, che finiva
         * per connettersi a un inbox non suo (rifiutato dal gating server) o, peggio,
         * a pubblicare un kind:10050 sbagliato. Lo switch NON passa dal logout
         * (AccountsRepository.activate), quindi azzerare il flag al logout non
         * sarebbe bastato.
         */
        /**
         * Le chiavi per-identità usano un'ETICHETTA derivata dalla pubkey, non la
         * pubkey stessa.
         *
         * Il nome di una preferenza DataStore è in chiaro nel file: con la pubkey
         * dentro, quel file elencava quali identità Nostr hanno usato questo
         * dispositivo — lo stesso metadato che `allowBackup="false"` e gli store
         * cifrati esistono per non far uscire. L'etichetta è i primi 16 byte di
         * SHA-256(pubkey): sufficiente a separare le identità, inutile a
         * identificarle senza sapere già quale pubkey cercare.
         *
         * NB: non è un segreto — chi conosce una pubkey può ricalcolarla. Toglie
         * l'enumerazione, non la verifica mirata. Per quest'ultima servirebbe un
         * salt persistito, che però va custodito e sarebbe un'altra cosa da
         * perdere; qui il guadagno non lo giustifica.
         */
        internal fun etichettaIdentita(pubkeyHex: String): String {
            val d = java.security.MessageDigest.getInstance("SHA-256")
                .digest(pubkeyHex.lowercase().toByteArray(Charsets.UTF_8))
            return d.take(16).joinToString("") { "%02x".format(it) }
        }

        private fun inboxEnabledKey(pubkeyHex: String) =
            booleanPreferencesKey("inbox_enabled_${etichettaIdentita(pubkeyHex)}")

        // Chiavi del formato precedente (pubkey in chiaro nel nome). Lette come
        // fallback e riscritte nella forma nuova al primo aggiornamento: senza
        // questo, aggiornare l'app avrebbe azzerato il flag dell'inbox e la
        // soglia anti-rollback del kind:10050, che è una protezione vera.
        private fun inboxEnabledKeyLegacy(pubkeyHex: String) =
            booleanPreferencesKey("inbox_enabled_${pubkeyHex.lowercase()}")

        /**
         * L'utente ha spento l'inbox DI PROPOSITO.
         *
         * Separata da `inbox_enabled` perché le due cose rispondono a domande
         * diverse: `inbox_enabled` dice se l'inbox è attiva ADESSO, questa dice
         * che l'utente ha scelto di non volerla. Senza la distinzione, spegnere
         * l'inbox non serviva a niente: `reconcileInbox()` la riaccendeva al
         * primo avvio vedendo l'entitlement attivo, e l'idratazione dal proprio
         * kind:10050 faceva lo stesso trovando l'inbox in una copia che
         * `activate()` aveva appena ripubblicato. Cioè lo switch nelle
         * impostazioni tornava indietro da solo, e i messaggi continuavano a
         * passare da un relay dell'operatore.
         *
         * Un entitlement attivo dice che l'utente PUÒ usare l'inbox, non che la
         * VUOLE. Questa chiave è l'unica che porta la sua volontà, e vince su
         * tutto il resto finché non la cambia lui.
         */
        private fun inboxOptOutKey(pubkeyHex: String) =
            booleanPreferencesKey("inbox_opt_out_${etichettaIdentita(pubkeyHex)}")

        /**
         * created_at del kind:10050 più recente che abbiamo applicato o pubblicato.
         * Persistito perché kind:10050 è replaceable e i relay servono copie stantie:
         * tenendo la soglia solo in memoria, a ogni riavvio riparte da zero e il primo
         * evento che arriva vince, fosse anche antecedente all'ultima scelta
         * dell'utente. Così invece una versione più vecchia non può mai sovrascriverla.
         */
        private fun inboxDmRelayListAtKey(pubkeyHex: String) =
            longPreferencesKey("inbox_10050_at_${etichettaIdentita(pubkeyHex)}")

        private fun inboxDmRelayListAtKeyLegacy(pubkeyHex: String) =
            longPreferencesKey("inbox_10050_at_${pubkeyHex.lowercase()}")

        /**
         * Relay visti nell'ultimo kind:10050 PROPRIO. Serve a non cancellare, quando
         * lo ripubblichiamo, i relay dichiarati da un ALTRO client: la lista relay è
         * locale a ogni dispositivo e non viene sincronizzata, quindi l'app e il sito
         * ne hanno di diverse. Senza questa memoria, attivare l'inbox dall'app
         * riscriveva il 10050 con la sola lista Android, facendo sparire i relay
         * aggiunti sul sito — e chi scrive smetteva di recapitare lì, in silenzio.
         */
        private fun knownDmRelaysKey(pubkeyHex: String) =
            stringSetPreferencesKey("dm_relays_seen_${etichettaIdentita(pubkeyHex)}")

        private fun knownDmRelaysKeyLegacy(pubkeyHex: String) =
            stringSetPreferencesKey("dm_relays_seen_${pubkeyHex.lowercase()}")

        private fun backupPromptShaKey(pubkeyHex: String) =
            stringPreferencesKey("backup_prompt_sha_${etichettaIdentita(pubkeyHex)}")

        private fun pinnedConversationsKey(pubkeyHex: String) =
            stringSetPreferencesKey("pinned_chats_${etichettaIdentita(pubkeyHex)}")

        private fun mutedConversationsKey(pubkeyHex: String) =
            stringSetPreferencesKey("muted_chats_${etichettaIdentita(pubkeyHex)}")

        private fun manualUnreadConversationsKey(pubkeyHex: String) =
            stringSetPreferencesKey("manual_unread_chats_${etichettaIdentita(pubkeyHex)}")

        private fun archivedConversationsKey(pubkeyHex: String) =
            stringSetPreferencesKey("archived_chats_${etichettaIdentita(pubkeyHex)}")

        private fun verifiedContactsKey(pubkeyHex: String) =
            stringSetPreferencesKey("verified_contacts_${etichettaIdentita(pubkeyHex)}")

        /** Stable sort: pinned items stay first while preserving existing relative order. */
        fun <T> sortPinnedFirst(items: List<T>, pinnedIds: Set<String>, idOf: (T) -> String): List<T> {
            if (pinnedIds.isEmpty() || items.size <= 1) return items
            val (top, rest) = items.partition { idOf(it) in pinnedIds }
            return top + rest
        }
    }

    private val mutedCache = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    // Fix SEC-12: filtra URL invalidi al restore da DataStore — un'app malevola
    // o un backup corrotto potrebbero aver scritto URL non-wss nel datastore.
    val relays: Flow<List<String>> = context.dataStore.data
        .map { prefs ->
            // Il fallback copre anche il caso in cui il filtro svuoti la lista: senza,
            // chi avesse SOLO relay deprecati resterebbe senza alcun relay.
            effectiveRelays(prefs[RELAY_KEY], prefs[RELAY_VERSION_KEY])
        }

    /**
     * Ogni scrittura parte dalla lista IN USO (già migrata se era vecchia) e
     * segna la versione corrente: da lì in poi le scelte dell'utente restano,
     * anche un relay ritirato riaggiunto apposta.
     */
    private suspend fun editRelays(change: (List<String>) -> List<String>) {
        context.dataStore.edit { prefs ->
            val current = effectiveRelays(prefs[RELAY_KEY], prefs[RELAY_VERSION_KEY])
            // Non permettere lista vuota
            prefs[RELAY_KEY] = change(current).toSet().ifEmpty { DEFAULT_RELAYS.toSet() }
            prefs[RELAY_VERSION_KEY] = RELAY_LIST_VERSION
        }
    }

    suspend fun addRelay(url: String) {
        // Fix SEC-8: validazione URL più rigorosa — controlla schema e hostname.
        if (!isValidRelayUrl(url)) throw IllegalArgumentException("URL relay non valido: richiesto wss://<hostname>")
        editRelays { it + url }
    }

    suspend fun removeRelay(url: String) = editRelays { it - url }

    suspend fun resetToDefaults() = editRelays { DEFAULT_RELAYS }

    val uploadServer: Flow<String> = context.dataStore.data
        .map { prefs -> prefs[UPLOAD_SERVER_KEY] ?: DEFAULT_UPLOAD_SERVER }

    suspend fun setUploadServer(url: String) {
        require(url.startsWith("https://")) { "Il server NIP-96 deve usare https://" }
        context.dataStore.edit { prefs -> prefs[UPLOAD_SERVER_KEY] = url }
    }

    val blossomServer: Flow<String> = context.dataStore.data
        .map { prefs -> prefs[BLOSSOM_SERVER_KEY] ?: DEFAULT_BLOSSOM_SERVER }

    suspend fun setBlossomServer(url: String) {
        require(url.startsWith("https://")) { "Il server Blossom deve usare https://" }
        context.dataStore.edit { prefs -> prefs[BLOSSOM_SERVER_KEY] = url }
    }

    suspend fun resetUploadServer() {
        context.dataStore.edit { prefs -> prefs.remove(UPLOAD_SERVER_KEY) }
    }

    val showExternalAvatars: Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[SHOW_EXTERNAL_AVATARS_KEY] ?: false }

    suspend fun setShowExternalAvatars(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[SHOW_EXTERNAL_AVATARS_KEY] = enabled }
    }

    // Parità col web (settingsStore.showConversationPreview, default true): mostra
    // l'anteprima dell'ultimo messaggio sotto il nome nella lista chat. Disattivato,
    // la lista mostra solo l'orario (e i non letti) — utile se la chat è visibile
    // a qualcuno alle spalle dell'utente.
    val showConversationPreview: Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[SHOW_CONVERSATION_PREVIEW_KEY] ?: true }

    suspend fun setShowConversationPreview(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[SHOW_CONVERSATION_PREVIEW_KEY] = enabled }
    }

    // Discovery relay per il fetch profili/relay-list (NIP-65, opt-in, default OFF).
    // Stessa scelta di privacy del web: ON = fan-out sui relay ANNUNCIATI dal target
    // (kind:10002). Migliora la copertura ma un target malevolo può includere nel
    // proprio NIP-65 un relay che controlla e ricavare il nostro IP quando apriamo
    // la sua chat (zero-click). Su Android accende il path NIP-65 in ProfileRepository.
    val relayDiscovery: Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[RELAY_DISCOVERY_KEY] ?: false }

    suspend fun setRelayDiscovery(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[RELAY_DISCOVERY_KEY] = enabled }
    }

    // Auto-backup on app open (scelta utente, default ON). Usato da BackupAuto
    // per decidere se lanciare il backup automatico dopo un onResume.
    val autoBackupOn: Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[AUTO_BACKUP_ON_KEY] ?: true }

    suspend fun setAutoBackupOn(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[AUTO_BACKUP_ON_KEY] = enabled }
    }

    // Sync cifrato della block list via NIP-51 kind:10000 (opt-in, default OFF).
    val syncBlocks: Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[SYNC_BLOCKS_KEY] ?: false }

    suspend fun setSyncBlocks(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[SYNC_BLOCKS_KEY] = enabled }
    }

    // Sync cifrato della rubrica via NIP-51 kind:30000 (opt-in, default OFF).
    val syncContacts: Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[SYNC_CONTACTS_KEY] ?: false }

    suspend fun setSyncContacts(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[SYNC_CONTACTS_KEY] = enabled }
    }

    // Sync cifrato dei soprannomi via NIP-78 kind:30078 (opt-in, default OFF).
    val syncNicknames: Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[SYNC_NICKNAMES_KEY] ?: false }

    suspend fun setSyncNicknames(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[SYNC_NICKNAMES_KEY] = enabled }
    }

    // Giorni di conservazione degli allegati chat in /allegati (0 = mai). Default 360.
    val attachmentRetentionDays: Flow<Int> = context.dataStore.data
        .map { prefs -> prefs[ATTACHMENT_RETENTION_KEY] ?: 360 }

    suspend fun setAttachmentRetentionDays(days: Int) {
        context.dataStore.edit { prefs -> prefs[ATTACHMENT_RETENTION_KEY] = days.coerceAtLeast(0) }
    }

    // Photo compression before E2EE upload (default ON; users can disable it in Settings or per-send).
    val compressPhotos: Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[COMPRESS_PHOTOS_KEY] ?: true }

    suspend fun setCompressPhotos(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[COMPRESS_PHOTOS_KEY] = enabled }
    }

    // Fase 4 — attivazione dell'inbox relay personale, PER IDENTITÀ (default OFF).
    // Fallback sulla chiave legacy (pubkey in chiaro nel nome): senza, aggiornare
    // l'app spegneva l'inbox a chi l'aveva attiva, in silenzio.
    fun inboxEnabled(pubkeyHex: String): Flow<Boolean> = context.dataStore.data
        .map { prefs ->
            prefs[inboxEnabledKey(pubkeyHex)] ?: prefs[inboxEnabledKeyLegacy(pubkeyHex)] ?: false
        }

    val inboxHost: Flow<String> = context.dataStore.data
        .map { prefs -> prefs[INBOX_HOST_KEY] ?: DEFAULT_INBOX_HOST }

    suspend fun setInboxEnabled(pubkeyHex: String, enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[inboxEnabledKey(pubkeyHex)] = enabled
            // Migrazione: il valore vive ora sotto la chiave nuova, e quella
            // vecchia — che aveva la pubkey nel nome — va tolta dal file.
            prefs.remove(inboxEnabledKeyLegacy(pubkeyHex))
        }
    }

    /** L'utente ha spento l'inbox di proposito? Vedi inboxOptOutKey. */
    fun inboxOptOut(pubkeyHex: String): Flow<Boolean> = context.dataStore.data
        .map { prefs -> prefs[inboxOptOutKey(pubkeyHex)] ?: false }

    /**
     * Registra la volontà dell'utente. Da chiamare SOLO da un'azione esplicita
     * (lo switch nelle impostazioni, l'acquisto del piano): mai dalle
     * riconciliazioni automatiche, che è il punto di avere questa chiave.
     */
    suspend fun setInboxOptOut(pubkeyHex: String, optOut: Boolean) {
        context.dataStore.edit { prefs -> prefs[inboxOptOutKey(pubkeyHex)] = optOut }
    }

    /** created_at dell'ultimo kind:10050 applicato o pubblicato (0 se mai). */
    suspend fun inboxDmRelayListAt(pubkeyHex: String): Long =
        context.dataStore.data.map {
            // Il fallback qui è la soglia anti-rollback: perderla farebbe vincere
            // il primo kind:10050 che arriva, anche se più vecchio dell'ultima
            // scelta dell'utente.
            it[inboxDmRelayListAtKey(pubkeyHex)] ?: it[inboxDmRelayListAtKeyLegacy(pubkeyHex)] ?: 0L
        }.first()

    /** Relay dell'ultimo kind:10050 proprio osservato (vuoto se mai visto). */
    suspend fun knownDmRelays(pubkeyHex: String): Set<String> =
        context.dataStore.data.map {
            it[knownDmRelaysKey(pubkeyHex)] ?: it[knownDmRelaysKeyLegacy(pubkeyHex)] ?: emptySet()
        }.first()

    suspend fun setKnownDmRelays(pubkeyHex: String, urls: Set<String>) {
        context.dataStore.edit { prefs ->
            prefs[knownDmRelaysKey(pubkeyHex)] = urls
            prefs.remove(knownDmRelaysKeyLegacy(pubkeyHex))
        }
    }

    suspend fun setInboxDmRelayListAt(pubkeyHex: String, createdAt: Long) {
        context.dataStore.edit { prefs ->
            val prev = prefs[inboxDmRelayListAtKey(pubkeyHex)]
                ?: prefs[inboxDmRelayListAtKeyLegacy(pubkeyHex)] ?: 0L
            if (createdAt > prev) prefs[inboxDmRelayListAtKey(pubkeyHex)] = createdAt
            prefs.remove(inboxDmRelayListAtKeyLegacy(pubkeyHex))
        }
    }

    /**
     * Cancella la vecchia chiave globale `inbox_enabled`. Non va migrata verso una
     * chiave per-pubkey: il valore non dice A QUALE identità appartenesse, e
     * assegnarlo a quella attiva sarebbe una tirata a indovinare. Lo stato corretto
     * viene ricostruito dal proprio kind:10050 (InboxRepository.reconcileFromOwnDmRelayList).
     */
    suspend fun pruneLegacyInboxFlag() {
        context.dataStore.edit { prefs -> prefs.remove(LEGACY_INBOX_ENABLED_KEY) }
    }

    /** Ultimo sha256 di backup già ripristinato, creato o ignorato su questo telefono. */
    suspend fun backupPromptHandledSha(pubkeyHex: String): String? =
        context.dataStore.data.map { it[backupPromptShaKey(pubkeyHex)] }.first()

    suspend fun setBackupPromptHandledSha(pubkeyHex: String, sha256Hex: String) {
        context.dataStore.edit { prefs ->
            prefs[backupPromptShaKey(pubkeyHex)] = sha256Hex.lowercase()
        }
    }

    fun pinnedConversations(pubkeyHex: String): Flow<Set<String>> =
        context.dataStore.data.map { it[pinnedConversationsKey(pubkeyHex)] ?: emptySet() }

    fun mutedConversations(pubkeyHex: String): Flow<Set<String>> =
        context.dataStore.data.map { prefs ->
            val set = prefs[mutedConversationsKey(pubkeyHex)] ?: emptySet()
            mutedCache[pubkeyHex.lowercase()] = set
            set
        }

    suspend fun togglePinnedConversation(pubkeyHex: String, conversationId: String) {
        if (conversationId.isBlank()) return
        context.dataStore.edit { prefs ->
            val key = pinnedConversationsKey(pubkeyHex)
            val current = prefs[key] ?: emptySet()
            prefs[key] = if (conversationId in current) current - conversationId else current + conversationId
        }
    }

    suspend fun toggleMutedConversation(pubkeyHex: String, conversationId: String) {
        if (conversationId.isBlank()) return
        var updated: Set<String> = emptySet()
        context.dataStore.edit { prefs ->
            val key = mutedConversationsKey(pubkeyHex)
            val current = prefs[key] ?: emptySet()
            updated = if (conversationId in current) current - conversationId else current + conversationId
            prefs[key] = updated
        }
        mutedCache[pubkeyHex.lowercase()] = updated
    }

    fun manualUnreadConversations(pubkeyHex: String): Flow<Set<String>> =
        context.dataStore.data.map { it[manualUnreadConversationsKey(pubkeyHex)] ?: emptySet() }

    suspend fun setManualUnreadConversation(pubkeyHex: String, conversationId: String, unread: Boolean) {
        if (conversationId.isBlank()) return
        context.dataStore.edit { prefs ->
            val key = manualUnreadConversationsKey(pubkeyHex)
            val current = prefs[key] ?: emptySet()
            val next = if (unread) current + conversationId else current - conversationId
            if (next != current) prefs[key] = next
        }
    }

    suspend fun clearManualUnreadConversation(pubkeyHex: String, conversationId: String) {
        setManualUnreadConversation(pubkeyHex, conversationId, false)
    }

    fun archivedConversations(pubkeyHex: String): Flow<Set<String>> =
        context.dataStore.data.map { it[archivedConversationsKey(pubkeyHex)] ?: emptySet() }

    suspend fun toggleArchivedConversation(pubkeyHex: String, conversationId: String) {
        if (conversationId.isBlank()) return
        context.dataStore.edit { prefs ->
            val key = archivedConversationsKey(pubkeyHex)
            val current = prefs[key] ?: emptySet()
            prefs[key] = if (conversationId in current) current - conversationId else current + conversationId
        }
    }

    suspend fun setArchivedConversation(pubkeyHex: String, conversationId: String, archived: Boolean) {
        if (conversationId.isBlank()) return
        context.dataStore.edit { prefs ->
            val key = archivedConversationsKey(pubkeyHex)
            val current = prefs[key] ?: emptySet()
            val next = if (archived) current + conversationId else current - conversationId
            if (next != current) prefs[key] = next
        }
    }

    /** Fast mute check safe from background notification threads (cold-start reads DataStore once). */
    fun isMutedBlocking(pubkeyHex: String, conversationId: String): Boolean {
        val norm = pubkeyHex.lowercase()
        val cached = mutedCache[norm]
        if (cached != null) return conversationId in cached
        val loaded = runCatching {
            kotlinx.coroutines.runBlocking { mutedConversations(norm).first() }
        }.getOrDefault(emptySet())
        mutedCache[norm] = loaded
        return conversationId in loaded
    }

    fun verifiedContacts(pubkeyHex: String): Flow<Set<String>> =
        context.dataStore.data.map { it[verifiedContactsKey(pubkeyHex)] ?: emptySet() }

    suspend fun toggleVerifiedContact(pubkeyHex: String, peerPubkey: String) {
        val norm = peerPubkey.trim().lowercase()
        if (norm.isEmpty()) return
        context.dataStore.edit { prefs ->
            val key = verifiedContactsKey(pubkeyHex)
            val current = prefs[key] ?: emptySet()
            prefs[key] = if (norm in current) current - norm else current + norm
        }
    }
}
