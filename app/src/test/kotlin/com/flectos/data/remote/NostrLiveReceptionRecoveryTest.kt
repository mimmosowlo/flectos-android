package com.flectos.data.remote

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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private class InteractiveFakeRelay(
    private val authChallengeOnOpen: String? = null,
    private val stalledHandshakes: Int = 0,
    private val onClientText: (String, (String) -> Unit) -> Unit = { _, _ -> },
) {
    private val server = ServerSocket(0)
    private val connectionIndex = AtomicInteger(0)
    private val openSockets = Collections.synchronizedList(mutableListOf<Socket>())
    val attempts = LinkedBlockingQueue<Int>()
    val receivedTexts = LinkedBlockingQueue<String>()
    val url get() = "ws://127.0.0.1:${server.localPort}/"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                openSockets.add(socket)
                val idx = connectionIndex.incrementAndGet()
                thread(isDaemon = true) { serve(socket, idx) }
            }
        }
    }

    private fun serve(socket: Socket, idx: Int) {
        val input = socket.getInputStream()
        val key = readUpgradeKey(input) ?: return
        attempts.add(idx)
        if (idx <= stalledHandshakes) {
            // Keep TCP open without completing HTTP 101 WebSocket upgrade.
            runCatching { while (input.read() >= 0) { } }
            return
        }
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
        if (authChallengeOnOpen != null) {
            runCatching { sendText("""["AUTH","$authChallengeOnOpen"]""") }
        }

        runCatching {
            while (!socket.isClosed) {
                val text = readTextFrame(input) ?: break
                receivedTexts.add(text)
                onClientText(text, sendText)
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
            val read = input.read(buf, offset, size - offset)
            if (read < 0) return null
            offset += read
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
            } else if (len == 127L) {
                val ext = readFully(input, 8) ?: return null
                len = 0L
                for (i in 0 until 8) {
                    len = (len shl 8) or (ext[i].toLong() and 0xFF)
                }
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
        when {
            bytes.size < 126 -> out.write(bytes.size)
            bytes.size <= 65_535 -> {
                out.write(126)
                out.write((bytes.size shr 8) and 0xFF)
                out.write(bytes.size and 0xFF)
            }
            else -> throw IllegalArgumentException("Frame too large for fake relay: ${bytes.size}")
        }
        out.write(bytes)
        out.flush()
    }

    fun close() {
        runCatching { server.close() }
        synchronized(openSockets) {
            openSockets.forEach { runCatching { it.close() } }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NostrLiveReceptionRecoveryTest {

    private lateinit var scope: CoroutineScope
    private val httpClient = OkHttpClient.Builder().build()
    private val gson = Gson()
    private var relay: InteractiveFakeRelay? = null

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        relay?.close()
        relay = null
    }

    private fun awaitStatus(statuses: List<RelayStatus>, expected: RelayStatus, timeoutMs: Long = 5_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val last = synchronized(statuses) { statuses.lastOrNull() }
            if (last == expected) return
            Thread.sleep(20)
        }
        val last = synchronized(statuses) { statuses.lastOrNull() }
        assertEquals(expected, last)
    }

    private fun pollReq(
        queue: LinkedBlockingQueue<String>,
        subId: String,
        requiredSubstring: String? = null,
        timeoutMs: Long = 5_000L,
    ): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val msg = queue.poll(remaining, TimeUnit.MILLISECONDS) ?: return null
            if (msg.startsWith("""["REQ","$subId"""") && (requiredSubstring == null || msg.contains(requiredSubstring))) {
                return msg
            }
        }
        return null
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            Thread.sleep(20)
        }
        return predicate()
    }

    private fun readBoolField(target: Any, name: String): Boolean =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.getBoolean(target)

    @Test
    fun `isRetryableClosedReason rejects permanent errors and allows transient reasons`() {
        assertTrue(isRetryableClosedReason(""))
        assertTrue(isRetryableClosedReason("error: temporarily unavailable"))
        assertTrue(isRetryableClosedReason("rate-limited: slow down"))
        assertFalse(isRetryableClosedReason("auth-required: authenticate first"))
        assertFalse(isRetryableClosedReason("AUTH-REQUIRED: please auth"))
        assertFalse(isRetryableClosedReason("too-many-subscriptions: max 20"))
        assertFalse(isRetryableClosedReason("filter-too-large: too big"))
        assertFalse(isRetryableClosedReason("invalid: bad filter"))
        assertFalse(isRetryableClosedReason("restricted: denied"))
        assertFalse(isRetryableClosedReason("blocked: banned"))
        assertFalse(isRetryableClosedReason("unsupported: nope"))
        assertFalse(isRetryableClosedReason("pow: need difficulty"))
        assertFalse(isRetryableClosedReason("duplicate: already exists"))
    }

    @Test
    fun `CLOSED transient error retries with backoff up to max attempts and EOSE resets counter`() {
        val subId = "dm-inbox-1234567890abcdef"
        val filter = mapOf("kinds" to listOf(1059), "#p" to listOf("a".repeat(64)), "since" to 0L)
        val reqCount = AtomicInteger(0)
        val reqTimes = Collections.synchronizedList(mutableListOf<Long>())
        val sendRef = AtomicReference<((String) -> Unit)?>(null)
        val r = InteractiveFakeRelay { text, send ->
            sendRef.set(send)
            val arr = JsonParser.parseString(text).asJsonArray
            if (arr[0].asString == "REQ" && arr[1].asString == subId) {
                val n = reqCount.incrementAndGet()
                reqTimes.add(System.currentTimeMillis())
                // Close on REQ #1..#4 (initial + 3 retries), expecting stop after attempt 3.
                if (n <= 4) {
                    send("""["CLOSED","$subId","error: transient backend restart"]""")
                }
            }
        }
        relay = r

        val statuses = Collections.synchronizedList(mutableListOf<RelayStatus>())
        val logs = Collections.synchronizedList(mutableListOf<String>())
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
            onLog = { logs.add(it) },
            closedRetryBaseMs = 60L,
            maxClosedRetries = 3,
        )

        conn.connect()
        awaitStatus(statuses, RelayStatus.CONNECTED)

        val deadline = System.currentTimeMillis() + 5_000L
        while (reqCount.get() < 4 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals("expected initial REQ + 3 retries", 4, reqCount.get())

        // No 5th REQ should be sent after hitting max retries.
        Thread.sleep(600L)
        assertEquals("retry loop must stop at maxClosedRetries", 4, reqCount.get())
        assertTrue(synchronized(logs) { logs.any { it.contains("CLOSED retry limit reached") } })

        // Verify backoff grew (retry 3 >= retry 1).
        val d1 = reqTimes[1] - reqTimes[0]
        val d3 = reqTimes[3] - reqTimes[2]
        assertTrue("expected exponential backoff (d1=$d1, d3=$d3)", d3 > d1)

        // EOSE resets the retry counter so a subsequent transient CLOSED can retry again.
        val send = requireNotNull(sendRef.get()) { "fake relay send handle missing" }
        send("""["EOSE","$subId"]""")
        Thread.sleep(80L)
        send("""["CLOSED","$subId","error: restarted again"]""")
        val resetDeadline = System.currentTimeMillis() + 3_000L
        while (reqCount.get() < 5 && System.currentTimeMillis() < resetDeadline) Thread.sleep(20)
        assertEquals("EOSE should reset CLOSED retry counter", 5, reqCount.get())

        conn.disconnect()
    }

    @Test
    fun `CLOSED permanent reasons and malformed short CLOSED frame do not loop or crash`() {
        val subId = "dm-inbox-perm"
        val filter = mapOf("kinds" to listOf(1059), "#p" to listOf("b".repeat(64)), "since" to 0L)
        val reqCount = AtomicInteger(0)
        val r = InteractiveFakeRelay { text, send ->
            val arr = JsonParser.parseString(text).asJsonArray
            if (arr[0].asString == "REQ" && arr[1].asString == subId) {
                reqCount.incrementAndGet()
                send("""["CLOSED"]""")
                send("""["CLOSED","$subId","too-many-subscriptions: max 20"]""")
            }
        }
        relay = r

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
            closedRetryBaseMs = 40L,
            maxClosedRetries = 3,
        )

        conn.connect()
        awaitStatus(statuses, RelayStatus.CONNECTED)
        Thread.sleep(400L)
        assertEquals("permanent CLOSED must not trigger re-REQ", 1, reqCount.get())
        assertEquals(RelayStatus.CONNECTED, synchronized(statuses) { statuses.lastOrNull() })
        conn.disconnect()
    }

    @Test
    fun `recoverIfStuck reopens only after handshake timeout threshold`() {
        val fakeClock = AtomicLong(1_000L)
        val r = InteractiveFakeRelay(stalledHandshakes = 1)
        relay = r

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
            clockMs = { fakeClock.get() },
            handshakeTimeoutMs = 5_000L,
        )

        conn.connect()
        assertEquals(1, r.attempts.poll(5, TimeUnit.SECONDS))

        fakeClock.set(5_999L)
        assertFalse("must not reopen before timeout threshold", conn.recoverIfStuck())
        assertNull(r.attempts.poll(200, TimeUnit.MILLISECONDS))

        fakeClock.set(6_000L)
        assertTrue("must reopen at timeout threshold", conn.recoverIfStuck())
        assertEquals(2, r.attempts.poll(5, TimeUnit.SECONDS))
        awaitStatus(statuses, RelayStatus.CONNECTED)
        conn.disconnect()
    }

    @Test
    fun `automatic handshake timeout watchdog recovers stalled connecting socket`() {
        val r = InteractiveFakeRelay(stalledHandshakes = 1)
        relay = r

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
            handshakeTimeoutMs = 250L,
        )

        conn.connect()
        assertEquals(1, r.attempts.poll(5, TimeUnit.SECONDS))
        assertEquals(2, r.attempts.poll(5, TimeUnit.SECONDS))
        awaitStatus(statuses, RelayStatus.CONNECTED)
        conn.disconnect()
    }

    @Test
    fun `refreshSubscription works after AUTH OK on auth-required relay and waits after reconnect`() {
        val subId = "dm-inbox-authrelay"
        val baseFilter = mapOf("kinds" to listOf(1059), "#p" to listOf("c".repeat(64)), "since" to 0L)
        val refreshFilter = mapOf("kinds" to listOf(1059), "#p" to listOf("c".repeat(64)), "since" to 123_456L)
        val sendRef = AtomicReference<((String) -> Unit)?>(null)
        val authedCount = AtomicInteger(0)
        val r = InteractiveFakeRelay { text, send ->
            sendRef.set(send)
            val arr = JsonParser.parseString(text).asJsonArray
            when (arr[0].asString) {
                "AUTH" -> {
                    val ev = arr[1].asJsonObject
                    val id = ev["id"].asString
                    if (authedCount.incrementAndGet() >= 1) {
                        send("""["OK","$id",true,""]""")
                    }
                }
            }
        }
        relay = r

        val statuses = Collections.synchronizedList(mutableListOf<RelayStatus>())
        val conn = NostrRelayConnection(
            url = r.url,
            okHttpClient = httpClient,
            scope = scope,
            gson = gson,
            onEvent = {},
            onAuthChallenge = { ch, url ->
                com.flectos.domain.model.NostrEvent(
                    id = "d".repeat(64),
                    pubkey = "e".repeat(64),
                    createdAt = 100L,
                    kind = 22242,
                    tags = listOf(listOf("relay", url), listOf("challenge", ch)),
                    content = "",
                    sig = "f".repeat(128),
                )
            },
            getActiveSubscriptions = { mapOf(subId to baseFilter) },
            onStatusChange = { _, s -> statuses.add(s) },
            isDuplicate = { false },
            isUserRelay = { true },
        )

        conn.connect()
        assertEquals(1, r.attempts.poll(5, TimeUnit.SECONDS))
        awaitStatus(statuses, RelayStatus.CONNECTED)

        // Wait for the initial REQ to reach the fake relay so sendRef is guaranteed initialized.
        assertNotNull("initial REQ must reach fake relay", pollReq(r.receivedTexts, subId))
        assertTrue("fake relay send handle missing", awaitCondition { sendRef.get() != null })
        val send = sendRef.get()!!

        // Learn authRequiredForReads = true via CLOSED auth-required (remains true permanently).
        send("""["CLOSED","$subId","auth-required: login first"]""")
        assertTrue(
            "client must learn authRequiredForReads",
            awaitCondition { readBoolField(conn, "authRequiredForReads") },
        )

        // Before AUTH OK on this socket, refresh MUST be skipped.
        assertFalse("refresh must wait for AUTH OK", conn.refreshSubscription(subId, refreshFilter))

        // Trigger AUTH challenge -> client signs -> fake relay replies OK -> authenticated = true.
        send("""["AUTH","challenge-1"]""")
        assertTrue("fake relay must receive AUTH", awaitCondition { authedCount.get() >= 1 })
        assertTrue(
            "client must mark socket authenticated",
            awaitCondition { readBoolField(conn, "authenticated") },
        )

        // Even though authRequiredForReads stays true, refresh MUST now succeed.
        assertTrue("refresh must work after AUTH OK", conn.refreshSubscription(subId, refreshFilter))
        val sentRefresh = pollReq(r.receivedTexts, subId, requiredSubstring = "\"since\":123456")
        assertNotNull(sentRefresh)

        // After socket recycle (before re-auth), authenticated must reset to false.
        conn.wake(RECYCLE_AFTER_BACKGROUND_MS + 1_000L)
        assertEquals(2, r.attempts.poll(5, TimeUnit.SECONDS))
        awaitStatus(statuses, RelayStatus.CONNECTED)
        assertFalse("refresh must wait again after reconnect before re-AUTH", conn.refreshSubscription(subId, refreshFilter))

        conn.disconnect()
    }

    @Test
    fun `client refreshSubscription sends override filter without overwriting canonical since 0`() {
        val subId = "dm-inbox-canonical"
        val canonicalFilter = mapOf("kinds" to listOf(1059), "#p" to listOf("a".repeat(64)), "since" to 0L)
        val overrideFilter = mapOf("kinds" to listOf(1059), "#p" to listOf("a".repeat(64)), "since" to 999_000L)
        val r = InteractiveFakeRelay()
        relay = r

        val client = NostrWebSocketClient(httpClient, gson, DeliveryTraceStore())
        val userRelays = setOf(r.url)
        client.javaClass.getDeclaredField("userRelays").apply { isAccessible = true }.set(client, userRelays)
        val statuses = Collections.synchronizedList(mutableListOf<RelayStatus>())
        val conn = NostrRelayConnection(
            url = r.url,
            okHttpClient = httpClient,
            scope = scope,
            gson = gson,
            onEvent = {},
            onAuthChallenge = { _, _ -> null },
            getActiveSubscriptions = { mapOf(subId to canonicalFilter) },
            onStatusChange = { _, s -> statuses.add(s) },
            isDuplicate = { false },
            isUserRelay = { true },
        )
        @Suppress("UNCHECKED_CAST")
        val connections = client.javaClass.getDeclaredField("connections").apply { isAccessible = true }.get(client)
            as ConcurrentHashMap<String, NostrRelayConnection>
        connections[r.url] = conn

        client.subscribe(subId, canonicalFilter)
        conn.connect()
        awaitStatus(statuses, RelayStatus.CONNECTED)

        val initialReq = pollReq(r.receivedTexts, subId)
        assertNotNull(initialReq)
        assertTrue("initial REQ must keep since=0", initialReq!!.contains("\"since\":0"))

        val refreshed = client.refreshSubscription(subId, overrideFilter)
        assertEquals(1, refreshed)
        val refreshReq = pollReq(r.receivedTexts, subId, requiredSubstring = "\"since\":999000")
        assertNotNull("refresh REQ must carry override since", refreshReq)

        @Suppress("UNCHECKED_CAST")
        val activeSubs = client.javaClass.getDeclaredField("activeSubscriptions").apply { isAccessible = true }.get(client)
            as ConcurrentHashMap<String, Sottoscrizione>
        assertEquals(0L, activeSubs.getValue(subId).filter["since"])

        conn.disconnect()
    }
}
