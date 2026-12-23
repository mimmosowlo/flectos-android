package com.flectos.domain.calls

/**
 * Tipo EFFETTIVO di una chiamata in arrivo: l'impostazione vince sul peer.
 *
 * Funzione PURA, separata dalla sessione e dalla persistenza: chi la interroga
 * porta quello che sa, qui c'e' solo la regola. E' lo stesso taglio di
 * RingBudgetPolicy e MicRecoveryPolicy, e per lo stesso motivo: la parte che si
 * sbaglia e' la regola, e va potuta verificare senza un telefono in mano.
 *
 * ── Il guasto ───────────────────────────────────────────────────────────────
 *
 * Il `call-type` di un 25050 lo sceglie CHI CHIAMA: e' un dato del peer, non
 * nostro. Chi ha spento le videochiamate in Impostazioni deve poter rispondere
 * come chiamata vocale, e la fotocamera non deve accendersi per una preferenza
 * che non e' stata rispettata. Se la sessione rilegge il tipo dal segnale, o se
 * chi apre la fotocamera si fida del solo valore di sessione, un peer che scrive
 * "video" accende la fotocamera di chi aveva detto di no. La UI, intanto, mostra
 * "chiamata vocale", perche' lei il filtro lo applica: la bugia resta visibile
 * solo dalla spia della fotocamera, che e' il posto peggiore.
 *
 * ── La regola ───────────────────────────────────────────────────────────────
 *
 * VIDEO solo se il peer ha chiesto video E l'utente lo consente. In ogni altro
 * caso VOICE. Non e' un rifiuto: rifiutare punirebbe chi chiama per una
 * preferenza nostra, quindi si risponde lo stesso, a voce.
 */
object InboundCallTypePolicy {

    /**
     * Tipo EFFETTIVO di una chiamata in arrivo: l'impostazione vince sul peer.
     *
     * [peerType] e' il tipo dichiarato nel segnale, che puo' mancare (`null`)
     * perche' il tag e' opzionale. [videoEnabled] e' l'impostazione utente
     * letta al momento della decisione: non un valore di sessione, che nel
     * frattempo puo' essere invecchiato.
     */
    fun effectiveIncomingType(peerType: NipAC.CallType?, videoEnabled: Boolean): NipAC.CallType =
        if (peerType == NipAC.CallType.VIDEO && videoEnabled) NipAC.CallType.VIDEO
        else NipAC.CallType.VOICE
}
