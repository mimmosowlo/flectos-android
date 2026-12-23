package com.flectos.util

import android.view.Window

/**
 * Blocca i tocchi che arrivano mentre una finestra ESTRANEA copre la nostra
 * (tapjacking / "overlay attack").
 *
 * FL-75 (audit 2026-09-21): l'app non aveva questa protezione. Da Android 12
 * (API 31) il sistema filtra da sé i tocchi attraverso le finestre non affidabili
 * per le app che hanno come target S+, quindi lì il flag è ridondante; su API
 * 26-30 è l'unica difesa. Il bersaglio tipico non è la lettura dello schermo ma il
 * tocco: un overlay invisibile sopra un pulsante che l'utente crede di premere per
 * un'altra ragione — accettazione di una chiamata, conferma di un pagamento,
 * sblocco dell'app.
 *
 * Si applica alla decor view e vale per TUTTI i discendenti: una condizione scritta
 * una volta sola non può essere dimenticata su una schermata nuova (è lo stesso
 * ragionamento del gate degli avatar sul web).
 */
fun bloccaTocchiDaFinestreOscurate(window: Window) {
    window.decorView.filterTouchesWhenObscured = true
}
