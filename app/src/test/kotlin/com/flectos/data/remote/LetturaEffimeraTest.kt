package com.flectos.data.remote

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.OutputStream
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

/**
 * Lettura one-shot da relay fuori dalla lista dell'utente (ancora comune del
 * puntatore di backup): passano solo eventi con firma valida, e i relay gia'
 * dell'utente non si interrogano due volte.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LetturaEffimeraTest {

    // Vettore reale (stesso di NostrEventVerifierTest): id e firma autentici.
    private val valido = NostrEvent(
        id = "65a5f9f4bc1fad2fe0a60bb741ef17f168617b852a516358f359866704447d98",
        pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
        createdAt = 1700000000L, kind = 1, tags = emptyList(), content = "ciao",
        sig = "0f3e9cbb954e794e2b4eeab991e11ce66c464a54a82b8251c29164e99ec7415910c581516414b69408c37283349d64cfe911b8c47aac1ae8fc6e8879a25b9285",
    )
    private val manomesso = valido.copy(content = "contenuto sostituito")
    private val gson = Gson()
    private val server = ServerSocket(0)

    @After fun tearDown() { server.close() }

    private fun frame(out: OutputStream, text: String) {
        val b = text.toByteArray()
        out.write(0x81)
        if (b.size < 126) out.write(b.size) else { out.write(126); out.write(b.size shr 8); out.write(b.size and 0xff) }
        out.write(b); out.flush()
    }

    /** Relay finto: handshake, poi alla prima REQ risponde con i due eventi ed EOSE. */
    private fun avviaRelay(subId: String) = thread(isDaemon = true) {
        val s = server.accept()
        val input = s.getInputStream()
        val reader = input.bufferedReader()
        var key = ""
        while (true) {
            val riga = reader.readLine() ?: return@thread
            if (riga.isEmpty()) break
            if (riga.lowercase().startsWith("sec-websocket-key:")) key = riga.substringAfter(":").trim()
        }
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        val out = s.getOutputStream()
        out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
        out.flush()
        runCatching { input.read() } // arriva la REQ (il contenuto non serve)
        frame(out, gson.toJson(listOf("EVENT", subId, manomesso)))
        frame(out, gson.toJson(listOf("EVENT", subId, valido)))
        frame(out, gson.toJson(listOf("EOSE", subId)))
        runCatching { while (input.read() >= 0) { } }
        s.close()
    }

    @Test
    fun `passa solo l'evento con firma valida`() = runBlocking {
        val client = NostrWebSocketClient(OkHttpClient(), gson, DeliveryTraceStore())
        val subId = "test-sub"
        avviaRelay(subId)
        val arrivati = mutableListOf<NostrEvent>()
        client.fetchEphemeralOne(
            "ws://127.0.0.1:${server.localPort}/", subId,
            gson.toJson(listOf("REQ", subId, mapOf("kinds" to listOf(1)))),
        ) { arrivati.add(it) }
        assertEquals(listOf(valido.id), arrivati.map { it.id })
    }

    @Test
    fun `si interrogano solo relay sicuri e non gia' dell'utente`() {
        val default = listOf("wss://nos.lol", "wss://relay.damus.io", "ws://insicuro.example", "wss://nos.lol")
        assertEquals(listOf("wss://relay.damus.io"), ephemeralTargets(default, setOf("wss://nos.lol")))
    }
}
