package com.flectos.data.repository

import com.flectos.data.local.OutboxDao
import com.flectos.data.local.entities.OutboxEntity
import com.flectos.data.remote.DeliveryTraceStore
import com.flectos.data.remote.NostrWebSocketClient
import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** DAO in memoria con la stessa semantica delle query Room. */
private class FakeOutboxDao : OutboxDao {
    val rows = MutableStateFlow<List<OutboxEntity>>(emptyList())
    // Chiave composta come la tabella vera: (messageId, recipientEventId).
    override suspend fun insert(row: OutboxEntity) {
        rows.value = rows.value.filter { !(it.messageId == row.messageId && it.recipientEventId == row.recipientEventId) } + row
    }
    override suspend fun pruneStale(cutoffMs: Long, nowSec: Long) {}
    override suspend fun clearAll() { rows.value = emptyList() }
    override suspend fun restartClock(messageId: String, nowMs: Long) {
        rows.value = rows.value.map { if (it.messageId == messageId) it.copy(createdAt = nowMs) else it }
    }
    override suspend fun all() = rows.value
    override suspend fun findAll(messageId: String) = rows.value.filter { it.messageId == messageId }
    override fun observe(): Flow<List<OutboxEntity>> = rows
    override suspend fun deleteByRecipientEvent(eventId: String) { rows.value = rows.value.filter { it.recipientEventId != eventId } }
    override suspend fun delete(messageId: String) { rows.value = rows.value.filter { it.messageId != messageId } }
    override suspend fun deleteConversation(pubkey: String) { rows.value = rows.value.filter { it.recipientPubkey != pubkey || it.groupId != null } }
    override suspend fun deleteGroup(groupId: String) { rows.value = rows.value.filter { it.groupId != groupId } }
    override suspend fun countAttempt(messageId: String, eventId: String) {
        rows.value = rows.value.map { if (it.messageId == messageId && it.recipientEventId == eventId) it.copy(attempts = it.attempts + 1) else it }
    }
}

/**
 * Il messaggio esce dalla coda quando un relay accetta il gift wrap per il
 * DESTINATARIO, e solo allora: un rifiuto non basta, e nemmeno l'OK alla copia
 * per se'. Robolectric solo per android.util.Log.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutboxRepositoryTest {

    private val dao = FakeOutboxDao()
    private val trace = DeliveryTraceStore()
    private val repo = OutboxRepository(
        outboxDao = { dao },
        wsClient = NostrWebSocketClient(OkHttpClient(), Gson(), trace),
        deliveryTrace = trace,
        messageRepository = { error("non usato in questo test") },
        groupRepository = { error("non usato in questo test") },
    )

    private fun riga() = OutboxEntity(
        messageId = "self-1", recipientPubkey = "alice", recipientEventId = "wrap-1",
        recipientEventJson = "{}", selfEventJson = "{}", createdAt = System.currentTimeMillis(),
    )

    @Test
    fun `solo l'OK di un relay al gift wrap del destinatario toglie il messaggio dalla coda`() = runBlocking {
        dao.insert(riga())
        repo.start()
        assertEquals(setOf("self-1"), withTimeoutOrNull(2_000) { repo.pending.first { it.isNotEmpty() } }?.keys)

        trace.recordOutcome("wrap-1", "wss://a", ok = false, reason = "blocked")
        trace.recordOutcome("self-1", "wss://a", ok = true)
        Thread.sleep(300)
        assertEquals("rifiuti e OK alla copia per se' non bastano", 1, dao.rows.value.size)

        trace.recordOutcome("wrap-1", "wss://b", ok = true)
        assertNotNull(
            "l'OK di un relay deve svuotare la coda",
            withTimeoutOrNull(2_000) { repo.pending.first { it.isEmpty() } },
        )
        assertEquals(0, dao.rows.value.size)
    }

    @Test
    fun `un messaggio a un gruppo piccolo resta in coda finche' ogni gift wrap non e' accettato`() = runBlocking {
        fun wrap(evento: String, membro: String) = OutboxEntity(
            messageId = "rumor-1", recipientPubkey = membro, recipientEventId = evento,
            recipientEventJson = "{}", selfEventJson = null, createdAt = System.currentTimeMillis(), groupId = "g1",
        )
        dao.insert(wrap("w-bob", "bob"))
        dao.insert(wrap("w-carla", "carla"))
        assertEquals("due gift wrap dello stesso messaggio sono due righe", 2, dao.rows.value.size)
        repo.start()
        assertEquals(setOf("rumor-1"), withTimeoutOrNull(2_000) { repo.pending.first { it.isNotEmpty() } }?.keys)

        trace.recordOutcome("w-bob", "wss://a", ok = true)
        Thread.sleep(300)
        assertEquals("con un solo wrap accettato il messaggio e' ancora in coda", setOf("rumor-1"), repo.pending.value.keys)

        assertEquals("il wrap di carla e' ancora in coda", listOf("w-carla"), dao.rows.value.map { it.recipientEventId })

        trace.recordOutcome("w-carla", "wss://a", ok = true)
        assertNotNull(withTimeoutOrNull(2_000) { repo.pending.first { it.isEmpty() } })
    }

    @Test
    fun `stop al logout ferma la coda e ne dimentica lo stato`() = runBlocking {
        dao.insert(riga())
        repo.start()
        assertNotNull(withTimeoutOrNull(2_000) { repo.pending.first { it.isNotEmpty() } })
        repo.stop()
        assertEquals(emptyMap<String, Long>(), repo.pending.value)
        // Dopo lo stop un OK non tocca piu' la tabella: nessuno la sta guardando.
        trace.recordOutcome("wrap-1", "wss://a", ok = true)
        Thread.sleep(300)
        assertEquals(1, dao.rows.value.size)
    }
}
