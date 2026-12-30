package com.flectos.data.remote

import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.UnknownHostException

class PublicRelayUrlTest {

    @Test
    fun `accetta solo wss pubblici validi`() {
        assertTrue(PublicRelayUrl.isSafePublicRelayUrl("wss://relay.damus.io"))
        assertTrue(PublicRelayUrl.isSafePublicRelayUrl("wss://nos.lol/"))
        assertTrue(PublicRelayUrl.isSafePublicRelayUrl("wss://1.1.1.1"))
        assertFalse(PublicRelayUrl.isSafePublicRelayUrl("ws://relay.damus.io"))
        assertFalse(PublicRelayUrl.isSafePublicRelayUrl("https://relay.damus.io"))
        assertFalse(PublicRelayUrl.isSafePublicRelayUrl(""))
    }

    @Test
    fun `rifiuta loopback, LAN RFC1918, CGNAT, link-local e suffissi locali`() {
        val blocked = listOf(
            "wss://localhost",
            "wss://localhost:8080",
            "wss://relay.localhost",
            "wss://nas.local",
            "wss://printer.home.arpa",
            "wss://127.0.0.1",
            "wss://127.0.1.1:443",
            "wss://10.0.0.1",
            "wss://172.16.5.4",
            "wss://192.168.1.1",
            "wss://169.254.169.254",
            "wss://100.64.0.1",
            "wss://0.0.0.0",
            "wss://[::1]",
            "wss://[fc00::1]",
            "wss://[fd12:3456::1]",
            "wss://[fe80::1]",
            "wss://[::ffff:127.0.0.1]",
            "wss://[::ffff:192.168.1.10]",
        )
        for (url in blocked) {
            assertFalse("Doveva essere rifiutato: $url", PublicRelayUrl.isSafePublicRelayUrl(url))
        }
    }

    @Test
    fun `resolvesToPublicIp blocca DNS che risolve verso rete privata`() {
        val lan = arrayOf(InetAddress.getByName("192.168.1.50"))
        assertFalse(PublicRelayUrl.resolvesToPublicIp("wss://evil.example") { lan })

        val mixed = arrayOf(
            InetAddress.getByName("1.1.1.1"),
            InetAddress.getByName("127.0.0.1"),
        )
        assertFalse(PublicRelayUrl.resolvesToPublicIp("wss://rebind.example") { mixed })

        val pub = arrayOf(InetAddress.getByName("1.1.1.1"))
        assertTrue(PublicRelayUrl.resolvesToPublicIp("wss://relay.example") { pub })
    }

    @Test
    fun `PublicIpDns rifiuta host locali e IP privati ma consente IP pubblici`() {
        val blocked = listOf("localhost", "relay.localhost", "nas.local", "127.0.0.1", "192.168.1.10", "::1")
        for (host in blocked) {
            val threw = try {
                PublicIpDns.lookup(host)
                false
            } catch (_: java.net.UnknownHostException) {
                true
            }
            assertTrue("PublicIpDns doveva rifiutare $host", threw)
        }
        val allowed = PublicIpDns.lookup("1.1.1.1")
        assertTrue(allowed.isNotEmpty() && allowed.all { PublicRelayUrl.isPublicAddress(it) })
    }

    @Test
    fun `lookupPublicIps blocca CGNAT, ULA, domini interni e DNS misti PRIV-05`() {
        val blockedHosts = listOf("svc.internal", "nas.home.arpa")
        for (h in blockedHosts) {
            val threw = try {
                lookupPublicIps(h) { listOf(InetAddress.getByName("1.1.1.1")) }
                false
            } catch (_: UnknownHostException) {
                true
            }
            assertTrue("lookupPublicIps doveva bloccare $h", threw)
        }
        val blockedIps = listOf(
            listOf(InetAddress.getByName("100.64.0.10")),
            listOf(InetAddress.getByName("fd12:3456:789a::1")),
            listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("10.0.0.1")),
        )
        for (ips in blockedIps) {
            val threw = try {
                lookupPublicIps("media.example") { ips }
                false
            } catch (_: UnknownHostException) {
                true
            }
            assertTrue("lookupPublicIps doveva bloccare $ips", threw)
        }
        val pub = listOf(InetAddress.getByName("1.1.1.1"))
        assertEquals(pub, lookupPublicIps("cdn.example") { pub })
    }

    private fun fakeChain(
        initial: Request,
        handler: (Request) -> Response,
    ): Interceptor.Chain = Proxy.newProxyInstance(
        Interceptor.Chain::class.java.classLoader,
        arrayOf(Interceptor.Chain::class.java),
    ) { _, method, args ->
        when (method.name) {
            "request" -> initial
            "proceed" -> handler(args!![0] as Request)
            else -> throw UnsupportedOperationException("Unexpected chain call: ${method.name}")
        }
    } as Interceptor.Chain

    private fun fakeResponse(req: Request, code: Int, location: String? = null): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Redirect")
            .body("".toResponseBody(null))
            .apply { if (location != null) header("Location", location) }
            .build()

    @Test
    fun `HttpsSafeRedirectInterceptor segue 3 hop HTTPS relativi e rimuove header sensibili PRIV-05`() {
        val seen = mutableListOf<Request>()
        val initial = Request.Builder()
            .url("https://blossom.example/blob")
            .header("Authorization", "Nostr secret")
            .header("Cookie", "sid=abc")
            .get()
            .build()
        val res = HttpsSafeRedirectInterceptor(maxRedirects = 3).intercept(
            fakeChain(initial) { req ->
                seen += req
                when (seen.size) {
                    1 -> fakeResponse(req, 302, "https://cdn1.example/a")
                    2 -> fakeResponse(req, 307, "/b")
                    3 -> fakeResponse(req, 308, "https://cdn2.example/final")
                    else -> fakeResponse(req, 200)
                }
            }
        )
        assertEquals(200, res.code)
        assertEquals(4, seen.size)
        assertEquals("https://cdn1.example/b", seen[2].url.toString())
        assertEquals("https://cdn2.example/final", seen[3].url.toString())
        for (hop in seen.drop(1)) {
            assertNull(hop.header("Authorization"))
            assertNull(hop.header("Cookie"))
            assertEquals("no-referrer", hop.header("Referrer-Policy"))
        }
    }

    @Test
    fun `HttpsSafeRedirectInterceptor blocca piu di 3 hop, downgrade HTTP e redirect non-GET PRIV-05`() {
        val initial = Request.Builder().url("https://blossom.example/blob").get().build()
        val tooMany = try {
            HttpsSafeRedirectInterceptor(maxRedirects = 3).intercept(
                fakeChain(initial) { req -> fakeResponse(req, 302, "https://cdn.example/${System.nanoTime()}") }
            )
            false
        } catch (_: IOException) {
            true
        }
        assertTrue("Doveva bloccare oltre 3 hop", tooMany)

        val downgrade = try {
            HttpsSafeRedirectInterceptor(maxRedirects = 3).intercept(
                fakeChain(initial) { req -> fakeResponse(req, 302, "http://insecure.example/blob") }
            )
            false
        } catch (_: IOException) {
            true
        }
        assertTrue("Doveva bloccare downgrade HTTPS->HTTP", downgrade)

        val putReq = Request.Builder()
            .url("https://blossom.example/upload")
            .method("PUT", "x".toRequestBody(null))
            .build()
        var calls = 0
        val putRes = HttpsSafeRedirectInterceptor(maxRedirects = 3).intercept(
            fakeChain(putReq) { req ->
                calls++
                fakeResponse(req, 307, "https://other.example/upload")
            }
        )
        assertEquals(307, putRes.code)
        assertEquals(1, calls)
    }

    @Test
    fun `client OkHttp distinguono fetch peer e Coil da endpoint utente PRIV-05`() {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        val app = File(dir, "app/src/main/kotlin/com/flectos/FlectosApp.kt").readText()
        assertTrue(app.contains(".dns(PublicIpDns)"))
        assertTrue(app.contains("HttpsSafeRedirectInterceptor("))
        assertTrue(app.contains("OkHttpNetworkFetcherFactory({ coilHttpClient })"))

        val blossom = File(dir, "app/src/main/kotlin/com/flectos/data/remote/BlossomUploader.kt").readText()
        assertTrue(blossom.contains("private val userEndpointClient"))
        assertTrue(blossom.contains("private val peerClient"))
        assertTrue(blossom.contains("HttpsSafeRedirectInterceptor("))

        val nip96 = File(dir, "app/src/main/kotlin/com/flectos/data/remote/Nip96Uploader.kt").readText()
        assertTrue(nip96.contains("private val uploadClient"))
        assertFalse(nip96.contains(".dns(PublicIpDns)"))
    }

    @Test
    fun `rifiuta userinfo e prefissi IPv6 riservati aggiuntivi (S-05)`() {
        val blocked = listOf(
            "wss://user:pass@relay.damus.io",
            "wss://user@relay.damus.io",
            "wss://[2002:7f00:1::]",
            "wss://[2001:0000:4136:e378::1]",
            "wss://[64:ff9b:1::1]",
            "wss://[100::1]",
            "wss://[2001:2::1]",
            "wss://[2001:10::1]",
            "wss://[2001:20::1]",
            "wss://[2001:db8::1]",
            "wss://[::ffff:0:127.0.0.1]",
        )
        for (url in blocked) {
            assertFalse("Doveva essere rifiutato: $url", PublicRelayUrl.isSafePublicRelayUrl(url))
        }
    }
}
