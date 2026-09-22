package com.flectos.domain.groups

/**
 * Fiducia nel ROSTER di un gruppo Tipo A, speculare al web
 * (`src/lib/nostr/groupMembershipTrust.ts`, sezioni FL-03 e FL-12 dell'audit
 * 2026-09-21). Complementare a [evaluateIncomingGroupKey], che copre invece la
 * distribuzione delle chiavi del Tipo B.
 *
 * Il Tipo A non ha una group key: la lista membri arriva dentro un `group_invite`
 * (un rumor NIP-17 a noi indirizzato) e ogni messaggio e' un gift wrap per-membro.
 * Due difetti misurati nell'audit:
 *
 *  - FL-03: un invito da uno SCONOSCIUTO crea il gruppo applicando VERBATIM la
 *    lista dichiarata dal payload, `role: "admin"` incluso. L'attaccante si
 *    elenca come admin e da quel momento il ramo di aggiornamento accetta da lui
 *    qualsiasi riscrittura del roster.
 *  - FL-12: il ramo di aggiornamento non confronta la recency, quindi un relay che
 *    ri-serve un vecchio invito admin ripristina il roster precedente e RIAMMETTE
 *    un membro rimosso (regressione di riservatezza: si ricomincia a incapsulare
 *    verso di lui).
 *
 * Funzioni pure: lo stato lo raccoglie il chiamante (Room + rubrica), cosi' la
 * logica resta testabile senza Android.
 */

/**
 * Un membro del roster come viaggia nel payload `group_invite` (`pubkey`, `role`).
 *
 * Deliberatamente NON e' [com.flectos.data.local.entities.GroupMemberEntity]:
 * il livello di dominio non deve dipendere da Room, e `addedAt` e' un dettaglio
 * di persistenza che non entra in nessuna decisione di fiducia.
 */
data class RosterMember(val pubkey: String, val role: String)

/**
 * Esito del bootstrap di un gruppo nato da un `group_invite`.
 *
 * @property members la lista da persistere (dichiarata INTERA, o il fallback).
 * @property confirmed false = gruppo NON verificato: badge in UI + un tap per
 *   confermarlo.
 * @property membersProvisional la lista locale e' ancora quella minima di
 *   bootstrap ({invitante, noi}): "fuori lista" significa "non lo so ancora",
 *   non "non e' membro".
 */
data class InviteBootstrapPlan(
    val members: List<RosterMember>,
    val confirmed: Boolean,
    val membersProvisional: Boolean,
)

/**
 * Member list iniziale per un gruppo NUOVO accettato via payload `group_invite`.
 *
 * Si accetta la lista DICHIARATA dall'invitante. C'e' stato un tentativo (fix F3)
 * di non fidarsene e tenere solo {invitante: admin, se: member}, contro un
 * invitante che elencasse persone mai coinvolte per dare autorevolezza al gruppo.
 * E' stato rimosso, per due ragioni misurate:
 *
 *  1. Non proteggeva. Il bootstrap rende l'invitante admin nella lista locale, e
 *     il ramo di aggiornamento accetta qualsiasi lista da un admin: bastava un
 *     SECONDO `group_invite` subito dopo per far applicare quella fabbricata.
 *     Costo per l'attaccante: un messaggio in piu'.
 *  2. Rompeva ogni gruppo nuovo. Con la lista troncata, il gate membership
 *     scartava i messaggi di tutti i membri veri tranne l'invitante, e niente li
 *     recuperava: l'admin non ha motivo di ripubblicare la lista. Verificato su
 *     produzione il 2026-08-27 (B e C non si vedevano fra loro; solo i messaggi
 *     dell'admin arrivavano a entrambi).
 *
 * Resta il fallback quando la lista NON c'e' (invito vecchio): li' si conosce
 * davvero solo {invitante, se}, e il chiamante marca il gruppo come provvisorio.
 */
fun initialMembersForInvite(
    declared: List<RosterMember>?,
    inviterPubkey: String,
    myPubkey: String,
): List<RosterMember> {
    if (!declared.isNullOrEmpty()) return declared
    if (inviterPubkey == myPubkey) return listOf(RosterMember(myPubkey, "admin"))
    return listOf(
        RosterMember(inviterPubkey, "admin"),
        RosterMember(myPubkey, "member"),
    )
}

// ── FL-03 (audit 2026-09-21): identita' != autorita' ────────────────────────
//
// Il bootstrap di un gruppo Tipo A continua ad accettare la lista dichiarata
// INTERA: troncarla rompe la consegna (lezione di F3, verificata in produzione
// il 2026-08-27, vedi [initialMembersForInvite]). Quello che non si accetta piu'
// e' l'AUTORITA' che quella lista si attribuisce da sola: un `role: "admin"`
// scritto dentro il DM di uno sconosciuto non e' una nomina. Finche' il titolare
// non conferma il gruppo, nessun admin dichiarato dal payload puo' riscrivere il
// roster, quindi l'attaccante non puo' usare il gruppo iniettato come base
// d'appoggio per riammettere se stesso o riscrivere la lista a piacere.
//
// La frizione sta solo dove sta il rischio: se l'invitante e' gia' un contatto
// salvato (o e' un nostro altro dispositivo) il gruppo nasce confermato e
// l'utente non vede nulla di diverso da prima. Il badge con il tap di conferma
// compare solo per i gruppi che arrivano da sconosciuti.
/**
 * Piano di bootstrap per un `group_invite` che crea un gruppo NUOVO.
 *
 * @param declared lista membri dichiarata dal payload, gia' validata dal
 *   chiamante (hex64 lowercase), o null se assente/vuota.
 * @param inviterIsKnownContact true se l'invitante e' gia' in rubrica su questo
 *   account.
 */
fun planInviteBootstrap(
    declared: List<RosterMember>?,
    inviterPubkey: String,
    myPubkey: String,
    inviterIsKnownContact: Boolean,
): InviteBootstrapPlan {
    val members = initialMembersForInvite(declared, inviterPubkey, myPubkey)
    val hasDeclared = !declared.isNullOrEmpty()
    return InviteBootstrapPlan(
        members = members,
        // Self-invite = un nostro altro dispositivo: fidato per costruzione.
        confirmed = inviterPubkey == myPubkey || inviterIsKnownContact,
        membersProvisional = !hasDeclared,
    )
}

// ── FL-12 (audit 2026-09-21): una sola timeline per il roster di un gruppo ──
//
// Il ramo di aggiornamento del Tipo A applicava qualsiasi lista arrivasse da un
// admin noto, senza confronto di recency: un relay che ri-serve un vecchio
// `group_invite` admin ripristina il roster precedente e RIAMMETTE un membro
// rimosso, dopo di che il client incapsula i messaggi futuri anche verso di lui.
// E' una regressione di riservatezza, non solo di UI.
//
// Soluzione: la stessa gia' adottata per il kind:39101 (fix F4) - chiave UNICA
// per gruppo ([groupReplaceableKey]) e versione strettamente crescente. Il valore
// e' il `created_at` del rumor, firmato dall'autore: stesso modello di fiducia del
// 39101, dove e' gia' in produzione.
//
// `ROSTER_VERSION_REQUIRED = false` durante la finestra di migrazione: un client
// non ancora aggiornato non dichiara alcuna versione nel payload, e rifiutargli
// gli update significherebbe che un rename o un'aggiunta di membro non si
// propagano piu' (una regressione di usabilita' per chiudere un buco di
// riservatezza). Con false i payload SENZA versione si applicano come prima; i
// payload che la dichiarano sono gia' strettamente monotoni, quindi il replay e'
// chiuso per tutti i client aggiornati. Da portare a true quando la telemetria
// dice che nessun client vecchio pubblica piu' roster.
//
// Nota sul marcatore: `rosterVersion` nel payload NON decide l'ordine (l'ordine
// lo decide il `created_at` del rumor, firmato dall'autore); serve solo a
// distinguere un client aggiornato da uno vecchio.
const val ROSTER_VERSION_REQUIRED = false

/** Motivi di rifiuto di un aggiornamento del roster (parita' web). */
enum class RosterUpdateRejectReason {
    /** Gruppo creato da uno sconosciuto e non ancora confermato dal titolare. */
    GROUP_UNCONFIRMED,

    /** Mittente non admin nella lista LOCALE (anti-spoofing). */
    NOT_ADMIN,

    /** Payload senza `rosterVersion` mentre la versione e' obbligatoria. */
    UNVERSIONED_ROSTER,

    /** `created_at` non piu' nuovo dell'ultimo applicato: replay, non un update. */
    STALE_ROSTER,
}

/**
 * Verdetto del ramo di aggiornamento del Tipo A, nella forma di
 * [GroupKeyVerdict]: `Apply` oppure `Reject(reason)`.
 */
sealed class RosterUpdateVerdict {
    /** Update applicabile: sostituisci la lista e marca la timeline. */
    data object Apply : RosterUpdateVerdict()

    /** Update rifiutato: logga il motivo, NON toccare il roster. */
    data class Reject(val reason: RosterUpdateRejectReason) : RosterUpdateVerdict()
}

/**
 * Decisione pura per il ramo di aggiornamento del Tipo A (addMember, rimozione,
 * rinomina). Ordine dei controlli, dal piu' al meno grave:
 *  1. gruppo non confermato -> nessuno ha autorita', nemmeno un admin dichiarato;
 *  2. mittente non admin -> anti-spoofing, come prima del fix;
 *  3. payload senza versione -> si applica solo in finestra di migrazione;
 *  4. versione non piu' nuova dell'ultima applicata -> replay, rifiutato.
 *
 * @param members lista membri LOCALE corrente: e' lei la fonte dell'autorita',
 *   non quella dichiarata dal payload in arrivo.
 * @param incomingCreatedAt `created_at` del payload in arrivo (rumor firmato
 *   dall'autore).
 * @param lastAppliedCreatedAt ultimo `created_at` applicato per questo gruppo
 *   (null = nessuno).
 * @param payloadDeclaresVersion true se il payload dichiara `rosterVersion`
 *   (client aggiornato).
 * @param requireVersion override per i test e per la finestra di migrazione.
 */
fun canApplyRosterUpdate(
    senderPubkey: String,
    members: List<RosterMember>,
    groupConfirmed: Boolean,
    incomingCreatedAt: Long,
    lastAppliedCreatedAt: Long?,
    payloadDeclaresVersion: Boolean,
    requireVersion: Boolean = ROSTER_VERSION_REQUIRED,
): RosterUpdateVerdict {
    if (!groupConfirmed) {
        return RosterUpdateVerdict.Reject(RosterUpdateRejectReason.GROUP_UNCONFIRMED)
    }
    val isFromAdmin = members.any {
        it.pubkey.equals(senderPubkey, ignoreCase = true) && it.role == "admin"
    }
    if (!isFromAdmin) {
        return RosterUpdateVerdict.Reject(RosterUpdateRejectReason.NOT_ADMIN)
    }
    if (!payloadDeclaresVersion) {
        return if (requireVersion) {
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.UNVERSIONED_ROSTER)
        } else {
            RosterUpdateVerdict.Apply
        }
    }
    if (!shouldApplyReplaceable(lastAppliedCreatedAt, incomingCreatedAt)) {
        return RosterUpdateVerdict.Reject(RosterUpdateRejectReason.STALE_ROSTER)
    }
    return RosterUpdateVerdict.Apply
}
