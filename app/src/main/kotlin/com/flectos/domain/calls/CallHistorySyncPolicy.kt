package com.flectos.domain.calls

import com.flectos.data.local.entities.CallRecordEntity
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Regole pure di sync cross-device per lo storico chiamate (parità 1:1 con
 * `src/lib/calls/callHistory.ts` sul web).
 *
 * Usa solo `JsonObject`/`JsonArray` espliciti — nessuna riflessione Gson su
 * data class nuove, quindi completamente immune alla minificazione R8.
 */
object CallHistorySyncPolicy {
    const val KIND_CALL_HISTORY = 30078
    const val CALL_HISTORY_D = "flectos/calls"
    const val KIND_CALL_MISSED_TRACE = 25056
    const val MAX_SYNCED_CALLS = 200
    const val MAX_CLEARED_PEERS = 200
    const val MAX_PAYLOAD_BYTES = 58_000
    const val MISSED_TRACE_NOTIFY_MAX_AGE_SEC = 24L * 60L * 60L

    private val HEX64 = Regex("^[0-9a-f]{64}$", RegexOption.IGNORE_CASE)
    private val VALID_DIRECTIONS = setOf(CallRecordEntity.DIR_IN, CallRecordEntity.DIR_OUT)
    private val VALID_OUTCOMES = setOf(
        CallRecordEntity.OUTCOME_ANSWERED,
        CallRecordEntity.OUTCOME_MISSED,
        CallRecordEntity.OUTCOME_DECLINED,
        CallRecordEntity.OUTCOME_CANCELLED,
        CallRecordEntity.OUTCOME_FAILED,
    )
    private val VALID_MEDIA = setOf(CallRecordEntity.MEDIA_VOICE, CallRecordEntity.MEDIA_VIDEO)

    data class ParsedCallHistory(
        val calls: List<CallRecordEntity>,
        val cleared: Map<String, Long>,
    )

    data class MissedCallTrace(
        val callId: String,
        val media: String,
        val startedAt: Long,
    )

    private fun outcomeRank(outcome: String): Int = when (outcome) {
        CallRecordEntity.OUTCOME_ANSWERED -> 5
        CallRecordEntity.OUTCOME_DECLINED -> 4
        CallRecordEntity.OUTCOME_CANCELLED -> 3
        CallRecordEntity.OUTCOME_MISSED -> 2
        CallRecordEntity.OUTCOME_FAILED -> 1
        else -> 0
    }

    /**
     * Merge deterministico di due record con lo stesso `callId` (parità web).
     * Precedenza esiti: answered (5) > declined (4) > cancelled (3) > missed (2) > failed (1).
     */
    fun mergeCallRecord(local: CallRecordEntity, remote: CallRecordEntity): CallRecordEntity {
        val remoteWins = outcomeRank(remote.outcome) > outcomeRank(local.outcome)
        val startedAt = when {
            local.startedAt > 0L && remote.startedAt > 0L -> minOf(local.startedAt, remote.startedAt)
            local.startedAt > 0L -> local.startedAt
            else -> remote.startedAt
        }
        val peer = local.peerPubkey.ifBlank { remote.peerPubkey }.lowercase()
        return CallRecordEntity(
            callId = local.callId,
            conversationId = peer,
            peerPubkey = peer,
            direction = if (remoteWins) remote.direction else local.direction,
            outcome = if (remoteWins) remote.outcome else local.outcome,
            media = if (local.media == CallRecordEntity.MEDIA_VIDEO || remote.media == CallRecordEntity.MEDIA_VIDEO) {
                CallRecordEntity.MEDIA_VIDEO
            } else {
                CallRecordEntity.MEDIA_VOICE
            },
            startedAt = startedAt,
            durationSec = maxOf(local.durationSec.coerceAtLeast(0L), remote.durationSec.coerceAtLeast(0L)),
            relayUsed = local.relayUsed || remote.relayUsed,
            addressExposed = local.addressExposed || remote.addressExposed,
        )
    }

    /** Valida e normalizza una lista deduplicando per `callId` e filtrando con `cleared`. */
    fun mergeCallLists(
        local: List<CallRecordEntity>,
        remote: List<CallRecordEntity>,
        cleared: Map<String, Long> = emptyMap(),
    ): List<CallRecordEntity> {
        val map = LinkedHashMap<String, CallRecordEntity>()
        for (raw in local + remote) {
            val clean = sanitizeRecord(raw) ?: continue
            if (clean.startedAt <= (cleared[clean.peerPubkey] ?: 0L)) continue
            val prev = map[clean.callId]
            map[clean.callId] = if (prev != null) mergeCallRecord(prev, clean) else clean
        }
        return map.values.sortedWith(
            compareByDescending<CallRecordEntity> { it.startedAt }.thenBy { it.callId }
        )
    }

    private fun sanitizeRecord(r: CallRecordEntity): CallRecordEntity? {
        if (r.callId.isEmpty() || r.callId.length > 128) return null
        if (!HEX64.matches(r.peerPubkey)) return null
        if (r.direction !in VALID_DIRECTIONS) return null
        if (r.outcome !in VALID_OUTCOMES) return null
        if (r.media !in VALID_MEDIA) return null
        if (r.startedAt <= 0L || r.durationSec < 0L) return null
        val peer = r.peerPubkey.lowercase()
        return r.copy(conversationId = peer, peerPubkey = peer)
    }

    private fun trimCleared(cleared: Map<String, Long>): LinkedHashMap<String, Long> {
        val out = LinkedHashMap<String, Long>()
        cleared.entries
            .filter { HEX64.matches(it.key) && it.value > 0L }
            .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key.lowercase() })
            .take(MAX_CLEARED_PEERS)
            .forEach { out[it.key.lowercase()] = it.value }
        return out
    }

    /** Serializza lo snapshot `flectos/calls` rispettando il tetto NIP-44 (`<= 58_000` byte UTF-8). */
    fun serializePayload(calls: List<CallRecordEntity>, cleared: Map<String, Long>): String {
        val trimmedCleared = trimCleared(cleared)
        val filtered = mergeCallLists(calls, emptyList(), trimmedCleared).take(MAX_SYNCED_CALLS)
        val clearedObj = JsonObject().apply {
            trimmedCleared.forEach { (peer, ts) -> addProperty(peer, ts) }
        }
        var count = filtered.size
        while (true) {
            val arr = JsonArray()
            for (i in 0 until count) {
                val c = filtered[i]
                arr.add(JsonObject().apply {
                    addProperty("callId", c.callId)
                    addProperty("peerPubkey", c.peerPubkey.lowercase())
                    addProperty("direction", c.direction)
                    addProperty("outcome", c.outcome)
                    addProperty("media", c.media)
                    addProperty("startedAt", c.startedAt)
                    addProperty("durationSec", c.durationSec)
                    addProperty("relayUsed", c.relayUsed)
                    addProperty("addressExposed", c.addressExposed)
                })
            }
            val root = JsonObject().apply {
                addProperty("v", 1)
                add("calls", arr)
                add("cleared", clearedObj)
            }
            val json = root.toString()
            if (json.toByteArray(Charsets.UTF_8).size <= MAX_PAYLOAD_BYTES || count == 0) {
                return json
            }
            count = if (count > 20) count - 10 else count - 1
        }
    }

    /** Parsea e valida il JSON decifrato di `kind:30078` `d="flectos/calls"`. */
    fun parsePayload(json: String): ParsedCallHistory? {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return null
        val version = root.get("v")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.let { runCatching { it.asInt }.getOrNull() } ?: return null
        if (version != 1) return null
        val arr = root.get("calls")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null

        val rawCleared = mutableMapOf<String, Long>()
        root.get("cleared")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (k, v) ->
            if (HEX64.matches(k) && v.isJsonPrimitive && v.asJsonPrimitive.isNumber) {
                val ts = runCatching { v.asLong }.getOrNull()
                if (ts != null && ts > 0L) rawCleared[k.lowercase()] = ts
            }
        }
        val cleared = trimCleared(rawCleared)

        val calls = mutableListOf<CallRecordEntity>()
        for (el in arr) {
            if (!el.isJsonObject) continue
            val o = el.asJsonObject
            val callId = o.optString("callId") ?: continue
            val peer = o.optString("peerPubkey")?.lowercase() ?: continue
            val direction = o.optString("direction") ?: continue
            val outcome = o.optString("outcome") ?: continue
            val media = o.optString("media") ?: continue
            val startedAt = o.optLong("startedAt") ?: continue
            val durationSec = o.optLong("durationSec") ?: continue
            val relayUsed = o.optBoolean("relayUsed") ?: false
            val addressExposed = o.optBoolean("addressExposed") ?: false
            val clean = sanitizeRecord(
                CallRecordEntity(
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
            ) ?: continue
            if (clean.startedAt <= (cleared[clean.peerPubkey] ?: 0L)) continue
            calls.add(clean)
        }
        return ParsedCallHistory(
            calls = mergeCallLists(calls, emptyList(), cleared).take(MAX_SYNCED_CALLS),
            cleared = cleared,
        )
    }

    /** Costruisce il content JSON del rumor `kind:25056` ("call_missed"). */
    fun buildMissedCallTraceContent(callId: String, media: String, startedAt: Long): String =
        JsonObject().apply {
            addProperty("__flectosCtrl", 1)
            addProperty("ctrl", "call_missed")
            addProperty("callId", callId)
            addProperty("media", media)
            addProperty("startedAt", startedAt)
        }.toString()

    /** Valida il content JSON del rumor `kind:25056` ("call_missed"). */
    fun parseMissedCallTrace(content: String, fallbackCreatedAt: Long): MissedCallTrace? {
        val o = runCatching { JsonParser.parseString(content).asJsonObject }.getOrNull() ?: return null
        val marker = o.optLong("__flectosCtrl") ?: return null
        if (marker != 1L || o.optString("ctrl") != "call_missed") return null
        val callId = o.optString("callId") ?: return null
        if (callId.length < 8 || callId.length > 128) return null
        val media = o.optString("media") ?: return null
        if (media !in VALID_MEDIA) return null
        val ts = o.optLong("startedAt")?.takeIf { it > 0L } ?: fallbackCreatedAt
        if (ts <= 0L) return null
        return MissedCallTrace(callId = callId, media = media, startedAt = ts)
    }

    /** True se il chiamante deve inviare una traccia di chiamata persa offline al destinatario. */
    fun shouldSendMissedCallTrace(direction: CallSession.Direction, info: CallSession.EndInfo): Boolean =
        direction == CallSession.Direction.OUT &&
            !info.answered &&
            (info.reason == CallSession.EndReason.TIMEOUT || info.reason == CallSession.EndReason.HANGUP_LOCAL)

    private fun JsonObject.optString(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.optLong(key: String): Long? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.let { runCatching { it.asLong }.getOrNull() }

    private fun JsonObject.optBoolean(key: String): Boolean? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
}
