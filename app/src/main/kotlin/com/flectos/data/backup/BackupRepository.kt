package com.flectos.data.backup

import android.util.Log
import androidx.room.withTransaction
import com.flectos.data.local.BlockedDao
import com.flectos.data.local.ContactDao
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.DeletedMessageDao
import com.flectos.data.local.EphemeralTimerDao
import com.flectos.data.local.GroupDao
import com.flectos.data.local.HiddenMessageDao
import com.flectos.data.local.MessageDao
import com.flectos.data.local.ProfileDao
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.SavedContactDao
import com.flectos.data.remote.BlossomUploader
import com.flectos.data.repository.DriveRepository
import com.flectos.domain.crypto.KeyManager
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "Backup"

/**
 * Orchestrazione del backup/restore. Parità con il web (`lib/backup/backupService.ts`):
 *
 * 1. doBackup: dump di tutte le tabelle Room → JSON → cifrato AES-GCM con la
 *    DB-key dell'identità (via `DriveRepository.dbKey()`, riusata dal Drive) →
 *    upload su Blossom (stesso server dei media E2E) → puntatore NIP-78
 *    `kind:30078 d="flectos/backup"` cifrato NIP-44 verso sé.
 *
 * 2. doRestore: legge il puntatore → scarica il blob → decifra → MERGE nel DB
 *    locale dentro una singola transazione atomica. Decisione titolare: MERGE,
 *    il locale vince. Non si cancella NULLA: i dati piu' recenti del backup
 *    (messaggi nuovi, un gruppo a cui ci si e' uniti dopo, una chiave di gruppo
 *    ricevuta dopo) restano. Su conflitto di chiave primaria: messaggi e tabelle
 *    di gruppo tengono il valore locale (INSERT OR IGNORE) — sovrascrivere una
 *    chiave di gruppo valida con una vecchia romperebbe la decifratura. Le
 *    tabelle di metadati (contatti, profili, bloccati, timer, ecc.) usano upsert:
 *    al piu' un refresh del metadato, mai una perdita, ed e' comunque
 *    recuperabile dai relay. Tutto in withTransaction: un restore interrotto
 *    (processo killato, insert che fallisce) fa rollback, non lascia il DB a
 *    meta'.
 *
 * 3. lastBackupInfo: legge il puntatore per mostrare "Ultimo backup: 3 ore fa".
 *
 * Limite cross-device: la DB-key è deterministica per login a chiave (HKDF
 * dalla nsec — stesse chiavi = stesso backup). Per login Amber/NIP-46 la
 * DB-key è generata e conservata locale → restore cross-device impossibile,
 * come sul web e come per il Drive.
 */
@Singleton
class BackupRepository @Inject constructor(
    private val messageDao: MessageDao,
    private val contactDao: ContactDao,
    private val profileDao: ProfileDao,
    private val groupDao: GroupDao,
    private val blockedDao: BlockedDao,
    private val deletedMessageDao: DeletedMessageDao,
    private val ephemeralTimerDao: EphemeralTimerDao,
    private val savedContactDao: SavedContactDao,
    private val hiddenMessageDao: HiddenMessageDao,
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

    /** Esegue un backup completo. Lancia se non autenticato, chiave assente, upload KO. */
    suspend fun doBackup(): BackupResult = withContext(Dispatchers.IO) {
        val pub = keyManager.getPublicKeyHex() ?: error("Non autenticato.")
        val dbKey = driveRepository.dbKey() ?: error("Chiave di cifratura non disponibile.")

        // 1. Dump di tutte le tabelle. Ogni riga viene serializzata come STRINGA
        // JSON (non come Map<String, JsonElement>): JsonObject non ha un
        // .toMap() compatibile con Iterable<Pair<K,V>>. Salvare la stringa
        // è anche più semplice da ricontrollare (test umano, debug) e round-trip
        // sicuro: serializzo ogni entity in JSON via toJson, sul restore
        // faccio fromJson(rowJson, clazz).
        val snapshot = BackupSnapshot(
            pubkey = pub,
            dbVersion = DB_VERSION,
            createdAt = System.currentTimeMillis() / 1000,
            tables = mapOf(
                "messages" to messageDao.getAll().map { gson.toJson(it) },
                "contacts" to contactDao.getAll().map { gson.toJson(it) },
                "profiles" to profileDao.getAll().map { gson.toJson(it) },
                "groups" to groupDao.getAllGroupsForBackup().map { gson.toJson(it) },
                "group_members" to groupDao.getAllMembersForBackup().map { gson.toJson(it) },
                "group_keys" to groupDao.getAllKeysForBackup().map { gson.toJson(it) },
                "blocked_users" to blockedDao.getAllForBackup().map { gson.toJson(it) },
                "deleted_messages" to deletedMessageDao.getAll().map { gson.toJson(it) },
                "ephemeral_timers" to ephemeralTimerDao.getAll().map { gson.toJson(it) },
                "saved_contacts" to savedContactDao.getAllForBackup().map { gson.toJson(it) },
                "hidden_messages" to hiddenMessageDao.getAll().map { gson.toJson(it) },
            )
        )
        // Avvolgi il formato con versione: serve a distinguere versioni future
        // (es. aggiunta di una nuova tabella) da quelle attuali.
        val envelope = mapOf(
            "formatVersion" to BackupSnapshot.FORMAT_VERSION,
            "snapshot" to snapshot
        )
        val json = gson.toJson(envelope)

        // 2. Cifra.
        val cipherBytes = backupCrypto.encrypt(json, dbKey)
        val size = cipherBytes.size.toLong()

        // 3. Puntatore precedente (per il cleanup dopo upload OK).
        val prev = backupPointer.fetchLatest()

        // 4. Upload Blossom (stesso server dei media).
        val server = relayRepository.blossomServer.first()
        val blobUrl = try {
            blossomUploader.upload(cipherBytes, server)
        } catch (e: Exception) {
            throw Exception("Upload Blossom fallito: ${e.message}", e)
        }
        // Lo SHA-256 del blob (BUD-02: indirizzato per SHA-256).
        val sha256 = blobSha256Hex(cipherBytes)

        // 5. Puntatore NIP-78 cifrato.
        backupPointer.publish(
            BackupPointerService.Pointer(
                sha256 = sha256,
                server = server,
                size = size,
                createdAt = snapshot.createdAt,
                dbVersion = DB_VERSION,
                formatVersion = BackupSnapshot.FORMAT_VERSION
            )
        )

        // 6. Cleanup del blob vecchio se esiste ed è diverso. Best-effort.
        if (prev != null && prev.sha256 != sha256) {
            try { backupPointer.deleteBlob(prev.server, prev.sha256) }
            catch (e: Exception) { Log.d(TAG, "cleanup blob vecchio: ${e.message}") }
        }
        Log.i(TAG, "Backup OK: sha=${sha256.take(12)}… size=$size")

        BackupResult(sha256, size, BackupSnapshot.FORMAT_VERSION)
    }

    /**
     * Ripristina dal puntatore più recente. MERGE (locale vince) in un'unica
     * transazione atomica: non cancella nulla, aggiunge cio' che manca e non
     * declassa i dati locali piu' recenti. Vedi la doc di classe per la
     * semantica per-tabella. Idempotente: rilanciarlo non duplica nulla.
     */
    suspend fun doRestore(): BackupPointerService.Pointer = withContext(Dispatchers.IO) {
        val pub = keyManager.getPublicKeyHex() ?: error("Non autenticato.")
        val dbKey = driveRepository.dbKey() ?: error("Chiave di cifratura non disponibile.")

        val ptr = backupPointer.fetchLatest() ?: error("Nessun backup trovato.")
        if (ptr.server.isBlank() || !ptr.sha256.matches(Regex("^[0-9a-fA-F]{64}$"))) {
            error("Puntatore backup malformato")
        }

        // 1. Download blob.
        val cipherBytes = downloadBlob(ptr.server, ptr.sha256)

        // 2. Decifra.
        val plain = try {
            backupCrypto.decrypt(cipherBytes, dbKey)
        } catch (e: Exception) {
            throw Exception("Decifratura fallita (chiave errata? backup corrotto?)", e)
        }
        val json = String(plain, Charsets.UTF_8)

        // 3. Parse envelope.
        val envelope = gson.fromJson(json, Map::class.java) as? Map<*, *>
            ?: throw Exception("Snapshot JSON non valido")
        @Suppress("UNCHECKED_CAST")
        val snapshotMap = (envelope["snapshot"] as? Map<String, Any?>)
            ?: throw Exception("Envelope senza 'snapshot'")
        @Suppress("UNCHECKED_CAST")
        val tables = snapshotMap["tables"] as? Map<String, List<String>>
            ?: throw Exception("Snapshot senza 'tables'")
        val formatVersion = (envelope["formatVersion"] as? Number)?.toInt() ?: 1
        if (formatVersion > BackupSnapshot.FORMAT_VERSION) {
            throw Exception("Formato backup più recente di quello supportato ($formatVersion > ${BackupSnapshot.FORMAT_VERSION})")
        }

        // 4. Ricostruisci le entity dal backup FUORI dalla transazione: il parse
        // Gson non tocca il DB e una riga malformata non deve far fallire il
        // merge (le righe non parsabili vengono semplicemente saltate da rowJsonToEntity).
        val messages = tables["messages"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.MessageEntity::class.java) }
        val contacts = tables["contacts"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.ContactEntity::class.java) }
        val profiles = tables["profiles"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.ProfileEntity::class.java) }
        val groups = tables["groups"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.GroupEntity::class.java) }
        val members = tables["group_members"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.GroupMemberEntity::class.java) }
        val keys = tables["group_keys"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.GroupKeyEntity::class.java) }
        val blocked = tables["blocked_users"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.BlockedUserEntity::class.java) }
        val deleted = tables["deleted_messages"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.DeletedMessageEntity::class.java) }
        val timers = tables["ephemeral_timers"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.EphemeralTimerEntity::class.java) }
        val saved = tables["saved_contacts"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.SavedContactEntity::class.java) }
        val hidden = tables["hidden_messages"]?.mapNotNull { rowJsonToEntity(it, com.flectos.data.local.entities.HiddenMessageEntity::class.java) }

        // 5. MERGE atomico: niente wipe. Tutti gli insert in UNA transazione, così
        // un'interruzione a metà fa rollback e il DB resta coerente. INSERT OR
        // IGNORE (messaggi/gruppi/chiavi) e upsert (metadati) — vedi doc in testa.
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
        Log.i(TAG, "Restore (merge) OK: ${tables.values.sumOf { it.size }} righe lette, formatVersion=$formatVersion")
        ptr
    }

    /** Info sull'ultimo backup (per la UI), o null. */
    suspend fun lastBackupInfo(): BackupPointerService.Pointer? = backupPointer.fetchLatest()

    // --- helpers --------------------------------------------------------------

    private suspend fun downloadBlob(server: String, sha256: String): ByteArray {
        // Il download da Blossom è un GET diretto sul blob URL (costruzione BUD-02).
        val url = "${server.trimEnd('/')}/$sha256"
        val req = Request.Builder().url(url)
            .header("Accept", "application/octet-stream")
            .get()
            .build()
        val res = okHttpClient.newCall(req).execute()
        res.use {
            if (!it.isSuccessful) throw Exception("Download Blossom fallito: HTTP ${it.code}")
            return it.body?.bytes() ?: throw Exception("Corpo download vuoto")
        }
    }

    /** SHA-256 hex del blob (BUD-02). Riusa MediaCrypto per non aggiungere dipendenze. */
    private fun blobSha256Hex(bytes: ByteArray): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val d = md.digest(bytes)
        return d.joinToString("") { "%02x".format(it) }
    }

    /**
     * Converte una riga JSON (stringa già serializzata) nella entity Room via Gson.
     * Round-trip esplicito: deserializzo da JSON a entity; Gson usa il costruttore
     * no-arg + setter (data class Room entity) o il costruttore con tutti gli
     * argomenti, in base alla entity.
     */
    private fun <T : Any> rowJsonToEntity(rowJson: String, clazz: Class<T>): T? = try {
        @Suppress("UNCHECKED_CAST")
        gson.fromJson(rowJson, clazz) as T
    } catch (e: Exception) {
        Log.w(TAG, "riga ${clazz.simpleName} non parsabile: ${e.message}")
        null
    }

    companion object {
        // Versione schema Room corrente. Da tenere in sync con AppDatabase.
        const val DB_VERSION = 15
    }
}
