package com.flectos.domain.crypto

import com.flectos.domain.contact.ContactInput
import com.flectos.domain.contact.ContactInputParser
import java.security.MessageDigest

/**
 * Numero di sicurezza: impronta condivisa di una conversazione fra due chiavi.
 *
 * Gemello di `src/lib/nostr/safetyNumber.ts`. DEVE produrre lo stesso valore:
 * un utente Android e uno web che confrontano numeri diversi concluderebbero
 * che qualcuno li sta intercettando, e smetterebbero di fidarsi di uno
 * strumento che funziona. Il falso allarme costa quanto il falso negativo.
 *
 * ── Perché serve ─────────────────────────────────────────────────────────────
 *
 * Nome visualizzato e badge NIP-05 vengono entrambi da un `kind:0`, e il NIP-05
 * lo verifica il dominio DICHIARATO dentro quell'evento: chi controlla
 * `attacker.com` ottiene un badge verde per `alice@attacker.com`. Verificare gli
 * eventi in arrivo — che ora si fa, vedi [NostrEventVerifier] — impedisce a un
 * relay di manomettere il profilo di Alice, ma non aiuta se la pubkey che credi
 * di Alice non è mai stata sua: lì non c'è niente di falsificato, l'evento è
 * autentico e appartiene a un'altra persona.
 *
 * L'unica difesa contro quel caso è confrontare qualcosa FUORI BANDA.
 *
 * ── Cosa garantisce ──────────────────────────────────────────────────────────
 *
 * Numeri uguali = state usando la stessa coppia di chiavi. Numeri diversi =
 * almeno uno dei due sta parlando con qualcun altro. Non dice nulla su CHI
 * controlla la chiave: quello lo stabilisce il confronto umano.
 */
object SafetyNumber {

    private val HEX64 = Regex("^[0-9a-fA-F]{64}$")

    /** Byte dell'impronta. 80 bit: leggibile a voce, costoso da collidere. */
    private const val BYTE_IMPRONTA = 10

    /**
     * 64 emoji distinte (singolo codepoint Unicode, senza variation selector),
     * identiche al client web (`safetyNumber.ts`) per il confronto rapido a voce/visivo.
     */
    val EMOJI_TABLE: List<String> = listOf(
        "🐶", "🐱", "🦊", "🐻", "🐼", "🐨", "🦁", "🐸",
        "🐵", "🦉", "🦋", "🐢", "🐙", "🐬", "🐳", "🦄",
        "🌸", "🌻", "🌵", "🌴", "🍄", "🍀", "🍁", "🍎",
        "🍋", "🍉", "🍓", "🍒", "🥑", "🍕", "🥨", "🍩",
        "☕", "🍯", "🔥", "💧", "⚡", "🌙", "⭐", "🌈",
        "🌞", "🪐", "🌊", "🌋", "🚀", "⛵", "🚲", "🚂",
        "⚓", "🧭", "🔑", "🔒", "🔔", "💎", "👑", "🎸",
        "🎺", "🎯", "🎲", "🧩", "💡", "📚", "🧲", "🔮",
    )

    private fun digestOf(pubkeyA: String?, pubkeyB: String?): ByteArray? {
        val a = pubkeyA?.lowercase() ?: return null
        val b = pubkeyB?.lowercase() ?: return null
        if (!HEX64.matches(a) || !HEX64.matches(b)) return null

        // Ordine lessicografico: i due lati devono ottenere lo stesso valore
        // senza doversi accordare su chi è "primo".
        val (primo, secondo) = if (a <= b) a to b else b to a
        return MessageDigest.getInstance("SHA-256")
            .digest(hexToBytes(primo) + hexToBytes(secondo))
    }

    /**
     * Numero di sicurezza fra due pubkey, in gruppi di quattro cifre esadecimali.
     *
     * `null` se una delle due chiavi non è valida: mostrare un'impronta
     * calcolata su spazzatura è peggio che non mostrarne nessuna, perché
     * l'utente la confronterebbe in buona fede.
     */
    fun of(pubkeyA: String?, pubkeyB: String?): String? {
        val digest = digestOf(pubkeyA, pubkeyB) ?: return null
        return digest.take(BYTE_IMPRONTA)
            .joinToString("") { "%02X".format(it) }
            .chunked(4)
            .joinToString(" ")
    }

    /** 6 emoji deterministiche derivate dallo stesso digest SHA-256 (parità web). */
    fun emojisOf(pubkeyA: String?, pubkeyB: String?): List<String>? {
        val digest = digestOf(pubkeyA, pubkeyB) ?: return null
        return List(6) { i -> EMOJI_TABLE[digest[i].toInt() and 0x3F] }
    }

    enum class QrVerdict { MATCH, MISMATCH, INVALID }

    private const val SAFETY_QR_PREFIX = "flectos:safety:"
    private val HEX20 = Regex("^[0-9A-F]{20}$")
    private val BARE_SAFETY = Regex("^[0-9a-fA-F]{4}(?:\\s+[0-9a-fA-F]{4}){4}$")

    /** Payload compatto e simmetrico per la verifica di identità tramite QR (parità web). */
    fun qrPayload(pubkeyA: String?, pubkeyB: String?): String? =
        of(pubkeyA, pubkeyB)?.let { "$SAFETY_QR_PREFIX${it.replace(" ", "")}" }

    /** Verifica un QR scansionato (safety code, impronta nuda o pubkey Nostr) contro il contatto. */
    fun verifyScanned(raw: String?, selfPubkey: String?, contactPubkey: String?): QrVerdict {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > 2048) return QrVerdict.INVALID
        val expected = of(selfPubkey, contactPubkey)?.replace(" ", "") ?: return QrVerdict.INVALID
        val contact = contactPubkey ?: return QrVerdict.INVALID

        if (text.startsWith(SAFETY_QR_PREFIX, ignoreCase = true)) {
            val code = text.substring(SAFETY_QR_PREFIX.length).replace(Regex("\\s+"), "").uppercase()
            if (!HEX20.matches(code)) return QrVerdict.INVALID
            return if (code == expected) QrVerdict.MATCH else QrVerdict.MISMATCH
        }
        if (BARE_SAFETY.matches(text)) {
            val code = text.replace(Regex("\\s+"), "").uppercase()
            return if (code == expected) QrVerdict.MATCH else QrVerdict.MISMATCH
        }
        val parsed = ContactInputParser.parse(text)
        if (parsed is ContactInput.Pubkey) {
            return if (parsed.hex.equals(contact, ignoreCase = true)) QrVerdict.MATCH else QrVerdict.MISMATCH
        }
        return QrVerdict.INVALID
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
