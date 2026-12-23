package com.flectos.domain.calls

import com.flectos.data.local.entities.CallRecordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallHistorySyncPolicyTest {

    private val peer = "f".repeat(64)

    private fun sample(
        callId: String = "call-1234",
        direction: String = CallRecordEntity.DIR_IN,
        outcome: String = CallRecordEntity.OUTCOME_MISSED,
        media: String = CallRecordEntity.MEDIA_VOICE,
        startedAt: Long = 1_700_000_000L,
        durationSec: Long = 0L,
        relayUsed: Boolean = false,
        addressExposed: Boolean = false,
    ) = CallRecordEntity(
        callId = callId,
        conversationId = peer,
        peerPubkey = peer,
        direction = direction,
        outcome = outcome,
        media = media,
        startedAt = startedAt,
        durationSec = durationSec,
        relayUsed = relayUsed,
        addressExposed = addressExposed,
    )

    @Test
    fun `mergeCallRecord non declassa mai answered e rispetta precedenza`() {
        val order = listOf(
            CallRecordEntity.OUTCOME_FAILED,
            CallRecordEntity.OUTCOME_MISSED,
            CallRecordEntity.OUTCOME_CANCELLED,
            CallRecordEntity.OUTCOME_DECLINED,
            CallRecordEntity.OUTCOME_ANSWERED,
        )
        for (i in order.indices) {
            for (j in i + 1 until order.size) {
                val low = sample(outcome = order[i], direction = CallRecordEntity.DIR_IN)
                val high = sample(outcome = order[j], direction = CallRecordEntity.DIR_OUT)
                assertEquals(order[j], CallHistorySyncPolicy.mergeCallRecord(low, high).outcome)
                assertEquals(CallRecordEntity.DIR_OUT, CallHistorySyncPolicy.mergeCallRecord(low, high).direction)
                assertEquals(order[j], CallHistorySyncPolicy.mergeCallRecord(high, low).outcome)
                assertEquals(CallRecordEntity.DIR_OUT, CallHistorySyncPolicy.mergeCallRecord(high, low).direction)
            }
        }
    }

    @Test
    fun `mergeCallRecord promuove video, max duration, min startedAt e OR flag`() {
        val a = sample(media = CallRecordEntity.MEDIA_VOICE, startedAt = 1010L, durationSec = 10L, relayUsed = false, addressExposed = false)
        val b = sample(media = CallRecordEntity.MEDIA_VIDEO, startedAt = 1002L, durationSec = 42L, relayUsed = true, addressExposed = true)
        val merged = CallHistorySyncPolicy.mergeCallRecord(a, b)
        assertEquals(CallRecordEntity.MEDIA_VIDEO, merged.media)
        assertEquals(1002L, merged.startedAt)
        assertEquals(42L, merged.durationSec)
        assertTrue(merged.relayUsed)
        assertTrue(merged.addressExposed)
    }

    @Test
    fun `serializePayload e parsePayload rispettano cleared e cap 200 e 58KB`() {
        val calls = listOf(
            sample(callId = "old-1234", startedAt = 100L),
            sample(callId = "new-5678", startedAt = 500L, media = CallRecordEntity.MEDIA_VIDEO, outcome = CallRecordEntity.OUTCOME_ANSWERED, durationSec = 30L),
        )
        val json = CallHistorySyncPolicy.serializePayload(calls, mapOf(peer to 200L))
        val parsed = CallHistorySyncPolicy.parsePayload(json)
        assertNotNull(parsed)
        assertEquals(mapOf(peer to 200L), parsed!!.cleared)
        assertEquals(1, parsed.calls.size)
        assertEquals("new-5678", parsed.calls[0].callId)

        val many = (0 until 260).map { i ->
            sample(callId = "call-${i.toString().padStart(4, '0')}-${"x".repeat(80)}", startedAt = 1_700_000_000L + i, durationSec = i.toLong())
        }
        val bigJson = CallHistorySyncPolicy.serializePayload(many, emptyMap())
        assertTrue(bigJson.toByteArray(Charsets.UTF_8).size <= CallHistorySyncPolicy.MAX_PAYLOAD_BYTES)
        val parsedBig = CallHistorySyncPolicy.parsePayload(bigJson)
        assertNotNull(parsedBig)
        assertTrue(parsedBig!!.calls.size <= CallHistorySyncPolicy.MAX_SYNCED_CALLS)
        assertEquals(1_700_000_259L, parsedBig.calls.first().startedAt)
    }

    @Test
    fun `parsePayload accetta JSON prodotto dal web senza addressExposed`() {
        val webJson = """{"v":1,"calls":[{"callId":"web-call-1","peerPubkey":"${peer.uppercase()}","direction":"out","outcome":"answered","media":"video","startedAt":1734950000,"durationSec":42,"relayUsed":true}],"cleared":{}}"""
        val parsed = CallHistorySyncPolicy.parsePayload(webJson)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.calls.size)
        val c = parsed.calls[0]
        assertEquals("web-call-1", c.callId)
        assertEquals(peer, c.peerPubkey)
        assertEquals(peer, c.conversationId)
        assertTrue(c.relayUsed)
        assertFalse(c.addressExposed)
    }

    @Test
    fun `parsePayload scarta righe malformate e versioni sconosciute`() {
        assertNull(CallHistorySyncPolicy.parsePayload("""{"v":2,"calls":[],"cleared":{}}"""))
        val mixed = """{"v":1,"calls":[{"callId":"bad","peerPubkey":"not-hex","direction":"in","outcome":"missed","media":"voice","startedAt":1,"durationSec":0},{"callId":"good-123","peerPubkey":"$peer","direction":"in","outcome":"missed","media":"voice","startedAt":10,"durationSec":0}],"cleared":{}}"""
        val parsed = CallHistorySyncPolicy.parsePayload(mixed)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.calls.size)
        assertEquals("good-123", parsed.calls[0].callId)
    }

    @Test
    fun `missed call trace roundtrip e shouldSendMissedCallTrace`() {
        val content = CallHistorySyncPolicy.buildMissedCallTraceContent("trace-123456", CallRecordEntity.MEDIA_VIDEO, 1_700_000_123L)
        val parsed = CallHistorySyncPolicy.parseMissedCallTrace(content, 999L)
        assertEquals(CallHistorySyncPolicy.MissedCallTrace("trace-123456", CallRecordEntity.MEDIA_VIDEO, 1_700_000_123L), parsed)
        assertNull(CallHistorySyncPolicy.parseMissedCallTrace("""{"__flectosCtrl":1,"ctrl":"pin"}""", 999L))
        assertNull(CallHistorySyncPolicy.parseMissedCallTrace("""{"__flectosCtrl":1,"ctrl":"call_missed","callId":"short","media":"voice","startedAt":1}""", 999L))

        val timeoutEnd = CallSession.EndInfo("c1", CallSession.EndReason.TIMEOUT, 0L, false, false, false, false)
        assertTrue(CallHistorySyncPolicy.shouldSendMissedCallTrace(CallSession.Direction.OUT, timeoutEnd))
        assertTrue(CallHistorySyncPolicy.shouldSendMissedCallTrace(CallSession.Direction.OUT, timeoutEnd.copy(reason = CallSession.EndReason.HANGUP_LOCAL)))
        assertFalse(CallHistorySyncPolicy.shouldSendMissedCallTrace(CallSession.Direction.OUT, timeoutEnd.copy(reason = CallSession.EndReason.REJECTED_REMOTE)))
        assertFalse(CallHistorySyncPolicy.shouldSendMissedCallTrace(CallSession.Direction.OUT, timeoutEnd.copy(reason = CallSession.EndReason.FAILED)))
        assertFalse(CallHistorySyncPolicy.shouldSendMissedCallTrace(CallSession.Direction.OUT, timeoutEnd.copy(answered = true)))
        assertFalse(CallHistorySyncPolicy.shouldSendMissedCallTrace(CallSession.Direction.IN, timeoutEnd))
    }
}
