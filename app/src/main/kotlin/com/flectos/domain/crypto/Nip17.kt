package com.flectos.domain.crypto

import com.flectos.domain.groups.ROSTER_FUTURE_TOLERANCE_SEC
import com.flectos.domain.model.NostrEvent
import com.flectos.util.SafeMime
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
/**
 * Tolleranza sul `created_at` di un rumor che guarda al futuro. Stesso valore
 * del web (RUMOR_FUTURE_TOLERANCE_SEC in src/lib/nostr/nip17.ts): 15 minuti
 * coprono l'orologio storto di un dispositivo, non un timestamp inventato.
 */
private const val RUMOR_FUTURE_TOLERANCE_SEC = ROSTER_FUTURE_TOLERANCE_SEC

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
        val dim: String? = null,     // "<w>x<h>" per immagini (tag "dim")
        val fileName: String? = null // nome file sanitizzato (estensione cifrata "file-name")
    )

    private fun fileMetaToTags(m: FileMeta): List<List<String>> = buildList {
        add(listOf("file-type", m.fileType))
        add(listOf("encryption-algorithm", "aes-gcm"))
        add(listOf("decryption-key", m.decryptionKey))
        add(listOf("decryption-nonce", m.decryptionNonce))
        add(listOf("x", m.hash))
        m.fileName?.takeIf { it.isNotBlank() }?.let { add(listOf("file-name", it)) }
        m.size?.let { add(listOf("size", it.toString())) }
        m.dim?.let { add(listOf("dim", it)) }
    }

    private fun tagsToFileMeta(tags: List<List<String>>): FileMeta? {
        fun t(name: String) = tags.firstOrNull { it.firstOrNull() == name }?.getOrNull(1)
        val key = t("decryption-key") ?: return null
        val nonce = t("decryption-nonce") ?: return null
        val fileType = SafeMime.normalizeDeclared(t("file-type"))
        val fileName = t("file-name")?.takeIf { it.isNotBlank() }?.let { SafeMime.sanitizeFileName(it, fileType) }
        return FileMeta(
            fileType = fileType,
            decryptionKey = key,
            decryptionNonce = nonce,
            hash = t("x") ?: "",
            size = t("size")?.toLongOrNull()?.takeIf { it >= 0L },
            dim = t("dim"),
            fileName = fileName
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
        expiration: Long? = null,
        rumorCreatedAt: Long? = null
    ): GiftWrapPair = when {
        keyManager.isAmberLogin() ->
            createGiftWrapsWithSigner(content, senderPubkeyHex, recipientPubkeyHex, replyToId, file,
                signFn = { signer.signEvent(it) },
                encryptFn = { pt, pub -> signer.nip44Encrypt(pt, pub) },
                expiration = expiration, rumorCreatedAt = rumorCreatedAt)
        keyManager.isNip46Login() ->
            createGiftWrapsWithSigner(content, senderPubkeyHex, recipientPubkeyHex, replyToId, file,
                signFn = { nip46Signer.signEvent(it) },
                encryptFn = { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) },
                expiration = expiration, rumorCreatedAt = rumorCreatedAt)
        else -> {
            val priv = keyManager.getPrivateKeyHex()
                ?: error("Nessuna chiave privata e login non-Amber/NIP-46")
            createGiftWraps(content, priv, senderPubkeyHex, recipientPubkeyHex, replyToId, file, expiration, rumorCreatedAt)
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
                if (recipientPubkeyHex.equals(senderPubkeyHex, ignoreCase = true)) {
                    val sealS = buildSignedSealExternal(rumorJson, senderPubkeyHex, senderPubkeyHex,
                        { signer.signEvent(it) }, { pt, pub -> signer.nip44Encrypt(pt, pub) })
                    val wrap = buildGiftWrap(sealS, senderPubkeyHex, wrapTags)
                    return GiftWrapPair(wrap, wrap, rumor.id)
                }
                val sealR = buildSignedSealExternal(rumorJson, senderPubkeyHex, recipientPubkeyHex,
                    { signer.signEvent(it) }, { pt, pub -> signer.nip44Encrypt(pt, pub) })
                val sealS = buildSignedSealExternal(rumorJson, senderPubkeyHex, senderPubkeyHex,
                    { signer.signEvent(it) }, { pt, pub -> signer.nip44Encrypt(pt, pub) })
                GiftWrapPair(buildGiftWrap(sealR, recipientPubkeyHex, wrapTags), buildGiftWrap(sealS, senderPubkeyHex, wrapTags), rumor.id)
            }
            keyManager.isNip46Login() -> {
                val rumorJson = serializeRumor(rumor)
                if (recipientPubkeyHex.equals(senderPubkeyHex, ignoreCase = true)) {
                    val sealS = buildSignedSealExternal(rumorJson, senderPubkeyHex, senderPubkeyHex,
                        { nip46Signer.signEvent(it) }, { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) })
                    val wrap = buildGiftWrap(sealS, senderPubkeyHex, wrapTags)
                    return GiftWrapPair(wrap, wrap, rumor.id)
                }
                val sealR = buildSignedSealExternal(rumorJson, senderPubkeyHex, recipientPubkeyHex,
                    { nip46Signer.signEvent(it) }, { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) })
                val sealS = buildSignedSealExternal(rumorJson, senderPubkeyHex, senderPubkeyHex,
                    { nip46Signer.signEvent(it) }, { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) })
                GiftWrapPair(buildGiftWrap(sealR, recipientPubkeyHex, wrapTags), buildGiftWrap(sealS, senderPubkeyHex, wrapTags), rumor.id)
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex()
                    ?: error("Nessuna chiave privata e login non-Amber/NIP-46")
                if (recipientPubkeyHex.equals(senderPubkeyHex, ignoreCase = true)) {
                    val sealS = buildSeal(rumor, priv, senderPubkeyHex, senderPubkeyHex)
                    val wrap = buildGiftWrap(sealS, senderPubkeyHex, wrapTags)
                    return GiftWrapPair(wrap, wrap, rumor.id)
                }
                val sealR = buildSeal(rumor, priv, senderPubkeyHex, recipientPubkeyHex)
                val sealS = buildSeal(rumor, priv, senderPubkeyHex, senderPubkeyHex)
                GiftWrapPair(buildGiftWrap(sealR, recipientPubkeyHex, wrapTags), buildGiftWrap(sealS, senderPubkeyHex, wrapTags), rumor.id)
            }
        }
    }

    suspend fun createRecipientOnlyControlGiftWrapAny(
        kind: Int,
        content: String,
        extraRumorTags: List<List<String>>,
        recipientPubkeyHex: String,
        rumorCreatedAt: Long? = null,
    ): NostrEvent {
        val senderPubkeyHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val timestamp = rumorCreatedAt ?: (System.currentTimeMillis() / 1000)
        val rumor = buildControlRumor(kind, content, senderPubkeyHex, recipientPubkeyHex, extraRumorTags, timestamp)
        return when {
            keyManager.isAmberLogin() -> {
                val rumorJson = serializeRumor(rumor)
                val sealR = buildSignedSealExternal(rumorJson, senderPubkeyHex, recipientPubkeyHex,
                    { signer.signEvent(it) }, { pt, pub -> signer.nip44Encrypt(pt, pub) })
                buildGiftWrap(sealR, recipientPubkeyHex, emptyList())
            }
            keyManager.isNip46Login() -> {
                val rumorJson = serializeRumor(rumor)
                val sealR = buildSignedSealExternal(rumorJson, senderPubkeyHex, recipientPubkeyHex,
                    { nip46Signer.signEvent(it) }, { pt, pub -> nip46Signer.nip44Encrypt(pt, pub) })
                buildGiftWrap(sealR, recipientPubkeyHex, emptyList())
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex()
                    ?: error("Nessuna chiave privata e login non-Amber/NIP-46")
                val sealR = buildSeal(rumor, priv, senderPubkeyHex, recipientPubkeyHex)
                buildGiftWrap(sealR, recipientPubkeyHex, emptyList())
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
        expiration: Long? = null,
        rumorCreatedAt: Long? = null
    ): GiftWrapPair {
        val timestamp = rumorCreatedAt ?: (System.currentTimeMillis() / 1000)
        val rumor = buildRumor(content, senderPubkeyHex, recipientPubkeyHex, timestamp, replyToId, file)
        val wrapTags = expirationWrapTags(expiration)
        if (recipientPubkeyHex.equals(senderPubkeyHex, ignoreCase = true)) {
            // Messaggi salvati (self-DM): un solo gift wrap verso sé stessi, niente doppione.
            val sealForSelf = buildSeal(rumor, senderPrivkeyHex, senderPubkeyHex, senderPubkeyHex)
            val toSelf = buildGiftWrap(sealForSelf, senderPubkeyHex, wrapTags)
            return GiftWrapPair(toSelf, toSelf, rumor.id)
        }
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
    /**
     * Limita un `created_at` che guarda al futuro.
     *
     * Il rumor NON è firmato — è il seal a esserlo — quindi il suo `created_at`
     * è un'affermazione del mittente e nient'altro. Con la lista ordinata per
     * data, un peer che ci scrive con timestamp all'anno 2100 si incolla in
     * cima alla conversazione e non se ne va più. Oltre la tolleranza si usa
     * "adesso": parità con `clampRumorCreatedAt` del web.
     */
    internal fun clampRumorCreatedAt(
        ts: Long,
        nowSec: Long = System.currentTimeMillis() / 1000,
    ): Long = when {
        ts <= 0 -> nowSec
        ts > nowSec + RUMOR_FUTURE_TOLERANCE_SEC -> nowSec
        else -> ts
    }

    private fun parseRumor(seal: NostrEvent, rumor: NostrEvent, giftWrap: NostrEvent): UnwrappedMessage {
        // kind:14 testo, 15 file, 7 reazione (NIP-25), 5 delete (NIP-09), 25056 traccia chiamata persa. Vedi wire-format.md.
        require(rumor.kind == 14 || rumor.kind == 15 || rumor.kind == 7 || rumor.kind == 5 || rumor.kind == 25056) { "decryption failed" }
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
            createdAt = clampRumorCreatedAt(rumor.createdAt),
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
        expiration: Long? = null,
        rumorCreatedAt: Long? = null
    ): GiftWrapPair {
        val timestamp = rumorCreatedAt ?: (System.currentTimeMillis() / 1000)
        val rumor = buildRumor(content, senderPubkeyHex, recipientPubkeyHex, timestamp, replyToId, file)
        val rumorJson = serializeRumor(rumor)
        val wrapTags = expirationWrapTags(expiration)
        if (recipientPubkeyHex.equals(senderPubkeyHex, ignoreCase = true)) {
            val sealForSelf = buildSignedSealExternal(rumorJson, senderPubkeyHex, senderPubkeyHex, signFn, encryptFn)
            val toSelf = buildGiftWrap(sealForSelf, senderPubkeyHex, wrapTags)
            return GiftWrapPair(toSelf, toSelf, rumor.id)
        }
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
     *
     * FL-24: il server brucia l'event.id e rifiuta il riuso (401 AUTH_REPLAY).
     * `created_at` ha granularità di un secondo, quindi i tag — e il nonce che
     * li accompagna, vedi [nip98AuthTags] — sono l'unica cosa che distingue due
     * richieste identiche partite nello stesso secondo.
     */
    suspend fun createNip98AuthEventAny(url: String, method: String, payloadHash: String): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val tags = nip98AuthTags(url, method, payloadHash, nonceNip98())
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

    /**
     * Crea l'evento di autorizzazione Blossom (kind:24242, BUD-01) per l'upload dei
     * MEDIA CIFRATI. I server NIP-96 rifiutano il ciphertext octet-stream; Blossom
     * lo accetta. Tag "x" = SHA-256 del blob (lega il token al file), scadenza breve.
     *
     * `serverUrl` è il server a cui la richiesta verrà mandata davvero: da lì si
     * ricava il tag `server` (BUD-11), che rende il token inutile su qualunque
     * ALTRO server. Chi chiama lo sa già — è l'URL che usa per la richiesta — e
     * passarlo qui è l'unico modo perché i due non possano divergere.
     *
     * (Questa KDoc stava sopra `nip44EncryptSelfAny`, che ha la sua: era un
     * commento orfano, invisibile a chi leggeva la funzione che descriveva.)
     */
    suspend fun createBlossomAuthEventAny(xHash: String, serverUrl: String): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val now = System.currentTimeMillis() / 1000
        val tags = blossomAuthTags("upload", xHash, serverUrl, now)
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
     * "list"), expiration +1h, e `server` = il dominio a cui si sta parlando
     * (BUD-11, vedi [blossomAuthTags]). verb ∈ upload | delete | list.
     */
    suspend fun createBlossomVerbAuthAny(verb: String, xHash: String?, serverUrl: String): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val now = System.currentTimeMillis() / 1000
        val content = when (verb) {
            "delete" -> "Elimina blob"
            "list" -> "Elenca blob"
            else -> "Upload media cifrato"
        }
        val tags = blossomAuthTags(verb, xHash, serverUrl, now)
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
    suspend fun signEventAny(
        kind: Int,
        content: String,
        tags: List<List<String>> = emptyList(),
        createdAt: Long? = null,
    ): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val ts = createdAt ?: (System.currentTimeMillis() / 1000)
        return when {
            keyManager.isAmberLogin() -> {
                val unsigned = NostrEvent("", pubHex, ts, kind, tags, content, "")
                gson.fromJson(signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            keyManager.isNip46Login() -> {
                val unsigned = NostrEvent("", pubHex, ts, kind, tags, content, "")
                gson.fromJson(nip46Signer.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            }
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                val event = NostrEvent("", pubHex, ts, kind, tags, content, "")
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
        extraTags: List<List<String>>,
        createdAt: Long? = null,
    ): List<NostrEvent> {
        val timestamp = createdAt ?: (System.currentTimeMillis() / 1000)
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
    suspend fun buildGroupEventAny(
        encryptedContent: String,
        groupId: String,
        keyVersion: Int,
        expiration: Long? = null,
        createdAt: Long? = null,
    ): NostrEvent {
        // Tag ["v", keyVersion]: permette al destinatario di scegliere subito la
        // chiave giusta dopo una rotazione. ["expiration", ts]: effimeri Tipo B (NIP-40).
        val tags = buildList {
            add(listOf("g", groupId))
            add(listOf("v", keyVersion.toString()))
            if (expiration != null && expiration > 0) add(listOf("expiration", expiration.toString()))
        }
        return buildAndSignEvent(1060, tags, encryptedContent, createdAt ?: (System.currentTimeMillis() / 1000))
    }

    /**
     * Costruisce e firma un evento generico (kind/tags/content arbitrari),
     * gestendo i tre metodi di firma (Amber, NIP-46, chiave locale). Usato per i
     * kind:1060 e per gli addressable Tipo B (39100 metadata, 39101 lista membri).
     */
    suspend fun buildAndSignEvent(kind: Int, tags: List<List<String>>, content: String,
        createdAt: Long = System.currentTimeMillis() / 1000): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val event = NostrEvent("", pubHex, createdAt, kind, tags, content, "")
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
        return withId.copy(sig = signEvent(withId, ephemeral.privateKeyHex))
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
     * Qui NON si ricalcola l'id, ed è corretto solo perché si tratta di un seal:
     * il suo content è ciphertext NIP-44 sotto la conversation key del mittente,
     * quindi nessuno può sostituirlo tenendo la firma. Il `kind == 13` è parte
     * dell'argomento, non una formalità — su un evento in chiaro lo stesso
     * ragionamento crolla (vedi [NostrEventVerifier]).
     *
     * Storicamente il ricalcolo veniva evitato anche per un motivo pratico —
     * client con serializzazione diversa producevano id diversi — che oggi non
     * esiste più: la serializzazione canonica è scritta a mano.
     */
    private fun verifySeal(seal: NostrEvent): Boolean =
        seal.kind == 13 && verifyEventSignature(seal)

    /**
     * Verifica la firma Schnorr BIP340 sull'id DICHIARATO, senza ricalcolarlo.
     *
     * ATTENZIONE: è sicura SOLO per eventi il cui contenuto sia ciphertext
     * autenticato (i seal NIP-59). Su un evento in chiaro non prova nulla sul
     * contenuto: id, pubkey e sig di un evento qualsiasi si riusano cambiando
     * `content`, `kind` e `tags`. Per tutto il resto serve [verifyEventFully],
     * che è ciò che il client WebSocket applica in ingresso a ogni evento.
     */
    fun verifyEventSignature(event: NostrEvent): Boolean =
        NostrEventVerifier.verifySignature(event)

    /**
     * BIP340 Schnorr signature verification.
     * @param pubkeyHex  coordinata x della chiave del firmatario (hex 64 chars)
     * @param msgHex     hash del messaggio, ovvero event.id (hex 64 chars)
     * @param sigHex     firma (hex 128 chars)
     */
    /** Delega: l'implementazione BIP-340 vive in [NostrEventVerifier]. */
    private fun schnorrVerify(pubkeyHex: String, msgHex: String, sigHex: String): Boolean =
        NostrEventVerifier.schnorrVerify(pubkeyHex, msgHex, sigHex)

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
     * Id canonico NIP-01.
     *
     * Storia: S48 introdusse la serializzazione via `gson.toJson(listOf(...))`,
     * S58 dovette aggiungere `disableHtmlEscaping()` perché senza l'id divergeva
     * da quello del relay. Restava però una divergenza residua — Gson escapa
     * U+2028/U+2029, NIP-01 li vuole verbatim — ed è quella che rendeva
     * "pericoloso" ricalcolare l'id degli eventi altrui. Ora la serializzazione
     * è scritta a mano in [NostrEventVerifier] e la questione è chiusa: si può
     * ricalcolare l'id di CHIUNQUE senza rischiare di scartare eventi validi.
     */
    private fun computeEventId(event: NostrEvent): String = NostrEventVerifier.computeId(event)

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

}
