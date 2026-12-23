package com.flectos.domain.calls

/**
 * Decide se riavviare la registrazione quando WebRTC segnala che il microfono è
 * caduto.
 *
 * Funzione PURA, separata da WebRTC: `CallSession` si occupa di ascoltare le
 * callback e di chiamare la libreria, qui c'è solo la regola. È lo stesso taglio
 * di RingBudgetPolicy, e per lo stesso motivo — la politica è la parte che si
 * sbaglia, e va potuta verificare senza un telefono in mano.
 *
 * ── Il guasto ───────────────────────────────────────────────────────────────
 *
 * A schermo spento, o quando un'altra app prende il microfono, il sistema può
 * chiudere la sessione di registrazione: `AudioRecord` muore e libwebrtc lo
 * segnala. Da lì in poi il sender spedisce silenzio, la chiamata sembra viva, e
 * chi ascolta non sente più niente. È lo stesso guasto che sul web fa morire la
 * traccia (`ended`) dopo 12 secondi — là si riprende con una nuova traccia, qui
 * si forza la ricreazione della sessione di registrazione.
 *
 * ── Perché una raffica e non un ciclo ───────────────────────────────────────
 *
 * Riprovare all'infinito terrebbe il telefono in un loop di apertura del
 * microfono, con l'indicatore di privacy che lampeggia: peggio del silenzio. Si
 * prova poche volte, ravvicinate; se il dispositivo è occupato da qualcun altro,
 * si lascia perdere e si riprova dopo una pausa lunga — quando la probabilità che
 * si sia liberato è cambiata.
 */
object MicRecoveryPolicy {

    /** Distanza minima fra due tentativi della stessa raffica. */
    const val INTERVALLO_MIN_MS = 3_000L
    /** Tentativi per raffica: oltre, si aspetta la pausa. */
    const val RAFFICA_MAX = 3
    /** Dopo quanto una raffica è considerata finita e se ne può aprire un'altra. */
    const val PAUSA_FRA_RAFFICHE_MS = 30_000L

    data class Stato(
        /** Inizio della raffica in corso; 0 = nessuna. */
        val da: Long = 0L,
        /** Ultimo tentativo (0 = nessuno). */
        val ultimoTentativoMs: Long = 0L,
        val tentativi: Int = 0,
    )

    data class Decisione(val riparti: Boolean, val nuovoStato: Stato)

    fun decidi(chiamataAttiva: Boolean, mutato: Boolean, ora: Long, stato: Stato): Decisione {
        // Chiamata finita, o microfono volutamente muto: la registrazione che si
        // ferma è quello che DEVE succedere. Riprenderla qui vorrebbe dire far
        // sentire chi si era zittito, cioè rompere il pulsante del muto.
        if (!chiamataAttiva || mutato) return Decisione(false, Stato())

        val rafficaNuova = stato.tentativi == 0 || ora - stato.da >= PAUSA_FRA_RAFFICHE_MS
        val corrente = if (rafficaNuova) Stato(da = ora) else stato

        if (corrente.tentativi >= RAFFICA_MAX) return Decisione(false, corrente)
        if (corrente.ultimoTentativoMs != 0L && ora - corrente.ultimoTentativoMs < INTERVALLO_MIN_MS) {
            return Decisione(false, corrente)
        }
        return Decisione(true, corrente.copy(ultimoTentativoMs = ora, tentativi = corrente.tentativi + 1))
    }
}
