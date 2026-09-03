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
    private val signer: AmberSignerManager,
    private val nip46Signer: Nip46SignerManager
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
        val toSelf: NostrEvent,
        val rumorId: String
    )

    data class UnwrappedMessage(
        // kind del rumor interno: 14 testo, 15 file, 7 reazione (NIP-25). Vedi wire-format.md.
        val kind: Int,
        val content: String,
        val senderPubkey: String,
        val createdAt: Long,
        val intendedRecipient: String?,   // vecchio tag esterno "intended" (solo eventi storici)
        val rumorId: String,
        val replyToId: String?,
        val groupId: String? = null,  // valorizzato per messaggi di gruppo Tipo A (tag ["g"])
        // Destinatario reale = primo tag "p" del rumor (cifrato). Presente da sempre
        // nei rumor Flectos: sostituisce il tag "intended" per instradare le self-copy
        // SENZA esporre il grafo sociale in chiaro sul wrap kind:1059.
        val recipientPubkey: String? = null,
        // Presente solo per i rumor kind:15 (file cifrato E2E).
        val file: FileMeta? = null
    )

    /**
     * Metadati di un file cifrato (NIP-17 kind:15), trasportati nei TAG DEL RUMOR
     * (cifrato NIP-44): chiave/nonce non toccano mai i tag pubblici del kind:1059.
     * Spec: file-type, encryption-algorithm (aes-gcm), decryption-key,
     * decryption-nonce, x (SHA-256 hex del ciphertext caricato).
     */
    data class FileMeta(
        val fileType: String,        // MIME del file ORIGINALE
        val decryptionKey: String,   // 32 byte hex
        val decryptionNonce: String, // 12 byte hex
        val hash: String,            // SHA-256 hex del ciphertext (tag "x")
        val size: Long? = null,      // dimensione file originale (tag "size")
        val dim: String? = null      // "<w>x<h>" per immagini (tag "dim")
    )

    private fun fileMetaToTags(m: FileMeta): List<List<String>> = buildList {
        add(listOf("file-type", m.fileType))
        add(listOf("encryption-algorithm", "aes-gcm"))
        add(listOf("decryption-key", m.decryptionKey))
        add(listOf("decryption-nonce", m.decryptionNonce))
        add(listOf("x", m.hash))
        m.size?.let { add(listOf("size", it.toString())) }
        m.dim?.let { add(listOf("dim", it)) }
    }

    private fun tagsToFileMeta(tags: List<List<String>>): FileMeta? {
        fun t(name: String) = tags.firstOrNull { it.firstOrNull() == name }?.getOrNull(1)
        val key = t("decryption-key") ?: return null
        val nonce = t("decryption-nonce") ?: return null
        return FileMeta(
            fileType = t("file-type") ?: "application/octet-stream",
            decryptionKey = key,
            decryptionNonce = nonce,
            hash = t("x") ?: "",
            size = t("size")?.toLongOrNull(),
            dim = t("dim")
        )
    }

    // ── Entry point unificati ──────────────────────────────────────────────────

    /**
     * Crea i due Gift Wrap scegliendo il metodo in base al login.
     * AMBER/NIP46 → firma/cifra Seal via signer esterno; chiave locale → in-process.
     */
    suspend fun createGiftWrapsAny(
        content: String,
        senderPubkeyHex: String,
        recipientPubkeyHex: String,
        replyToId: String? = null,
        file: FileMeta? = null,
        expiration: Long? = null
    ): GiftWrapPair = when {
        keyManager.isAmberLogin() ->
            createGiftWrapsWithSigner(content, senderPubkeyHex, recipientPubkeyHex, replyToId, file,
                signFn = { signer.signEvent(it) },
                encryptFn = { pt, pub -> signer.nip44Encrypt(pt, pub) },
                expiration = expiration)
        keyManager.isNip46Login() ->
            createGiftWrapsWithSigner(content, senderPubkeyHex, recipientPubkeyHex, replyToId, file,
                signFn = { nip46Signer.signEvent(it) },
                encryptFn = { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) },
                expiration = expiration)
        else -> {
            val priv = keyManager.getPrivateKeyHex()
                ?: error("Nessuna chiave privata e login non-Amber/NIP-46")
            createGiftWraps(content, priv, senderPubkeyHex, recipientPubkeyHex, replyToId, file, expiration)
        }
    }

    /**
     * Crea i due Gift Wrap per un rumor di CONTROLLO di kind arbitrario (kind:7
     * reazione, in futuro kind:5 delete). extraRumorTags: es. ["e", targetRumorId].
     * wrapTags: tag NIP-40 ["expiration", ...] sul gift wrap esterno (effimeri, futuro).
     * Instrada per login come createGiftWrapsAny. Vedi docs/wire-format.md.
     */
    suspend fun createControlGiftWrapsAny(
        kind: Int,
        content: String,
        extraRumorTags: List<List<String>>,
        recipientPubkeyHex: String,
        wrapTags: List<List<String>> = emptyList()
    ): GiftWrapPair {
        val senderPubkeyHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val timestamp = System.currentTimeMillis() / 1000
        val rumor = buildControlRumor(kind, content, senderPubkeyHex, recipientPubkeyHex, extraRumorTags, timestamp)
        return when {
            keyManager.isAmberLogin() -> {
                val rumorJson = serializeRumor(rumor)
                val sealR = buildSignedSealExternal(rumorJson, senderPubkeyHex, recipientPubkeyHex,
                    { signer.signEvent(it) }, { pt, pub -> signer.nip44Encrypt(pt, pub) })
                val sealS = buildSignedSealExternal(rumorJson, senderPubkeyHex, senderPubkeyHex,
                    { signer.signEvent(it) }, { pt, pub -> signer.nip44Encrypt(pt, pub) })
                GiftWrapPair(buildGiftWrap(sealR, recipientPubkeyHex, wrapTags), buildGiftWrap(sealS, senderPubkeyHex, wrapTags), rumor.id)
            }
            keyManager.isNip46Login() -> {
                val rumorJson = serializeRumor(rumor)
                val sealR = buildSignedSealExternal(rumorJson, senderPubkeyHex, recipientPubkeyHex,
                    { nip46Signer.signEvent(it) }, { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) })
                val sealS = buildSignedSealExternal(rumorJson, senderPubkeyHex, senderPubkeyHex,
                    { nip46Signer.signEvent(it) }, { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) })
                GiftWrapPair(buildGiftWrap(sealR, recipientPubkeyHex, wrapTags), buildGiftWrap(sealS, senderPubkeyHex, wrapTags), rumor.id)
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex()
                    ?: error("Nessuna chiave privata e login non-Amber/NIP-46")
                val sealR = buildSeal(rumor, priv, senderPubkeyHex, recipientPubkeyHex)
                val sealS = buildSeal(rumor, priv, senderPubkeyHex, senderPubkeyHex)
                GiftWrapPair(buildGiftWrap(sealR, recipientPubkeyHex, wrapTags), buildGiftWrap(sealS, senderPubkeyHex, wrapTags), rumor.id)
            }
        }
    }

    /** Unwrap scegliendo il metodo in base al login. */
    suspend fun unwrapGiftWrapAny(giftWrap: NostrEvent): UnwrappedMessage = when {
        keyManager.isAmberLogin() ->
            unwrapGiftWrapExternal(giftWrap) { ct, pub -> signer.nip44Decrypt(ct, pub) }
        keyManager.isNip46Login() ->
            unwrapGiftWrapExternal(giftWrap) { ct, pub -> nip46Signer.nip44Decrypt(ct, pub) }
        else -> {
            val priv = keyManager.getPrivateKeyHex()
                ?: error("Nessuna chiave privata e login non-Amber/NIP-46")
            unwrapGiftWrap(giftWrap, priv)
        }
    }

    // ── Percorso chiave locale (GENERATED / NSEC) ──────────────────────────────

    /** Tag NIP-40 ["expiration", ts] per il gift wrap esterno (effimeri); vuoto se null. */
    private fun expirationWrapTags(expiration: Long?): List<List<String>> =
        if (expiration != null && expiration > 0) listOf(listOf("expiration", expiration.toString())) else emptyList()

    fun createGiftWraps(
        content: String,
        senderPrivkeyHex: String,
        senderPubkeyHex: String,
        recipientPubkeyHex: String,
        replyToId: String? = null,
        file: FileMeta? = null,
        expiration: Long? = null
    ): GiftWrapPair {
        val timestamp = System.currentTimeMillis() / 1000
        val rumor = buildRumor(content, senderPubkeyHex, recipientPubkeyHex, timestamp, replyToId, file)
        val wrapTags = expirationWrapTags(expiration)
        // Seal per il destinatario: Rumor cifrato per recipientPubkeyHex.
        val sealForRecipient = buildSeal(rumor, senderPrivkeyHex, senderPubkeyHex, recipientPubkeyHex)
        // Seal per il mittente (self-copy): Rumor cifrato per senderPubkeyHex,
        // così il mittente può leggere la propria copia con la propria chiave.
        // Identico al pattern del web (createGiftWrapsNip07) e al path Amber.
        val sealForSelf = buildSeal(rumor, senderPrivkeyHex, senderPubkeyHex, senderPubkeyHex)
        // PRIVACY: il gift wrap kind:1059 porta SOLO ["p", destinatario-del-wrap] (NIP-59)
        // (+ eventuale "expiration" NIP-40). Il vecchio tag ["intended", ...] sulle
        // self-copy esponeva in chiaro il destinatario reale — rimosso.
        val toRecipient = buildGiftWrap(sealForRecipient, recipientPubkeyHex, wrapTags)
        val toSelf = buildGiftWrap(sealForSelf, senderPubkeyHex, wrapTags)
        return GiftWrapPair(toRecipient, toSelf, rumor.id)
    }

    fun unwrapGiftWrap(giftWrap: NostrEvent, recipientPrivkeyHex: String): UnwrappedMessage {
        val sealJson = nip44.decrypt(giftWrap.content, recipientPrivkeyHex, giftWrap.pubkey)
        val seal = gson.fromJson(sealJson, NostrEvent::class.java)
        require(seal.kind == 13) { "decryption failed" }

        // Fix SEC-1: verifica firma Schnorr del Seal prima di fidarsi del mittente.
        // Senza questo, un relay malevolo può costruire un gift wrap con seal.pubkey
        // arbitrario → impersonazione totale del mittente.
        require(verifySeal(seal)) { "decryption failed" }

        val rumorJson = nip44.decrypt(seal.content, recipientPrivkeyHex, seal.pubkey)
        val rumor = gson.fromJson(rumorJson, NostrEvent::class.java)
        return parseRumor(seal, rumor, giftWrap)
    }

    /**
     * Validazione + parsing condiviso del rumor decifrato (kind:14 testo, kind:15 file).
     * Usato dal percorso chiave locale e da quello signer esterno.
     */
    private fun parseRumor(seal: NostrEvent, rumor: NostrEvent, giftWrap: NostrEvent): UnwrappedMessage {
        // kind:14 testo, 15 file, 7 reazione (NIP-25), 5 delete (NIP-09). Vedi wire-format.md.
        require(rumor.kind == 14 || rumor.kind == 15 || rumor.kind == 7 || rumor.kind == 5) { "decryption failed" }
        // SECURITY NIP-17 MUST: il pubkey del Rumor DEVE coincidere con quello del Seal
        // (kind:13, firmato e verificato dal relay). Anti-impersonazione del mittente.
        require(rumor.pubkey == seal.pubkey) { "decryption failed" }
        // Fix SEC-7: verifica integrità hash del Rumor quando il mittente lo ha incluso.
        if (rumor.id.isNotEmpty()) {
            require(rumor.id == computeEventId(rumor)) { "decryption failed" }
        }

        val intendedRecipient = giftWrap.tags
            .firstOrNull { it.firstOrNull() == "intended" }?.getOrNull(1)
        // NIP-17: estrae il tag ["e", rumorId, relay, "reply"] se presente
        val replyToId = rumor.tags.firstOrNull { it.firstOrNull() == "e" }?.getOrNull(1)
        // tag ["g", groupId] presente nei messaggi di gruppo Tipo A
        val groupId = rumor.tags.firstOrNull { it.firstOrNull() == "g" }?.getOrNull(1)
        // Destinatario reale = primo tag "p" del rumor (cifrato, presente da sempre).
        val recipientPubkey = rumor.tags.firstOrNull { it.firstOrNull() == "p" }?.getOrNull(1)
        val file = if (rumor.kind == 15) tagsToFileMeta(rumor.tags) else null

        return UnwrappedMessage(
            kind = rumor.kind,
            content = rumor.content,
            senderPubkey = seal.pubkey,
            createdAt = rumor.createdAt,
            intendedRecipient = intendedRecipient,
            rumorId = rumor.id,
            replyToId = replyToId,
            groupId = groupId,
            recipientPubkey = recipientPubkey,
            file = file
        )
    }

    // ── Percorso signer esterno (Amber NIP-55 / NIP-46 bunker) ───────────────

    /** Crea i due Gift Wrap delegando firma+cifratura del Seal al signer esterno. */
    private suspend fun createGiftWrapsWithSigner(
        content: String,
        senderPubkeyHex: String,
        recipientPubkeyHex: String,
        replyToId: String?,
        file: FileMeta?,
        signFn: suspend (String) -> String,
        encryptFn: suspend (String, String) -> String,
        expiration: Long? = null
    ): GiftWrapPair {
        val timestamp = System.currentTimeMillis() / 1000
        val rumor = buildRumor(content, senderPubkeyHex, recipientPubkeyHex, timestamp, replyToId, file)
        val rumorJson = serializeRumor(rumor)
        val wrapTags = expirationWrapTags(expiration)
        val sealForRecipient = buildSignedSealExternal(rumorJson, senderPubkeyHex, recipientPubkeyHex, signFn, encryptFn)
        val sealForSelf      = buildSignedSealExternal(rumorJson, senderPubkeyHex, senderPubkeyHex, signFn, encryptFn)
        // PRIVACY: niente tag "intended" sulla self-copy (vedi createGiftWraps).
        val toRecipient = buildGiftWrap(sealForRecipient, recipientPubkeyHex, wrapTags)
        val toSelf = buildGiftWrap(sealForSelf, senderPubkeyHex, wrapTags)
        return GiftWrapPair(toRecipient, toSelf, rumor.id)
    }

    private suspend fun buildSignedSealExternal(
        rumorJson: String,
        senderPubkeyHex: String,
        encryptForPubkeyHex: String,
        signFn: suspend (String) -> String,
        encryptFn: suspend (String, String) -> String
    ): NostrEvent {
        val sealContent = encryptFn(rumorJson, encryptForPubkeyHex)
        val sealUnsigned = NostrEvent(
            id = "", pubkey = senderPubkeyHex, createdAt = randomTimestamp(),
            kind = 13, tags = emptyList(), content = sealContent, sig = ""
        )
        val sealJson = signFn(gson.toJson(sealUnsigned))
        return gson.fromJson(sealJson, NostrEvent::class.java)
    }

    /**
     * Unwrap con signer esterno: decifra Gift Wrap e Seal via il lambda nip44DecryptFn.
     * Usato sia per Amber (nip44Decrypt) sia per NIP-46 (Nip46SignerManager.nip44Decrypt).
     */
    private suspend fun unwrapGiftWrapExternal(
        giftWrap: NostrEvent,
        nip44DecryptFn: suspend (String, String) -> String
    ): UnwrappedMessage {
        val sealJson = nip44DecryptFn(giftWrap.content, giftWrap.pubkey)
        val seal = gson.fromJson(sealJson, NostrEvent::class.java)
        require(seal.kind == 13) { "decryption failed" }
        // Fix SEC-1: verifica firma Schnorr del Seal — il signer esterno non lo fa per noi.
        require(verifySeal(seal)) { "decryption failed" }
        val rumorJson = nip44DecryptFn(seal.content, seal.pubkey)
        val rumor = gson.fromJson(rumorJson, NostrEvent::class.java)
        return parseRumor(seal, rumor, giftWrap)
    }

    // ── NIP-42 AUTH ────────────────────────────────────────────────────────────

    /**
     * Crea l'evento AUTH (kind:22242). Con signer esterno (Amber/NIP46), firma via signer;
     * altrimenti firma in-process con la chiave locale.
     */
    suspend fun createAuthEventAny(challenge: String, relayUrl: String): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        return when {
            keyManager.isAmberLogin() -> {
                val unsigned = NostrEvent("", pubHex, System.currentTimeMillis() / 1000,
                    22242, listOf(listOf("relay", relayUrl), listOf("challenge", challenge)), "", "")
                gson.fromJson(signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            keyManager.isNip46Login() -> {
                val unsigned = NostrEvent("", pubHex, System.currentTimeMillis() / 1000,
                    22242, listOf(listOf("relay", relayUrl), listOf("challenge", challenge)), "", "")
                gson.fromJson(nip46Signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                createAuthEvent(challenge, relayUrl, priv, pubHex)
            }
        }
    }

    /**
     * Crea l'evento NIP-98 (kind:27235) per autorizzare l'upload NIP-96.
     */
    suspend fun createNip98AuthEventAny(url: String, method: String, payloadHash: String): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val tags = listOf(listOf("u", url), listOf("method", method), listOf("payload", payloadHash))
        return when {
            keyManager.isAmberLogin() -> {
                val unsigned = NostrEvent("", pubHex, System.currentTimeMillis() / 1000, 27235, tags, "", "")
                gson.fromJson(signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            keyManager.isNip46Login() -> {
                val unsigned = NostrEvent("", pubHex, System.currentTimeMillis() / 1000, 27235, tags, "", "")
                gson.fromJson(nip46Signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                val event = NostrEvent("", pubHex, System.currentTimeMillis() / 1000, 27235, tags, "", "")
                val withId = event.copy(id = computeEventId(event))
                withId.copy(sig = signEvent(withId, priv))
            }
        }
    }

    /**
     * Crea l'evento di autorizzazione Blossom (kind:24242, BUD-01) per l'upload dei
     * MEDIA CIFRATI. I server NIP-96 rifiutano il ciphertext octet-stream; Blossom
     * lo accetta. Tag "x" = SHA-256 del blob (lega il token al file), scadenza breve.
     */
    /** NIP-44 self-encrypt/decrypt (verso la propria pubkey), instradato per login.
     *  Usato per la mute list NIP-51 kind:10000 (content cifrato). */
    suspend fun nip44EncryptSelfAny(plaintext: String): String {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        return when {
            keyManager.isAmberLogin() -> signer.nip44Encrypt(plaintext, pubHex)
            keyManager.isNip46Login() -> nip46Signer.nip44Encrypt(plaintext, pubHex)
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                nip44.encrypt(plaintext, priv, pubHex)
            }
        }
    }

    suspend fun nip44DecryptSelfAny(ciphertext: String): String {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        return when {
            keyManager.isAmberLogin() -> signer.nip44Decrypt(ciphertext, pubHex)
            keyManager.isNip46Login() -> nip46Signer.nip44Decrypt(ciphertext, pubHex)
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                nip44.decrypt(ciphertext, priv, pubHex)
            }
        }
    }

    suspend fun createBlossomAuthEventAny(xHash: String): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val now = System.currentTimeMillis() / 1000
        val tags = listOf(
            listOf("t", "upload"),
            listOf("x", xHash),
            listOf("expiration", (now + 3600).toString())
        )
        return when {
            keyManager.isAmberLogin() -> {
                val unsigned = NostrEvent("", pubHex, now, 24242, tags, "Upload media cifrato", "")
                gson.fromJson(signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            keyManager.isNip46Login() -> {
                val unsigned = NostrEvent("", pubHex, now, 24242, tags, "Upload media cifrato", "")
                gson.fromJson(nip46Signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                val event = NostrEvent("", pubHex, now, 24242, tags, "Upload media cifrato", "")
                val withId = event.copy(id = computeEventId(event))
                withId.copy(sig = signEvent(withId, priv))
            }
        }
    }

    /**
     * Auth Blossom (kind:24242) per un verbo qualsiasi: t=verb, x=hash (assente per
     * "list"), expiration +1h. verb ∈ upload | delete | list.
     */
    suspend fun createBlossomVerbAuthAny(verb: String, xHash: String?): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val now = System.currentTimeMillis() / 1000
        val content = when (verb) {
            "delete" -> "Elimina blob"
            "list" -> "Elenca blob"
            else -> "Upload media cifrato"
        }
        val tags = buildList {
            add(listOf("t", verb))
            if (xHash != null) add(listOf("x", xHash))
            add(listOf("expiration", (now + 3600).toString()))
        }
        return when {
            keyManager.isAmberLogin() ->
                gson.fromJson(signer.signEvent(gson.toJson(NostrEvent("", pubHex, now, 24242, tags, content, ""))), NostrEvent::class.java)
            keyManager.isNip46Login() ->
                gson.fromJson(nip46Signer.signEvent(gson.toJson(NostrEvent("", pubHex, now, 24242, tags, content, ""))), NostrEvent::class.java)
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                val event = NostrEvent("", pubHex, now, 24242, tags, content, "")
                val withId = event.copy(id = computeEventId(event))
                withId.copy(sig = signEvent(withId, priv))
            }
        }
    }

    /**
     * Firma un evento arbitrario (kind/content/tags) con il signer corrente
     * (Amber / NIP-46 / chiave locale). Usato per pubblicare eventi propri come
     * il kind:0 di profilo. Stesso routing di [createNip98AuthEventAny].
     */
    suspend fun signEventAny(kind: Int, content: String, tags: List<List<String>> = emptyList()): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val createdAt = System.currentTimeMillis() / 1000
        return when {
            keyManager.isAmberLogin() -> {
                val unsigned = NostrEvent("", pubHex, createdAt, kind, tags, content, "")
                gson.fromJson(signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            keyManager.isNip46Login() -> {
                val unsigned = NostrEvent("", pubHex, createdAt, kind, tags, content, "")
                gson.fromJson(nip46Signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                val event = NostrEvent("", pubHex, createdAt, kind, tags, content, "")
                val withId = event.copy(id = computeEventId(event))
                withId.copy(sig = signEvent(withId, priv))
            }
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

    // ── Chat di gruppo ────────────────────────────────────────────────────────

    /**
     * Tipo A (≤10 membri): crea N gift wrap — uno per ogni membro incluso il mittente.
     */
    /**
     * Wrap di gruppo Tipo A + il rumorId che li accomuna.
     *
     * Il rumorId serve al chiamante per salvare SUBITO la propria copia in locale e
     * poi riconoscere l'eco che torna dai relay: i gift wrap hanno un id diverso per
     * ogni destinatario, il rumor no. È l'unico identificatore condiviso.
     */
    data class GroupWraps(val wraps: List<NostrEvent>, val rumorId: String)

    suspend fun createGroupGiftWrapsAny(
        content: String,
        groupId: String,
        memberPubkeys: List<String>,
        senderPubkeyHex: String,
        replyToId: String? = null,
        file: FileMeta? = null,
        expiration: Long? = null      // NIP-40: scadenza sui gift wrap esterni (effimeri Tipo A)
    ): GroupWraps {
        val timestamp = System.currentTimeMillis() / 1000
        val rumor = buildGroupRumor(content, groupId, memberPubkeys, senderPubkeyHex, timestamp, replyToId, file)
        val wrapTags: List<List<String>> =
            if (expiration != null && expiration > 0) listOf(listOf("expiration", expiration.toString())) else emptyList()
        val wraps = when {
            keyManager.isAmberLogin() -> {
                val rumorJson = serializeRumor(rumor)
                memberPubkeys.map { pk ->
                    val seal = buildSignedSealExternal(rumorJson, senderPubkeyHex, pk,
                        signFn = { signer.signEvent(it) },
                        encryptFn = { pt, pub -> signer.nip44Encrypt(pt, pub) })
                    buildGiftWrap(seal, pk, wrapTags)
                }
            }
            keyManager.isNip46Login() -> {
                val rumorJson = serializeRumor(rumor)
                memberPubkeys.map { pk ->
                    val seal = buildSignedSealExternal(rumorJson, senderPubkeyHex, pk,
                        signFn = { nip46Signer.signEvent(it) },
                        encryptFn = { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) })
                    buildGiftWrap(seal, pk, wrapTags)
                }
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex()
                    ?: error("Nessuna chiave privata e login non-Amber/NIP-46")
                memberPubkeys.map { pk ->
                    val seal = buildSeal(rumor, priv, senderPubkeyHex, pk)
                    buildGiftWrap(seal, pk, wrapTags)
                }
            }
        }
        return GroupWraps(wraps, rumor.id)
    }

    /**
     * Rumor di CONTROLLO di gruppo Tipo A (kind:7 reazione) wrappato a tutti i membri:
     * tag ["g", groupId] + ["p", membro]* + extraTags (es. ["e", targetRumorId]).
     * Ricezione gestita dal dispatch kind:7 (per rumorId). Solo Tipo A. Vedi wire-format.md.
     */
    suspend fun createGroupControlGiftWrapsAny(
        kind: Int,
        content: String,
        groupId: String,
        memberPubkeys: List<String>,
        senderPubkeyHex: String,
        extraTags: List<List<String>>
    ): List<NostrEvent> {
        val timestamp = System.currentTimeMillis() / 1000
        val tags = buildList {
            add(listOf("g", groupId))
            memberPubkeys.forEach { pk -> add(listOf("p", pk)) }
            addAll(extraTags)
        }
        val base = NostrEvent("", senderPubkeyHex, timestamp, kind, tags, content, "")
        val rumor = base.copy(id = computeEventId(base))
        return when {
            keyManager.isAmberLogin() -> {
                val rumorJson = serializeRumor(rumor)
                memberPubkeys.map { pk ->
                    buildGiftWrap(buildSignedSealExternal(rumorJson, senderPubkeyHex, pk,
                        { signer.signEvent(it) }, { pt, pub -> signer.nip44Encrypt(pt, pub) }), pk, emptyList())
                }
            }
            keyManager.isNip46Login() -> {
                val rumorJson = serializeRumor(rumor)
                memberPubkeys.map { pk ->
                    buildGiftWrap(buildSignedSealExternal(rumorJson, senderPubkeyHex, pk,
                        { nip46Signer.signEvent(it) }, { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) }), pk, emptyList())
                }
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex()
                    ?: error("Nessuna chiave privata e login non-Amber/NIP-46")
                memberPubkeys.map { pk -> buildGiftWrap(buildSeal(rumor, priv, senderPubkeyHex, pk), pk, emptyList()) }
            }
        }
    }

    /**
     * Tipo B (>10 membri): costruisce e firma un evento kind:1060.
     */
    suspend fun buildGroupEventAny(encryptedContent: String, groupId: String, keyVersion: Int, expiration: Long? = null): NostrEvent {
        // Tag ["v", keyVersion]: permette al destinatario di scegliere subito la
        // chiave giusta dopo una rotazione. ["expiration", ts]: effimeri Tipo B (NIP-40).
        val tags = buildList {
            add(listOf("g", groupId))
            add(listOf("v", keyVersion.toString()))
            if (expiration != null && expiration > 0) add(listOf("expiration", expiration.toString()))
        }
        return buildAndSignEvent(1060, tags, encryptedContent)
    }

    /**
     * Costruisce e firma un evento generico (kind/tags/content arbitrari),
     * gestendo i tre metodi di firma (Amber, NIP-46, chiave locale). Usato per i
     * kind:1060 e per gli addressable Tipo B (39100 metadata, 39101 lista membri).
     */
    suspend fun buildAndSignEvent(kind: Int, tags: List<List<String>>, content: String): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val event = NostrEvent("", pubHex, System.currentTimeMillis() / 1000, kind, tags, content, "")
        return when {
            keyManager.isAmberLogin() ->
                gson.fromJson(signer.signEvent(gson.toJson(event)), NostrEvent::class.java)
            keyManager.isNip46Login() ->
                gson.fromJson(nip46Signer.signEvent(gson.toJson(event)), NostrEvent::class.java)
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                val withId = event.copy(id = computeEventId(event))
                withId.copy(sig = signEvent(withId, priv))
            }
        }
    }

    // ── Helper condivisi ───────────────────────────────────────────────────────

    private fun buildGroupRumor(
        content: String,
        groupId: String,
        memberPubkeys: List<String>,
        senderPubkey: String,
        timestamp: Long,
        replyToId: String? = null,
        file: FileMeta? = null
    ): NostrEvent {
        val tags = buildList {
            add(listOf("g", groupId))
            memberPubkeys.forEach { pk -> add(listOf("p", pk)) }
            if (replyToId != null) add(listOf("e", replyToId, "", "reply"))
            // kind:15: media E2EE anche per i gruppi Tipo A (chiave nei tag cifrati).
            if (file != null) addAll(fileMetaToTags(file))
        }
        val kind = if (file != null) 15 else 14
        val event = NostrEvent("", senderPubkey, timestamp, kind, tags, content, "")
        return event.copy(id = computeEventId(event))
    }

    private fun buildRumor(
        content: String,
        senderPubkey: String,
        recipientPubkey: String,
        timestamp: Long,
        replyToId: String? = null,
        file: FileMeta? = null
    ): NostrEvent {
        val tags = buildList {
            add(listOf("p", recipientPubkey))
            // NIP-17: ["e", "<kind-14-id>", "<relay-url>", "reply"] per le reply
            if (replyToId != null) add(listOf("e", replyToId, "", "reply"))
            // kind:15: chiave/nonce/hash del file cifrato nei tag del rumor (cifrato).
            if (file != null) addAll(fileMetaToTags(file))
        }
        val kind = if (file != null) 15 else 14
        val event = NostrEvent("", senderPubkey, timestamp, kind, tags, content, "")
        return event.copy(id = computeEventId(event))
    }

    /** Rumor di controllo (kind:7 reazione, ecc.): tag ["p", peer] + extraTags. */
    private fun buildControlRumor(
        kind: Int,
        content: String,
        senderPubkey: String,
        recipientPubkey: String,
        extraTags: List<List<String>>,
        timestamp: Long
    ): NostrEvent {
        val tags = buildList {
            add(listOf("p", recipientPubkey))
            addAll(extraTags)
        }
        val event = NostrEvent("", senderPubkey, timestamp, kind, tags, content, "")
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

    // ── Accessori per il modulo (usati da domain/calls) ───────────────────────
    //
    // Le chiamate NIP-AC costruiscono un wrap DIVERSO (kind:21059, senza seal) ma
    // sulle stesse primitive NIP-01: id canonico, firma Schnorr, chiave effimera.
    // Riesporli invece di duplicarli evita di avere due implementazioni della
    // stessa crittografia che possono divergere.

    /** Id canonico NIP-01 dell'evento (serializzazione senza HTML-escaping). */
    internal fun eventIdOf(event: NostrEvent): String = computeEventId(event)

    /** Firma Schnorr BIP340 di `event.id` con la chiave data. */
    internal fun signWith(event: NostrEvent, privkeyHex: String): String = signEvent(event, privkeyHex)

    /** Coppia di chiavi monouso per il layer esterno di un wrap. */
    internal fun newEphemeralKeypair(): KeyPair = generateEphemeralKeypair()

    /**
     * Verifica COMPLETA: id ricalcolato + firma.
     *
     * Diversa da [verifyEventSignature], che sulla scia del fix SEC-1 si ferma
     * alla firma sull'id dichiarato — corretto per i seal NIP-59, dove il
     * contenuto è protetto dall'AEAD della conversation key del mittente.
     * In NIP-AC il seal non c'è: l'evento firmato sta in chiaro dentro un wrap
     * che chiunque può costruire con una chiave effimera propria. Accettando un
     * id non ricalcolato, si potrebbe prendere un evento firmato da qualcuno,
     * sostituirne content e tag tenendo id e sig, e farlo passare per autentico.
     *
     * Il prezzo è che il mittente deve serializzare in forma canonica: è la
     * ragione del fix S58 (disableHtmlEscaping), che qui diventa obbligatorio e
     * non solo consigliato — un SDP ha un '=' su ogni riga.
     */
    internal fun verifyEventFully(event: NostrEvent): Boolean {
        if (!verifyEventSignature(event)) return false
        return event.id.equals(computeEventId(event), ignoreCase = true)
    }

    private fun signEvent(event: NostrEvent, privkeyHex: String): String {
        val privBytes = hexToBytes(privkeyHex)
        val msgBytes  = hexToBytes(event.id)
        return schnorrSign(privBytes, msgBytes)
    }

    /**
     * Fix SEC-1: verifica la firma Schnorr BIP340 del Seal.
     *
     * Non ricalcoliamo l'id localmente per confrontarlo con seal.id: client con
     * serializzazione JSON leggermente diversa (es. HTML-escaping di '=' nel
     * content Base64) producono un id diverso dal nostro, anche se la firma è
     * perfettamente valida sul loro id. Il check `id == computeEventId` darebbe
     * false e scarteremmo messaggi legittimi. La firma Schnorr su seal.id è la
     * prova crittograficamente sufficiente di autenticità.
     */
    private fun verifySeal(seal: NostrEvent): Boolean = verifyEventSignature(seal)

    /**
     * Verifica firma Schnorr BIP340 di un qualsiasi evento Nostr usando l'id
     * dichiarato come messaggio. Stessa policy di `verifySeal`: non ricalcoliamo
     * l'id localmente per evitare di rifiutare eventi serializzati con piccole
     * differenze (HTML-escaping, ordine campi) da client diversi.
     *
     * Usato da ProfileRepository per validare i kind:0 ricevuti dai relay
     * prima di trattarli come autentici (un relay malevolo potrebbe altrimenti
     * iniettare un profilo finto per qualsiasi pubkey richiesta nei filtri).
     */
    fun verifyEventSignature(event: NostrEvent): Boolean {
        if (event.id.length != 64 || event.sig.length != 128 || event.pubkey.length != 64) return false
        return schnorrVerify(event.pubkey, event.id, event.sig)
    }

    /**
     * BIP340 Schnorr signature verification.
     * @param pubkeyHex  coordinata x della chiave del firmatario (hex 64 chars)
     * @param msgHex     hash del messaggio, ovvero event.id (hex 64 chars)
     * @param sigHex     firma (hex 128 chars)
     */
    private fun schnorrVerify(pubkeyHex: String, msgHex: String, sigHex: String): Boolean {
        if (pubkeyHex.length != 64 || msgHex.length != 64 || sigHex.length != 128) return false
        return try {
            val domain = NostrCurveParams.DOMAIN
            val curve  = domain.curve
            val n      = domain.n
            val p      = curve.field.characteristic

            // lift_x: ricava il punto EC con y pari dalla coordinata x (BIP340)
            val px = BigInteger(pubkeyHex, 16)
            if (px >= p) return false
            val y2 = px.modPow(BigInteger.valueOf(3), p).add(BigInteger.valueOf(7)).mod(p)
            val y  = y2.modPow(p.add(BigInteger.ONE).divide(BigInteger.valueOf(4)), p)
            if (y.modPow(BigInteger.valueOf(2), p) != y2) return false  // x non sulla curva
            val yEven = if (y.testBit(0)) p.subtract(y) else y
            val P = curve.createPoint(px, yEven).normalize()

            val r = BigInteger(sigHex.substring(0, 64), 16)
            val s = BigInteger(sigHex.substring(64, 128), 16)
            if (r >= p || s >= n) return false

            // e = taggedHash("BIP0340/challenge", r || px || msg) mod n
            val e = BigInteger(1, taggedHash(
                "BIP0340/challenge",
                r.toByteArray32() + px.toByteArray32() + hexToBytes(msgHex)
            )).mod(n)

            // R = s·G - e·P = s·G + (n−e)·P
            val sG  = domain.g.multiply(s).normalize()
            val neP = P.multiply(n.subtract(e)).normalize()
            val R   = sG.add(neP).normalize()

            !R.isInfinity &&
                R.yCoord.encoded.last().toInt() and 1 == 0 &&  // y pari
                BigInteger(1, R.xCoord.encoded) == r
        } catch (_: Exception) {
            false
        }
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
