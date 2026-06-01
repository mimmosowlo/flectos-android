package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Nip17 @Inject constructor(
    private val nip44: Nip44,
    private val keyManager: KeyManager,
    private val signer: AmberSignerManager
) {
    // FIX S58: il Gson() di default applica l'HTML-escaping (< > & = ') sulle
    // stringhe. Nella serializzazione NIP-01 per il calcolo dell'event id questo
    // produce un id DIVERSO da quello che ricalcola il relay (es. il '=' del
    // padding base64 nel content cifrato diventa =) → ogni evento firmato
    // localmente (Rumor, Seal, Gift Wrap, AUTH kind:22242) viene rifiutato con
    // "invalid: event id does not match". disableHtmlEscaping() allinea
    // l'escaping a NIP-01. Causa radice di invio E ricezione non funzionanti su
    // identità locale (l'AUTH rifiutato blocca anche la consegna su relay NIP-42).
    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val random = SecureRandom()

    data class GiftWrapPair(
        val toRecipient: NostrEvent,
        val toSelf: NostrEvent
    )

    data class UnwrappedMessage(
        val content: String,
        val senderPubkey: String,
        val createdAt: Long,
        val intendedRecipient: String?
    )

    // ── Entry point unificati ──────────────────────────────────────────────────

    /**
     * Crea i due Gift Wrap scegliendo il metodo in base al login.
     * AMBER → firma/cifra Seal via signer esterno; chiave locale → in-process.
     */
    suspend fun createGiftWrapsAny(
        content: String,
        senderPubkeyHex: String,
        recipientPubkeyHex: String
    ): GiftWrapPair {
        return if (keyManager.isAmberLogin()) {
            createGiftWrapsAmber(content, senderPubkeyHex, recipientPubkeyHex)
        } else {
            val priv = keyManager.getPrivateKeyHex()
                ?: error("Nessuna chiave privata e login non-Amber")
            createGiftWraps(content, priv, senderPubkeyHex, recipientPubkeyHex)
        }
    }

    /** Unwrap scegliendo il metodo in base al login. */
    suspend fun unwrapGiftWrapAny(giftWrap: NostrEvent): UnwrappedMessage {
        return if (keyManager.isAmberLogin()) {
            unwrapGiftWrapAmber(giftWrap)
        } else {
            val priv = keyManager.getPrivateKeyHex()
                ?: error("Nessuna chiave privata e login non-Amber")
            unwrapGiftWrap(giftWrap, priv)
        }
    }

    // ── Percorso chiave locale (GENERATED / NSEC) ──────────────────────────────

    fun createGiftWraps(
        content: String,
        senderPrivkeyHex: String,
        senderPubkeyHex: String,
        recipientPubkeyHex: String
    ): GiftWrapPair {
        val timestamp = System.currentTimeMillis() / 1000
        val rumor = buildRumor(content, senderPubkeyHex, recipientPubkeyHex, timestamp)
        // Seal per il destinatario: Rumor cifrato per recipientPubkeyHex.
        val sealForRecipient = buildSeal(rumor, senderPrivkeyHex, senderPubkeyHex, recipientPubkeyHex)
        // Seal per il mittente (self-copy): Rumor cifrato per senderPubkeyHex,
        // così il mittente può leggere la propria copia con la propria chiave.
        // Identico al pattern del web (createGiftWrapsNip07) e al path Amber.
        val sealForSelf = buildSeal(rumor, senderPrivkeyHex, senderPubkeyHex, senderPubkeyHex)
        val toRecipient = buildGiftWrap(sealForRecipient, recipientPubkeyHex, emptyList())
        val toSelf = buildGiftWrap(sealForSelf, senderPubkeyHex,
            listOf(listOf("intended", recipientPubkeyHex)))
        return GiftWrapPair(toRecipient, toSelf)
    }

    fun unwrapGiftWrap(giftWrap: NostrEvent, recipientPrivkeyHex: String): UnwrappedMessage {
        val sealJson = nip44.decrypt(giftWrap.content, recipientPrivkeyHex, giftWrap.pubkey)
        val seal = gson.fromJson(sealJson, NostrEvent::class.java)
        require(seal.kind == 13) { "decryption failed" }

        val rumorJson = nip44.decrypt(seal.content, recipientPrivkeyHex, seal.pubkey)
        val rumor = gson.fromJson(rumorJson, NostrEvent::class.java)
        require(rumor.kind == 14) { "decryption failed" }
        // SECURITY NIP-17 MUST: il pubkey del Rumor (kind:14) DEVE coincidere con quello
        // del Seal (kind:13, firmato e verificato dal relay). Senza questo controllo,
        // un mittente può incapsulare un Rumor che dichiara un pubkey arbitrario,
        // permettendo impersonazione di mittente nelle metadata interne all'evento.
        require(rumor.pubkey == seal.pubkey) { "decryption failed" }

        val intendedRecipient = giftWrap.tags
            .firstOrNull { it.firstOrNull() == "intended" }?.getOrNull(1)

        return UnwrappedMessage(
            content = rumor.content,
            senderPubkey = seal.pubkey,
            createdAt = rumor.createdAt,
            intendedRecipient = intendedRecipient
        )
    }

    // ── Percorso Amber (NIP-55) ────────────────────────────────────────────────

    /**
     * Crea i due Gift Wrap delegando a Amber firma+cifratura del Seal (via AmberSignerManager,
     * background-first con fallback foreground). Il Gift Wrap esterno usa una chiave
     * effimera LOCALE (non coinvolge l'identità): identico al Web (createGiftWrapsNip07).
     */
    private suspend fun createGiftWrapsAmber(
        content: String,
        senderPubkeyHex: String,
        recipientPubkeyHex: String
    ): GiftWrapPair {
        val timestamp = System.currentTimeMillis() / 1000
        // Rumor (kind:14) — NON firmato (spec NIP-17), ma con id calcolato.
        val rumor = buildRumor(content, senderPubkeyHex, recipientPubkeyHex, timestamp)
        val rumorJson = serializeRumor(rumor)

        // Seal per il destinatario: Rumor cifrato per recipientPubkeyHex.
        val sealForRecipient = buildSignedSealAmber(rumorJson, senderPubkeyHex, recipientPubkeyHex)

        // Seal per il mittente (self-copy): Rumor cifrato per senderPubkeyHex,
        // così il mittente può decifrarlo con la propria chiave.
        val sealForSelf = buildSignedSealAmber(rumorJson, senderPubkeyHex, senderPubkeyHex)

        val toRecipient = buildGiftWrap(sealForRecipient, recipientPubkeyHex, emptyList())
        val toSelf = buildGiftWrap(sealForSelf, senderPubkeyHex,
            listOf(listOf("intended", recipientPubkeyHex)))
        return GiftWrapPair(toRecipient, toSelf)
    }

    private suspend fun buildSignedSealAmber(
        rumorJson: String,
        senderPubkeyHex: String,
        encryptForPubkeyHex: String
    ): NostrEvent {
        val sealContent = signer.nip44Encrypt(rumorJson, encryptForPubkeyHex)
        val sealUnsigned = NostrEvent(
            id = "", pubkey = senderPubkeyHex, createdAt = randomTimestamp(),
            kind = 13, tags = emptyList(), content = sealContent, sig = ""
        )
        // Amber calcola id+sig e restituisce l'evento firmato completo (colonna "event").
        val sealJson = signer.signEvent(gson.toJson(sealUnsigned))
        return gson.fromJson(sealJson, NostrEvent::class.java)
    }

    /** Unwrap con Amber: decifra Gift Wrap e Seal via signer esterno. */
    private suspend fun unwrapGiftWrapAmber(giftWrap: NostrEvent): UnwrappedMessage {
        // Step 1: Gift Wrap (kind:1059) cifrato dalla chiave effimera → mittente = giftWrap.pubkey
        val sealJson = signer.nip44Decrypt(giftWrap.content, giftWrap.pubkey)
        val seal = gson.fromJson(sealJson, NostrEvent::class.java)
        require(seal.kind == 13) { "decryption failed" }

        // Step 2: Seal (kind:13) cifrato dal mittente reale → mittente = seal.pubkey
        val rumorJson = signer.nip44Decrypt(seal.content, seal.pubkey)
        val rumor = gson.fromJson(rumorJson, NostrEvent::class.java)
        require(rumor.kind == 14) { "decryption failed" }
        // SECURITY NIP-17 MUST: stesso check del path locale (vedi unwrapGiftWrap).
        require(rumor.pubkey == seal.pubkey) { "decryption failed" }

        val intendedRecipient = giftWrap.tags
            .firstOrNull { it.firstOrNull() == "intended" }?.getOrNull(1)

        return UnwrappedMessage(
            content = rumor.content,
            senderPubkey = seal.pubkey,
            createdAt = rumor.createdAt,
            intendedRecipient = intendedRecipient
        )
    }

    // ── NIP-42 AUTH ────────────────────────────────────────────────────────────

    /**
     * Crea l'evento AUTH (kind:22242). Con login Amber, firma via signer (suspend);
     * altrimenti firma in-process con la chiave locale.
     */
    suspend fun createAuthEventAny(challenge: String, relayUrl: String): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        return if (keyManager.isAmberLogin()) {
            val unsigned = NostrEvent(
                id = "", pubkey = pubHex, createdAt = System.currentTimeMillis() / 1000,
                kind = 22242,
                tags = listOf(listOf("relay", relayUrl), listOf("challenge", challenge)),
                content = "", sig = ""
            )
            gson.fromJson(signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
        } else {
            val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
            createAuthEvent(challenge, relayUrl, priv, pubHex)
        }
    }

    fun createAuthEvent(
        challenge: String,
        relayUrl: String,
        privkeyHex: String,
        pubkeyHex: String
    ): NostrEvent {
        val event = NostrEvent(
            id = "", pubkey = pubkeyHex, createdAt = System.currentTimeMillis() / 1000,
            kind = 22242,
            tags = listOf(listOf("relay", relayUrl), listOf("challenge", challenge)),
            content = "", sig = ""
        )
        val withId = event.copy(id = computeEventId(event))
        return withId.copy(sig = signEvent(withId, privkeyHex))
    }

    // ── Helper condivisi ───────────────────────────────────────────────────────

    private fun buildRumor(
        content: String,
        senderPubkey: String,
        recipientPubkey: String,
        timestamp: Long
    ): NostrEvent {
        val event = NostrEvent("", senderPubkey, timestamp, 14,
            listOf(listOf("p", recipientPubkey)), content, "")
        return event.copy(id = computeEventId(event))
    }

    /**
     * Serializzazione canonica del Rumor (kind:14) SENZA il campo `sig`, come da spec NIP-17:
     * il Rumor non è mai firmato, alcuni client strict rifiutano un oggetto con "sig":""
     * o lo interpretano come firma non valida.
     */
    private fun serializeRumor(rumor: NostrEvent): String {
        val ordered = linkedMapOf<String, Any>(
            "id" to rumor.id,
            "pubkey" to rumor.pubkey,
            "created_at" to rumor.createdAt,
            "kind" to rumor.kind,
            "tags" to rumor.tags,
            "content" to rumor.content,
        )
        return gson.toJson(ordered)
    }

    private fun buildSeal(
        rumor: NostrEvent,
        senderPrivkeyHex: String,
        senderPubkeyHex: String,
        recipientPubkeyHex: String
    ): NostrEvent {
        val encrypted = nip44.encrypt(serializeRumor(rumor), senderPrivkeyHex, recipientPubkeyHex)
        val event = NostrEvent("", senderPubkeyHex, randomTimestamp(), 13, emptyList(), encrypted, "")
        val withId = event.copy(id = computeEventId(event))
        return withId.copy(sig = signEvent(withId, senderPrivkeyHex))
    }

    private fun buildGiftWrap(
        seal: NostrEvent,
        recipientPubkeyHex: String,
        extraTags: List<List<String>>
    ): NostrEvent {
        val ephemeral = generateEphemeralKeypair()
        val encrypted = nip44.encrypt(gson.toJson(seal), ephemeral.privateKeyHex!!, recipientPubkeyHex)
        val tags = mutableListOf(listOf("p", recipientPubkeyHex))
        tags.addAll(extraTags)
        val event = NostrEvent("", ephemeral.publicKeyHex, randomTimestamp(), 1059, tags, encrypted, "")
        val withId = event.copy(id = computeEventId(event))
        return withId.copy(sig = signEvent(withId, ephemeral.privateKeyHex!!))
    }

    private fun signEvent(event: NostrEvent, privkeyHex: String): String {
        val privBytes = hexToBytes(privkeyHex)
        val msgBytes  = hexToBytes(event.id)
        return schnorrSign(privBytes, msgBytes)
    }

    private fun schnorrSign(privBytes: ByteArray, msgBytes: ByteArray): String {
        val domain = NostrCurveParams.DOMAIN
        val n = domain.n
        val G = domain.g

        val privInt = BigInteger(1, privBytes)
        val pubPoint = G.multiply(privInt).normalize()

        val privScalar = if (pubPoint.yCoord.encoded.last().toInt() and 1 == 1)
            n.subtract(privInt)
        else
            privInt

        val Px = pubPoint.xCoord.encoded          // 32 byte, coordinata x della chiave pubblica
        val privScalarBytes = privScalar.toByteArray32()

        // BIP340 nonce derivation: t = privScalar XOR taggedHash("BIP0340/aux", rand)
        val rand = ByteArray(32).also { random.nextBytes(it) }
        val auxHash = taggedHash("BIP0340/aux", rand)
        val t = ByteArray(32) { i -> (privScalarBytes[i].toInt() xor auxHash[i].toInt()).toByte() }
        val k0 = BigInteger(1, taggedHash("BIP0340/nonce", t + Px + msgBytes)).mod(n)
        require(k0 != BigInteger.ZERO) { "Nonce zero — riprovare" }

        val R = G.multiply(k0).normalize()
        val k = if (R.yCoord.encoded.last().toInt() and 1 == 1)
            n.subtract(k0)
        else
            k0

        val Rx = R.xCoord.encoded                 // 32 byte
        // BIP340 challenge: taggedHash("BIP0340/challenge", Rx || Px || msg)
        val e = BigInteger(1, taggedHash("BIP0340/challenge", Rx + Px + msgBytes)).mod(n)

        val s = k.add(e.multiply(privScalar)).mod(n)
        return (Rx.toHex() + s.toByteArray32().toHex())
    }

    // BIP340 tagged hash: SHA256(SHA256(tag) || SHA256(tag) || data)
    private fun taggedHash(tag: String, data: ByteArray): ByteArray {
        val tagHash = sha256(tag.toByteArray(Charsets.UTF_8))
        return sha256(tagHash + tagHash + data)
    }

    /**
     * FIX S48 — Serializzazione NIP-01 via gson.toJson(listOf(...)).
     * FIX S58 — Il `gson` di classe ora usa disableHtmlEscaping(): senza, l'id
     * calcolato qui divergeva da quello del relay e ogni evento veniva rifiutato.
     */
    private fun computeEventId(event: NostrEvent): String {
        val elements = listOf(
            0,
            event.pubkey,
            event.createdAt,
            event.kind,
            event.tags,
            event.content
        )
        val serialized = gson.toJson(elements)
        return sha256Hex(serialized.toByteArray(Charsets.UTF_8))
    }

    private fun randomTimestamp(): Long {
        val now = System.currentTimeMillis() / 1000
        // SECURITY: jitter uniforme in [0, 172800). `random.nextLong() % N` ha bias
        // non trascurabile sui valori bassi; `ushr 1` rende il segno positivo e
        // il modulo opera su un range pieno → distribuzione effettivamente uniforme
        // per N << 2^63 come nel nostro caso (172800 = 2 giorni).
        val jitter = (random.nextLong() ushr 1) % 172800L
        return now - jitter
    }

    private fun generateEphemeralKeypair(): KeyPair {
        val privBytes = ByteArray(32).also { random.nextBytes(it) }
        val privHex = privBytes.toHex()
        val pubHex = keyManager.derivePublicKey(privBytes)
        return KeyPair(publicKeyHex = pubHex, privateKeyHex = privHex)
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun sha256Hex(bytes: ByteArray): String =
        sha256(bytes).joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun BigInteger.toByteArray32(): ByteArray {
        val raw = toByteArray()
        return when {
            raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
            raw.size < 32 -> ByteArray(32 - raw.size) + raw
            else -> raw.copyOf(32)
        }
    }
}
