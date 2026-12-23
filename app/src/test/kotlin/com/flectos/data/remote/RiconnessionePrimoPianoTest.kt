package com.flectos.data.remote

import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Relay minimo: fa l'handshake WebSocket (RFC 6455) e tiene il socket aperto
 * senza dire nulla, oppure risponde 503. Scritto qui per non aggiungere una
 * dipendenza di test (la verifica delle dipendenze di Gradle la bloccherebbe).
 */
private class RelayFinto {
    private val server = ServerSocket(0)
    /** Risposte da dare, in ordine: true = accetta, false = 503. */
    val risposte = LinkedBlockingQueue<Boolean>()
    /** Una voce per ogni tentativo di connessione ricevuto. */
    val tentativi = LinkedBlockingQueue<Unit>()
    private val aperti = mutableListOf<Socket>()
    val url get() = "ws://127.0.0.1:${server.localPort}/"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                synchronized(aperti) { aperti.add(s) }
                thread(isDaemon = true) { servi(s) }
            }
        }
    }

    private fun servi(s: Socket) {
        val input = s.getInputStream().bufferedReader()
        var key = ""
        while (true) {
            val riga = input.readLine() ?: return
            if (riga.isEmpty()) break
            if (riga.lowercase().startsWith("sec-websocket-key:")) key = riga.substringAfter(":").trim()
        }
        tentativi.add(Unit)
        val accetta = risposte.poll() ?: false
        val out = s.getOutputStream()
        if (!accetta) {
            out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush(); s.close(); return
        }
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
        )
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n" +
            "Connection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n").toByteArray())
        out.flush()
        // Resta aperto e muto: legge finche' il client non chiude.
        runCatching { while (s.getInputStream().read() >= 0) { } }
    }

    fun chiudi() {
        server.close()
        synchronized(aperti) { aperti.forEach { runCatching { it.close() } } }
    }
}

/**
 * Ritorno in primo piano: un relay deve ripartire da solo, senza chiudere l'app.
 *
 * Prima, al ritorno nessuno svegliava le connessioni: un relay finito nella fascia
 * lenta del backoff restava giu' fino a cinque minuti, e un socket rimasto "aperto"
 * a processo congelato sembrava connesso senza ricevere nulla.
 *
 * Robolectric solo per `android.util.Log`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RiconnessionePrimoPianoTest {

    private lateinit var relay: RelayFinto
    private lateinit var scope: CoroutineScope
    private val client = OkHttpClient.Builder().build()
    private val stati = mutableListOf<RelayStatus>()

    @Before fun setUp() {
        relay = RelayFinto()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After fun tearDown() {
        scope.cancel()
        relay.chiudi()
    }

    private fun connessione(foreground: Boolean = true) = NostrRelayConnection(
        url = relay.url,
        okHttpClient = client,
        scope = scope,
        gson = Gson(),
        onEvent = {},
        onAuthChallenge = { _, _ -> null },
        getActiveSubscriptions = { emptyMap() },
        onStatusChange = { _, s -> synchronized(stati) { stati.add(s) } },
        isDuplicate = { false },
        isUserRelay = { true },
        isForeground = { foreground },
    )

    private fun ultimoStato() = synchronized(stati) { stati.lastOrNull() }

    private fun aspettaStato(atteso: RelayStatus) {
        val fine = System.currentTimeMillis() + 5_000
        while (ultimoStato() != atteso && System.currentTimeMillis() < fine) Thread.sleep(20)
        assertEquals(atteso, ultimoStato())
    }

    @Test
    fun `dopo un background lungo il socket aperto viene riaperto, una volta sola`() {
        relay.risposte.add(true)
        relay.risposte.add(true)
        val conn = connessione()
        conn.connect()
        assertNotNull(relay.tentativi.poll(5, TimeUnit.SECONDS))
        aspettaStato(RelayStatus.CONNECTED)

        conn.wake(RECYCLE_AFTER_BACKGROUND_MS + 1_000)

        assertNotNull("al ritorno il socket va riaperto", relay.tentativi.poll(5, TimeUnit.SECONDS))
        aspettaStato(RelayStatus.CONNECTED)
        // Il vecchio socket, chiuso da noi, non deve innescare un retry: i suoi
        // callback appartengono a una connessione superata.
        assertNull("nessuna terza connessione", relay.tentativi.poll(2_500, TimeUnit.MILLISECONDS))
        assertEquals(RelayStatus.CONNECTED, ultimoStato())
        conn.disconnect()
    }

    @Test
    fun `dopo un background breve il socket aperto resta quello`() {
        relay.risposte.add(true)
        val conn = connessione()
        conn.connect()
        assertNotNull(relay.tentativi.poll(5, TimeUnit.SECONDS))
        aspettaStato(RelayStatus.CONNECTED)

        conn.wake(5_000)

        assertNull(relay.tentativi.poll(1_500, TimeUnit.MILLISECONDS))
        assertEquals(RelayStatus.CONNECTED, ultimoStato())
        conn.disconnect()
    }

    @Test
    fun `un relay giu' riprova subito al ritorno, senza aspettare il backoff`() {
        // Primo tentativo rifiutato: parte un retry in attesa (1s, poi 2s, ...).
        relay.risposte.add(false)
        relay.risposte.add(false)
        relay.risposte.add(false)
        val conn = connessione()
        conn.connect()
        assertNotNull(relay.tentativi.poll(5, TimeUnit.SECONDS))
        aspettaStato(RelayStatus.ERROR)
        // Simula un relay arrivato in fondo alla scala: altri due fallimenti.
        assertNotNull(relay.tentativi.poll(5, TimeUnit.SECONDS))
        assertNotNull(relay.tentativi.poll(5, TimeUnit.SECONDS))
        aspettaStato(RelayStatus.ERROR)

        relay.risposte.add(true)
        val t0 = System.currentTimeMillis()
        conn.wake(10 * 60_000L)
        assertNotNull(relay.tentativi.poll(5, TimeUnit.SECONDS))
        // Il prossimo retry del backoff sarebbe stato a 4s: qui deve partire subito.
        val attesa = System.currentTimeMillis() - t0
        assert(attesa < 1_500) { "riconnessione dopo ${attesa}ms, doveva essere immediata" }
        aspettaStato(RelayStatus.CONNECTED)
        conn.disconnect()
    }
}
