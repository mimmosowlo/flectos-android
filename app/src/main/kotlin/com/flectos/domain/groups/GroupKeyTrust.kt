package com.flectos.domain.groups

/**
 * Valutazione di fiducia per i payload `group_key` (gruppi Tipo B) ricevuti via
 * DM NIP-17. Un group_key è un JSON { type:'group_key', groupId, keyHex,
 * keyVersion } dentro un gift wrap kind:1059 — inviabile da CHIUNQUE a chiunque,
 * e i groupId NON sono segreti (tag ["g"] pubblico su kind:1060/39100/39101).
 *
 * Prima di questo modulo il ricevente persisteva la chiave senza alcuna
 * autenticazione del mittente: un estraneo poteva iniettare una keyVersion
 * altissima con una chiave propria (da quel momento la vittima cifrava i messaggi
 * in uscita con la chiave dell'attaccante, che leggeva tutto) oppure sovrascrivere
 * una versione esistente (storico cifrato con quella versione illeggibile).
 * La decisione di fiducia passa ora SOLO da [evaluateIncomingGroupKey].
 *
 * Port fedele di `groupKeyTrust.ts` del sito web (sessione Kimi 27-28 lug 2026),
 * adattato a Kotlin con sealed class per i verdetti.
 */
data class IncomingGroupKeyPayload(
    val groupId: String,
    val keyHex: String,
    val keyVersion: Int,
)

/**
 * Stato locale rilevante, raccolto dal chiamante (Room + identità corrente)
 * così la funzione resta pura e testabile.
 */
data class GroupKeyLocalState(
    /** Il gruppo è già nel DB locale. */
    val groupExists: Boolean,
    /** [senderPubkey] è admin nella member list locale (se il gruppo esiste). */
    val senderIsAdmin: Boolean,
    /** Versioni di chiave già persistite per il gruppo. */
    val knownKeyVersions: List<Int>,
    /** Nostra pubkey (per riconoscere le self-copy). */
    val myPubkey: String? = null,
    /** Ruoli del bootstrap non diventano autorità prima del consenso. */
    val groupConfirmed: Boolean = true,
    /** La distribuzione chiavi appartiene soltanto ai gruppi Tipo B. */
    val groupType: String = "large",
)

enum class GroupKeyRejectReason {
    GROUP_UNCONFIRMED,
    WRONG_GROUP_TYPE,
    /** keyHex non 64 hex lowercase, o keyVersion non intero >= 1. */
    MALFORMED_KEY,
    /** Mittente non admin nella member list locale. */
    NOT_ADMIN,
    /** Versione già presente: MAI sovrascrivere (neppure da admin). */
    DUPLICATE_VERSION,
    /** Versione <= massima nota: replay, non una rotazione. */
    DOWNGRADE,
}

sealed class GroupKeyVerdict {
    /** Chiave applicabile: salva e procedi con eventuale creazione gruppo. */
    data object Accept : GroupKeyVerdict()

    /** Chiave rifiutata: logga il motivo, NON salvare nulla. */
    data class Reject(val reason: GroupKeyRejectReason) : GroupKeyVerdict()

    /** Gruppo sconosciuto da non-self: serve consenso esplicito in UI. */
    data object PendingInvite : GroupKeyVerdict()
}

private val GROUP_KEY_HEX_RE = Regex("^[0-9a-f]{64}$")

/**
 * Valuta se accettare un payload `group_key` in arrivo.
 *
 * Regole, in ordine:
 *  1. **Validazione formale**: keyHex 64 hex lowercase, keyVersion intero >= 1.
 *  2. **Gruppo sconosciuto**: eccezione solo per self-copy (sender === nostra
 *     pubkey), altrimenti pending-invite.
 *  3. **Gruppo noto**: solo admin della member list locale può distribuire chiavi.
 *  4. **Mai sovrascrivere una versione esistente**, neppure da admin.
 *  5. **Solo avanti**: keyVersion > massimo noto (catch-up consentito, replay no).
 */
fun evaluateIncomingGroupKey(
    payload: IncomingGroupKeyPayload,
    senderPubkey: String,
    localState: GroupKeyLocalState,
): GroupKeyVerdict {
    if (!GROUP_KEY_HEX_RE.matches(payload.keyHex) || payload.keyVersion < 1) {
        return GroupKeyVerdict.Reject(GroupKeyRejectReason.MALFORMED_KEY)
    }

    if (!localState.groupExists) {
        return if (senderPubkey.equals(localState.myPubkey, ignoreCase = true)) {
            GroupKeyVerdict.Accept
        } else {
            GroupKeyVerdict.PendingInvite
        }
    }

    if (!localState.groupConfirmed) {
        return GroupKeyVerdict.Reject(GroupKeyRejectReason.GROUP_UNCONFIRMED)
    }
    if (localState.groupType != "large") {
        return GroupKeyVerdict.Reject(GroupKeyRejectReason.WRONG_GROUP_TYPE)
    }

    if (!localState.senderIsAdmin) {
        return GroupKeyVerdict.Reject(GroupKeyRejectReason.NOT_ADMIN)
    }

    if (payload.keyVersion in localState.knownKeyVersions) {
        return GroupKeyVerdict.Reject(GroupKeyRejectReason.DUPLICATE_VERSION)
    }

    val maxKnown = localState.knownKeyVersions.maxOrNull() ?: 0
    if (payload.keyVersion <= maxKnown) {
        return GroupKeyVerdict.Reject(GroupKeyRejectReason.DOWNGRADE)
    }

    return GroupKeyVerdict.Accept
}
