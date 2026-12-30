package com.flectos.data.repository

import com.flectos.data.local.EphemeralTimerDao
import com.flectos.data.local.entities.EphemeralTimerEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EphemeralTimerRepository @Inject constructor(
    private val dao: EphemeralTimerDao,
) {
    /** Durata (secondi) del timer effimero per la conversazione; 0 = disattivato. */
    fun secondsFlow(peer: String): Flow<Int> = dao.observe(peer).map { it?.seconds ?: 0 }

    suspend fun secondsOnce(peer: String): Int = dao.get(peer)?.seconds ?: 0

    /**
     * Imposta il timer applicando solo se `updatedAt` è >= a quello registrato
     * (i control message arrivano fuori ordine → last-write-wins per created_at reale).
     */
    suspend fun setTimer(peer: String, seconds: Int, updatedAt: Long) {
        val clamped = seconds.coerceIn(0, MAX_EPHEMERAL_SECONDS)
        val cur = dao.get(peer)
        if (cur != null && updatedAt < cur.updatedAt) return
        dao.upsert(EphemeralTimerEntity(peer, clamped, updatedAt))
    }

    companion object {
        const val MAX_EPHEMERAL_SECONDS: Int = 365 * 86_400

        fun isValidSeconds(seconds: Double): Boolean =
            seconds.isFinite() && seconds == Math.rint(seconds) && seconds in 0.0..MAX_EPHEMERAL_SECONDS.toDouble()
    }
}
