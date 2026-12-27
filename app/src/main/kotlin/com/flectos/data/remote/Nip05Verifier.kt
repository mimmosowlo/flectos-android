package com.flectos.data.remote

import com.flectos.domain.contact.parseNip05Address
import android.util.Log
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "Nip05"

private const val MAX_RESPONSE_BYTES = 64 * 1024L
private const val TIMEOUT_SECONDS = 5L

/**
 * Verifica un identificativo NIP-05 contro la pubkey hex dichiarata.
 *
 * Si veda https://github.com/nostr-protocol/nips/blob/master/05.md. La verifica
 * richiede `https://{domain}/.well-known/nostr.json?name={local}` (HTTPS
 * obbligatorio: forzato anche da NetworkSecurityConfig, qui replichiamo il
 * check come difesa in profondità). I redirect sono vietati dalla spec.
 *
 * Singleton perché istanzia un proprio OkHttpClient con timeout dedicati:
 * non vogliamo che un server NIP-05 lento blocchi il pool principale.
 */
@Singleton
class Nip05Verifier internal constructor(
    dns: okhttp3.Dns = PublicIpDns,
) {
    @Inject
    constructor() : this(PublicIpDns)

    private val client = OkHttpClient.Builder()
        .dns(dns)
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /**
     * @return true  se il server conferma la mappatura name → pubkey;
     *         false se il server ha RISPOSTO e la mappatura non regge (formato
     *               invalido, 4xx "definitivo" come 404/403/400/410, JSON
     *               malformato, name assente, pubkey diversa) — un esito definitivo;
     *         null  se non è stato possibile verificare ORA: 5xx, 429 (rate-limited),
     *               rete assente, DNS giù, timeout, CORS. NON è un fallimento
     *               della verifica.
     *
     * La distinzione fra "esito definitivo" e "non verificabile ora" è il punto.
     * Un singolo 503 o 429 (server momentaneamente sovraccarico) NON dice che il
     * name non è di quella pubkey: scriverlo come `false` marcherebbe un contatto
     * legittimo come "non verificato" per la durata del TTL negativo (1h) — finestra
     * esattamente sbagliata per recuperare. Con `null` lo stato `nip05Verified`
     * resta invariato e il prossimo verifyNip05IfNeeded lo ritenta.
     *
     * Su mobile il caso "rete assente un attimo" è la norma, non un'eccezione:
     * tutti i path "non verificabile" vanno a null. I 4xx "classici" (404/403/400/410)
     * restano `false` perché sono verdetti — il name non c'è, o la richiesta è
     * malformata, e riprovare non cambierà la risposta.
     *
     * Non solleva mai eccezioni.
     */
    suspend fun verify(nip05: String, pubkeyHex: String): Boolean? = withContext(Dispatchers.IO) {
        val parsed = parse(nip05) ?: return@withContext false
        if (!pubkeyHex.matches(Regex("^[0-9a-fA-F]{64}$"))) return@withContext false

        val url = "https://${parsed.domain}/.well-known/nostr.json?name=${parsed.name}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    // Distingui "il server ha detto no" (false, definitivo) da
                    // "il server è temporaneamente fuori uso" (null, da ritentare).
                    // 429 = rate-limited; 5xx = errore server. Gli altri non-2xx
                    // (404, 403, 400, 410) sono verdetti sul name.
                    if (response.code == 429 || response.code >= 500) {
                        Log.d(TAG, "$nip05: HTTP ${response.code} (non verificabile ora)")
                        return@use null
                    }
                    Log.d(TAG, "$nip05: HTTP ${response.code} (esito negativo definitivo)")
                    return@use false
                }
                val body = response.body

                // Limite hard sulla taglia per evitare che un server malevolo
                // riempia memoria con una risposta multi-MB.
                if (body.contentLength() > MAX_RESPONSE_BYTES) {
                    Log.w(TAG, "$nip05: body troppo grande (${body.contentLength()})")
                    return@use false
                }
                val source = body.source()
                source.request(MAX_RESPONSE_BYTES + 1)
                if (source.buffer.size > MAX_RESPONSE_BYTES) {
                    Log.w(TAG, "$nip05: body supera $MAX_RESPONSE_BYTES byte")
                    return@use false
                }
                val text = source.readUtf8()

                val json = JsonParser.parseString(text).asJsonObject
                val names = json["names"]?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return@use false
                val claimed = extractName(names, parsed.name)
                    ?: return@use false
                claimed.equals(pubkeyHex, ignoreCase = true)
            }
        } catch (e: java.io.IOException) {
            // Rete assente, DNS giù, timeout, TLS non negoziabile: il server non ha
            // detto nulla, quindi non sappiamo. `null` così il chiamante non incide
            // una spunta negativa che poi resterebbe in cache.
            Log.d(TAG, "$nip05: non verificabile ora (${e.javaClass.simpleName}: ${e.message})")
            null
        } catch (e: Exception) {
            // Risposta ricevuta ma inutilizzabile (JSON malformato, struttura
            // inattesa): esito definitivo, il server ha parlato.
            Log.d(TAG, "$nip05: risposta non valida (${e.javaClass.simpleName}: ${e.message})")
            false
        }
    }

    /**
     * Risolve un identificativo NIP-05 nella pubkey hex corrispondente.
     * @return la pubkey (hex lowercase, 64 char) o null se non trovata/errore.
     *         Non solleva mai eccezioni. Usato per aggiungere membri via NIP-05.
     */
    suspend fun lookup(nip05: String): String? = withContext(Dispatchers.IO) {
        val parsed = parse(nip05) ?: run {
            Log.w(TAG, "lookup: formato NIP-05 non valido: '$nip05'")
            return@withContext null
        }
        val url = "https://${parsed.domain}/.well-known/nostr.json?name=${parsed.name}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "lookup $url: HTTP ${response.code}")
                    return@use null
                }
                val body = response.body
                if (body.contentLength() > MAX_RESPONSE_BYTES) return@use null
                val source = body.source()
                source.request(MAX_RESPONSE_BYTES + 1)
                if (source.buffer.size > MAX_RESPONSE_BYTES) return@use null
                val text = source.readUtf8()

                val json = JsonParser.parseString(text).asJsonObject
                val names = json["names"]?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: run { Log.w(TAG, "lookup $url: campo 'names' assente/non oggetto"); return@use null }
                // Match case-insensitive della chiave: alcuni server rispondono con la
                // chiave nel case di registrazione, non necessariamente lowercase.
                val claimed = extractName(names, parsed.name)
                    ?: run { Log.w(TAG, "lookup $url: nome '${parsed.name}' non presente in 'names'"); return@use null }
                if (claimed.matches(Regex("^[0-9a-fA-F]{64}$"))) claimed.lowercase()
                else { Log.w(TAG, "lookup $url: pubkey non hex valida"); null }
            }
        } catch (e: Exception) {
            Log.w(TAG, "lookup ${parsed.domain} ($nip05): ${e.javaClass.simpleName} ${e.message}")
            null
        }
    }

    /** Estrae names[name] con match esatto e, in fallback, case-insensitive sulle chiavi. */
    private fun extractName(names: com.google.gson.JsonObject, name: String): String? {
        names[name]?.takeIf { !it.isJsonNull }?.let { return it.asString }
        for ((k, v) in names.entrySet()) {
            if (k.equals(name, ignoreCase = true) && !v.isJsonNull) return v.asString
        }
        return null
    }

    private data class Parsed(val name: String, val domain: String)

    // Sintassi in un punto solo, condivisa col parser dei contatti.
    private fun parse(nip05: String): Parsed? =
        parseNip05Address(nip05)?.let { Parsed(it.name, it.domain) }
}
