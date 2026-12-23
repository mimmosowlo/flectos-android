package com.flectos.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.di.MIGRATION_18_19
import com.flectos.di.MIGRATION_19_20
import com.flectos.di.MIGRATION_20_21
import com.flectos.di.MIGRATION_21_22
import com.flectos.di.MIGRATION_22_23
import com.flectos.di.MIGRATION_23_24
import com.flectos.di.MIGRATION_24_25
import com.flectos.di.MIGRATION_25_26
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PendingRosterMigrationTest {
    @Test fun `version 18 migrates without losing groups or changing existing consent`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val filename = "migration-pending-roster.db"
        context.deleteDatabase(filename)
        val schema = listOf(File("app/schemas/com.flectos.data.local.AppDatabase/18.json"), File("schemas/com.flectos.data.local.AppDatabase/18.json")).first { it.isFile }
        val entities = JsonParser.parseString(schema.readText()).asJsonObject.getAsJsonObject("database").getAsJsonArray("entities")
        val file = context.getDatabasePath(filename).apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            entities.forEach { element ->
                val e = element.asJsonObject
                val name = e.get("tableName").asString
                old.execSQL(e.get("createSql").asString.replace("\${TABLE_NAME}", name))
                e.getAsJsonArray("indices")?.forEach { index ->
                    old.execSQL(index.asJsonObject.get("createSql").asString.replace("\${TABLE_NAME}", name))
                }
            }
            old.execSQL("INSERT INTO groups (groupId,name,groupType,access,myRole,createdAt,lastMessageAt,unreadCount,unconfirmed) VALUES ('group','kept','small','closed','member',100,100,7,1)")
            old.version = 18
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename).addMigrations(MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26).build()
        try {
            val group = db.groupDao().getGroupById("group")!!
            assertEquals("kept", group.name)
            assertEquals(7, group.unreadCount)
            assertTrue(group.unconfirmed)
            assertNull(group.pendingRoster)
        } finally { db.close(); context.deleteDatabase(filename) }
    }
}
