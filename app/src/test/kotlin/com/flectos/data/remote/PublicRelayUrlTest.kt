package com.flectos.data.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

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
}
