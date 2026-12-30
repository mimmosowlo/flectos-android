package com.flectos.data.backup

import android.content.Context
import android.util.Log
import com.flectos.util.eliminaMediaDecifrati
import dagger.hilt.android.qualifiers.ApplicationContext
import androidx.room.withTransaction
import com.flectos.data.local.BlockedDao
import com.flectos.data.local.CallHistoryDao
import com.flectos.data.local.ContactDao
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.DeletedMessageDao
import com.flectos.data.local.EphemeralTimerDao
import com.flectos.data.local.GroupDao
import com.flectos.data.local.HiddenMessageDao
import com.flectos.data.local.MessageDao
import com.flectos.data.local.PinnedMessageDao
import com.flectos.data.local.ProfileDao
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.SavedContactDao
import com.flectos.data.local.entities.BlockedUserEntity
import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.data.local.entities.ContactEntity
import com.flectos.data.local.entities.DeletedMessageEntity
import com.flectos.data.local.entities.EphemeralTimerEntity
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupKeyEntity
import com.flectos.data.local.entities.GroupMemberEntity
import com.flectos.data.local.entities.HiddenMessageEntity
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.local.entities.PinnedMessageEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.local.entities.SavedContactEntity
import com.flectos.data.remote.BlossomUploader
import com.flectos.data.remote.PublicIpDns
import com.flectos.data.repository.DriveRepository
import java.util.concurrent.TimeUnit
import com.flectos.domain.crypto.KeyManager
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton
import com.flectos.util.leggiCorpoConTetto

private const val TAG = "Backup"

/**
 * Orchestrazione del backup/restore, INTEROPERABILE col web (formato canonico
 * v2, `lib/backup/canonical.ts` — regola IDENTICA sulle due piattaforme):
 *
 * 1. doBackup: dump di tutte le tabelle Room → snapshot CANONICO v2 (righe
 *    oggetto, nomi tabella canonici snake_case, campi camelCase) → cifrato
 *    AES-GCM con la CHIAVE CANONICA del Drive (`driveDbKey()`, escrow-first:
 *    identica per tutti i login e identica al web) → upload Blossom → puntatore
 *    NIP-78 kind:30078 d="flectos/backup" cifrato NIP-44 verso sé. Fallback
 *    alla dbKey legacy solo se la canonica non è ottenibile ora (offline).
 *
 * 2. doRestore: puntatore → blob → verifica SHA-256 → decifratura MULTI-KEY
 *    (canonica prima, legacy dopo: recovery dei backup pre-convergenza) →
 *    riconoscimento formato:
 *      - v2 canonico (prodotto da web O Android): MERGE nel DB locale;
 *      - v1 legacy Android (envelope {formatVersion, snapshot}): MERGE come
 *        prima, inclusi i blob con campi obfuscati da R8 (rescue);
 *      - v1 legacy del web: RIFIUTO PULITO (formato incompatibile);
 *      - versione più nuova: RIFIUTO PULITO ("aggiorna l'app").
 *    Il merge resta MERGE atomico (withTransaction + INSERT OR IGNORE su
 *    messaggi/gruppi/chiavi, upsert sui metadati): mai un wipe.
 *    Se il blob v2 si è decifrato con una chiave legacy e la canonica è
 *    disponibile, RI-PUBBLICA il blob cifrato con la canonica (convergenza).
 *
 * 3. lastBackupInfo: legge il puntatore per mostrare "Ultimo backup: 3 ore fa".
 */
/**
 * Tetto al blob di backup scaricato. Allineato a `MAX_MEDIA_BYTES` di
 * `BlossomUploader` (100 MB): è l'ordine di grandezza del blob più grande che
 * l'app tratta, quindi non taglia un backup legittimo e ferma uno stream infinito.
 */
private const val MAX_BACKUP_BYTES = BackupSnapshot.MAX_BYTES

@Singleton
class BackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messageDao: MessageDao,
    private val contactDao: ContactDao,
    private val profileDao: ProfileDao,
    private val groupDao: GroupDao,
    private val blockedDao: BlockedDao,
    private val deletedMessageDao: DeletedMessageDao,
    private val ephemeralTimerDao: EphemeralTimerDao,
    private val savedContactDao: SavedContactDao,
    private val hiddenMessageDao: HiddenMessageDao,
    private val callHistoryDao: CallHistoryDao,
    private val pinnedMessageDao: PinnedMessageDao,
    private val keyManager: KeyManager,
    private val databaseHolder: DatabaseHolder,
    private val driveRepository: DriveRepository,
    private val relayRepository: RelayRepository,
    private val blossomUploader: BlossomUploader,
    private val backupCrypto: BackupCrypto,
    private val backupPointer: BackupPointerService,
    private val okHttpClient: OkHttpClient,
    private val gson: Gson
) {
    data class BackupResult(val sha256: String, val size: Long, val formatVersion: Int)

    /** Esegue un backup completo in formato canonico v2. Lancia se non
     *  autenticato, chiave assente, upload KO. */
    suspend fun doBackup(): BackupResult = withContext(Dispatchers.IO) {
        val pub = keyManager.getPublicKeyHex() ?: error("Not signed in.")
        // Chiave CANONICA del Drive (escrow-first, parità web resolveDriveDbKey):
        // è la stessa chiave sul web e su Android per la stessa identità, per
        // qualunque metodo di login → i blob sono decifrabili cross-platform.
        // Fallback legacy (offline/convergenza non riuscita): il restore prova
        // comunque entrambe le chiavi, quindi nessun backup diventa illeggibile.
        val dbKey = driveRepository.driveDbKey() ?: driveRepository.dbKey()
            ?: error("Encryption key unavailable.")

        // Snapshot canonico v2: JsonObject espliciti, nessuna serializzazione
        // riflessa dell'envelope (le entity Room — già kept in proguard — sono
        // serializzate da Gson coi loro nomi campo, che SONO i nomi canonici).
        val createdAt = System.currentTimeMillis() / 1000
        val expiredIds = messageDao.getExpiredIds(createdAt)
        messageDao.deleteExpired(createdAt)
        if (expiredIds.isNotEmpty()) eliminaMediaDecifrati(context, expiredIds)
        val tables = JsonObject()
        tables.add("messages", gson.toJsonTree(messageDao.getAll()))
        tables.add("contacts", gson.toJsonTree(contactDao.getAll()))
        tables.add("profiles", gson.toJsonTree(profileDao.getAll()))
        tables.add("groups", com.google.gson.JsonArray().apply {
            groupDao.getAllGroupsForBackup().forEach { add(groupRowToCanonical(gson.toJsonTree(it).asJsonObject)) }
        })
        tables.add("group_members", gson.toJsonTree(groupDao.getAllMembersForBackup()))
        tables.add("group_keys", gson.toJsonTree(groupDao.getAllKeysForBackup()))
        tables.add("blocked_users", gson.toJsonTree(blockedDao.getAllForBackup()))
        tables.add("deleted_messages", gson.toJsonTree(deletedMessageDao.getAll()))
        tables.add("ephemeral_timers", gson.toJsonTree(ephemeralTimerDao.getAll()))
        tables.add("saved_contacts", gson.toJsonTree(savedContactDao.getAllForBackup()))
        tables.add("hidden_messages", gson.toJsonTree(hiddenMessageDao.getAll()))
        tables.add("calls", gson.toJsonTree(callHistoryDao.getAll()))
        tables.add("pinned_messages", gson.toJsonTree(pinnedMessageDao.getAll()))

        val root = JsonObject()
        root.addProperty("format", BackupSnapshot.CANONICAL_FORMAT)
        root.addProperty("formatVersion", BackupSnapshot.CANONICAL_FORMAT_VERSION)
        root.addProperty("pubkey", pub.lowercase())
        root.addProperty("createdAt", createdAt)
        root.addProperty("platform", "android")
        root.addProperty("dbVersion", DB_VERSION)
        root.add("tables", tables)
        val json = root.toString()

        // Cifra (AES-GCM IV||ct, stesso schema byte-per-byte del web).
        val cipherBytes = backupCrypto.encrypt(json, dbKey)
        val size = cipherBytes.size.toLong()

        // Puntatore precedente (per il cleanup dopo upload OK).
        val prev = backupPointer.fetchLatest()

        // Upload Blossom (stesso server dei media).
        val server = relayRepository.blossomServer.first()
        try {
            blossomUploader.upload(cipherBytes, server)
        } catch (e: Exception) {
            throw Exception("Blossom upload failed: ${e.message}", e)
        }
        // Lo SHA-256 del blob (BUD-02: indirizzato per SHA-256).
        val sha256 = blobSha256Hex(cipherBytes)

        // Puntatore NIP-78 cifrato.
        backupPointer.publish(
            BackupPointerService.Pointer(
                sha256 = sha256,
                server = server,
                size = size,
                createdAt = createdAt,
                dbVersion = DB_VERSION,
                formatVersion = BackupSnapshot.CANONICAL_FORMAT_VERSION
            )
        )

        // Cleanup del blob vecchio se esiste ed è diverso. Best-effort: il blob
        // vecchio si cancella SOLO dopo che il nuovo puntatore è pubblicato.
        if (prev != null && prev.sha256 != sha256) {
            try { backupPointer.deleteBlob(prev.server, prev.sha256) }
            catch (e: Exception) { Log.d(TAG, "cleanup blob vecchio: ${e.message}") }
        }
        Log.i(TAG, "Backup canonico v2 OK: sha=${sha256.take(12)}… size=$size")
        runCatching { relayRepository.setBackupPromptHandledSha(pub, sha256) }

        BackupResult(sha256, size, BackupSnapshot.CANONICAL_FORMAT_VERSION)
    }

    /**
     * Ripristina dal puntatore più recente. MERGE (locale vince) in un'unica
     * transazione atomica: non cancella nulla, aggiunge cio' che manca e non
     * declassa i dati locali piu' recenti. Idempotente: rilanciarlo non duplica
     * nulla. Gli errori sono sempre MESSAGGI CHIARI (versione più nuova, altra
     * identità, chiave errata…), mai un wipe né un crash criptico.
     */
    suspend fun doRestore(): BackupPointerService.Pointer = withContext(Dispatchers.IO) {
        val pub = keyManager.getPublicKeyHex() ?: error("Not signed in.")

        // Candidate key: PRIMA la canonica (quella dei backup interop), POI la
        // legacy (backup pre-convergenza). Dedup per contenuto.
        val canonicalKey = driveRepository.driveDbKey()
        val legacyKey = driveRepository.dbKey()
        val candidates = mutableListOf<Pair<ByteArray, Boolean>>() // chiave → èCanonica
        canonicalKey?.let { candidates.add(it to true) }
        legacyKey?.let { l -> if (candidates.none { it.first.contentEquals(l) }) candidates.add(l to false) }
        if (candidates.isEmpty()) error("Encryption key unavailable.")

        val ptr = backupPointer.fetchLatest() ?: error("No backup found.")
        if (ptr.server.isBlank() || !ptr.sha256.matches(HEX64)) {
            error("Malformed backup pointer")
        }
        // Rifiuto pulito in anticipo: il puntatore dichiara un formato più nuovo.
        if (ptr.formatVersion > BackupSnapshot.CANONICAL_FORMAT_VERSION) {
            error("Backup format newer than supported (${ptr.formatVersion} > ${BackupSnapshot.CANONICAL_FORMAT_VERSION}): update the app")
        }

        // 1. Download blob + verifica integrità contro l'hash del puntatore.
        val cipherBytes = downloadBlob(ptr.server, ptr.sha256)
        val sha = blobSha256Hex(cipherBytes)
        if (!sha.equals(ptr.sha256, ignoreCase = true)) {
            error("Blob does not match the pointer (different SHA-256)")
        }

        // 2. Decifratura multi-key: la prima chiave che decifra vince.
        var plainJson: String? = null
        var wonCanonical = false
        for ((key, isCanonical) in candidates) {
            val plain = runCatching { backupCrypto.decrypt(cipherBytes, key) }.getOrNull() ?: continue
            plainJson = String(plain, Charsets.UTF_8)
            wonCanonical = isCanonical
            break
        }
        val json = plainJson
            ?: throw Exception("Decryption failed (wrong key? corrupted backup?)")

        // 3. Riconoscimento formato + validazione + merge.
        val root = try {
            JsonParser.parseString(json).asJsonObject
        } catch (e: Exception) {
            throw Exception("Invalid snapshot JSON")
        }
        when {
            root.get("format")?.let { !it.isJsonNull && it.asString == BackupSnapshot.CANONICAL_FORMAT } == true
                && root.has("formatVersion") -> {
                val fv = runCatching { root.get("formatVersion").asInt }.getOrDefault(Int.MAX_VALUE)
                if (fv > BackupSnapshot.CANONICAL_FORMAT_VERSION) {
                    throw Exception("Backup format newer than supported ($fv > ${BackupSnapshot.CANONICAL_FORMAT_VERSION}): update the app")
                }
                val owner = root.get("pubkey")?.takeIf { !it.isJsonNull }?.asString?.lowercase()
                if (owner == null || owner != pub.lowercase()) {
                    throw Exception("The backup belongs to another identity: restore refused")
                }
                val tables = root.get("tables")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: throw Exception("Snapshot without 'tables'")
                mergeCanonicalTables(tables)
                // 4. Convergenza: decifrato con chiave legacy ma canonica
                //    disponibile → ripubblica il blob cifrato con la canonica.
                if (!wonCanonical && canonicalKey != null) {
                    runCatching {
                        rekeyCanonical(json, canonicalKey, ptr, root.get("dbVersion")?.takeIf { !it.isJsonNull }?.asInt ?: ptr.dbVersion)
                    }.onFailure { Log.w(TAG, "re-key canonico fallito (best-effort): ${it.message}") }
                }
                Log.i(TAG, "Restore canonico v2 (merge) OK, chiave canonica=$wonCanonical")
            }
            root.has("snapshot") -> restoreLegacyAndroid(root, pub)
            root.has("v") && root.has("tables") ->
                throw Exception("Backup v1 created by the web app: update the web app, create a new backup, then retry")
            else -> throw Exception("Unrecognised backup format")
        }
        runCatching { relayRepository.setBackupPromptHandledSha(pub, ptr.sha256) }
        ptr
    }

    /** Info sull'ultimo backup (per la UI), o null. */
    suspend fun lastBackupInfo(): BackupPointerService.Pointer? = backupPointer.fetchLatest()

    // --- formato canonico v2 ---------------------------------------------------

    /**
     * Campi obbligatori per tabella (chiavi primarie + NOT NULL critici): una
     * riga che li omette viene scartata SINGOLARMENTE, il restore prosegue.
     * Parità web: validazione in canonical.ts / database.ts.
     */
    private val requiredFields = mapOf(
        "messages" to listOf("id", "conversationId", "senderPubkey", "content", "createdAt", "isOwn"),
        "contacts" to listOf("pubkey", "nickname"),
        "profiles" to listOf("pubkey"),
        "groups" to listOf("groupId", "name", "groupType", "access", "myRole", "createdAt"),
        "group_members" to listOf("groupId", "pubkey", "role", "addedAt"),
        "group_keys" to listOf("groupId", "keyVersion", "keyHex"),
        "blocked_users" to listOf("pubkey"),
        "deleted_messages" to listOf("rumorId", "deleterPubkey"),
        "ephemeral_timers" to listOf("peerPubkey", "seconds", "updatedAt"),
        "saved_contacts" to listOf("pubkey"),
        "hidden_messages" to listOf("messageId", "ownerPubkey"),
        "calls" to listOf("callId", "conversationId", "peerPubkey", "direction", "outcome", "media", "startedAt", "durationSec"),
        "pinned_messages" to listOf("conversationId", "targetId", "pinned", "updatedAt", "pinnedBy"),
    )

    /**
     * MERGE atomico delle tabelle canoniche. STESSA semantica del restore v1:
     * INSERT OR IGNORE su messaggi/gruppi/membri/chiavi (il locale vince: mai
     * una chiave di gruppo vecchia che sostituisce la nuova), upsert sui
     * metadati. Righe = oggetti JSON → entity Room via Gson (i campi extra del
     * canonico, es. keyVersion sui gruppi, sono ignorati da Gson).
     */
    private suspend fun mergeCanonicalTables(tables: JsonObject) {
        val messages = rowsAsEntities(tables, "messages", MessageEntity::class.java)
        val contacts = rowsAsEntities(tables, "contacts", ContactEntity::class.java)
        val profiles = rowsAsEntities(tables, "profiles", ProfileEntity::class.java)
        val groups = rowsAsEntities(tables, "groups", GroupEntity::class.java)
        val members = rowsAsEntities(tables, "group_members", GroupMemberEntity::class.java)
        val keys = rowsAsEntities(tables, "group_keys", GroupKeyEntity::class.java)
        val blocked = rowsAsEntities(tables, "blocked_users", BlockedUserEntity::class.java)
        val deleted = rowsAsEntities(tables, "deleted_messages", DeletedMessageEntity::class.java)
        val timers = rowsAsEntities(tables, "ephemeral_timers", EphemeralTimerEntity::class.java)
        val saved = rowsAsEntities(tables, "saved_contacts", SavedContactEntity::class.java)
        val hidden = rowsAsEntities(tables, "hidden_messages", HiddenMessageEntity::class.java)
        val calls = rowsAsEntities(tables, "calls", CallRecordEntity::class.java)
        val pinned = rowsAsEntities(tables, "pinned_messages", PinnedMessageEntity::class.java)

        databaseHolder.get().withTransaction {
            messages?.let { messageDao.insertAllBackup(it) }
            contacts?.let { contactDao.upsertAll(it) }
            profiles?.let { profileDao.upsertAll(it) }
            groups?.let { groupDao.insertGroupsBackup(it) }
            members?.let { groupDao.insertMembersBackup(it) }
            keys?.let { groupDao.insertKeysBackup(it) }
            blocked?.let { blockedDao.upsertAll(it) }
            deleted?.let { deletedMessageDao.upsertAll(it) }
            timers?.let { ephemeralTimerDao.upsertAll(it) }
            saved?.let { savedContactDao.upsertAll(it) }
            hidden?.let { hiddenMessageDao.upsertAll(it) }
            calls?.let { incomingCalls ->
                val merged = incomingCalls.map { remote ->
                    val existing = callHistoryDao.getById(remote.callId)
                    if (existing != null) {
                        com.flectos.domain.calls.CallHistorySyncPolicy.mergeCallRecord(existing, remote)
                    } else {
                        remote
                    }
                }
                if (merged.isNotEmpty()) callHistoryDao.upsertAll(merged)
            }
            pinned?.let { incomingPins ->
                val toUpsert = mutableListOf<PinnedMessageEntity>()
                for (remote in incomingPins) {
                    val cleanTarget = remote.targetId.trim()
                    if (remote.conversationId.isBlank() || cleanTarget.isEmpty() ||
                        cleanTarget.length > com.flectos.data.repository.PinnedMessageRepository.MAX_TARGET_ID_LEN
                    ) continue
                    val existing = pinnedMessageDao.get(remote.conversationId, cleanTarget)
                    if (com.flectos.data.repository.PinnedMessageRepository.shouldApply(existing, remote.pinned, remote.updatedAt)) {
                        toUpsert.add(remote.copy(targetId = cleanTarget))
                    }
                }
                if (toUpsert.isNotEmpty()) pinnedMessageDao.upsertAll(toUpsert)
            }
        }
        val rows = listOfNotNull(messages, contacts, profiles, groups, members, keys, blocked, deleted, timers, saved, hidden, calls, pinned).sumOf { it.size }
        Log.i(TAG, "Merge canonico: $rows righe")
    }

    /** Righe di una tabella canonica → entity; null se la tabella è assente
     *  (un produttore può omettere le tabelle di metadati). Righe malformate o
     *  senza campi obbligatori: scartate con warning, il restore prosegue. */
    private fun <T : Any> rowsAsEntities(tables: JsonObject, name: String, clazz: Class<T>): List<T>? {
        val arr = tables.get(name)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val required = requiredFields[name] ?: emptyList()
        return arr.mapNotNull { el ->
            if (!el.isJsonObject) {
                Log.w(TAG, "riga $name non oggetto: scartata")
                return@mapNotNull null
            }
            val o = el.asJsonObject
            val missing = required.firstOrNull { !o.has(it) || o.get(it).isJsonNull }
            if (missing != null) {
                Log.w(TAG, "riga $name senza campo obbligatorio '$missing': scartata")
                return@mapNotNull null
            }
            try {
                gson.fromJson(if (name == "groups") groupRowToRoom(o) else o, clazz)
            } catch (e: Exception) {
                Log.w(TAG, "riga $name non parsabile: ${e.message}")
                null
            }
        }
    }

    /** Re-key di convergenza: stesso snapshot, cifrato con la chiave canonica.
     *  Il blob vecchio si cancella SOLO dopo il nuovo puntatore. */
    private suspend fun rekeyCanonical(json: String, canonicalKey: ByteArray, ptr: BackupPointerService.Pointer, dbVersion: Int) {
        val cipher = backupCrypto.encrypt(json, canonicalKey)
        val sha256 = blobSha256Hex(cipher)
        if (sha256.equals(ptr.sha256, ignoreCase = true)) return
        val server = ptr.server
        blossomUploader.upload(cipher, server)
        backupPointer.publish(
            BackupPointerService.Pointer(
                sha256 = sha256,
                server = server,
                size = cipher.size.toLong(),
                createdAt = ptr.createdAt,
                dbVersion = dbVersion,
                formatVersion = BackupSnapshot.CANONICAL_FORMAT_VERSION
            )
        )
        runCatching { backupPointer.deleteBlob(ptr.server, ptr.sha256) }
        Log.i(TAG, "re-key canonico OK: sha=${sha256.take(12)}…")
    }

    // --- formato v1 legacy (backup pre-canonicali, stessa piattaforma) ---------

    /**
     * Restore di un backup v1 ANDROID (envelope {formatVersion, snapshot}). I
     * backup v1 delle build release avevano i campi di BackupSnapshot rinominati
     * da R8 (mancava la keep rule): il rescue riconosce le tabelle anche sotto
     * nomi obfuscati. Le righe v1 sono STRINGHE JSON di entity Room.
     */
    private suspend fun restoreLegacyAndroid(root: JsonObject, expectedPubkey: String) {
        val fv = runCatching { root.get("formatVersion")?.takeIf { !it.isJsonNull }?.asInt }
            .getOrNull() ?: BackupSnapshot.LEGACY_FORMAT_VERSION
        if (fv > BackupSnapshot.LEGACY_FORMAT_VERSION) {
            throw Exception("Backup format newer than supported ($fv > ${BackupSnapshot.LEGACY_FORMAT_VERSION}): update the app")
        }
        val snapshot = root.get("snapshot")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw Exception("Envelope without 'snapshot'")
        val snapshotPubkey = extractLegacySnapshotPubkey(snapshot)
        if (snapshotPubkey == null || snapshotPubkey != expectedPubkey.lowercase()) {
            throw Exception("The backup belongs to another identity: restore refused")
        }
        val tables = legacyTablesFrom(snapshot)
            ?: throw Exception("Snapshot without 'tables'")

        val messages = tables["messages"]?.mapNotNull { rowJsonToEntity(it, MessageEntity::class.java) }
        val contacts = tables["contacts"]?.mapNotNull { rowJsonToEntity(it, ContactEntity::class.java) }
        val profiles = tables["profiles"]?.mapNotNull { rowJsonToEntity(it, ProfileEntity::class.java) }
        val groups = tables["groups"]?.mapNotNull { rowJsonToEntity(it, GroupEntity::class.java) }
        val members = tables["group_members"]?.mapNotNull { rowJsonToEntity(it, GroupMemberEntity::class.java) }
        val keys = tables["group_keys"]?.mapNotNull { rowJsonToEntity(it, GroupKeyEntity::class.java) }
        val blocked = tables["blocked_users"]?.mapNotNull { rowJsonToEntity(it, BlockedUserEntity::class.java) }
        val deleted = tables["deleted_messages"]?.mapNotNull { rowJsonToEntity(it, DeletedMessageEntity::class.java) }
        val timers = tables["ephemeral_timers"]?.mapNotNull { rowJsonToEntity(it, EphemeralTimerEntity::class.java) }
        val saved = tables["saved_contacts"]?.mapNotNull { rowJsonToEntity(it, SavedContactEntity::class.java) }
        val hidden = tables["hidden_messages"]?.mapNotNull { rowJsonToEntity(it, HiddenMessageEntity::class.java) }

        databaseHolder.get().withTransaction {
            messages?.let { messageDao.insertAllBackup(it) }
            contacts?.let { contactDao.upsertAll(it) }
            profiles?.let { profileDao.upsertAll(it) }
            groups?.let { groupDao.insertGroupsBackup(it) }
            members?.let { groupDao.insertMembersBackup(it) }
            keys?.let { groupDao.insertKeysBackup(it) }
            blocked?.let { blockedDao.upsertAll(it) }
            deleted?.let { deletedMessageDao.upsertAll(it) }
            timers?.let { ephemeralTimerDao.upsertAll(it) }
            saved?.let { savedContactDao.upsertAll(it) }
            hidden?.let { hiddenMessageDao.upsertAll(it) }
        }
        val rows = listOfNotNull(messages, contacts, profiles, groups, members, keys, blocked, deleted, timers, saved, hidden).sumOf { it.size }
        Log.i(TAG, "Restore v1 legacy (merge) OK: $rows righe")
    }

    /**
     * Estrae le tabelle v1 dallo snapshot. Se il campo "tables" non esiste
     * (build release con BackupSnapshot obfuscato da R8) cerca l'UNICA voce
     * dello snapshot che sia un oggetto di array di stringhe — le tabelle sono
     * riconoscibili strutturalmente (pubkey/dbVersion/createdAt sono primitive).
     */
    private fun legacyTablesFrom(snapshot: JsonObject): Map<String, List<String>>? {
        snapshot.get("tables")?.takeIf { it.isJsonObject }?.let { return it.asJsonObject.asRowMap() }
        val candidates = snapshot.entrySet().filter { (_, v) ->
            v.isJsonObject && v.asJsonObject.entrySet().isNotEmpty() && v.asJsonObject.entrySet().all { (_, vv) ->
                vv.isJsonArray && vv.asJsonArray.all { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            }
        }
        if (candidates.size == 1) {
            Log.w(TAG, "rescue envelope v1 obfuscato (R8): tabelle riconosciute strutturalmente")
            return candidates[0].value.asJsonObject.asRowMap()
        }
        return null
    }

    /** Oggetto di array di stringhe → mappa righe; null se malformato. */
    private fun JsonObject.asRowMap(): Map<String, List<String>>? = runCatching {
        entrySet().associate { (k, v) -> k to v.asJsonArray.map { it.asString } }
    }.getOrNull()

    /** Riga v1 (stringa JSON) → entity via Gson; null se non parsabile. */
    private fun <T : Any> rowJsonToEntity(rowJson: String, clazz: Class<T>): T? = try {
        gson.fromJson(rowJson, clazz)
    } catch (e: Exception) {
        Log.w(TAG, "riga ${clazz.simpleName} non parsabile: ${e.message}")
        null
    }

    // --- helpers --------------------------------------------------------------

    private val backupHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .dns(PublicIpDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private suspend fun downloadBlob(server: String, sha256: String): ByteArray {
        // Il download da Blossom è un GET diretto sul blob URL (costruzione BUD-02).
        //
        // FL-46 (audit 2026-09-21): due controlli che prima non c'erano.
        //  - SCHEMA: `server` arriva dal puntatore del backup. Senza controllo un
        //    `http://` farebbe scaricare il backup in chiaro (ciphertext e
        //    metadati in transito), e uno schema non-http porterebbe OkHttp a
        //    errori oscuri invece che a un rifiuto esplicito.
        //  - DIMENSIONE: `body.bytes()` senza tetto si tiene in memoria tutto ciò
        //    che il server manda, e il server lo sceglie lui.
        val base = server.trim().trimEnd('/')
        if (!base.startsWith("https://", ignoreCase = true)) {
            throw Exception("Blossom server non https, download rifiutato")
        }
        val cleanSha = sha256.trim().lowercase()
        if (!HEX64.matches(cleanSha)) {
            throw Exception("Invalid backup SHA-256 hash")
        }
        val url = "$base/$cleanSha"
        val req = Request.Builder().url(url)
            .header("Accept", "application/octet-stream")
            .get()
            .build()
        val res = backupHttpClient.newCall(req).execute()
        res.use {
            if (!it.isSuccessful) throw Exception("Blossom download failed: HTTP ${it.code}")
            return leggiCorpoConTetto(it.body, MAX_BACKUP_BYTES, "Backup")
        }
    }

    /** SHA-256 hex del blob (BUD-02). */
    private fun blobSha256Hex(bytes: ByteArray): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val d = md.digest(bytes)
        return d.joinToString("") { "%02x".format(it) }
    }

    companion object {
        // Versione schema Room corrente. Da tenere in sync con AppDatabase.
        const val DB_VERSION = 26
        private val HEX64 = Regex("^[0-9a-fA-F]{64}$")

        /** Extracts lowercase hex64 pubkey from a legacy v1 snapshot, supporting R8-obfuscated field names. */
        internal fun extractLegacySnapshotPubkey(snapshot: JsonObject): String? {
            val plain = snapshot.get("pubkey")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString
                ?.trim()
                ?.lowercase()
            if (plain != null && HEX64.matches(plain)) return plain
            val hexCandidates = snapshot.entrySet().mapNotNull { (_, value) ->
                value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString
                    ?.trim()
                    ?.takeIf { HEX64.matches(it) }
                    ?.lowercase()
            }
            return hexCandidates.singleOrNull()
        }
    }
}
