package com.flectos.data.remote

import com.flectos.domain.model.NostrEvent
import com.google.gson.GsonBuilder
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Timeout
import okio.buffer
import okio.source
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.security.MessageDigest
import java.util.Base64

class SignedHttpTransportTest {
    private data class Reply(val ok: Boolean)
    private class ApiError(val status: Int, message: String) : Exception(message)
    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val event = NostrEvent("id", "pubkey", 123, 27235, emptyList(), "", "sig")
    private val exceptionFactory: (String, Int) -> Exception = { message, code -> ApiError(code, message) }

    private fun transport(factory: Call.Factory, sign: suspend (String, String, String) -> NostrEvent) =
        SignedHttpTransport(factory, gson, sign, { body, code -> body ?: "HTTP $code" }, { "empty $it" })

    @Test fun `serialized UTF8 bytes are signed once and sent without rewriting`() = runBlocking {
        var signedHash = ""
        var calls = 0
        var transmitted = byteArrayOf()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val request = chain.request()
            transmitted = Buffer().also { request.body!!.writeTo(it) }.readByteArray()
            assertEquals("POST", request.method)
            assertEquals("application/json; charset=utf-8", request.body!!.contentType().toString())
            assertEquals("https://example.test/reserve", request.url.toString())
            assertEquals("Nostr " + Base64.getEncoder().encodeToString(gson.toJson(event).toByteArray()), request.header("Authorization"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{\"ok\":true}".toResponseBody("application/json".toMediaType())).build()
        }.build()
        var signatures = 0
        val transport = transport(client) { url, method, hash ->
            signatures++
            assertEquals("https://example.test/reserve", url)
            assertEquals("POST", method)
            signedHash = hash
            event
        }
        val body = linkedMapOf("name" to "caffè<&=", "tier" to "1y")
        assertTrue(transport.post("https://example.test/reserve", body, Reply::class.java, exceptionFactory).ok)
        assertArrayEquals(gson.toJson(body).toByteArray(Charsets.UTF_8), transmitted)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(transmitted).joinToString("") { "%02x".format(it) }, signedHash)
        assertEquals(1, signatures)
        assertEquals(1, calls)
    }

    @Test fun `signed GET authenticates empty bytes and has no request body`() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            assertNull(chain.request().body)
            assertEquals("application/json", chain.request().header("Accept"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{\"ok\":true}".toResponseBody()).build()
        }.build()
        val transport = transport(client) { _, method, hash ->
            assertEquals("GET", method)
            assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hash)
            event
        }
        assertTrue(transport.get("https://example.test/names", Reply::class.java, exceptionFactory).ok)
        assertEquals(1, calls)
    }

    @Test fun `HTTP and empty-response errors retain domain exception and status`() = runBlocking {
        for ((code, body, expected) in listOf(Triple(409, "name_taken", "name_taken"), Triple(200, "", "empty 200"))) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("response")
                    .body(body.toResponseBody()).build()
            }.build()
            try {
                transport(client) { _, _, _ -> event }.post("https://example.test/reserve", emptyMap<String, String>(), Reply::class.java, exceptionFactory)
                fail("Expected domain exception")
            } catch (e: ApiError) {
                assertEquals(code, e.status)
                assertEquals(expected, e.message)
            }
        }
    }

    @Test fun `signer failure never sends a request`() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor {
            calls++; error("request must not be sent")
        }.build()
        try {
            transport(client) { _, _, _ -> throw IOException("signer rejected") }
                .get("https://example.test/names", Reply::class.java, exceptionFactory)
            fail("Expected signer error")
        } catch (e: IOException) { assertEquals("signer rejected", e.message) }
        assertEquals(0, calls)
    }

    @Test fun `cancelling HTTP cancels the call and closes a late response`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        lateinit var pending: PendingCall
        val factory = Call.Factory { request -> PendingCall(request).also { pending = it; started.complete(Unit) } }
        val job = launch {
            transport(factory) { _, _, _ -> event }
                .get("https://example.test/names", Reply::class.java, exceptionFactory)
        }
        started.await()
        // Ensure enqueue ran before cancelling the request.
        while (pending.callback == null) yield()
        job.cancelAndJoin()
        assertTrue(pending.isCanceled())
        var closed = false
        val lateBody = object : ResponseBody() {
            private val data = Buffer().writeUtf8("{\"ok\":true}")
            override fun contentType(): MediaType? = null
            override fun contentLength() = data.size
            override fun source() = data
            override fun close() { closed = true; super.close() }
        }
        pending.callback!!.onResponse(pending, Response.Builder().request(pending.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(lateBody).build())
        assertTrue(closed)
    }

    @Test fun `cancellation after headers interrupts a stalled response body`() = runBlocking {
        withTimeout(5_000) {
            val enqueued = CompletableDeferred<Unit>()
            val bodyStarted = CompletableDeferred<Unit>()
            val bodyClosed = CompletableDeferred<Unit>()
            val cancelled = CountDownLatch(1)
            lateinit var pending: PendingCall
            val factory = Call.Factory { request ->
                PendingCall(request, onCancel = { cancelled.countDown() }).also {
                    pending = it; enqueued.complete(Unit)
                }
            }
            val job = launch {
                transport(factory) { _, _, _ -> event }.get("https://example.test/names", Reply::class.java, exceptionFactory)
            }
            enqueued.await()
            while (pending.callback == null) yield()
            val body = object : ResponseBody() {
                private val data = object : InputStream() {
                    override fun read(): Int {
                        bodyStarted.complete(Unit)
                        check(cancelled.await(5, TimeUnit.SECONDS))
                        throw IOException("cancelled body")
                    }
                }.source().buffer()
                override fun contentType(): MediaType? = null
                override fun contentLength() = -1L
                override fun source() = data
                override fun close() { super.close(); bodyClosed.complete(Unit) }
            }
            val callbackThread = Thread {
                pending.callback!!.onResponse(pending, Response.Builder().request(pending.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(body).build())
            }.apply { isDaemon = true; start() }
            bodyStarted.await()
            job.cancelAndJoin()
            assertTrue(pending.isCanceled())
            bodyClosed.await()
            callbackThread.join(1_000)
            assertFalse(callbackThread.isAlive)
        }
    }

    private class PendingCall(private val req: Request, private val onCancel: () -> Unit = {}) : Call {
        @Volatile var callback: Callback? = null
        @Volatile private var cancelled = false
        override fun request() = req
        override fun execute(): Response = error("asynchronous only")
        override fun enqueue(responseCallback: Callback) { callback = responseCallback }
        override fun cancel() { cancelled = true; onCancel() }
        override fun isExecuted() = callback != null
        override fun isCanceled() = cancelled
        override fun clone(): Call = PendingCall(req)
        override fun timeout() = Timeout()
        // OkHttp 5: Call ha listener e tag propri. Questo finto non li usa.
        override fun addEventListener(eventListener: okhttp3.EventListener) {}
        override fun <T : Any> tag(type: kotlin.reflect.KClass<T>): T? = null
        override fun <T> tag(type: Class<out T>): T? = null
        override fun <T : Any> tag(type: kotlin.reflect.KClass<T>, computeIfAbsent: () -> T): T = computeIfAbsent()
        override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T = computeIfAbsent()
    }
}
