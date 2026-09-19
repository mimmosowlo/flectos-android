package com.flectos.domain.settings

/**
 * Se chiedere la biometrica quando l'app torna in primo piano.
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

        /**
         * Il blocco spetterebbe, ma c'è una chiamata: si rimanda.
         *
         * Chi rimanda NON deve azzerare il cronometro dello sfondo, ed è il punto
         * di tutta questa classe. Vedi [valuta].
         */
        RIMANDA,

        /** Non è passato abbastanza tempo: niente da fare. */
        NIENTE,
    }

    /**
     * La regola.
     *
     * ── Perché una chiamata sospende il blocco ──────────────────────────────
     *
     * In una chiamata vocale il telefono sta in tasca con lo schermo spento per
     * minuti: è la norma, non il caso limite. Al ritorno l'utente deve trovare
     * muto, vivavoce e riaggancia, non una richiesta di impronta — e la chiamata
     * È l'interazione in corso, quindi l'app non è stata abbandonata.
     *
     * ── Perché rimandare non è cancellare ───────────────────────────────────
     *
     * Prima il cronometro dello sfondo veniva azzerato ANCHE quando il blocco
     * veniva saltato per la chiamata. Conseguenza: bastava che l'app tornasse in
     * primo piano mentre il telefono squillava — uno stato che dura fino a 60
     * secondi e che chiunque possa chiamarti sa produrre — perché il blocco
     * dovuto sparisse del tutto. Non per quei 60 secondi: per sempre, fino al
     * successivo sfondo di cinque minuti.
     *
     * Non è un buco drammatico (serve il telefono in mano, e uno squillo non
     * passa inosservato), ma è una protezione che si spegne per un evento che
     * arriva da FUORI, e questo la rende diversa da una scelta dell'utente.
     *
     * Rimandare invece conserva il debito: finita la chiamata, il primo ritorno
     * in primo piano lo riscuote. La chiamata non viene mai interrotta da una
     * richiesta di impronta, che era tutto ciò che l'esenzione doveva ottenere.
     */
    fun valuta(sfondoMs: Long, sogliaMs: Long, chiamataInCorso: Boolean): Esito = when {
        sfondoMs <= sogliaMs -> Esito.NIENTE
        chiamataInCorso -> Esito.RIMANDA
        else -> Esito.BLOCCA
    }

    /** Il cronometro dello sfondo si azzera solo se il conto è chiuso. */
    fun azzeraCronometro(esito: Esito): Boolean = esito != Esito.RIMANDA
}
