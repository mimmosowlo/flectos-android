package com.flectos.domain.drive

import com.flectos.data.remote.BlossomUploadException

/**
 * Quanto aspettare prima di ritentare un chunk, e quando rinunciare.
 *
 * Funzione PURA, separata dalla rete: `DriveRepository` si occupa di leggere lo
 * stream e di chiamare Blossom, qui c'è solo la regola. È lo stesso taglio di
 * RingBudgetPolicy e ReplaceableSyncPolicy, e per lo stesso motivo — senza, la
 * regola sarebbe verificabile solo con un server vero, cioè in pratica non
 * verificabile.
 *
 * Gemello di `attesaPrimaDiRitentare` in `src/lib/drive/driveService.ts` sul web:
 * stessi parametri, stesse decisioni.
 *
 * ── Perché esiste ───────────────────────────────────────────────────────────
 *
 * Un file da 1,55 GB sono ~50 chunk, e prima di questa regola un solo guasto
 * transitorio buttava via tutto il caricamento: nessun ritentativo, e il
 * tentativo successivo ripartiva da zero con una chiave nuova. Su un telefono in
 * mobilità un guasto di rete a metà di un file così è la norma, non l'eccezione.
 *
 * ── La regola ───────────────────────────────────────────────────────────────
 *
 * Rete caduta (`status == null`) e 5xx si ritentano con attesa che raddoppia;
 * un 429 si aspetta esattamente quanto chiede il server, ma solo se l'attesa sta
 * entro [ATTESA_429_MAX_MS] — oltre, tenere ferma la barra per minuti è peggio
 * che uscire e riprendere quando lo decide l'utente. Un 402 o un 413 non si
 * ritentano mai: la richiesta è respinta nel merito, e ripeterla identica
 * brucerebbe centinaia di MB per lo stesso esito.
 */
object BlossomRetryPolicy {

    /** Tentativi per lo STESSO chunk, in linea. Oltre, l'errore esce. */
    const val TENTATIVI_MAX = 4
    /** Attesa massima che si accetta di fare in linea per un 429. */
    const val ATTESA_429_MAX_MS = 60_000L
    const val BACKOFF_BASE_MS = 1_500L
    const val BACKOFF_MAX_MS = 15_000L
    /** Secondi di ripiego per un 429 senza `Retry-After`: mai zero. */
    const val RETRY_AFTER_DEFAULT_SEC = 60L

    /**
     * Millisecondi da aspettare prima del tentativo successivo, o null per
     * rinunciare e lasciare uscire l'errore.
     *
     * [tentativo] parte da 1 (il tentativo appena fallito).
     */
    fun attesaMs(status: Int?, retryAfterSec: Long?, tentativo: Int): Long? {
        if (tentativo >= TENTATIVI_MAX) return null
        if (status == 429) {
            // `maxOf(1)` e non il valore grezzo: un `Retry-After: 0` (o un
            // chiamante che passa zero) diventerebbe "riprova subito", cioè il
            // contrario di quello che il server ha appena chiesto.
            val secondi = maxOf(1L, retryAfterSec ?: RETRY_AFTER_DEFAULT_SEC)
            if (secondi > ATTESA_429_MAX_MS / 1000L) return null
            return secondi * 1000L
        }
        if (status == null || status >= 500) {
            // `shl` con esponente limitato: oltre il tetto il valore non cambia,
            // e uno shift troppo grande su Long è comportamento da non avere in giro.
            return minOf(BACKOFF_BASE_MS shl (tentativo - 1).coerceIn(0, 20), BACKOFF_MAX_MS)
        }
        return null
    }

    /**
     * Come sopra, ma dalla causa così com'è arrivata.
     *
     * Un errore che non è di Blossom (cifratura, stream chiuso, bug) non si
     * ritenta: non è transitorio, e ritentarlo nasconderebbe il difetto dietro
     * tre attese.
     */
    fun attesaMs(errore: Throwable, tentativo: Int): Long? {
        val e = errore as? BlossomUploadException ?: return null
        return attesaMs(e.status, e.retryAfterSec, tentativo)
    }
}
