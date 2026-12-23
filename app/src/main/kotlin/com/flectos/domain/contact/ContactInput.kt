package com.flectos.domain.contact

import com.flectos.domain.crypto.Bech32
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Cio' che l'utente incolla, scansiona, condivide o apre con un link `nostr:`
 * per avviare una chat. Stesse regole del web (`src/lib/nostr/contactInput.ts`).
 *
 * Il testo di un QR, di un link o di una condivisione e' input ostile: l'unico
 * URL riconosciuto e' l'invito a un gruppo di flectos.com, ricostruito dai soli
 * parametri noti, cosi' nulla di estraneo arriva al resto dell'app.
 */
sealed interface ContactInput {
    data class Pubkey(val hex: String) : ContactInput
    data class Nip05(val address: String) : ContactInput
    /** URL d'invito ricostruito: `https://flectos.com/#/group/join?...`. */
    data class GroupInvite(val url: String) : ContactInput
}

data class Nip05Address(val name: String, val domain: String)

private val HEX64 = Regex("^[0-9a-fA-F]{64}$")
private val NIP05_NAME = Regex("^[a-zA-Z0-9._-]+$")
// Niente path, porta o schema: blocca URL completi spacciati per dominio.
private val NIP05_DOMAIN = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$")
private val GROUP_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

/** Oltre questa lunghezza non e' un contatto: niente decodifiche su testo enorme. */
private const val MAX_LEN = 2048
private const val INVITE_HOST = "flectos.com"

/** Sintassi NIP-05 (nome@dominio), in minuscolo. Unica fonte, la usa anche Nip05Verifier. */
fun parseNip05Address(input: String): Nip05Address? {
    val trimmed = input.trim()
    val at = trimmed.indexOf('@')
    if (at <= 0 || at == trimmed.length - 1) return null
    // NIP-05: local-part e dominio sono case-insensitive; in minuscolo la query
    // `?name=` e la chiave in "names" combaciano coi server.
    val name = trimmed.substring(0, at).lowercase()
    val domain = trimmed.substring(at + 1).lowercase()
    if (!NIP05_NAME.matches(name) || !NIP05_DOMAIN.matches(domain)) return null
    return Nip05Address(name, domain)
}

object ContactInputParser {

    fun parse(raw: String): ContactInput? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > MAX_LEN) return null

        groupInvite(text)?.let { return ContactInput.GroupInvite(it) }

        // Link personale di invito Flectos: https://flectos.com/c/<npub> (o /#/c/<npub>)
        personalInviteNpub(text)?.let { npub ->
            return bech32Pubkey(npub)?.let { ContactInput.Pubkey(it) }
        }

        // NIP-21: `nostr:` davanti a un identificatore bech32.
        val value = if (text.startsWith("nostr:", ignoreCase = true)) text.substring(6) else text
        val lower = value.lowercase()

        if (lower.startsWith("npub1") || lower.startsWith("nprofile1")) {
            return bech32Pubkey(value)?.let { ContactInput.Pubkey(it) }
        }
        if (HEX64.matches(value)) return ContactInput.Pubkey(lower)
        // NIP-05 solo senza `nostr:` davanti.
        if (value == text) parseNip05Address(value)?.let { return ContactInput.Nip05("${it.name}@${it.domain}") }
        return null
    }

    /**
     * Il primo contatto dentro un testo libero: chi condivide da un'altra app
     * spesso manda "Ecco il mio npub: npub1…" o un invito con una frase intorno.
     * Prova il testo intero, poi le singole parole ripulite dalla punteggiatura.
     */
    fun findIn(text: String): ContactInput? {
        if (text.length > MAX_LEN * 4) return null
        parse(text)?.let { return it }
        return text.split(Regex("\\s+")).asSequence()
            .take(200)
            .map { it.trim('"', '\'', '(', ')', '<', '>', '[', ']', ',', ';', '.', '!', '?', '«', '»') }
            .filter { it.isNotEmpty() }
            .mapNotNull { parse(it) }
            .firstOrNull()
    }

    /** Come mostrarlo nel campo "Nuova chat": la forma che l'utente riconosce. */
    fun displayForm(input: ContactInput): String = when (input) {
        is ContactInput.Pubkey -> Bech32.encode("npub", input.hex)
        is ContactInput.Nip05 -> input.address
        is ContactInput.GroupInvite -> input.url
    }

    /** npub o nprofile (TLV tipo 0 = pubkey a 32 byte) in pubkey hex. */
    private fun bech32Pubkey(value: String): String? {
        val hex = runCatching { Bech32.decode(value) }.getOrNull() ?: return null
        val hrp = value.lowercase().substringBeforeLast('1')
        val pubkey = when (hrp) {
            "npub" -> hex
            "nprofile" -> nprofilePubkey(hex)
            else -> null
        }
        return pubkey?.takeIf { HEX64.matches(it) }?.lowercase()
    }

    private fun nprofilePubkey(hex: String): String? {
        val bytes = hex.chunked(2).map { it.toInt(16) }
        var i = 0
        while (i + 2 <= bytes.size) {
            val type = bytes[i]
            val len = bytes[i + 1]
            val start = i + 2
            if (start + len > bytes.size) return null
            if (type == 0 && len == 32) return hex.substring(start * 2, (start + len) * 2)
            i = start + len
        }
        return null
    }

    /** Invito a un gruppo di flectos.com, ricostruito dai parametri noti; altrimenti null. */
    private fun groupInvite(value: String): String? {
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https" || uri.host?.lowercase() != INVITE_HOST) return null
        if (uri.port != -1 || uri.rawUserInfo != null) return null
        // HashRouter: la rotta sta nel frammento, es. /#/group/join?id=...
        val fragment = uri.rawFragment ?: return null
        val route = fragment.substringBefore('?')
        if (route != "/group/join" || !fragment.contains('?')) return null
        val params = fragment.substringAfter('?').split('&').mapNotNull { kv ->
            val eq = kv.indexOf('=')
            if (eq <= 0) null
            else kv.substring(0, eq) to runCatching { URLDecoder.decode(kv.substring(eq + 1), "UTF-8") }.getOrNull()
        }.filter { it.second != null }.associate { it.first to it.second!! }

        val id = params["id"]?.lowercase()?.takeIf { GROUP_ID.matches(it) } ?: return null
        val out = StringBuilder("https://$INVITE_HOST/#/group/join?id=").append(id)
        params["name"]?.take(200)?.takeIf { it.isNotBlank() }?.let { out.append("&name=").append(URLEncoder.encode(it, "UTF-8")) }
        params["admin"]?.lowercase()?.takeIf { HEX64.matches(it) }?.let { out.append("&admin=").append(it) }
        // `key` resta solo per far dire "formato vecchio" a joinGroupViaLink, che
        // poi rifiuta il link: la chiave in un URL non viene mai usata.
        params["key"]?.lowercase()?.takeIf { HEX64.matches(it) }?.let { out.append("&key=").append(it) }
        return out.toString()
    }

    /** Link personale di invito https://flectos.com/c/<npub> o /#/c/<npub>. */
    private fun personalInviteNpub(value: String): String? {
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https" || uri.host?.lowercase() != INVITE_HOST) return null
        if (uri.port != -1 || uri.rawUserInfo != null) return null
        val pathCandidate = uri.path?.takeIf { it.startsWith("/c/") }?.removePrefix("/c/")?.trimEnd('/')
        val fragCandidate = uri.rawFragment?.takeIf { it.startsWith("/c/") }?.removePrefix("/c/")?.trimEnd('/')
        val candidate = (pathCandidate ?: fragCandidate)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return candidate.takeIf { it.lowercase().startsWith("npub1") }
    }
}
