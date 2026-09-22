package com.flectos.domain.crypto

import java.net.URI

/**
 * Durata di un token di autorizzazione Blossom: un'ora dal momento della firma.
 *
 * Il server accetta al massimo due ore (`MAX_EXPIRATION_WINDOW_SEC` in
 * `functions/lib/blossom/auth.ts`): la tolleranza serve al clock dei dispositivi,
 * non a far vivere più a lungo un token. Più corta sarebbe più sicura e più
 * fragile — un upload di un file grande può durare minuti, e un token che scade
 * a metà caricamento non è ritentabile senza ri-firmare.
 */
const val BLOSSOM_AUTH_DURATA_SEC = 3600L

/**
 * I tag dell'evento di autorizzazione Blossom (kind:24242). Funzione PURA.
 *
 * È separata da `Nip17` per lo stesso motivo di `BlossomRetryPolicy` e
 * `RingBudgetPolicy`: la regola si verifica con un test normale invece che con un
 * server vero, cioè in pratica mai. Il pezzo che conta qui è il tag `server`.
 *
 * ── Perché il tag `server` (BUD-11) ────────────────────────────────────────
 *
 * BUD-11 § "Unscoped Tokens" è esplicito: "a token that does not include a
 * `server` tag is valid on any Blossom server that accepts it… an unscoped
 * `delete` token intercepted from one server can be reused to delete the same
 * blob from any other server where it exists". Il token è firmato dall'utente e
 * il server lo usa per decidere chi sta parlando: senza binding, un token
 * catturato vale OVUNQUE, non solo dove è stato emesso.
 *
 * Il valore deve essere il dominio nudo in minuscolo (`cdn.example.com`), non un
 * URL: `hostBlossom` fa esattamente quella conversione, e il gemello web
 * (`hostDelServer` in `src/lib/nostr/blossom.ts`) deve restare d'accordo —
 * stesso formato, altrimenti il server rifiuta i token di uno dei due client.
 *
 * Il binding non difende dall'uso del token CONTRO il server per cui è stato
 * emesso: quello lo fanno il verbo (`t`), il tag `x` e la scadenza breve. Toglie
 * di valore al token dappertutto altrove.
 */
fun blossomAuthTags(
    verb: String,
    xHash: String?,
    serverUrl: String?,
    nowSec: Long,
): List<List<String>> {
    val tags = ArrayList<List<String>>(4)
    tags.add(listOf("t", verb))
    // `list` non è legato a un blob: è l'unico verbo senza `x`.
    if (xHash != null) tags.add(listOf("x", xHash))
    // Se l'URL non è interpretabile il tag non si mette. Non è un caso che capita
    // — il server di default è una costante e l'utente può sceglierne uno solo
    // https — e se succede la richiesta fallisce comunque: meglio nessun token
    // che un token senza binding.
    hostBlossom(serverUrl)?.let { tags.add(listOf("server", it)) }
    tags.add(listOf("expiration", (nowSec + BLOSSOM_AUTH_DURATA_SEC).toString()))
    return tags
}

/**
 * Il dominio nudo di un server Blossom, per il tag `server` di BUD-11.
 *
 * BUD-11: "the value MUST be a lowercase domain name only (e.g. `cdn.example.com`),
 * not a full URL". La porta resta attaccata quando c'è, perché il server
 * confronta con `new URL(request.url).host`: in sviluppo il client chiama
 * `http://localhost:8788/blossom` e il server si vede arrivare `localhost:8788`.
 * Confrontando la sola hostname, un token emesso per `localhost:9999` varrebbe
 * anche qui.
 *
 * `null` quando non c'è un host: schema assente, stringa vuota, URL malformato.
 */
fun hostBlossom(serverUrl: String?): String? {
    if (serverUrl.isNullOrBlank()) return null
    return runCatching {
        val uri = URI(serverUrl.trim())
        val host = uri.host ?: return@runCatching null
        if (uri.port != -1) "$host:${uri.port}" else host
    }.getOrNull()?.lowercase()
}
