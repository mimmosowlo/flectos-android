package com.flectos.data.remote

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

// NIP-05 local-part: solo caratteri ASCII safe per evitare URL malformate e
// payload che potrebbero confondere il server. La spec dice "case insensitive".
private val NIP05_NAME_REGEX = Regex("^[a-zA-Z0-9._-]+$")

// Domain regex minimale (no path, no port, no schema): blocca tentativi di
// iniettare URL completi nel campo nip05 del kind:0.
private val NIP05_DOMAIN_REGEX = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$")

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
class Nip05Verifier @Inject constructor() {

    private val client = OkHttpClient.Builder()
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /**
     * @return true  se il server conferma la mappatura name → pubkey;
     *         false se il server ha RISPOSTO e la mappatura non regge (formato
     *               invalido, HTTP non-200, JSON malformato, name assente,
     *               pubkey diversa) — cioè un esito definitivo;
     *         null  se non è stato possibile verificare ORA (rete assente, DNS
     *               giù, timeout). NON è un fallimento della verifica.
     *
     * La distinzione è il punto. Prima un errore di rete tornava `false` come un
     * NIP-05 davvero falso, e il chiamante lo scriveva in cache per 24 ore: un
     * contatto legittimo compariva come non verificato per un giorno intero dopo
     * un singolo momento di rete assente. Su mobile è la norma, non un caso limite.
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
                    Log.d(TAG, "$nip05: HTTP ${response.code}")
                    return@use false
                }
                val body = response.body ?: return@use false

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
                val body = response.body ?: return@use null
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

    private fun parse(nip05: String): Parsed? {
        val trimmed = nip05.trim()
        val at = trimmed.indexOf('@')
        if (at <= 0 || at == trimmed.length - 1) return null
        // NIP-05: il local-part e il dominio sono case-insensitive. Normalizziamo a
        // lowercase così la query `?name=` e il match della chiave in "names"
        // combaciano coi server che listano i nomi in minuscolo (convenzione della spec).
        val name = trimmed.substring(0, at).lowercase()
        val domain = trimmed.substring(at + 1).lowercase()
        if (!NIP05_NAME_REGEX.matches(name)) return null
        if (!NIP05_DOMAIN_REGEX.matches(domain)) return null
        return Parsed(name, domain)
    }
}
