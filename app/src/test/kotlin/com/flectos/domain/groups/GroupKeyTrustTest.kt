package com.flectos.domain.groups

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Copertura del modulo puro [evaluateIncomingGroupKey], spec 1:1 con i test web
 * (`groupKeyTrust.test.ts` del branch `fix/group-key-injection`).
 *
 * Non tocca Android/Room/Hilt: serve solo la JVM per il puro. L'integrazione in
 * GroupRepository (raccolta del localState, dispatch dei verdetti) richiede invece
 * Robolectric, fuori dallo scope del task.
 */
class GroupKeyTrustTest {

    private val myPubkey = "a".repeat(64)
    private val adminPubkey = "b".repeat(64)
    private val attackerPubkey = "c".repeat(64)
    private val validKeyHex = "d".repeat(64)

    private fun payload(
        keyHex: String = validKeyHex,
        keyVersion: Int = 1,
        groupId: String = "group-1",
    ) = IncomingGroupKeyPayload(groupId, keyHex, keyVersion)

    private fun state(
        groupExists: Boolean = true,
        senderIsAdmin: Boolean = true,
        knownKeyVersions: List<Int> = emptyList(),
        myPubkey: String? = this.myPubkey,
    ) = GroupKeyLocalState(groupExists, senderIsAdmin, knownKeyVersions, myPubkey)

    // ── 1. Validazione formale ────────────────────────────────────────────────

    @Test
    fun `malformed keyHex not 64 chars is rejected`() {
        val v = evaluateIncomingGroupKey(
            payload(keyHex = "abcd"),
            adminPubkey,
            state(),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.MALFORMED_KEY), v)
    }

    @Test
    fun `malformed keyHex uppercase is rejected`() {
        // 64 char ma con lettere maiuscole: NON valido (la spec vuole lowercase).
        val v = evaluateIncomingGroupKey(
            payload(keyHex = "A".repeat(64)),
            adminPubkey,
            state(),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.MALFORMED_KEY), v)
    }

    @Test
    fun `keyHex containing non-hex char is rejected`() {
        // 64 char ma include 'z', non hex.
        val v = evaluateIncomingGroupKey(
            payload(keyHex = "z".repeat(64)),
            adminPubkey,
            state(),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.MALFORMED_KEY), v)
    }

    @Test
    fun `keyVersion 0 is rejected as malformed`() {
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 0),
            adminPubkey,
            state(),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.MALFORMED_KEY), v)
    }

    @Test
    fun `keyVersion negative is rejected as malformed`() {
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = -3),
            adminPubkey,
            state(),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.MALFORMED_KEY), v)
    }

    // ── 2. Gruppo sconosciuto ────────────────────────────────────────────────

    @Test
    fun `unknown group from self is accepted (multi-device sync)`() {
        // Self-copy: mittente = nostra pubkey. Il seal NIP-17 è firmato dalla nostra
        // stessa chiave: è un nostro altro dispositivo, accettazione equivalente a noi.
        val v = evaluateIncomingGroupKey(
            payload(),
            senderPubkey = myPubkey,
            state(groupExists = false),
        )
        assertEquals(GroupKeyVerdict.Accept, v)
    }

    @Test
    fun `unknown group from non-self triggers pending-invite`() {
        // Gruppo mai visto + mittente sconosciuto: serve consenso UI prima di creare.
        val v = evaluateIncomingGroupKey(
            payload(),
            senderPubkey = attackerPubkey,
            state(groupExists = false),
        )
        assertEquals(GroupKeyVerdict.PendingInvite, v)
    }

    // ── 3. Gruppo noto: solo admin ───────────────────────────────────────────

    @Test
    fun `known group from non-admin is rejected as not-admin`() {
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 2),
            senderPubkey = attackerPubkey,
            state(groupExists = true, senderIsAdmin = false, knownKeyVersions = listOf(1)),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.NOT_ADMIN), v)
    }

    @Test
    fun `known group from member role is rejected as not-admin`() {
        // Anche un membro "regolare" non può distribuire chiavi: solo admin.
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 2),
            senderPubkey = "e".repeat(64),
            state(groupExists = true, senderIsAdmin = false, knownKeyVersions = listOf(1)),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.NOT_ADMIN), v)
    }

    // ── 4. No overwrite ──────────────────────────────────────────────────────

    @Test
    fun `existing version from admin is rejected as duplicate`() {
        // Una rotazione legittima ha sempre versione NUOVA: sovrascrivere renderebbe
        // illeggibile lo storico cifrato con la versione rimpiazzata.
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 1),
            senderPubkey = adminPubkey,
            state(groupExists = true, senderIsAdmin = true, knownKeyVersions = listOf(1)),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.DUPLICATE_VERSION), v)
    }

    @Test
    fun `duplicate version is rejected even when old key versions also present`() {
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 2),
            senderPubkey = adminPubkey,
            state(groupExists = true, senderIsAdmin = true, knownKeyVersions = listOf(1, 2, 3)),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.DUPLICATE_VERSION), v)
    }

    // ── 5. Solo avanti (anti-downgrade) ──────────────────────────────────────

    @Test
    fun `version below max known is rejected as downgrade`() {
        // Max noto = 5, payload = 4: replay di una chiave vecchia, NON una rotazione.
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 4),
            senderPubkey = adminPubkey,
            state(groupExists = true, senderIsAdmin = true, knownKeyVersions = listOf(1, 3, 5)),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.DOWNGRADE), v)
    }

    @Test
    fun `version equal to max known is rejected as duplicate`() {
        // 5 è GIÀ in knownKeyVersions → duplicato. Spec web: una versione già nota
        // è 'duplicate-version' (anche se coincide col massimo); il 'downgrade' è
        // per una versione NON nota e <= max (vedi test sopra, payload 4 su [1,3,5]).
        // In ogni caso 5 viene rifiutato: "solo strettamente > del massimo è nuovo".
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 5),
            senderPubkey = adminPubkey,
            state(groupExists = true, senderIsAdmin = true, knownKeyVersions = listOf(1, 3, 5)),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.DUPLICATE_VERSION), v)
    }

    @Test
    fun `catch-up over gap is accepted (forward only)`() {
        // Max noto = 1, payload = 5: ci siamo persi le rotazioni 2-4, recuperiamo.
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 5),
            senderPubkey = adminPubkey,
            state(groupExists = true, senderIsAdmin = true, knownKeyVersions = listOf(1)),
        )
        assertEquals(GroupKeyVerdict.Accept, v)
    }

    @Test
    fun `next version after single known is accepted`() {
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 2),
            senderPubkey = adminPubkey,
            state(groupExists = true, senderIsAdmin = true, knownKeyVersions = listOf(1)),
        )
        assertEquals(GroupKeyVerdict.Accept, v)
    }

    @Test
    fun `first version on empty known is accepted`() {
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 1),
            senderPubkey = adminPubkey,
            state(groupExists = true, senderIsAdmin = true, knownKeyVersions = emptyList()),
        )
        assertEquals(GroupKeyVerdict.Accept, v)
    }

    // ── Caso composito: self-copy con gruppo ignoto e key esistente non collide

    @Test
    fun `self-copy on unknown group shortcircuits before overwrite check`() {
        // Verifica che il ramo self-copy per gruppo ignoto NON verifichi overwrite:
        // la self-copy crea il gruppo da zero, non deve confrontarsi con niente.
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 1),
            senderPubkey = myPubkey,
            state(groupExists = false, knownKeyVersions = listOf(1, 2, 3)),
        )
        assertEquals(GroupKeyVerdict.Accept, v)
    }

    // ── Attacker scenario ────────────────────────────────────────────────────

    @Test
    fun `attacker injecting high version on unknown group is pending-invite`() {
        // Scenario del bug originale: un estraneo con groupId noto invia una
        // group_key con keyVersion altissima. Senza questo modulo sarebbe stata
        // salvata → la vittima cifrava con la chiave dell'attaccante.
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 9999),
            senderPubkey = attackerPubkey,
            state(groupExists = false),
        )
        assertEquals(GroupKeyVerdict.PendingInvite, v)
    }

    @Test
    fun `attacker injecting on existing group is rejected as not-admin`() {
        // L'attacker conosce il groupId ma non è admin: rejected.
        val v = evaluateIncomingGroupKey(
            payload(keyVersion = 5),
            senderPubkey = attackerPubkey,
            state(groupExists = true, senderIsAdmin = false, knownKeyVersions = listOf(1, 2)),
        )
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.NOT_ADMIN), v)
    }

    @Test
    fun `rejected verdict always rejects regardless of myPubkey`() {
        // Anche per una self-copy (mio altro device), una chiave malformata è reject.
        val v = evaluateIncomingGroupKey(
            payload(keyHex = "not-hex"),
            senderPubkey = myPubkey,
            state(groupExists = true),
        )
        assertTrue(v is GroupKeyVerdict.Reject)
        assertEquals(GroupKeyRejectReason.MALFORMED_KEY, (v as GroupKeyVerdict.Reject).reason)
    }
}