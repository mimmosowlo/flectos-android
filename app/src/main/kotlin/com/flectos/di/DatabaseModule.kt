package com.flectos.di

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flectos.data.local.AppDatabase
import com.flectos.data.local.BlockedDao
import com.flectos.data.local.ContactDao
import com.flectos.data.local.DeletedMessageDao
import com.flectos.data.local.DraftDao
import com.flectos.data.local.HiddenMessageDao
import com.flectos.data.local.EphemeralTimerDao
import com.flectos.data.local.SavedContactDao
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.GroupDao
import com.flectos.data.local.MessageDao
import com.flectos.data.local.PendingGroupInviteDao
import com.flectos.data.local.PinnedMessageDao
import com.flectos.data.local.ProfileDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
// F-38: coordinate attuali di SQLCipher (net.zetetic:sqlcipher-android). Quelle
// legacy (net.sqlcipher:android-database-sqlcipher) non ricevono più fix: il
// formato del DB non cambia, cambia dove l'upstream vive.
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import javax.inject.Singleton

private const val DB_NAME = "flectos.db"
private const val TAG = "DatabaseModule"

private val SQLITE_PLAINTEXT_MAGIC: ByteArray =
    "SQLite format 3".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x00)

private fun isPlaintextSqlite(file: File): Boolean {
    if (!file.exists() || file.length() < SQLITE_PLAINTEXT_MAGIC.size) return false
    return try {
        file.inputStream().use { stream ->
            val header = ByteArray(SQLITE_PLAINTEXT_MAGIC.size)
            val n = stream.read(header)
            n == SQLITE_PLAINTEXT_MAGIC.size && header.contentEquals(SQLITE_PLAINTEXT_MAGIC)
        }
    } catch (_: Exception) { false }
}

/**
 * Il file del database esiste ed è cifrato, ma con questa passphrase non si apre.
 *
 * Volutamente NON un errore da "risolvere" cancellando: contiene lo storico dei
 * messaggi e le `group_keys`, che dai relay non si ricostruiscono. Chi la riceve
 * deve fermarsi e chiedere all'utente, non decidere per lui.
 */
class DbUnreadableException(dbName: String, cause: Throwable) :
    IllegalStateException("Database '$dbName' non apribile con la passphrase corrente", cause)

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS contacts " +
            "(pubkey TEXT NOT NULL PRIMARY KEY, nickname TEXT NOT NULL)"
        )
    }
}

private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS profiles (
                pubkey TEXT NOT NULL PRIMARY KEY,
                name TEXT,
                displayName TEXT,
                picture TEXT,
                about TEXT,
                nip05 TEXT,
                nip05Verified INTEGER,
                nip05VerifiedAt INTEGER NOT NULL DEFAULT 0,
                fetchedAt INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
    }
}

private val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN replyToId TEXT")
        db.execSQL("ALTER TABLE messages ADD COLUMN replyToContent TEXT")
        db.execSQL("ALTER TABLE messages ADD COLUMN replyToIsOwn INTEGER")
    }
}

private val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN rumorId TEXT")
    }
}

// Media E2EE (kind:15): colonne chiave/nonce/hash/mime del file cifrato.
private val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN mediaKey TEXT")
        db.execSQL("ALTER TABLE messages ADD COLUMN mediaNonce TEXT")
        db.execSQL("ALTER TABLE messages ADD COLUMN mediaHash TEXT")
        db.execSQL("ALTER TABLE messages ADD COLUMN mediaMime TEXT")
    }
}

private val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN groupId TEXT")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_groupId ON messages (groupId)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `groups` (
                `groupId` TEXT NOT NULL PRIMARY KEY,
                `name` TEXT NOT NULL,
                `picture` TEXT,
                `groupType` TEXT NOT NULL,
                `access` TEXT NOT NULL,
                `myRole` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `lastMessageAt` INTEGER NOT NULL DEFAULT 0,
                `unreadCount` INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_groups_lastMessageAt ON `groups` (lastMessageAt)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `group_members` (
                `groupId` TEXT NOT NULL,
                `pubkey` TEXT NOT NULL,
                `role` TEXT NOT NULL,
                `addedAt` INTEGER NOT NULL,
                PRIMARY KEY (`groupId`, `pubkey`)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_group_members_groupId ON group_members (groupId)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `group_keys` (
                `groupId` TEXT NOT NULL,
                `keyVersion` INTEGER NOT NULL,
                `keyHex` TEXT NOT NULL,
                `receivedAt` INTEGER NOT NULL,
                PRIMARY KEY (`groupId`, `keyVersion`)
            )
        """.trimIndent())
    }
}

// Block/mute locale (parità web Fase 1): tabella dei pubkey bloccati. Stesso stile
// inline-PK del MIGRATION_1_2 (contacts), che Room accetta.
private val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS blocked_users " +
            "(pubkey TEXT NOT NULL PRIMARY KEY, blockedAt INTEGER NOT NULL)"
        )
    }
}

// Elimina-per-tutti (NIP-09): tabella tombstone dei messaggi eliminati.
private val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS deleted_messages " +
            "(rumorId TEXT NOT NULL PRIMARY KEY, deleterPubkey TEXT NOT NULL)"
        )
    }
}

// Messaggi effimeri (NIP-40): colonna di scadenza sui messaggi.
private val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN expiresAt INTEGER")
    }
}

// Timer effimero per-conversazione (invio effimeri).
private val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS ephemeral_timers " +
            "(peerPubkey TEXT NOT NULL PRIMARY KEY, seconds INTEGER NOT NULL, updatedAt INTEGER NOT NULL)"
        )
    }
}

// Rubrica: contatti salvati.
private val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS saved_contacts " +
            "(pubkey TEXT NOT NULL PRIMARY KEY, savedAt INTEGER NOT NULL)"
        )
    }
}

// Flag "rimosso dal gruppo": NOT NULL con default 0, cosi' le righe esistenti
// restano valide senza doverle riscrivere.
private val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE groups ADD COLUMN removed INTEGER NOT NULL DEFAULT 0")
    }
}

// Fix F3: la lista di un gruppo appena ricevuto via invito non e' fidata. NOT NULL
// con default 0 come removed, cosi' i gruppi esistenti restano "confermati" - la
// loro lista e' gia' passata da aggiornamenti dell'admin.
private val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE groups ADD COLUMN membersProvisional INTEGER NOT NULL DEFAULT 0")
    }
}

// Tombstone della cancellazione LOCALE ("Elimina", non "Elimina per tutti"): senza,
// il messaggio tornava alla prima ri-consegna del gift wrap dai relay. Chiave
// composta con ownerPubkey perche' la stessa installazione puo' ospitare piu'
// identita' e la scelta non deve travasare fra loro.
private val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS hidden_messages " +
            "(messageId TEXT NOT NULL, ownerPubkey TEXT NOT NULL, " +
            "PRIMARY KEY(messageId, ownerPubkey))"
        )
    }
}

// Pending group invites: inviti di gruppo arrivati via group_key da mittente
// non-self su gruppo sconosciuto. In attesa di consenso utente (Accept/Decline)
// per evitare creazione automatica da parte di un attacker che conosce un
// groupId pubblico. Chiave composta (groupId, senderPubkey): due admin distinti
// per lo stesso groupId sono due inviti distinti (futuro multi-admin).
private val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS pending_group_invites " +
            "(groupId TEXT NOT NULL, senderPubkey TEXT NOT NULL, " +
            "groupName TEXT, picture TEXT, keyHex TEXT NOT NULL, " +
            "keyVersion INTEGER NOT NULL, access TEXT, receivedAt INTEGER NOT NULL, " +
            "PRIMARY KEY(groupId, senderPubkey))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_pending_group_invites_receivedAt " +
            "ON pending_group_invites (receivedAt)")
    }
}

// FL-03 (audit 2026-09-21): gruppo nato da un `group_invite` di uno SCONOSCIUTO e
// non ancora confermato dal titolare. NOT NULL con default 0 come `removed` e
// `membersProvisional`: i gruppi esistenti restano "confermati" - la loro lista e'
// gia' passata da inviti di contatti o da aggiornamenti di un admin - e solo i
// bootstrap nuovi da sconosciuti nascono con il flag a 1.
private val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE groups ADD COLUMN unconfirmed INTEGER NOT NULL DEFAULT 0")
    }
}

// FL-37 (audit 2026-09-21): il tombstone era chiavato sul solo rumorId e l'@Upsert
// della DAO è last-writer-wins: il kind:5 di un ESTRANO per lo stesso rumorId
// sovrascriveva il fatto registrato dall'autore, la soppressione non scattava più e
// il messaggio eliminato ricompariva alla ri-consegna del gift wrap. La chiave
// diventa (rumorId, deleterPubkey), così i due fatti coesistono e il controllo può
// chiedere "esiste un tombstone di QUESTO autore?".
//
// CHI AGGIORNA CON LA TABELLA PIENA NON PERDE NIENTE: la vecchia chiave era il solo
// rumorId, quindi al massimo una riga per rumorId e nessun conflitto con la chiave
// composta; la copia è riga per riga e preserva rumorId e deleter identici. Ogni
// tombstone esistente resta valido e nessun messaggio già eliminato ricompare. Una
// migrazione distruttiva qui significherebbe esattamente il ritorno dei messaggi
// cancellati: è la ragione per cui la copia è esplicita e non un DROP + CREATE.
//
// internal e non private (come le altre): il test della migrazione la esegue
// direttamente, su un database costruito a mano nella forma v17.
internal val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Il nome temporaneo NON è italiano ("new" e non "nuova"): finisce nel
        // sorgente come letterale SQL, e il guardiano delle stringhe hardcoded
        // legge i letterali — un identificatore italiano lo farebbe scattare.
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS deleted_messages_new " +
            "(rumorId TEXT NOT NULL, deleterPubkey TEXT NOT NULL, " +
            "PRIMARY KEY(rumorId, deleterPubkey))"
        )
        db.execSQL(
            "INSERT OR IGNORE INTO deleted_messages_new (rumorId, deleterPubkey) " +
            "SELECT rumorId, deleterPubkey FROM deleted_messages"
        )
        db.execSQL("DROP TABLE deleted_messages")
        db.execSQL("ALTER TABLE deleted_messages_new RENAME TO deleted_messages")
    }
}

// Il candidato pre-consenso resta separato dal roster autorevole e dai suoi ruoli.
internal val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE groups ADD COLUMN pendingRoster TEXT")
    }
}

// Additive seek index: keep every existing row and the canonical backup tables.
internal val MIGRATION_19_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_conversationId_createdAt_id ON messages (conversationId, createdAt, id)")
    }
}

// Coda di uscita dei messaggi diretti: tabella nuova, nessun dato esistente toccato.
internal val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `outbox` (`messageId` TEXT NOT NULL, `recipientPubkey` TEXT NOT NULL, `recipientEventId` TEXT NOT NULL, `recipientEventJson` TEXT NOT NULL, `selfEventJson` TEXT, `createdAt` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, PRIMARY KEY(`messageId`))")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_outbox_recipientPubkey` ON `outbox` (`recipientPubkey`)")
    }
}

// Coda di uscita anche per i gruppi: una riga per EVENTO (un gift wrap per membro
// nei gruppi piccoli), quindi la chiave diventa (messageId, recipientEventId), e
// compare groupId. SQLite non cambia una chiave primaria: si ricrea la tabella
// copiando le righe (tutte di messaggi diretti, groupId NULL).
internal val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `outbox_new` (`messageId` TEXT NOT NULL, `recipientPubkey` TEXT NOT NULL, `recipientEventId` TEXT NOT NULL, `recipientEventJson` TEXT NOT NULL, `selfEventJson` TEXT, `createdAt` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, `groupId` TEXT, PRIMARY KEY(`messageId`, `recipientEventId`))")
        db.execSQL("INSERT INTO outbox_new (messageId, recipientPubkey, recipientEventId, recipientEventJson, selfEventJson, createdAt, attempts, groupId) SELECT messageId, recipientPubkey, recipientEventId, recipientEventJson, selfEventJson, createdAt, attempts, NULL FROM outbox")
        db.execSQL("DROP TABLE outbox")
        db.execSQL("ALTER TABLE outbox_new RENAME TO outbox")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_outbox_recipientPubkey` ON `outbox` (`recipientPubkey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_outbox_groupId` ON `outbox` (`groupId`)")
    }
}

// Storico locale delle chiamate 1:1 (parita' web tabella `calls` in Dexie).
internal val MIGRATION_22_23 = object : Migration(22, 23) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `calls` (" +
                "`callId` TEXT NOT NULL, " +
                "`conversationId` TEXT NOT NULL, " +
                "`peerPubkey` TEXT NOT NULL, " +
                "`direction` TEXT NOT NULL, " +
                "`outcome` TEXT NOT NULL, " +
                "`media` TEXT NOT NULL, " +
                "`startedAt` INTEGER NOT NULL, " +
                "`durationSec` INTEGER NOT NULL, " +
                "`relayUsed` INTEGER NOT NULL, " +
                "`addressExposed` INTEGER NOT NULL, " +
                "PRIMARY KEY(`callId`))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_calls_conversationId_startedAt` ON `calls` (`conversationId`, `startedAt`)")
    }
}

// Metadati opzionali per allegati generici (nome sanitizzato + dimensione originale).
internal val MIGRATION_23_24 = object : Migration(23, 24) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN mediaName TEXT")
        db.execSQL("ALTER TABLE messages ADD COLUMN mediaSize INTEGER")
    }
}

internal val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `pinned_messages` (" +
                "`conversationId` TEXT NOT NULL, " +
                "`targetId` TEXT NOT NULL, " +
                "`pinned` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "`pinnedBy` TEXT NOT NULL, " +
                "PRIMARY KEY(`conversationId`, `targetId`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_pinned_messages_conversationId_pinned_updatedAt` " +
                "ON `pinned_messages` (`conversationId`, `pinned`, `updatedAt`)"
        )
    }
}

internal val MIGRATION_25_26 = object : Migration(25, 26) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `drafts` (" +
                "`conversationId` TEXT NOT NULL, " +
                "`text` TEXT NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`conversationId`))"
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    /**
     * Costruisce il database SQLCipher con la passphrase fornita.
     *
     * Chiamato da MainActivity dopo che la passphrase è disponibile:
     * - Senza biometrica: subito in onCreate (passphrase da EncryptedSharedPreferences).
     * - Con biometrica: dopo lo sblocco (passphrase decifrata tramite CryptoObject).
     * - Da BootReceiver: solo se biometrica non attiva.
     * - Da onLoggedIn(): al primo login.
     *
     * A differenza della prima versione, qui forziamo l'apertura reale del file
     * (SQLCipher deriva la chiave e valida l'header) SUBITO, dentro questa chiamata
     * — che gira già su Dispatchers.IO. Così un file corrotto o una passphrase non
     * combaciante emergono in un punto controllato e recuperabile, invece che più
     * tardi dentro un ViewModel (dove diventerebbe un crash non gestito).
     */
    /**
     * @param allowRecreate se il file cifrato non si apre, ricrearlo da zero.
     *   Default FALSE, e deve restare tale per ogni apertura ordinaria: "non si
     *   apre" significa quasi sempre "passphrase sbagliata", non "file
     *   corrotto", e i due casi sono indistinguibili dall'errore di SQLCipher.
     *   Cancellare buttava via l'intero storico dei messaggi e — cosa che dai
     *   relay NON si ricostruisce — le `group_keys`, che viaggiano solo negli
     *   eventi di rotazione. Solo un chiamante che ha appena coniato una
     *   passphrase NUOVA sa che sotto non c'è niente da perdere.
     */
    fun openDatabase(
        context: Context,
        passphrase: ByteArray,
        dbName: String = DB_NAME,
        allowRecreate: Boolean = false,
    ): AppDatabase {
        try {
            // Il caricamento della libreria nativa, nell'artifact nuovo, non passa
            // più da SQLiteDatabase.loadLibs(context): si carica il .so per nome.
            System.loadLibrary("sqlcipher")
        } catch (t: Throwable) {
            Log.e(TAG, "SQLCipher loadLibrary fallito: ${t.message}", t)
            throw t
        }
        val dbFile = context.getDatabasePath(dbName)
        if (isPlaintextSqlite(dbFile)) {
            Log.w(TAG, "Trovato DB legacy plaintext (magic SQLite v3), cancellazione")
            context.deleteDatabase(dbName)
        }
        return try {
            buildAndOpen(context, passphrase.copyOf(), dbName)
        } catch (e: android.database.SQLException) {
            // File cifrato non apribile. android.database.SQLException è la
            // superclasse da cui derivano le eccezioni SQLCipher di apertura
            // (es. "file is not a database"). NON è il caso "migrazione
            // mancante" (IllegalStateException, propagato a parte).
            //
            // Prima qui si cancellava il database e lo si ricreava, sempre. Ma
            // le due cause — file corrotto e passphrase sbagliata — danno lo
            // STESSO errore, e la seconda è di gran lunga la più probabile: un
            // dato ancora perfettamente integro veniva distrutto perché non
            // avevamo più la chiave per leggerlo. Con le `group_keys` dentro,
            // che dai relay non tornano.
            if (!allowRecreate) {
                Log.e(TAG, "Apertura SQLCipher fallita: NON cancello, la causa più probabile è la passphrase", e)
                throw DbUnreadableException(dbName, e)
            }
            Log.w(TAG, "Apertura SQLCipher fallita e ricreazione autorizzata dal chiamante", e)
            context.deleteDatabase(dbName)
            buildAndOpen(context, passphrase.copyOf(), dbName)
        }
    }

    /**
     * Costruisce il [AppDatabase] e ne forza l'apertura reale.
     * Usa una COPIA della passphrase perché SupportFactory(clearPassphrase=true)
     * azzera l'array dopo l'uso: senza copia un eventuale retry di recupero
     * troverebbe la passphrase già cancellata.
     */
    private fun buildAndOpen(context: Context, passphrase: ByteArray, dbName: String = DB_NAME): AppDatabase {
        // Nell'artifact nuovo il terzo parametro del factory è WAL, NON
        // clearPassphrase. NON azzerare qui l'array per conto proprio: il
        // factory ne tiene un RIFERIMENTO e lo usa per ogni connessione che
        // Room apre oltre alla prima (query concorrenti in WAL) — azzerarlo
        // dopo la prima apertura fa morire l'app con
        // SQLiteNotADatabaseException alla prima query in parallelo.
        // Verificato su emulatore il 2026-09-12: crash riprodotto e rimosso.
        // La passphrase vive quindi in memoria Java per la durata del DB,
        // come in qualunque app SQLCipher; i chiamanti passano già una copia
        // (copyOf) che protegge il loro esemplare dal riuso dopo l'apertura.
        val factory = SupportOpenHelperFactory(passphrase, null, false)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .openHelperFactory(factory)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26)
            // SECURITY: NON usare fallbackToDestructiveMigration — cancellerebbe
            // silenziosamente tutti i messaggi in caso di migrazione mancante.
            .build()
        // Forza apertura + validazione header SQLCipher + esecuzione migrazioni ORA.
        db.openHelper.writableDatabase
        return db
    }

    @Provides
    @Singleton
    fun provideDatabaseHolder(): DatabaseHolder = DatabaseHolder()

    // DAOs non sono Singleton: vengono risolti la prima volta che un repository o ViewModel
    // viene istanziato da Hilt. A quel punto DatabaseHolder è sempre già inizializzato
    // (MainActivity lo popola prima di rendere il NavHost o avviare il Service).
    @Provides
    fun provideMessageDao(holder: DatabaseHolder): MessageDao = holder.get().messageDao()

    @Provides
    fun provideOutboxDao(holder: DatabaseHolder): com.flectos.data.local.OutboxDao = holder.get().outboxDao()

    @Provides
    fun provideCallHistoryDao(holder: DatabaseHolder): com.flectos.data.local.CallHistoryDao = holder.get().callHistoryDao()

    @Provides
    fun provideContactDao(holder: DatabaseHolder): ContactDao = holder.get().contactDao()

    @Provides
    fun provideProfileDao(holder: DatabaseHolder): ProfileDao = holder.get().profileDao()

    @Provides
    fun provideGroupDao(holder: DatabaseHolder): GroupDao = holder.get().groupDao()

    @Provides
    fun provideBlockedDao(holder: DatabaseHolder): BlockedDao = holder.get().blockedDao()

    @Provides
    fun provideDeletedMessageDao(holder: DatabaseHolder): DeletedMessageDao = holder.get().deletedMessageDao()

    @Provides
    fun provideEphemeralTimerDao(holder: DatabaseHolder): EphemeralTimerDao = holder.get().ephemeralTimerDao()

    @Provides
    fun provideSavedContactDao(holder: DatabaseHolder): SavedContactDao = holder.get().savedContactDao()

    @Provides
    fun provideHiddenMessageDao(holder: DatabaseHolder): HiddenMessageDao = holder.get().hiddenMessageDao()

    @Provides
    fun providePendingGroupInviteDao(holder: DatabaseHolder): PendingGroupInviteDao = holder.get().pendingGroupInviteDao()

    @Provides
    fun providePinnedMessageDao(holder: DatabaseHolder): PinnedMessageDao = holder.get().pinnedMessageDao()

    @Provides
    fun provideDraftDao(holder: DatabaseHolder): DraftDao = holder.get().draftDao()
}
