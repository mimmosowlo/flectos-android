package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import java.math.BigInteger
import java.security.MessageDigest

/**
 * Verifica di un evento Nostr: id ricalcolato in forma canonica + firma BIP-340.
 *
 * Vive fuori da [Nip17] perché serve anche a chi con NIP-17 non ha niente a che
 * fare — in particolare al client WebSocket, che è il punto in cui gli eventi
 * ENTRANO nell'app. Nessuna dipendenza iniettata, nessuno stato: funzioni pure
 * su [NostrEvent], quindi invocabili da qualunque strato e testabili su JVM.
 *
 * ── Perché la serializzazione è scritta a mano ──────────────────────────────
 *
 * La ragione per cui l'id NON veniva ricalcolato era pratica, non teorica: la
 * serializzazione passava da Gson, e un client che scrive il JSON in modo
 * leggermente diverso produce un id diverso pur avendo una firma perfettamente
 * valida — quindi ricalcolare significava scartare messaggi legittimi. Da lì la
 * scelta di verificare solo la firma sull'id DICHIARATO.
 *
 * Solo che quella scelta è sana esclusivamente per un seal NIP-59, il cui
 * contenuto è ciphertext AEAD che nessuno tranne il firmatario può produrre. Su
 * un evento in CHIARO — un kind:0, un kind:10002 — cade: si prende un evento
 * qualsiasi firmato da Alice, si tengono `id`, `pubkey` e `sig`, si sostituisce
 * tutto il resto, e passa per autentico.
 *
 * La soluzione non è rinunciare al ricalcolo: è renderlo affidabile. NIP-01
 * definisce ESATTAMENTE una serializzazione — array compatto, nessuno spazio, e
 * solo sette sequenze di escape nelle stringhe. Gson non la rispetta del tutto
 * (escapa U+2028/U+2029, che NIP-01 vuole verbatim), quindi qui la si scrive a
 * mano. Fatto questo, il ricalcolo combacia con quello di ogni altro client e
 * non c'è più nessun motivo per accettare un id non verificato.
 */
object NostrEventVerifier {

    /**
     * Serializzazione canonica NIP-01:
     *
     *     [0,"<pubkey>",<created_at>,<kind>,<tags>,"<content>"]
     *
     * Nessuno spazio, nessuna virgola pendente, campi nell'ordine fissato.
     */
    fun serialize(event: NostrEvent): String {
        val sb = StringBuilder(event.content.length + 256)
        sb.append("[0,")
        appendJsonString(sb, event.pubkey)
        sb.append(',').append(event.createdAt)
        sb.append(',').append(event.kind)
        sb.append(',')
        appendTags(sb, event.tags)
        sb.append(',')
        appendJsonString(sb, event.content)
        sb.append(']')
        return sb.toString()
    }

    /** Id canonico dell'evento: SHA-256 esadecimale della serializzazione. */
    fun computeId(event: NostrEvent): String =
        sha256(serialize(event).toByteArray(Charsets.UTF_8)).toHex()

    /**
     * Verifica SOLO la firma BIP-340 sull'id DICHIARATO.
     *
     * Sufficiente per un seal NIP-59 e per nient'altro: chi la chiama si assume
     * l'onere di aver già stabilito che il contenuto è ciphertext autenticato.
     * Nel dubbio, [verifyFully].
     */
    fun verifySignature(event: NostrEvent): Boolean {
        if (event.id.length != 64 || event.sig.length != 128 || event.pubkey.length != 64) return false
        if (!isHex(event.id) || !isHex(event.sig) || !isHex(event.pubkey)) return false
        return schnorrVerify(event.pubkey, event.id, event.sig)
    }

    /**
     * Verifica COMPLETA: l'id dichiarato deve essere quello canonico, e la firma
     * deve essere valida su quell'id. È ciò che va applicato a qualsiasi evento
     * ricevuto da un relay.
     */
    fun verifyFully(event: NostrEvent): Boolean {
        if (!verifySignature(event)) return false
        return event.id.equals(computeId(event), ignoreCase = true)
    }

    // ── Serializzazione ──────────────────────────────────────────────────────

    private fun appendTags(sb: StringBuilder, tags: List<List<String>>) {
        sb.append('[')
        for ((i, tag) in tags.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append('[')
            for ((j, value) in tag.withIndex()) {
                if (j > 0) sb.append(',')
                appendJsonString(sb, value)
            }
            sb.append(']')
        }
        sb.append(']')
    }

    /**
     * Stringa JSON secondo NIP-01: si escapano SOLO `"` `\` e i cinque controlli
     * con abbreviazione (\n \r \t \b \f). Ogni altro carattere va verbatim —
     * accenti, emoji, U+2028 e U+2029 inclusi, che è il punto in cui Gson
     * divergeva. Gli altri caratteri di controllo sotto 0x20 non hanno
     * abbreviazione e devono comunque uscire come \u00XX per restare JSON valido.
     */
    private fun appendJsonString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else ->
                    if (c < ' ') sb.append(String.format("\\u%04x", c.code))
                    else sb.append(c)
            }
        }
        sb.append('"')
    }

    // ── BIP-340 ──────────────────────────────────────────────────────────────

    /**
     * Verifica Schnorr BIP-340. Identica nella sostanza a quella che stava in
     * [Nip17], che ora delega qui: due copie della stessa matematica sarebbero
     * due copie da tenere allineate.
     */
    fun schnorrVerify(pubkeyHex: String, msgHex: String, sigHex: String): Boolean {
        if (pubkeyHex.length != 64 || msgHex.length != 64 || sigHex.length != 128) return false
        return try {
            val domain = NostrCurveParams.DOMAIN
            val curve = domain.curve
            val n = domain.n
            val p = curve.field.characteristic

            // lift_x: ricava il punto EC con y pari dalla coordinata x (BIP340).
            val px = BigInteger(pubkeyHex, 16)
            if (px >= p) return false
            val y2 = px.modPow(BigInteger.valueOf(3), p).add(BigInteger.valueOf(7)).mod(p)
            val y = y2.modPow(p.add(BigInteger.ONE).divide(BigInteger.valueOf(4)), p)
            if (y.modPow(BigInteger.valueOf(2), p) != y2) return false // x non sulla curva
            val yEven = if (y.testBit(0)) p.subtract(y) else y
            val P = curve.createPoint(px, yEven).normalize()

            val r = BigInteger(sigHex.substring(0, 64), 16)
            val s = BigInteger(sigHex.substring(64, 128), 16)
            if (r >= p || s >= n) return false

            val e = BigInteger(
                1,
                taggedHash("BIP0340/challenge", r.toByteArray32() + px.toByteArray32() + hexToBytes(msgHex)),
            ).mod(n)

            // R = s·G - e·P = s·G + (n−e)·P
            val sG = domain.g.multiply(s).normalize()
            val neP = P.multiply(n.subtract(e)).normalize()
            val R = sG.add(neP).normalize()

            !R.isInfinity &&
                R.yCoord.encoded.last().toInt() and 1 == 0 && // y pari
                BigInteger(1, R.xCoord.encoded) == r
        } catch (_: Exception) {
            false
        }
    }

    private fun taggedHash(tag: String, data: ByteArray): ByteArray {
        val tagHash = sha256(tag.toByteArray(Charsets.UTF_8))
        return sha256(tagHash + tagHash + data)
    }

    private fun isHex(s: String): Boolean = s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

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
