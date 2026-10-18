package com.flectos.data.remote

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap

/** Usa publish/publishTo veri: nessun socket è aperto, gli EVENT restano nelle code reali. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GiftWrapDeliveryTest {
    private val http = OkHttpClient()
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val ownRelay = "wss://personal.example"
    private val target = "wss://relay.damus.io"
    private val unrelated = "wss://purplepag.es"
    private val ownInbox = "wss://inbox.example/me"
    private val me = "a".repeat(64)
    private val peer = "b".repeat(64)

    private fun client(user: Set<String> = setOf(ownRelay)): Pair<NostrWebSocketClient, Map<String, NostrRelayConnection>> {
        val client = NostrWebSocketClient(http, gson, DeliveryTraceStore())
        client.javaClass.getDeclaredField("userRelays").apply { isAccessible = true }.set(client, user)
        client.javaClass.getDeclaredField("extraRelays").apply { isAccessible = true }.set(client, setOf(ownInbox))
        val connections = (user + target + unrelated + ownInbox).associateWith { url ->
            NostrRelayConnection(url, http, scope, gson, onEvent = {}, onAuthChallenge = { _, _ -> null },
                getActiveSubscriptions = { emptyMap() }, onStatusChange = { _, _ -> }, isDuplicate = { false }, isUserRelay = { it in user })
        }
        @Suppress("UNCHECKED_CAST")
        val map = client.javaClass.getDeclaredField("connections").apply { isAccessible = true }.get(client)
            as ConcurrentHashMap<String, NostrRelayConnection>
        map.putAll(connections)
        return client to connections
    }
    private fun wrap(recipient: String, id: String = "event") =
        NostrEvent(id, "c".repeat(64), 100, 1059, listOf(listOf("p", recipient)), "ciphertext", "signature")
    private fun messages(conn: NostrRelayConnection): List<String> {
        val queue = conn.javaClass.getDeclaredField("pendingMessages").apply { isAccessible = true }.get(conn)
        @Suppress("UNCHECKED_CAST")
        return (queue as Collection<String>).toList()
    }

    @Test fun `DM relay already connected only for discovery still receives recipient copy`() = runBlocking {
        val (client, connections) = client()
        client.publish(wrap(peer), skipOwnInbox = true)
        client.publishTo(wrap(peer), listOf(target), skipAlreadyInPool = true)
        assertEquals(1, messages(connections.getValue(target)).size)
        assertEquals(1, messages(connections.getValue(ownRelay)).size)
        assertTrue(messages(connections.getValue(unrelated)).isEmpty())
        assertTrue(messages(connections.getValue(ownInbox)).isEmpty())
    }

    @Test fun `recipient relay selected by sender is not published twice`() = runBlocking {
        val (client, connections) = client(setOf(ownRelay, target))
        client.publish(wrap(peer), skipOwnInbox = true)
        client.publishTo(wrap(peer), listOf(target), skipAlreadyInPool = true)
        assertEquals(1, messages(connections.getValue(target)).size)
    }

    @Test fun `group copies reach different member DM relays without leaking peers to own inbox`() = runBlocking {
        val (client, connections) = client()
        routeGroupGiftWraps(listOf(wrap(me, "self-copy"), wrap(peer, "peer-copy"))) { event, recipient ->
            client.publish(event, skipOwnInbox = recipient != me)
            runBlocking { client.publishTo(event, if (recipient == me) listOf(ownInbox) else listOf(target), skipAlreadyInPool = true) }
        }
        val inbox = messages(connections.getValue(ownInbox))
        assertEquals(1, inbox.size)
        assertTrue(inbox.single().contains("self-copy"))
        assertFalse(inbox.single().contains("peer-copy"))
        val recipient = messages(connections.getValue(target))
        assertEquals(1, recipient.size)
        assertTrue(recipient.single().contains("peer-copy"))
        assertTrue(messages(connections.getValue(unrelated)).isEmpty())
    }
}
