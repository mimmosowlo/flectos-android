package com.flectos.data.local

import android.content.Context
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flectos.data.local.entities.MessageEntity
import com.flectos.di.DatabaseModule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real SQLCipher upgrade/restore test. Device ABI must match the test APK. */
@RunWith(AndroidJUnit4::class)
class MessageWindowSqlcipherTest {
    @Test fun v19_upgrade_keeps_encrypted_history_and_restored_rows_are_seekable() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val name = "flectos-window-migration-test.db"
        val key = "isolated-test-passphrase".toByteArray()
        context.deleteDatabase(name)
        try {
            val old = DatabaseModule.openDatabase(context, key, name)
            val originals = (0 until 237).map { i ->
                MessageEntity("id${i.toString().padStart(5, '0')}", "peer", "sender", "kept-$i",
                    (i / 17).toLong(), false, mediaKey = "key-$i", mediaNonce = "nonce", replyToId = "parent")
            }
            old.messageDao().insertAllBackup(originals)
            // Schema 20 differs from 19 only by this additive index. Recreate
            // the exact prior schema/identity on an encrypted file, then reopen.
            old.openHelper.writableDatabase.execSQL("DROP INDEX index_messages_conversationId_createdAt_id")
            old.openHelper.writableDatabase.execSQL("UPDATE room_master_table SET identity_hash='67da571020a7d3b1008f607ea71f1452' WHERE id=42")
            old.openHelper.writableDatabase.execSQL("PRAGMA user_version=19")
            old.close()
            val db = DatabaseModule.openDatabase(context, key, name)
            try {
                assertEquals(originals, db.messageDao().getAll())
                db.messageDao().clearAll()
                db.messageDao().insertAllBackup(originals)
                val rows = db.messageDao().observeMessageWindow(SimpleSQLiteQuery(
                    "SELECT * FROM (SELECT * FROM messages WHERE conversationId=? AND (createdAt,id)<(?,?) ORDER BY createdAt DESC,id DESC LIMIT 100) ORDER BY createdAt ASC,id ASC",
                    arrayOf<Any>("peer", 999L, "z"),
                )).first()
                assertEquals(originals.takeLast(100), rows)
                assertEquals(20, db.openHelper.readableDatabase.version)
                val file = context.getDatabasePath(name)
                val header = ByteArray(16).also { bytes -> file.inputStream().use { it.read(bytes) } }
                assertFalse(header.contentEquals("SQLite format 3\u0000".toByteArray()))
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }
}
