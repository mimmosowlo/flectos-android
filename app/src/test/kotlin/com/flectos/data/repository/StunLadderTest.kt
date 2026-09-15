package com.flectos.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.webrtc.PeerConnection

/**
 * La scala STUN: un server alla volta, mai due insieme.
 *
 * Non è pignoleria di stile. Il 2026-09-14, misurato su rete reale: con
 * `stun.cloudflare.com:3478` e `:53` nella stessa configurazione non usciva un
 * solo candidate srflx, con la sola 3478 ne usciva uno in 65 ms. Le reti che
 * intercettano il DNS dirottano ogni pacchetto UDP verso la porta 53, e poiché
 * WebRTC interroga tutti gli STUN dallo stesso socket, la risposta fasulla del
 * resolver fa sparire anche le risposte dell'altro server. Senza srflx la
 * chiamata non si aggancia, nemmeno se il peer ha un TURN.
 *
 * Il test difende l'invariante che rende sicuro tenere la 53 in lista: in una
 * configurazione ICE non c'è mai più di uno STUN.
 *
 * Gli stessi casi sono fissati nella suite web (`callSession.test.ts`,
 * "scala STUN"): le due piattaforme devono comportarsi allo stesso modo.
 *
 * Test PURO JVM: `IceServer.builder` non tocca il codice nativo di WebRTC.
 */
class StunLadderTest {

    private val stunSolo = listOf(
        PeerConnection.IceServer.builder(IceServersRepository.FALLBACK_STUN).createIceServer(),
    )

    private val conTurn = stunSolo + PeerConnection.IceServer.builder("turn:turn.esempio:3478")
        .setUsername("utente")
        .setPassword("segreto")
        .createIceServer()

    private fun urls(servers: List<PeerConnection.IceServer>) = servers.flatMap { it.urls }

    @Test
    fun `il primo gradino non e la porta 53`() {
        assertFalse(IceServersRepository.STUN_LADDER[0].endsWith(":53"))
        assertEquals(IceServersRepository.FALLBACK_STUN, IceServersRepository.STUN_LADDER[0])
    }

    @Test
    fun `ogni gradino mette un solo STUN`() {
        for (gradino in IceServersRepository.STUN_LADDER.indices) {
            val urls = urls(IceServersRepository.withStunRung(stunSolo, gradino))
            assertEquals(
                "il gradino $gradino deve avere un solo STUN",
                1,
                urls.count { it.startsWith("stun:") },
            )
            assertEquals(listOf(IceServersRepository.STUN_LADDER[gradino]), urls)
        }
    }

    @Test
    fun `oltre l ultimo gradino non resta nessuno STUN`() {
        val oltre = IceServersRepository.withStunRung(stunSolo, IceServersRepository.STUN_LADDER.size)
        assertEquals(emptyList<String>(), urls(oltre))
    }

    // Il TURN non c'entra col guasto e fa anche da STUN per conto suo: salire di
    // gradino non deve fargli perdere il posto, né le credenziali senza le quali
    // l'allocazione verrebbe rifiutata.
    @Test
    fun `salendo di gradino il TURN resta, credenziali comprese`() {
        val gradino1 = IceServersRepository.withStunRung(conTurn, 1)
        val urls = urls(gradino1)
        assertEquals(1, urls.count { it.startsWith("stun:") })
        assertEquals(IceServersRepository.FILTERED_NET_STUN, urls.first { it.startsWith("stun:") })

        val turn = gradino1.first { s -> s.urls.any { it.startsWith("turn:") } }
        assertEquals("utente", turn.username)
        assertEquals("segreto", turn.password)
    }
}
