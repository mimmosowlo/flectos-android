package com.flectos.domain.calls

/**
 * Decide se una chiamata in arrivo può far squillare il telefono.
 *
 * Funzione PURA, separata dalla persistenza: `RingBudgetRepository` si occupa di
 * leggere e scrivere lo stato cifrato, qui c'è solo la regola. È lo stesso
 * taglio di GroupKeyTrust e ReplaceableSyncPolicy, e per lo stesso motivo —
 * senza, la regola sarebbe verificabile solo con un Context Android, cioè in
 * pratica non verificabile.
 *
 * ── Perché esiste ───────────────────────────────────────────────────────────
 *
 * Non c'era alcun limite: bastava richiamare con un `callId` nuovo per far
 * ripartire tutto, all'infinito. E su Android "tutto" è parecchio — suoneria in
 * loop, vibrazione ripetuta e notifica a schermo intero con priorità alta. Il
 * filtro "solo contatti" non protegge: chi molesta di solito è già in rubrica.
 *
 * ── La regola ───────────────────────────────────────────────────────────────
 *
 * [MAX_SQUILLI] squilli in [FINESTRA_MS]. Esaurita la finestra, silenzio che
 * RADDOPPIA a ogni esaurimento consecutivo fino a [SILENZIO_MAX_MS]: chi insiste
 * smette di essere efficace in fretta, chi ha davvero bisogno (tre o quattro
 * tentativi e poi si ferma) non incontra mai il limite.
 *
 * Gemello di `src/lib/calls/ringBudget.ts` sul web, stessi parametri.
 */
object RingBudgetPolicy {

    /** Squilli consentiti da una stessa pubkey dentro la finestra. */
    const val MAX_SQUILLI = 5
    /** Ampiezza della finestra, in millisecondi. */
    const val FINESTRA_MS = 15L * 60 * 1000
    /** Silenzio dopo il primo esaurimento; raddoppia a ogni esaurimento successivo. */
    const val SILENZIO_BASE_MS = 15L * 60 * 1000
    /** Tetto del silenzio: oltre, non cresce più. */
    const val SILENZIO_MAX_MS = 6L * 60 * 60 * 1000

    /** Esito: si squilla? e con quale stato si prosegue. */
    data class Decisione(val consenti: Boolean, val nuovoStato: StatoSquilli)

    fun decidi(stato: StatoSquilli, ora: Long): Decisione {
        // Ancora in silenzio: nessun consumo, nessuna modifica. Non si prolunga
        // il silenzio a ogni tentativo — sarebbe un blocco perpetuo per chi
        // continua a provare, anche dopo che il motivo è passato.
        if (ora < stato.silenzioFinoA) return Decisione(false, stato)

        val recenti = stato.squilli.filter { ora - it < FINESTRA_MS }

        if (recenti.size >= MAX_SQUILLI) {
            val esaurimenti = stato.esaurimenti + 1
            // `shl` con esponente limitato: oltre i 20 raddoppi il valore
            // sfonderebbe comunque il tetto, e uno shift troppo grande su Long
            // è un comportamento che non vale la pena avere in giro.
            val durata = minOf(SILENZIO_BASE_MS shl (esaurimenti - 1).coerceAtMost(20), SILENZIO_MAX_MS)
            // `squilli` si azzera: la finestra riparte alla fine del silenzio.
            // Tenerli renderebbe il silenzio di fatto permanente.
            return Decisione(false, StatoSquilli(emptyList(), ora + durata, esaurimenti))
        }

        return Decisione(true, stato.copy(squilli = recenti + ora, silenzioFinoA = 0))
    }
}

/**
 * Stato per-chiamante. Vive qui, accanto alla regola che lo usa; la
 * persistenza (cifrata) è in `RingBudgetRepository`. I nomi dei campi sono
 * serializzati: cambiarli invalida i budget già salvati.
 */
data class StatoSquilli(
    val squilli: List<Long> = emptyList(),
    val silenzioFinoA: Long = 0,
    val esaurimenti: Int = 0,
)
