package com.flectos.di

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flectos.data.local.AppDatabase
import com.flectos.data.local.ContactDao
import com.flectos.data.local.MessageDao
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
            .addMigrations(MIGRATION_1_2)
            .fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    fun provideMessageDao(db: AppDatabase): MessageDao = db.messageDao()

    @Provides
    fun provideContactDao(db: AppDatabase): ContactDao = db.contactDao()
}
