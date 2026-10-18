package com.flectos.domain.groups

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Copertura del modulo puro [planInviteBootstrap] e [canApplyRosterUpdate],
 * spec 1:1 con i test web `groupMembershipTrust.test.ts` (FL-03 e FL-12
 * dell'audit 2026-09-21).
 *
 * Non tocca Android/Room/Hilt: serve solo la JVM per il puro. L'integrazione in
 * GroupRepository (raccolta dello stato da Room, rubrica, timeline dei
 * replaceable) richiede invece Robolectric, fuori dallo scope del task.
 */
class GroupRosterTrustPolicyTest {

    private val me = "a".repeat(64)
    private val admin = "b".repeat(64)
    private val stranger = "c".repeat(64)
    private val member = "d".repeat(64)

    private fun rosterMember(pubkey: String, role: String = "member") = RosterMember(pubkey, role)

    // ── planInviteBootstrap (FL-03: identita' != autorita') ──────────────────

    private val declared = listOf(rosterMember(stranger, "admin"), rosterMember(member), rosterMember(me))

    @Test
    fun `invito da SCONOSCIUTO - lista dichiarata intera ma gruppo NON confermato`() {
        val plan = planInviteBootstrap(
            declared = declared,
            inviterPubkey = stranger,
            myPubkey = me,
            inviterIsKnownContact = false,
        )
        // Anti-F3: nessun troncamento, la consegna dei messaggi resta intatta.
        assertEquals(declared, plan.members)
        // Anti-FL-03: ma nessun ruolo dichiarato e' una nomina finche' non confermiamo.
        assertFalse(plan.confirmed)
        assertFalse(plan.membersProvisional)
    }

    @Test
    fun `invito da un CONTATTO noto - confermato, zero frizione per l utente`() {
        val plan = planInviteBootstrap(
            declared = declared,
            inviterPubkey = admin,
            myPubkey = me,
            inviterIsKnownContact = true,
        )
        assertTrue(plan.confirmed)
        assertEquals(declared, plan.members)
    }

    @Test
    fun `self-invite (nostro altro dispositivo) - confermato per costruzione`() {
        val plan = planInviteBootstrap(
            declared = declared,
            inviterPubkey = me,
            myPubkey = me,
            inviterIsKnownContact = false,
        )
        assertTrue(plan.confirmed)
    }

    @Test
    fun `invito senza lista (formato vecchio) - bootstrap invitante+se e lista provvisoria`() {
        val plan = planInviteBootstrap(
            declared = null,
            inviterPubkey = admin,
            myPubkey = me,
            inviterIsKnownContact = true,
        )
        assertEquals(listOf(rosterMember(admin, "admin"), rosterMember(me)), plan.members)
        assertTrue(plan.membersProvisional)
        assertTrue(plan.confirmed)
    }

    @Test
    fun `lista dichiarata vuota equivale a lista assente`() {
        // Un array vuoto non e' una lista: senza membri si ricade sul fallback
        // {invitante, se} e il gruppo nasce provvisorio.
        val plan = planInviteBootstrap(
            declared = emptyList(),
            inviterPubkey = admin,
            myPubkey = me,
            inviterIsKnownContact = true,
        )
        assertEquals(listOf(rosterMember(admin, "admin"), rosterMember(me)), plan.members)
        assertTrue(plan.membersProvisional)
    }

    @Test
    fun `initialMembersForInvite con self-invite da solo me stesso admin`() {
        // Parita' col web: il creatore che riceve il proprio gift wrap su un altro
        // dispositivo non si elenca due volte.
        assertEquals(
            listOf(rosterMember(me, "admin")),
            initialMembersForInvite(null, inviterPubkey = me, myPubkey = me),
        )
    }

    // ── canApplyRosterUpdate (FL-03 autorita' + FL-12 anti-replay) ───────────

    private val roster = listOf(rosterMember(stranger, "admin"), rosterMember(me))

    private fun verdict(
        senderPubkey: String = stranger,
        members: List<RosterMember> = roster,
        groupConfirmed: Boolean = true,
        incomingCreatedAt: Long = 100,
        lastAppliedCreatedAt: Long? = null,
        payloadDeclaresVersion: Boolean = true,
        requireVersion: Boolean = ROSTER_VERSION_REQUIRED,
    ) = canApplyRosterUpdate(
        senderPubkey = senderPubkey,
        members = members,
        groupConfirmed = groupConfirmed,
        incomingCreatedAt = incomingCreatedAt,
        lastAppliedCreatedAt = lastAppliedCreatedAt,
        payloadDeclaresVersion = payloadDeclaresVersion,
        requireVersion = requireVersion,
    )

    @Test
    fun `FL-03 - in un gruppo non confermato un admin DICHIARATO non riscrive il roster`() {
        assertEquals(
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.GROUP_UNCONFIRMED),
            verdict(groupConfirmed = false),
        )
    }

    @Test
    fun `gruppo confermato + mittente admin - si applica`() {
        assertEquals(RosterUpdateVerdict.Apply, verdict())
    }

    @Test
    fun `gruppo confermato + mittente non admin - anti-spoofing come prima del fix`() {
        assertEquals(
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.NOT_ADMIN),
            verdict(senderPubkey = member),
        )
    }

    @Test
    fun `FL-12 - replay di un payload non piu nuovo - rifiutato (uguale e piu vecchio)`() {
        assertEquals(
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.STALE_ROSTER),
            verdict(incomingCreatedAt = 100, lastAppliedCreatedAt = 100),
        )
        assertEquals(
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.STALE_ROSTER),
            verdict(incomingCreatedAt = 99, lastAppliedCreatedAt = 100),
        )
    }

    @Test
    fun `FL-12 - update legittimo piu recente - applicato (timeline non congelata)`() {
        assertEquals(
            RosterUpdateVerdict.Apply,
            verdict(incomingCreatedAt = 101, lastAppliedCreatedAt = 100),
        )
    }

    @Test
    fun `FL-12 - stesso payload su device fresco (nessun applied) si applica`() {
        // La timeline parte vuota: la PRIMA versione diventa la baseline. E' il
        // limite noto dell'anti-rollback local-first, non un via libera al replay.
        assertEquals(RosterUpdateVerdict.Apply, verdict(lastAppliedCreatedAt = null))
    }

    @Test
    fun `finestra di migrazione - payload senza versione si applica (client non aggiornati)`() {
        assertEquals(
            RosterUpdateVerdict.Apply,
            verdict(payloadDeclaresVersion = false, requireVersion = false),
        )
    }

    @Test
    fun `legacy replay is rejected against versioned baseline but fresh legacy still applies`() {
        for (timestamp in listOf(99L, 100L)) {
            assertEquals(RosterUpdateVerdict.Reject(RosterUpdateRejectReason.STALE_ROSTER),
                verdict(incomingCreatedAt = timestamp, lastAppliedCreatedAt = 100, payloadDeclaresVersion = false))
        }
        assertEquals(RosterUpdateVerdict.Apply,
            verdict(incomingCreatedAt = 101, lastAppliedCreatedAt = 100, payloadDeclaresVersion = false))
    }

    @Test
    fun `post-migrazione - payload senza versione rifiutato`() {
        assertEquals(
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.UNVERSIONED_ROSTER),
            verdict(payloadDeclaresVersion = false, requireVersion = true),
        )
    }

    @Test
    fun `la finestra di migrazione e aperta - ROSTER_VERSION_REQUIRED e false`() {
        // Da portare a true quando la telemetria dice che nessun client vecchio
        // pubblica piu' roster. Il default della funzione segue la costante.
        assertFalse(ROSTER_VERSION_REQUIRED)
        assertEquals(RosterUpdateVerdict.Apply, verdict(payloadDeclaresVersion = false))
    }

    @Test
    fun `ordine dei controlli - il gruppo non confermato vince su tutto`() {
        // Anche con un payload senza versione e non admin, il primo motivo e'
        // group-unconfirmed: nessuno ha autorita' su un gruppo non confermato.
        assertEquals(
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.GROUP_UNCONFIRMED),
            verdict(
                senderPubkey = member,
                groupConfirmed = false,
                payloadDeclaresVersion = false,
                requireVersion = true,
            ),
        )
    }

    @Test
    fun `ordine dei controlli - non-admin vince sul payload senza versione`() {
        assertEquals(
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.NOT_ADMIN),
            verdict(
                senderPubkey = member,
                payloadDeclaresVersion = false,
                requireVersion = true,
            ),
        )
    }

    @Test
    fun `scenario completo - il gruppo iniettato non diventa base d appoggio per consolidarsi`() {
        // Lo sconosciuto si dichiara admin nell'invito e prova SUBITO DOPO a
        // riscrivere il roster (il "secondo group_invite" che rendeva inutile il
        // fix F3). Prima di questo fix passava; ora il gruppo e' non confermato e
        // nessuno ha autorita'.
        val plan = planInviteBootstrap(
            declared = listOf(rosterMember(stranger, "admin"), rosterMember(me)),
            inviterPubkey = stranger,
            myPubkey = me,
            inviterIsKnownContact = false,
        )
        assertEquals(
            RosterUpdateVerdict.Reject(RosterUpdateRejectReason.GROUP_UNCONFIRMED),
            verdict(
                senderPubkey = stranger,
                members = plan.members,
                groupConfirmed = plan.confirmed,
                incomingCreatedAt = 200,
                lastAppliedCreatedAt = null,
            ),
        )

        // Dopo la conferma ESPLICITA dell'utente (o se l'invitante era un contatto),
        // l'admin vero torna a poter aggiornare: il fix non blocca il caso legittimo.
        assertEquals(
            RosterUpdateVerdict.Apply,
            verdict(
                senderPubkey = stranger,
                members = plan.members,
                groupConfirmed = true,
                incomingCreatedAt = 200,
                lastAppliedCreatedAt = null,
            ),
        )
    }

    @Test
    fun `confronto admin senza distinzione maiuscole minuscole`() {
        // Le pubkey in ingresso sono lowercase, ma il confronto non deve diventare
        // un modo per eludere l'anti-spoofing se una maiuscola sfugge a monte.
        val upper = stranger.uppercase()
        assertEquals(
            RosterUpdateVerdict.Apply,
            verdict(senderPubkey = upper, members = roster),
        )
    }
}
