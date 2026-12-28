package com.flectos.data.remote

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private class P1FakeRelay(
    private val sendAuthChallenge: Boolean = false,
    private val onClientText: (Int, String, (String) -> Unit) -> Unit = { _, _, _ -> },
) {
    private val server = ServerSocket(0)
    private val connIdx = AtomicInteger(0)
    private val openSockets = Collections.synchronizedList(mutableListOf<Socket>())
    val attempts = LinkedBlockingQueue<Int>()
    val receivedTexts = LinkedBlockingQueue<String>()
    val url get() = "ws://127.0.0.1:${server.localPort}/"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                openSockets.add(socket)
                val idx = connIdx.incrementAndGet()
                thread(isDaemon = true) { serve(socket, idx) }
            }
        }
    }

    private fun serve(socket: Socket, idx: Int) {
        val input = socket.getInputStream()
        val key = readUpgradeKey(input) ?: return
        attempts.add(idx)
        val out = socket.getOutputStream()
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
        )
        out.write(
            (
                "HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $accept\r\n\r\n"
                ).toByteArray(),
        )
        out.flush()
        val sendText: (String) -> Unit = { text ->
            synchronized(out) { writeTextFrame(out, text) }
        }
        if (sendAuthChallenge) {
            runCatching { sendText("""["AUTH","ch-$idx"]""") }
        }
        runCatching {
            while (!socket.isClosed) {
                val text = readTextFrame(input) ?: break
                receivedTexts.add(text)
                onClientText(idx, text, sendText)
            }
        }
    }

    private fun readUpgradeKey(input: InputStream): String? {
        val header = StringBuilder()
        var key = ""
        while (true) {
            val b = input.read()
            if (b < 0) return null
            header.append(b.toChar())
            if (header.endsWith("\r\n\r\n")) break
        }
        for (line in header.toString().split("\r\n")) {
            if (line.lowercase().startsWith("sec-websocket-key:")) {
                key = line.substringAfter(":").trim()
            }
        }
        return key
    }

    private fun readFully(input: InputStream, size: Int): ByteArray? {
        val buf = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val n = input.read(buf, offset, size - offset)
            if (n < 0) return null
            offset += n
        }
        return buf
    }

    private fun readTextFrame(input: InputStream): String? {
        while (true) {
            val b0 = input.read()
            if (b0 < 0) return null
            val b1 = input.read()
            if (b1 < 0) return null
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                val ext = readFully(input, 2) ?: return null
                len = ((ext[0].toInt() and 0xFF) shl 8 or (ext[1].toInt() and 0xFF)).toLong()
            }
            val mask = if (masked) (readFully(input, 4) ?: return null) else null
            val payload = readFully(input, len.toInt()) ?: return null
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }
            if (opcode == 0x8) return null
            if (opcode == 0x1) return String(payload, Charsets.UTF_8)
        }
    }

    private fun writeTextFrame(out: OutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.write(0x81)
        out.write(bytes.size)
        out.write(bytes)
        out.flush()
    }

    fun close() {
        runCatching { server.close() }
        synchronized(openSockets) { openSockets.forEach { runCatching { it.close() } } }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NostrP1ReliabilityTest {

    private lateinit var scope: CoroutineScope
    private val httpClient = OkHttpClient.Builder().build()
    private val gson = Gson()
    private val relays = mutableListOf<P1FakeRelay>()

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        relays.forEach { it.close() }
        relays.clear()
    }

    private fun fakeAuthEvent(relayUrl: String, challenge: String) = NostrEvent(
        id = "a".repeat(64),
        pubkey = "b".repeat(64),
        createdAt = 100L,
        kind = 22242,
        tags = listOf(listOf("relay", relayUrl), listOf("challenge", challenge)),
        content = "",
        sig = "c".repeat(128),
    )

    private fun awaitStatus(statuses: List<RelayStatus>, expected: RelayStatus, timeoutMs: Long = 5_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (synchronized(statuses) { statuses.lastOrNull() } == expected) return
            Thread.sleep(20)
        }
        assertEquals(expected, synchronized(statuses) { statuses.lastOrNull() })
    }

    @Test
    fun `sottoscrizioneAmmessaPerInbox excludes public and large-group kinds`() {
        assertTrue(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(1059))))
        assertTrue(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(21059))))
        assertTrue(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(10000))))
        assertTrue(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(30000))))
        assertTrue(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(30078))))

        assertFalse(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(0))))
        assertFalse(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(10002))))
        assertFalse(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(10050))))
        assertFalse(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(1060, 39100, 39101))))
        assertFalse(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to listOf(0, 1059))))
        assertFalse(sottoscrizioneAmmessaPerInbox(mapOf("kinds" to emptyList<Int>())))
        assertFalse(sottoscrizioneAmmessaPerInbox(emptyMap()))
    }

    @Test
    fun `client sends only allowed subscriptions to inbox extraRelays`() {
        val client = NostrWebSocketClient(httpClient, gson, DeliveryTraceStore())
        val userUrl = "wss://user.example"
        val inboxUrl = "wss://inbox.example/" + "f".repeat(64)
        client.javaClass.getDeclaredField("userRelays").apply { isAccessible = true }.set(client, setOf(userUrl))
        client.javaClass.getDeclaredField("extraRelays").apply { isAccessible = true }.set(client, setOf(inboxUrl))

        val userConn = NostrRelayConnection(
            url = userUrl,
            okHttpClient = httpClient,
            scope = scope,
            gson = gson,
            onEvent = {},
            onAuthChallenge = { _, _ -> null },
            getActiveSubscriptions = { emptyMap() },
            onStatusChange = { _, _ -> },
            isDuplicate = { false },
            isUserRelay = { true },
        )
        val inboxConn = NostrRelayConnection(
            url = inboxUrl,
            okHttpClient = httpClient,
            scope = scope,
            gson = gson,
            onEvent = {},
            onAuthChallenge = { _, _ -> null },
            getActiveSubscriptions = { emptyMap() },
            onStatusChange = { _, _ -> },
            isDuplicate = { false },
            isUserRelay = { true },
            requiresAuthForReads = true,
        )
        @Suppress("UNCHECKED_CAST")
        val connections = client.javaClass.getDeclaredField("connections").apply { isAccessible = true }.get(client)
            as ConcurrentHashMap<String, NostrRelayConnection>
        connections[userUrl] = userConn
        connections[inboxUrl] = inboxConn

        client.subscribe("dm-inbox-1", mapOf("kinds" to listOf(1059), "#p" to listOf("a".repeat(64)), "since" to 0L))
        client.subscribe("call-1", mapOf("kinds" to listOf(21059), "#p" to listOf("a".repeat(64))))
        client.subscribe("dm-profiles-1", mapOf("kinds" to listOf(0), "authors" to listOf("b".repeat(64))))
        client.subscribe("grp-1", mapOf("kinds" to listOf(1060, 39100, 39101), "#g" to listOf("g1")))

        @Suppress("UNCHECKED_CAST")
        val inboxPending = (inboxConn.javaClass.getDeclaredField("pendingMessages").apply { isAccessible = true }.get(inboxConn)
            as Collection<String>).toList()
        @Suppress("UNCHECKED_CAST")
        val userPending = (userConn.javaClass.getDeclaredField("pendingMessages").apply { isAccessible = true }.get(userConn)
            as Collection<String>).toList()

        assertTrue(inboxPending.any { it.contains("dm-inbox-1") })
        assertTrue(inboxPending.any { it.contains("call-1") })
        assertFalse("kind:0 must not be sent to inbox", inboxPending.any { it.contains("dm-profiles-1") })
        assertFalse("large group kinds must not be sent to inbox", inboxPending.any { it.contains("grp-1") })
        assertTrue(userPending.any { it.contains("dm-profiles-1") })
        assertTrue(userPending.any { it.contains("grp-1") })

        // Verify onOpen re-emission helper also filters inbox identically.
        val method = client.javaClass.getDeclaredMethod("sottoscrizioniPerRelay", String::class.java)
            .apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val inboxOnOpen = method.invoke(client, inboxUrl) as Map<String, Map<String, Any>>
        assertEquals(setOf("dm-inbox-1", "call-1"), inboxOnOpen.keys)
    }

    @Test
    fun `subscribe before connect emits exactly one initial REQ on onOpen`() {
        val subId = "dm-inbox-single"
        val filter = mapOf("kinds" to listOf(1059), "#p" to listOf("a".repeat(64)), "since" to 0L)
        val r = P1FakeRelay().also { relays.add(it) }

        val client = NostrWebSocketClient(httpClient, gson, DeliveryTraceStore())
        client.javaClass.getDeclaredField("userRelays").apply { isAccessible = true }.set(client, setOf(r.url))
        val statuses = Collections.synchronizedList(mutableListOf<RelayStatus>())
        val conn = NostrRelayConnection(
            url = r.url,
            okHttpClient = httpClient,
            scope = scope,
            gson = gson,
            onEvent = {},
            onAuthChallenge = { _, _ -> null },
            getActiveSubscriptions = { mapOf(subId to filter) },
            onStatusChange = { _, s -> statuses.add(s) },
            isDuplicate = { false },
            isUserRelay = { true },
        )
        @Suppress("UNCHECKED_CAST")
        val connections = client.javaClass.getDeclaredField("connections").apply { isAccessible = true }.get(client)
            as ConcurrentHashMap<String, NostrRelayConnection>
        connections[r.url] = conn

        client.subscribe(subId, filter)
        conn.connect()
        awaitStatus(statuses, RelayStatus.CONNECTED)

        Thread.sleep(250L)
        val reqs = r.receivedTexts.toList().filter { it.startsWith("""["REQ","$subId"""") }
        assertEquals("must emit exactly one initial REQ", 1, reqs.size)
        conn.disconnect()
    }

    @Test
    fun `inbox AUTH failure recycles socket with backoff and succeeds on next challenge`() {
        val subId = "dm-inbox-authretry"
        val filter = mapOf("kinds" to listOf(1059), "#p" to listOf("a".repeat(64)), "since" to 0L)
        val authAttempts = AtomicInteger(0)
        val postAuthReqSeen = AtomicInteger(0)
        val r = P1FakeRelay(sendAuthChallenge = true) { _, text, send ->
            val arr = JsonParser.parseString(text).asJsonArray
            when (arr[0].asString) {
                "AUTH" -> send("""["OK","${arr[1].asJsonObject["id"].asString}",true,""]""")
                "REQ" -> if (arr[1].asString == subId) postAuthReqSeen.incrementAndGet()
            }
        }.also { relays.add(it) }

        val statuses = Collections.synchronizedList(mutableListOf<RelayStatus>())
        val conn = NostrRelayConnection(
            url = r.url,
            okHttpClient = httpClient,
            scope = scope,
            gson = gson,
            onEvent = {},
            onAuthChallenge = { ch, url ->
                if (authAttempts.incrementAndGet() == 1) null else fakeAuthEvent(url, ch)
            },
            getActiveSubscriptions = { mapOf(subId to filter) },
            onStatusChange = { _, s -> statuses.add(s) },
            isDuplicate = { false },
            isUserRelay = { true },
            requiresAuthForReads = true,
            authWaitBeforeSubsMs = 3_000L,
        )

        conn.connect()
        assertEquals(1, r.attempts.poll(5, TimeUnit.SECONDS))
        // After failed sign on conn #1, socket must recycle to conn #2 for a fresh challenge.
        assertEquals(2, r.attempts.poll(5, TimeUnit.SECONDS))
        val deadline = System.currentTimeMillis() + 5_000L
        while (postAuthReqSeen.get() < 1 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals("expected REQ emitted after second-attempt AUTH OK", 1, postAuthReqSeen.get())
        conn.disconnect()
    }

    @Test
    fun `inbox queues EVENT frames until NIP-42 AUTH OK and flushes after AUTH`() {
        val authReceived = java.util.concurrent.atomic.AtomicBoolean(false)
        val authReplySent = java.util.concurrent.atomic.AtomicBoolean(false)
        val eventsBeforeAuthReply = AtomicInteger(0)
        val receivedEvents = Collections.synchronizedList(mutableListOf<String>())
        val r = P1FakeRelay(sendAuthChallenge = true) { _, text, send ->
            val arr = JsonParser.parseString(text).asJsonArray
            when (arr[0].asString) {
                "AUTH" -> {
                    authReceived.set(true)
                    // Hold AUTH OK briefly so event2 is sent while isConnected == true && !authenticated.
                    Thread.sleep(150L)
                    authReplySent.set(true)
                    send("""["OK","${arr[1].asJsonObject["id"].asString}",true,""]""")
                }
                "EVENT" -> {
                    if (!authReplySent.get()) eventsBeforeAuthReply.incrementAndGet()
                    receivedEvents.add(arr[1].asJsonObject["id"].asString)
                }
            }
        }.also { relays.add(it) }

        val event1Id = "1".repeat(64)
        val event2Id = "2".repeat(64)
        val event1Msg = gson.toJson(
            listOf(
                "EVENT",
                NostrEvent(
                    id = event1Id,
                    pubkey = "b".repeat(64),
                    createdAt = 101L,
                    kind = 30078,
                    tags = listOf(listOf("d", "flectos/calls")),
                    content = "enc1",
                    sig = "c".repeat(128),
                ),
            ),
        )
        val event2Msg = gson.toJson(
            listOf(
                "EVENT",
                NostrEvent(
                    id = event2Id,
                    pubkey = "b".repeat(64),
                    createdAt = 102L,
                    kind = 30078,
                    tags = listOf(listOf("d", "flectos/backup")),
                    content = "enc2",
                    sig = "d".repeat(128),
                ),
            ),
        )

        val conn = NostrRelayConnection(
            url = r.url,
            okHttpClient = httpClient,
            scope = scope,
            gson = gson,
            onEvent = {},
            onAuthChallenge = { ch, url -> fakeAuthEvent(url, ch) },
            getActiveSubscriptions = { emptyMap() },
            onStatusChange = { _, _ -> },
            isDuplicate = { false },
            isUserRelay = { true },
            requiresAuthForReads = true,
            authWaitBeforeSubsMs = 3_000L,
        )

        // Queued before connect.
        conn.send(event1Msg)
        conn.connect()

        val authDeadline = System.currentTimeMillis() + 5_000L
        while (!authReceived.get() && System.currentTimeMillis() < authDeadline) Thread.sleep(10)
        assertTrue("expected AUTH frame from client", authReceived.get())
        assertFalse("expected AUTH OK to still be pending", authReplySent.get())

        // Sent after onOpen while socket is connected but not yet authenticated.
        conn.send(event2Msg)

        val evDeadline = System.currentTimeMillis() + 5_000L
        while (synchronized(receivedEvents) { receivedEvents.size } < 2 && System.currentTimeMillis() < evDeadline) {
            Thread.sleep(20)
        }
        assertEquals("no EVENT may be sent before AUTH OK", 0, eventsBeforeAuthReply.get())
        assertEquals(listOf(event1Id, event2Id), synchronized(receivedEvents) { receivedEvents.toList() })
        val frames = r.receivedTexts.toList()
        val authIdx = frames.indexOfFirst { it.startsWith("""["AUTH"""") }
        val ev1Idx = frames.indexOfFirst { it.contains(event1Id) }
        val ev2Idx = frames.indexOfFirst { it.contains(event2Id) }
        assertTrue(authIdx >= 0 && ev1Idx > authIdx && ev2Idx > authIdx)
        conn.disconnect()
    }

    @Test
    fun `onNetworkHandover recycles an already-connected socket`() {
        val r = P1FakeRelay().also { relays.add(it) }
        val statuses = Collections.synchronizedList(mutableListOf<RelayStatus>())
        val conn = NostrRelayConnection(
            url = r.url,
            okHttpClient = httpClient,
            scope = scope,
            gson = gson,
            onEvent = {},
            onAuthChallenge = { _, _ -> null },
            getActiveSubscriptions = { emptyMap() },
            onStatusChange = { _, s -> statuses.add(s) },
            isDuplicate = { false },
            isUserRelay = { true },
        )

        conn.connect()
        assertEquals(1, r.attempts.poll(5, TimeUnit.SECONDS))
        awaitStatus(statuses, RelayStatus.CONNECTED)

        conn.onNetworkHandover()
        assertEquals(2, r.attempts.poll(5, TimeUnit.SECONDS))
        awaitStatus(statuses, RelayStatus.CONNECTED)
        conn.disconnect()
    }

    @Test
    fun `RelayLogStore persists capped redacted ring buffer and clears cleanly`() {
        val tmp = File.createTempFile("relay-diag-test", ".log")
        try {
            val store = RelayLogStore(tmp, cap = 200)
            val fullPk = "ab".repeat(32)
            val entries = (1..220).map { i ->
                RelayLogEntry(
                    ts = 1_700_000_000_000L + i,
                    url = "wss://inbox.flectos.com/$fullPk",
                    msg = "CLOSED sub=dm-inbox-0123456789abcdef\nline=$i",
                )
            }
            store.save(entries)
            val loaded = store.load()
            assertEquals(200, loaded.size)
            assertEquals(1_700_000_000_021L, loaded.first().ts)
            assertEquals(1_700_000_000_220L, loaded.last().ts)
            assertEquals("wss://inbox.flectos.com/<inbox>", loaded.last().url)
            assertFalse("full pubkey must be redacted", loaded.last().url.contains(fullPk))
            assertFalse("sub hex suffix must be redacted", loaded.last().msg.contains("0123456789abcdef"))
            assertTrue(loaded.last().msg.contains("dm-inbox-<redacted>"))
            assertFalse("newlines must be sanitized", loaded.last().msg.contains('\n'))

            val raw = tmp.readText(Charsets.UTF_8)
            assertNotNull(raw)
            assertFalse(raw.contains(fullPk))

            store.clear()
            assertTrue(store.load().isEmpty())
            assertFalse(tmp.exists())
        } finally {
            tmp.delete()
        }
    }
}
