package com.flectos.data.repository

import com.flectos.data.remote.SignedHttpTransport
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.model.MyName
import com.flectos.domain.model.MyNamesResult
import com.flectos.domain.model.NameBody
import com.flectos.domain.model.RenewBody
import com.flectos.domain.model.RenewResult
import com.flectos.domain.model.ReserveBody
import com.flectos.domain.model.ReserveResult
import com.flectos.domain.model.RestoreResult
import com.flectos.domain.model.RevokeBody
import com.flectos.domain.model.RevokeResult
import com.flectos.domain.model.StatusResult
import com.flectos.domain.model.Tier
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import com.flectos.R
import dagger.hilt.android.qualifiers.ApplicationContext

/** Errore applicativo del servizio NIP-05 (porta il messaggio del server). */
class Nip05Exception(message: String, val code: Int? = null) : Exception(message)

/**
 * Client del servizio NIP-05 @flectos.com (Cloudflare Pages Functions, in prod).
 * Rispecchia il client web `nip05Register.ts`. Le richieste firmate riusano
 * `SignedHttpTransport` → NIP-98 con qualsiasi signer (locale/Amber/
 * NIP-46). Il body firmato è IDENTICO al body inviato (serializzato una volta,
 * di cui si hasha il `payload`). Vedi `App android/PROGETTO-NIP05-ANDROID.md`.
 */
@Singleton
class Nip05Repository @Inject constructor(
    // Identity errors remain domain errors; transport errors use the same resources.
    @ApplicationContext private val context: android.content.Context,
    private val keyManager: KeyManager,
    private val transport: SignedHttpTransport,
) {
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
        val body = transport.execute(request, JsonObject::class.java, ::Nip05Exception)
        val names = body.getAsJsonObject("names") ?: throw Nip05Exception("Malformed name lookup")
        names.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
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
        transport.get(url, MyNamesResult::class.java, ::Nip05Exception).names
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

    private suspend fun <T> signedPost(path: String, bodyObj: Any, type: Class<T>): T =
        transport.post(BASE + path, bodyObj, type, ::Nip05Exception)

    private suspend fun <T> execute(request: Request, type: Class<T>): T =
        transport.execute(request, type, ::Nip05Exception)

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    companion object {
        const val BASE = "https://flectos.com"
    }
}
