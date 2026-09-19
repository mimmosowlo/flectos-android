package com.flectos.data.repository

import android.util.Base64
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.MyName
import com.flectos.domain.model.MyNamesResult
import com.flectos.domain.model.NameBody
import com.flectos.domain.model.NostrEvent
import com.flectos.domain.model.RenewBody
import com.flectos.domain.model.RenewResult
import com.flectos.domain.model.ReserveBody
import com.flectos.domain.model.ReserveResult
import com.flectos.domain.model.RestoreResult
import com.flectos.domain.model.RevokeBody
import com.flectos.domain.model.RevokeResult
import com.flectos.domain.model.StatusResult
import com.flectos.domain.model.Tier
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import com.flectos.R
import com.flectos.data.remote.CodiciApi
import dagger.hilt.android.qualifiers.ApplicationContext

/** Errore applicativo del servizio NIP-05 (porta il messaggio del server). */
class Nip05Exception(message: String, val code: Int? = null) : Exception(message)

/**
 * Client del servizio NIP-05 @flectos.com (Cloudflare Pages Functions, in prod).
 * Rispecchia il client web `nip05Register.ts`. Le richieste firmate riusano
 * `Nip17.createNip98AuthEventAny` → NIP-98 con qualsiasi signer (locale/Amber/
 * NIP-46). Il body firmato è IDENTICO al body inviato (serializzato una volta,
 * di cui si hasha il `payload`). Vedi `App android/PROGETTO-NIP05-ANDROID.md`.
 */
@Singleton
class Nip05Repository @Inject constructor(
    // Serve ai due messaggi di questa classe: senza `Context` non c'e' modo di
    // risolverli, e una frase risolta qui resta nella lingua sbagliata.
    @ApplicationContext private val context: android.content.Context,
    private val okHttpClient: OkHttpClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val gson: Gson,
) {
    private val jsonMedia = "application/json".toMediaTypeOrNull()

    // sha256 del body VUOTO: le GET firmate (lista nomi) non hanno body ma il
    // server richiede comunque il tag `payload`. Precalcolato una volta.
    private val emptyPayloadHash = sha256Hex(ByteArray(0))

    // --- Endpoint pubblici (non firmati) -------------------------------------

    /**
     * Pubkey hex se il nome è ATTIVO (occupato), null se libero. Best-effort:
     * una prenotazione `pending` altrui non compare qui — la verità è reserve().
     */
    suspend fun lookupActiveName(name: String): String? = withContext(Dispatchers.IO) {
        val n = enc(name)
        val request = Request.Builder()
            .url("$BASE/.well-known/nostr.json?name=$n")
            .header("Accept", "application/json")
            .get().build()
        runCatching {
            okHttpClient.newCall(request).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val body = res.body?.string() ?: return@use null
                val names = JsonParser.parseString(body).asJsonObject.getAsJsonObject("names")
                names?.get(name)?.takeIf { it.isJsonPrimitive }?.asString
            }
        }.getOrNull()
    }

    /** Stato corrente di un nome (per il polling post-invoice). */
    suspend fun getStatus(name: String): StatusResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$BASE/api/nip05/status?name=${enc(name)}")
            .header("Accept", "application/json")
            .get().build()
        execute(request, StatusResult::class.java)
    }

    // --- Endpoint firmati NIP-98 ---------------------------------------------

    /** Prenota un nome → entry `pending` con invoice da pagare. */
    suspend fun reserve(name: String, tier: Tier): ReserveResult = withContext(Dispatchers.IO) {
        val pubkey = keyManager.getPublicKeyHex()
            ?: throw Nip05Exception(context.getString(R.string.nip05_error_no_identity))
        signedPost(
            "/api/nip05/reserve",
            ReserveBody(name = name, pubkeyHex = pubkey, tier = tier),
            ReserveResult::class.java,
        )
    }

    /**
     * Elenca i nomi del titolare loggato. Firma NIP-98 su GET (body vuoto): la
     * pubkey è ricavata dalla FIRMA (no reverse-enumeration via query param).
     */
    suspend fun listMyNames(): List<MyName> = withContext(Dispatchers.IO) {
        val url = "$BASE/api/nip05/names"
        val authEvent = nip17.createNip98AuthEventAny(url, "GET", emptyPayloadHash)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", authHeader(authEvent))
            .get().build()
        execute(request, MyNamesResult::class.java).names
    }

    /** Rinnova un nome posseduto → invoice (stessa shape di reserve). */
    suspend fun renew(name: String, tier: Tier): RenewResult = withContext(Dispatchers.IO) {
        signedPost("/api/nip05/renew", RenewBody(name, tier), RenewResult::class.java)
    }

    /** Revoca un nome posseduto (status → revoked, mai DELETE). Idempotente. */
    suspend fun revoke(name: String, reason: String? = null): RevokeResult =
        withContext(Dispatchers.IO) {
            signedPost("/api/nip05/revoke", RevokeBody(name, reason), RevokeResult::class.java)
        }

    /** Ripristina (gratis) un nome revocato entro la finestra di reclaim. */
    suspend fun restore(name: String): RestoreResult = withContext(Dispatchers.IO) {
        signedPost("/api/nip05/restore", NameBody(name), RestoreResult::class.java)
    }

    // --- Interni --------------------------------------------------------------

    private suspend fun <T> signedPost(path: String, bodyObj: Any, type: Class<T>): T {
        val url = BASE + path
        // Il body firmato DEVE essere identico al body inviato: serializzato una
        // volta sola, se ne hasha la stringa per il tag `payload`.
        val body = gson.toJson(bodyObj)
        val payloadHash = sha256Hex(body.toByteArray(Charsets.UTF_8))
        val authEvent = nip17.createNip98AuthEventAny(url, "POST", payloadHash)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", authHeader(authEvent))
            .post(body.toRequestBody(jsonMedia))
            .build()
        return execute(request, type)
    }

    private fun <T> execute(request: Request, type: Class<T>): T {
        okHttpClient.newCall(request).execute().use { res ->
            val raw = res.body?.string()
            if (!res.isSuccessful) {
                throw Nip05Exception(serverError(raw) ?: context.getString(R.string.nip05_error_http, res.code), res.code)
            }
            if (raw.isNullOrBlank()) {
                throw Nip05Exception(context.getString(R.string.nip05_error_empty_response, res.code), res.code)
            }
            return gson.fromJson(raw, type)
        }
    }

    /**
     * Il motivo mandato dal server, tradotto.
     *
     * Era `message ?: error`: il campo `message` non esiste piu' — l'API manda
     * un CODICE e la frase vive nel dizionario dell'app, cosi' un utente
     * inglese non legge piu' una frase italiana composta dal server. Vedi
     * `CodiciApi`.
     */
    private fun serverError(raw: String?): String? = CodiciApi.messaggio(context, raw)

    private fun authHeader(authEvent: NostrEvent): String {
        val json = gson.toJson(authEvent)
        val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "Nostr $b64"
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val BASE = "https://flectos.com"
    }
}
