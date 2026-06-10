package com.flectos.di

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flectos.data.local.AppDatabase
import com.flectos.data.local.ContactDao
import com.flectos.data.local.MessageDao
import com.flectos.data.local.ProfileDao
import com.flectos.domain.crypto.KeyManager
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
    } catch (_: Exception) {
        false
    }
}

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS contacts " +
            "(pubkey TEXT NOT NULL PRIMARY KEY, nickname TEXT NOT NULL)"
        )
    }
}

/**
 * Aggiunge la tabella `profiles` per la cache dei kind:0 dei contatti
 * (NIP-01 metadata + NIP-05 verification cache). Non tocca le tabelle
 * esistenti: i messaggi cifrati restano dove sono. Senza migration esplicita,
 * `fallbackToDestructiveMigration` cancellerebbe TUTTI i messaggi degli
 * utenti — comportamento inaccettabile per una chat.
 */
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

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
        keyManager: KeyManager
    ): AppDatabase {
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

        val passphrase = keyManager.getOrCreateDbPassphrase()
        val factory = SupportFactory(passphrase, null, true)
        return Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .openHelperFactory(factory)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            // SECURITY: NON usare fallbackToDestructiveMigration — cancellerebbe
            // silenziosamente tutti i messaggi in caso di migrazione mancante.
            // Se una versione futura aggiunge schema senza migration esplicita,
            // Room lancerà un'eccezione chiara invece di distruggere i dati.
            .build()
    }

    @Provides
    fun provideMessageDao(db: AppDatabase): MessageDao = db.messageDao()

    @Provides
    fun provideContactDao(db: AppDatabase): ContactDao = db.contactDao()

    @Provides
    fun provideProfileDao(db: AppDatabase): ProfileDao = db.profileDao()
}
