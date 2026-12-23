package com.flectos.domain.settings

import com.flectos.domain.calls.CallSession

/**
 * Se chiedere la biometrica quando l'app torna in primo piano, e cosa può
 * comparire SOPRA il blocco.
 *
 * Funzione pura e separata dall'Activity perché è una DECISIONE di sicurezza, e
 * una decisione di sicurezza dentro `onStart()` si può verificare solo con un
 * telefono in mano — cioè quasi mai.
 */
object BloccoAppPolicy {

    /** Cosa fare all'arrivo in primo piano. */
    enum class Esito {
        /** Chiedi la biometrica adesso. */
        BLOCCA,

        /** Non è passato abbastanza tempo: niente da fare. */
        NIENTE,
    }

    /**
     * La regola: oltre la soglia si blocca. Sempre, anche durante una chiamata.
     *
     * ── Perché la chiamata non c'entra più (audit 2026-12-05, A-SEC-1) ──────
     *
     * Prima una chiamata in corso RIMANDAVA il blocco, perché al ritorno l'utente
     * doveva trovare i comandi della chiamata e non una richiesta di impronta.
     * Ma "in corso" comprendeva lo squillo, che chiunque conosca il tuo numero
     * Nostr sa produrre: bastava far squillare il telefono e aprire l'app per
     * trovarla sbloccata, e restava sbloccata anche dopo — `onStop` riscriveva
     * il cronometro e il blocco rimandato andava perso.
     *
     * Ora la schermata della chiamata sta SOPRA la schermata di blocco (vedi
     * [mostraChiamataSopraBlocco]): i comandi ci sono senza impronta, ma chat,
     * contatti e impostazioni restano chiusi, e a chiamata finita resta il
     * blocco. Non c'è più niente da rimandare.
     */
    fun valuta(sfondoMs: Long, sogliaMs: Long): Esito =
        if (sfondoMs > sogliaMs) Esito.BLOCCA else Esito.NIENTE

    /**
     * Stati in cui la schermata della chiamata compare sopra il blocco dell'app e
     * sopra il blocco del telefono, come fa il telefono normale: squillo in
     * arrivo, chiamata in uscita, connessione, chiamata attiva. Mai a riposo.
     */
    fun mostraChiamataSopraBlocco(stato: CallSession.State): Boolean = when (stato) {
        CallSession.State.INCOMING,
        CallSession.State.OFFERING,
        CallSession.State.CONNECTING,
        CallSession.State.CONNECTED -> true
        CallSession.State.IDLE, CallSession.State.ENDED -> false
    }

    /** Lo schermo si accende solo per lo squillo in arrivo: è l'unico caso in
     *  cui l'utente non ha appena toccato il telefono. */
    fun accendiSchermo(stato: CallSession.State): Boolean = stato == CallSession.State.INCOMING
}
