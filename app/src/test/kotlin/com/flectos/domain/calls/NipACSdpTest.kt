package com.flectos.domain.calls

import com.flectos.domain.model.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * F-47: pinning delle m-line e validazione dei candidate in-band in
 * requireSdp. Parità con i test "m-line non ammessa / candidate in-band" di
 * nipAC.test.ts (web): le due implementazioni devono rifiutare le stesse cose.
 */
class NipACSdpTest {

    private val self = "b".padEnd(64, '0')
    private val callId = "550e8400-e29b-41d4-a716-446655440000"

    private val sdp =
        "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\n" +
            "m=audio 9 UDP/TLS/RTP/SAVPF 111 0 8\r\na=rtpmap:111 opus/48000/2\r\n"

    private fun offerWith(sdp: String): NostrEvent {
        val t = NipAC.buildOffer(callId, self, sdp, NipAC.CallType.VOICE)
        return NostrEvent(
            id = "0".repeat(64), pubkey = "a".repeat(64), createdAt = t.createdAt,
            kind = t.kind, tags = t.tags, content = t.content, sig = "0".repeat(128),
        )
    }

    private fun parse(sdp: String) = NipAC.parseSignal(offerWith(sdp), self)

    @Test
    fun `SDP audio valido passa`() {
        assertEquals(NipAC.KIND_OFFER, parse(sdp).kind)
    }

    @Test
    fun `m-line non ammessa viene rifiutata`() {
        assertThrows(NipAC.InvalidSignal::class.java) {
            parse(sdp + "m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n")
        }
    }

    @Test
    fun `m-line duplicata viene rifiutata`() {
        assertThrows(NipAC.InvalidSignal::class.java) {
            parse(sdp + "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\n")
        }
    }

    @Test
    fun `SDP senza m-line viene rifiutato`() {
        assertThrows(NipAC.InvalidSignal::class.java) { parse("v=0\r\ns=-\r\n") }
    }

    @Test
    fun `candidate in-band malformato viene rifiutato`() {
        assertThrows(NipAC.InvalidSignal::class.java) {
            parse(sdp + "a=candidate:garbage non-structurato\r\n")
        }
    }

    @Test
    fun `candidate in-band oltre il cap viene rifiutato`() {
        val tanti = sdp + (0..50).joinToString("\r\n") {
            "a=candidate:$it 1 udp 2130706431 192.168.1.${(it % 250) + 1} ${50000 + it} typ host"
        }
        assertThrows(NipAC.InvalidSignal::class.java) { parse(tanti) }
    }

    @Test
    fun `candidate in-band ben formato passa (ICE vanilla)`() {
        parse(sdp + "a=candidate:1 1 udp 2130706431 192.168.1.4 50000 typ host\r\n")
    }

    @Test
    fun `CR isolato non puo nascondere m-line o candidate malformati`() {
        assertThrows(NipAC.InvalidSignal::class.java) {
            parse(sdp + "a=ice-options:trickle\rm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n")
        }
        assertThrows(NipAC.InvalidSignal::class.java) {
            parse(sdp + "a=ice-options:trickle\ra=candidate:garbage bad\r\n")
        }
    }

    @Test
    fun `candidate trickle valida forma, newline, sdpMid e sdpMLineIndex`() {
        fun candEvent(json: String): NostrEvent {
            val t = NipAC.buildHangup(callId, self)
            return NostrEvent(
                id = "1".repeat(64), pubkey = "a".repeat(64), createdAt = t.createdAt,
                kind = NipAC.KIND_CANDIDATE, tags = t.tags, content = json, sig = "0".repeat(128),
            )
        }
        val ok = NipAC.parseSignal(
            candEvent("""{"candidate":"candidate:1 1 udp 1 203.0.113.1 44323 typ srflx","sdpMid":"0","sdpMLineIndex":0}"""),
            self,
        )
        assertEquals("1".repeat(64), ok.eventId)
        assertEquals("", NipAC.parseSignal(candEvent("""{"candidate":"","sdpMid":null,"sdpMLineIndex":null}"""), self).candidate?.candidate)

        val badPayloads = listOf(
            """{"candidate":"garbage"}""",
            """{"candidate":"candidate:1 1 udp 1 203.0.113.1 44323 typ srflx\r\na=ext:evil"}""",
            """{"candidate":"candidate:1 1 udp 1 203.0.113.1 44323 typ srflx","sdpMid":"0\nX:1"}""",
            """{"candidate":"candidate:1 1 udp 1 203.0.113.1 44323 typ srflx","sdpMid":"${"a".repeat(65)}"}""",
            """{"candidate":"candidate:1 1 udp 1 203.0.113.1 44323 typ srflx","sdpMLineIndex":-1}""",
            """{"candidate":"candidate:1 1 udp 1 203.0.113.1 44323 typ srflx","sdpMLineIndex":17}""",
            """{"candidate":"candidate:1 1 udp 1 203.0.113.1 44323 typ srflx","sdpMLineIndex":1.5}""",
        )
        for (bad in badPayloads) {
            assertThrows(NipAC.InvalidSignal::class.java) { NipAC.parseSignal(candEvent(bad), self) }
        }
    }
}
