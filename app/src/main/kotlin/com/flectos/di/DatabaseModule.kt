package com.flectos.di

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flectos.data.local.AppDatabase
import com.flectos.data.local.ContactDao
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.GroupDao
import com.flectos.data.local.MessageDao
import com.flectos.data.local.ProfileDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import net.sqlcipher.database.SQLiteDatabase
import net.sqlcipher.database.SupportFactory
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
     * Room non apre effettivamente il file DB qui — lo fa alla prima query.
     * Il SupportFactory SQLCipher usa la passphrase alla prima apertura reale.
     */
    fun openDatabase(context: Context, passphrase: ByteArray): AppDatabase {
        try {
            SQLiteDatabase.loadLibs(context)
        } catch (t: Throwable) {
            Log.e(TAG, "SQLCipher loadLibs fallito: ${t.message}", t)
            throw t
        }
        val dbFile = context.getDatabasePath(DB_NAME)
        if (isPlaintextSqlite(dbFile)) {
            Log.w(TAG, "Trovato DB legacy plaintext (magic SQLite v3), cancellazione")
            context.deleteDatabase(DB_NAME)
        }
        val factory = SupportFactory(passphrase, null, true)
        return Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .openHelperFactory(factory)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
            // SECURITY: NON usare fallbackToDestructiveMigration — cancellerebbe
            // silenziosamente tutti i messaggi in caso di migrazione mancante.
            .build()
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
    fun provideContactDao(holder: DatabaseHolder): ContactDao = holder.get().contactDao()

    @Provides
    fun provideProfileDao(holder: DatabaseHolder): ProfileDao = holder.get().profileDao()

    @Provides
    fun provideGroupDao(holder: DatabaseHolder): GroupDao = holder.get().groupDao()
}
