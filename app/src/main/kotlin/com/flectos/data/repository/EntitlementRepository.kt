package com.flectos.data.repository

import android.util.Base64
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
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

// ─── Modelli (rispecchiano entitlementClient.ts del web) ──────────────────────

data class EntitlementQuota(val bytes: Long? = null, val retentionSec: Long? = null)

data class EntitlementTier(
    val id: String,
    val priceSat: Long = 0,
    val durationSec: Long? = null, // null = a vita
    val quota: EntitlementQuota? = null,
)

data class EntitlementPayment(
    val provider: String? = null,
    val bolt11: String? = null,
    val amount_sat: Long? = null,
    val payment_hash: String? = null,
)

data class EntitlementReserveResult(
    val service: String = "",
    val tier: String = "",
    val status: String = "", // "pending" | "active"
    val paid_until: Long? = null,
    val reserved_until: Long? = null,
    val payment: EntitlementPayment? = null,
)

data class EntitlementStatus(
    val service: String = "",
    val active: Boolean = false,
    val tier: String? = null,
    val paid_until: Long? = null,
    val in_grace: Boolean = false,
    val row_status: String? = null,
    val reserved_until: Long? = null,
)

private data class TiersResponse(val service: String? = null, val tiers: List<EntitlementTier> = emptyList())

class EntitlementException(message: String, val code: Int? = null) : Exception(message)

/**
 * Client degli endpoint entitlement (Fase 0) @flectos.com. Stesso schema di
 * [Nip05Repository]: catalogo pubblico non firmato, azioni firmate NIP-98
 * (kind:27235) via [Nip17.createNip98AuthEventAny] (locale/Amber/NIP-46). Il body
 * firmato è IDENTICO a quello inviato (serializzato una volta, di cui si hasha il
 * payload). La pubkey è ricavata dalla firma, non dal body.
 */
@Singleton
class EntitlementRepository @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val gson: Gson,
) {
    private val jsonMedia = "application/json".toMediaTypeOrNull()

    /** Catalogo pubblico dei tier di un servizio (prezzi/durate/quota). */
    suspend fun fetchCatalog(service: String): List<EntitlementTier> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$BASE/api/entitlement/tiers?service=${enc(service)}")
            .header("Accept", "application/json").get().build()
        okHttpClient.newCall(req).execute().use { res ->
            val raw = res.body?.string()
            if (!res.isSuccessful || raw.isNullOrBlank())
                throw EntitlementException("Catalogo non disponibile (HTTP ${res.code})", res.code)
            gson.fromJson(raw, TiersResponse::class.java).tiers
        }
    }

    /** Stato dell'entitlement della pubkey firmante (per il polling post-invoice). */
    suspend fun status(service: String): EntitlementStatus =
        signedPost("/api/entitlement/status", mapOf("service" to service), EntitlementStatus::class.java)

    /** Riserva un tier → invoice bolt11 (o attivo subito se free). */
    suspend fun reserve(service: String, tier: String): EntitlementReserveResult =
        signedPost("/api/entitlement/reserve", mapOf("service" to service, "tier" to tier), EntitlementReserveResult::class.java)

    /** Rinnova/estende un entitlement attivo o in grace (anche cambio tier). */
    suspend fun renew(service: String, tier: String): EntitlementReserveResult =
        signedPost("/api/entitlement/renew", mapOf("service" to service, "tier" to tier), EntitlementReserveResult::class.java)

    /** reserve; se il server risponde 409 (già attivo) ripiega su renew. */
    suspend fun reserveOrRenew(service: String, tier: String): EntitlementReserveResult =
        try {
            reserve(service, tier)
        } catch (e: EntitlementException) {
            if (e.code == 409) renew(service, tier) else throw e
        }

    // --- Interni --------------------------------------------------------------

    private suspend fun <T> signedPost(path: String, bodyObj: Any, type: Class<T>): T =
        withContext(Dispatchers.IO) {
            keyManager.getPublicKeyHex() ?: throw EntitlementException("Nessuna identità: effettua il login.")
            val url = BASE + path
            val body = gson.toJson(bodyObj)
            val payloadHash = sha256Hex(body.toByteArray(Charsets.UTF_8))
            val authEvent = nip17.createNip98AuthEventAny(url, "POST", payloadHash)
            val req = Request.Builder()
                .url(url)
                .header("Authorization", authHeader(authEvent))
                .post(body.toRequestBody(jsonMedia))
                .build()
            okHttpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string()
                if (!res.isSuccessful) throw EntitlementException(serverError(raw) ?: "Errore ${res.code}", res.code)
                if (raw.isNullOrBlank()) throw EntitlementException("Risposta server vuota (HTTP ${res.code})", res.code)
                gson.fromJson(raw, type)
            }
        }

    private fun serverError(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val o = JsonParser.parseString(raw).asJsonObject
            (o.get("message") ?: o.get("error"))?.asString
        }.getOrNull()
    }

    private fun authHeader(authEvent: NostrEvent): String {
        val json = gson.toJson(authEvent)
        val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "Nostr $b64"
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val BASE = "https://flectos.com"
    }
}
