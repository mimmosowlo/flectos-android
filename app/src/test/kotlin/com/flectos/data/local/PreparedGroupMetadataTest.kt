package com.flectos.data.local

import androidx.room.Room
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupKeyEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreparedGroupMetadataTest {
    private fun group() = GroupEntity("group", "Original", null, "large", "closed", "admin", 100L)

    @Test fun `prepared update preserves concurrent message activity`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.upsertGroup(group().copy(unreadCount = 8, lastMessageAt = 900L))
            dao.upsertGroupKey(GroupKeyEntity("group", 1, "11".repeat(32), 100L))
            assertEquals(1, dao.updatePreparedLargeGroupMetadata("group", "Changed", "https://example.com/a", "Original", null, 1))
            val stored = dao.getGroupById("group")!!
            assertEquals("Changed", stored.name)
            assertEquals(8, stored.unreadCount)
            assertEquals(900L, stored.lastMessageAt)
        } finally { db.close() }
    }

    @Test fun `changed authority consent metadata or key rejects the prepared update`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
        try {
            val dao = db.groupDao()
            dao.upsertGroupKey(GroupKeyEntity("group", 1, "11".repeat(32), 100L))
            val changes = listOf(group().copy(removed = true), group().copy(unconfirmed = true),
                group().copy(myRole = "member"), group().copy(name = "Remote"), group().copy(picture = "https://example.com/remote"))
            for (changed in changes) {
                dao.upsertGroup(changed)
                assertEquals(0, dao.updatePreparedLargeGroupMetadata("group", "Changed", null, "Original", null, 1))
                assertEquals(changed, dao.getGroupById("group"))
            }
            dao.upsertGroup(group())
            dao.upsertGroupKey(GroupKeyEntity("group", 2, "22".repeat(32), 101L))
            assertEquals(0, dao.updatePreparedLargeGroupMetadata("group", "Changed", null, "Original", null, 1))
            assertEquals("Original", dao.getGroupById("group")!!.name)
        } finally { db.close() }
    }
}
