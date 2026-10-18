package com.flectos.data.repository

import com.flectos.data.local.entities.GroupMemberEntity

/** DEFER = lista membri non ancora nota: bufferizza e rivaluta, non scartare. */
internal enum class SenderVerdict { ACCEPT, REJECT, DEFER }

/**
 * Il mittente è un membro CORRENTE del gruppo?
 *
 * Serve perché saper decifrare non prova l'appartenenza: nel Tipo B possedere la
 * group key basta, e un espulso che se l'è tenuta scriverebbe nel gruppo per
 * sempre. Nel Tipo A non serve nemmeno quello — un rumor con tag ["g"] arriva
 * come DM diretto, quindi chiunque conosca il groupId (sta nei link d'invito)
 * potrebbe iniettare messaggi in quella conversazione.
 *
 * Funzione pura: lo stato lo raccoglie il chiamante. Allineata a
 * groupMembershipTrust.evaluateGroupSender del sito.
 */
internal fun evaluateGroupSender(
    senderPubkey: String,
    localMembers: List<GroupMemberEntity>,
    myPubkey: String?,
    /**
     * La lista locale e' ancora quella minima di bootstrap ({invitante, noi}),
     * perche' il gruppo e' nato da un invito e l'admin non ha ancora confermato
     * i membri veri (fix F3). In quello stato "non nella lista" non significa
     * "non e' membro": significa "non lo so ancora".
     */
    membersProvisional: Boolean = false,
    groupUnconfirmed: Boolean = false,
): SenderVerdict = when {
    // I propri eventi sempre accettati: la self-copy resta leggibile anche se
    // per qualsiasi motivo non risultiamo nella lista locale.
    myPubkey != null && senderPubkey.equals(myPubkey, ignoreCase = true) -> SenderVerdict.ACCEPT
    // Lista mai caricata (i messaggi possono precedere il 39101 o il
    // group_invite): NON scartare alla cieca, bufferizza e rivaluta dopo.
    localMembers.isEmpty() -> SenderVerdict.DEFER
    localMembers.any { it.pubkey.equals(senderPubkey, ignoreCase = true) } -> SenderVerdict.ACCEPT
    // Senza questo ramo F3 e il gate si sommavano in un guasto: la lista
    // troncata faceva scartare i messaggi di TUTTI i membri veri tranne
    // l'invitante, e niente li recuperava piu'. Ora restano in attesa e
    // compaiono appena l'admin conferma la lista.
    membersProvisional || groupUnconfirmed -> SenderVerdict.DEFER
    else -> SenderVerdict.REJECT
}

