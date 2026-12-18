package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.flectos.domain.calls.CallSession

/**
 * Storico locale delle chiamate 1:1 (gemello della tabella `calls` in Dexie sul web).
 * Resta locale fuori dal backup finche' non viene introdotto nel formato canonico condiviso.
 */
@Entity(
    tableName = "calls",
    indices = [Index(value = ["conversationId", "startedAt"])],
)
data class CallRecordEntity(
    @PrimaryKey val callId: String,
    val conversationId: String,
    val peerPubkey: String,
    /** "in" | "out" */
    val direction: String,
    /** "answered" | "missed" | "declined" | "cancelled" | "failed" */
    val outcome: String,
    /** "voice" | "video" */
    val media: String,
    /** Epoch secondi dell'inizio (squillo). */
    val startedAt: Long,
    val durationSec: Long,
    val relayUsed: Boolean,
    val addressExposed: Boolean,
) {
    companion object {
        const val DIR_IN = "in"
        const val DIR_OUT = "out"

        const val OUTCOME_ANSWERED = "answered"
        const val OUTCOME_MISSED = "missed"
        const val OUTCOME_DECLINED = "declined"
        const val OUTCOME_CANCELLED = "cancelled"
        const val OUTCOME_FAILED = "failed"

        const val MEDIA_VOICE = "voice"
        const val MEDIA_VIDEO = "video"

        /** Traduce l'esito tecnico di [CallSession] nell'esito mostrato in chat (parita' web). */
        fun outcomeFor(
            direction: CallSession.Direction,
            reason: CallSession.EndReason,
            answered: Boolean,
        ): String {
            if (answered) return OUTCOME_ANSWERED
            return when (reason) {
                CallSession.EndReason.FAILED -> OUTCOME_FAILED
                CallSession.EndReason.REJECTED_LOCAL,
                CallSession.EndReason.REJECTED_REMOTE -> OUTCOME_DECLINED
                CallSession.EndReason.HANGUP_LOCAL ->
                    if (direction == CallSession.Direction.OUT) OUTCOME_CANCELLED else OUTCOME_DECLINED
                CallSession.EndReason.HANGUP_REMOTE ->
                    if (direction == CallSession.Direction.IN) OUTCOME_MISSED else OUTCOME_CANCELLED
                CallSession.EndReason.TIMEOUT,
                CallSession.EndReason.GLARE_LOST,
                CallSession.EndReason.HANDLED_ELSEWHERE -> OUTCOME_MISSED
            }
        }
    }
}
