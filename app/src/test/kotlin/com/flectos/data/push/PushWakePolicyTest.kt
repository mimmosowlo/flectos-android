package com.flectos.data.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Policy di terminazione della sveglia push in-process (FCM / UnifiedPush):
 * - notifica vera arrivata → breve finestra di raffica poi uscita pulita (nessun fallback);
 * - EOSE ricevuto ma nessuna notifica (es. self-copy dal web) → dopo la finestra di grazia esce in silenzio;
 * - nessun EOSE entro il timeout → mostra il fallback generico "Hai nuovi messaggi".
 */
class PushWakePolicyTest {

    @Test
    fun `dopo una notifica reale aspetta la breve raffica e poi chiude in silenzio`() {
        assertEquals(
            WakeSyncAction.CONTINUE,
            PushWakePolicy.evaluate(elapsedMs = 1_500L, notified = true, notifiedElapsedMs = 1_000L, eoseSeen = false),
        )
        assertEquals(
            WakeSyncAction.FINISH_SILENT,
            PushWakePolicy.evaluate(
                elapsedMs = 1_000L + PushWakePolicy.POST_NOTIFY_BURST_MS,
                notified = true,
                notifiedElapsedMs = 1_000L,
                eoseSeen = false,
            ),
        )
    }

    @Test
    fun `con EOSE ma senza notifica aspetta la grazia per l'inbox poi non spamma il fallback`() {
        assertEquals(
            WakeSyncAction.CONTINUE,
            PushWakePolicy.evaluate(elapsedMs = 1_000L, notified = false, notifiedElapsedMs = null, eoseSeen = true),
        )
        assertEquals(
            WakeSyncAction.FINISH_SILENT,
            PushWakePolicy.evaluate(
                elapsedMs = PushWakePolicy.EOSE_GRACE_MS,
                notified = false,
                notifiedElapsedMs = null,
                eoseSeen = true,
            ),
        )
    }

    @Test
    fun `senza EOSE ne notifica entro il timeout mostra il fallback generico`() {
        assertEquals(
            WakeSyncAction.CONTINUE,
            PushWakePolicy.evaluate(
                elapsedMs = PushWakePolicy.MAX_SYNC_MS - 1L,
                notified = false,
                notifiedElapsedMs = null,
                eoseSeen = false,
            ),
        )
        assertEquals(
            WakeSyncAction.SHOW_FALLBACK,
            PushWakePolicy.evaluate(
                elapsedMs = PushWakePolicy.MAX_SYNC_MS,
                notified = false,
                notifiedElapsedMs = null,
                eoseSeen = false,
            ),
        )
    }

    @Test
    fun `con inbox attiva non chiude la sveglia sul solo EOSE di un relay pubblico`() {
        assertEquals(
            WakeSyncAction.CONTINUE,
            PushWakePolicy.evaluate(
                elapsedMs = PushWakePolicy.EOSE_GRACE_MS + 1_000L,
                notified = false,
                notifiedElapsedMs = null,
                eoseSeen = true,
                inboxRequired = true,
                inboxEoseSeen = false,
            ),
        )
        assertEquals(
            WakeSyncAction.FINISH_SILENT,
            PushWakePolicy.evaluate(
                elapsedMs = PushWakePolicy.EOSE_GRACE_MS,
                notified = false,
                notifiedElapsedMs = null,
                eoseSeen = true,
                inboxRequired = true,
                inboxEoseSeen = true,
            ),
        )
        assertEquals(
            WakeSyncAction.SHOW_FALLBACK,
            PushWakePolicy.evaluate(
                elapsedMs = PushWakePolicy.MAX_SYNC_MS,
                notified = false,
                notifiedElapsedMs = null,
                eoseSeen = true,
                inboxRequired = true,
                inboxEoseSeen = false,
            ),
        )
    }

    @Test
    fun `isFallbackRingAllowed enforces cooldown and tolerates reboot clock reset`() {
        assertTrue(PushWakePolicy.isFallbackRingAllowed(nowElapsedMs = 5_000L, lastRingElapsedMs = 0L))
        assertFalse(
            PushWakePolicy.isFallbackRingAllowed(
                nowElapsedMs = 10_000L + PushWakePolicy.FALLBACK_RING_COOLDOWN_MS - 1L,
                lastRingElapsedMs = 10_000L,
            ),
        )
        assertTrue(
            PushWakePolicy.isFallbackRingAllowed(
                nowElapsedMs = 10_000L + PushWakePolicy.FALLBACK_RING_COOLDOWN_MS,
                lastRingElapsedMs = 10_000L,
            ),
        )
        assertTrue(PushWakePolicy.isFallbackRingAllowed(nowElapsedMs = 2_000L, lastRingElapsedMs = 50_000L))
    }
}
