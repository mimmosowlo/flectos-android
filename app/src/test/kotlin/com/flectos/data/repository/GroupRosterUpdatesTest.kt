package com.flectos.data.repository

import android.content.Context
import androidx.room.Room
import com.flectos.data.local.AppDatabase
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupMemberEntity
import com.flectos.domain.groups.RosterMember
import com.flectos.domain.groups.groupReplaceableKey
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Esegue la stessa adozione transazionale usata dai payload remoti e dal tap Conferma. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroupRosterUpdatesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val filename = "roster-consent-test.db"
    private lateinit var db: AppDatabase
    private val admin = "a".repeat(64)
    private val me = "b".repeat(64)
    private val other = "c".repeat(64)
    private val groupId = "consent-group"
    private val key = groupReplaceableKey(groupId, 39101)
    private val versions = mutableMapOf<String, Long>()
    private val timeline = object : RosterTimeline {
        override suspend fun lastApplied(key: String) = versions[key]
        override suspend fun markApplied(key: String, createdAt: Long) {
            versions[key] = maxOf(versions[key] ?: Long.MIN_VALUE, createdAt)
        }
    }
    private fun openDb() = Room.databaseBuilder(context, AppDatabase::class.java, filename).build()
    private fun inbox() = GroupRosterUpdates(db.groupDao(), timeline)
    private fun roster(vararg extra: RosterMember) = listOf(RosterMember(admin, "admin"), RosterMember(me, "member")) + extra
    private suspend fun incoming(inbox: GroupRosterUpdates, timestamp: Long, members: List<RosterMember> = roster(), sender: String = admin, versioned: Boolean = true) =
        inbox.receive(groupId, members, sender, "new name", "https://example.com/new.png", timestamp, versioned, me)

    @Before fun setup() = runBlocking {
        context.deleteDatabase(filename)
        db = openDb()
        db.groupDao().upsertGroup(GroupEntity(groupId, "original", picture = null, groupType = "small", access = "closed", myRole = "member", createdAt = 100, unconfirmed = true))
        db.groupDao().upsertMembers(roster().map { GroupMemberEntity(groupId, it.pubkey, it.role, 100) })
        versions[key] = 100
    }
    @After fun teardown() { db.close(); context.deleteDatabase(filename) }

    @Test fun `candidate persists across restart without assigning authority until consent`() = runBlocking {
        assertFalse(incoming(inbox(), 101, roster(RosterMember(other, "member"))))
        assertEquals(2, db.groupDao().getMembersForGroup(groupId).size)
        assertEquals("original", db.groupDao().getGroupById(groupId)!!.name)
        assertTrue(db.groupDao().getGroupById(groupId)!!.unconfirmed)
        assertEquals(100L, versions[key])
        db.close()
        db = openDb()
        assertNotNull(db.groupDao().getGroupById(groupId)!!.pendingRoster)
        assertTrue(inbox().confirm(groupId, me))
        assertEquals(3, db.groupDao().getMembersForGroup(groupId).size)
        assertEquals("new name", db.groupDao().getGroupById(groupId)!!.name)
        assertFalse(db.groupDao().getGroupById(groupId)!!.unconfirmed)
        assertNull(db.groupDao().getGroupById(groupId)!!.pendingRoster)
        assertEquals(101L, versions[key])
    }

    @Test fun `candidate cannot authorize another candidate and latest legitimate update survives`() = runBlocking {
        val inbox = inbox()
        incoming(inbox, 101, roster(RosterMember(other, "admin")))
        incoming(inbox, 999, listOf(RosterMember(other, "admin")), sender = other)
        incoming(inbox, 102, roster(RosterMember(other, "member")))
        assertEquals(2, db.groupDao().getMembersForGroup(groupId).size)
        inbox.confirm(groupId, me)
        assertEquals("member", db.groupDao().getMembersForGroup(groupId).single { it.pubkey == other }.role)
        assertEquals(102L, versions[key])
    }

    @Test fun `legacy update is retained before consent and old legacy replay never restores expelled member`() = runBlocking {
        val inbox = inbox()
        incoming(inbox, 101, roster(RosterMember(other, "member")), versioned = false)
        inbox.confirm(groupId, me)
        assertEquals(3, db.groupDao().getMembersForGroup(groupId).size)
        assertTrue(incoming(inbox, 200, roster()))
        assertFalse(incoming(inbox, 101, roster(RosterMember(other, "member")), versioned = false))
        assertEquals(2, db.groupDao().getMembersForGroup(groupId).size)
        assertEquals(200L, versions[key])
        assertTrue(incoming(inbox, 201, roster(RosterMember(other, "member")), versioned = false))
    }

    @Test fun `stale candidate at confirmation cannot roll baseline back`() = runBlocking {
        val inbox = inbox()
        incoming(inbox, 101, roster(RosterMember(other, "member")))
        versions[key] = 200
        inbox.confirm(groupId, me)
        assertEquals(2, db.groupDao().getMembersForGroup(groupId).size)
        assertEquals(200L, versions[key])
        assertNull(db.groupDao().getGroupById(groupId)!!.pendingRoster)
    }

    @Test fun `large group refuses small group roster even from current admin`() = runBlocking {
        val group = db.groupDao().getGroupById(groupId)!!
        db.groupDao().upsertGroup(group.copy(groupType = "large", unconfirmed = false))
        assertFalse(incoming(inbox(), 101, roster(RosterMember(other, "admin"))))
        assertEquals(2, db.groupDao().getMembersForGroup(groupId).size)
        assertNull(db.groupDao().getGroupById(groupId)!!.pendingRoster)
    }

    @Test fun `removal received before consent is adopted only after confirmation`() = runBlocking {
        val inbox = inbox()
        assertFalse(inbox.receive(groupId, roster(), admin, "original", null, 102, false, me, removed = true))
        assertFalse(db.groupDao().getGroupById(groupId)!!.removed)
        assertEquals(2, db.groupDao().getMembersForGroup(groupId).size)
        assertTrue(inbox.confirm(groupId, me))
        assertTrue(db.groupDao().getGroupById(groupId)!!.removed)
        assertFalse(db.groupDao().getMembersForGroup(groupId).any { it.pubkey == me })
    }

    @Test fun `messages from candidate members wait for consent and are rechecked afterward`() = runBlocking {
        val inbox = inbox()
        incoming(inbox, 101, roster(RosterMember(other, "member")))
        val before = db.groupDao().getGroupById(groupId)!!
        assertEquals(SenderVerdict.DEFER, evaluateGroupSender(other,
            db.groupDao().getMembersForGroup(groupId), me, groupUnconfirmed = before.unconfirmed))
        assertFalse(db.groupDao().getMembersForGroup(groupId).any { it.pubkey == other })
        inbox.confirm(groupId, me)
        val after = db.groupDao().getGroupById(groupId)!!
        assertEquals(SenderVerdict.ACCEPT, evaluateGroupSender(other,
            db.groupDao().getMembersForGroup(groupId), me, groupUnconfirmed = after.unconfirmed))
        assertEquals(SenderVerdict.REJECT, evaluateGroupSender("d".repeat(64),
            db.groupDao().getMembersForGroup(groupId), me, groupUnconfirmed = after.unconfirmed))
    }

    @Test fun `confirmation racing an update never loses the update`() = runBlocking {
        val inbox = inbox()
        coroutineScope {
            val update = async { incoming(inbox, 101, roster(RosterMember(other, "member"))) }
            val consent = async { inbox.confirm(groupId, me) }
            update.await(); consent.await()
        }
        assertFalse(db.groupDao().getGroupById(groupId)!!.unconfirmed)
        assertEquals(3, db.groupDao().getMembersForGroup(groupId).size)
        assertEquals(101L, versions[key])
    }
}
