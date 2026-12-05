package com.flectos.domain.calls

/**
 * Quando una chiamata va FERMATA per proteggere l'indirizzo IP (decisione D1
 * del 2026-12-05, gemella di `relayMancante` in `src/store/callStore.ts`).
 *
 * Solo la scelta esplicita "Nascondi sempre il mio indirizzo" blocca: chi l'ha
 * accesa ha chiesto di non mostrarlo MAI, e partire in chiaro con un avviso era
 * una promessa tradita in silenzio. "Relay verso sconosciuti" invece è una
 * protezione best-effort e non deve poter impedire una chiamata: non compare qui.
 *
 * `allowDirect` è il "Chiama/Rispondi lo stesso" dell'utente. Pura.
 */
object RelayGatePolicy {
    fun ferma(forceRelay: Boolean, hasRelay: Boolean, allowDirect: Boolean): Boolean =
        forceRelay && !hasRelay && !allowDirect
}
