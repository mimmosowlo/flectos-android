package com.flectos.domain.model

import com.google.gson.annotations.SerializedName
import androidx.annotation.StringRes
import com.flectos.R

// Modelli e costanti del servizio NIP-05 @flectos.com. Rispecchiano il client
// web `src/lib/nostr/nip05Register.ts`. Gli endpoint (Cloudflare Pages Functions)
// sono già in produzione: l'app è un secondo client degli stessi endpoint.
// Vedi `App android/PROGETTO-NIP05-ANDROID.md`.

/** Durata della registrazione. Il `wire` è il valore inviato/atteso dal server. */
enum class Tier(
    val wire: String,
    @StringRes val labelRes: Int,
    @StringRes val hintRes: Int,
) {
    @SerializedName("1y") ONE_YEAR("1y", R.string.nip05_tier_1y, R.string.nip05_tier_1y_hint),
    @SerializedName("5y") FIVE_YEARS("5y", R.string.nip05_tier_5y, R.string.nip05_tier_5y_hint),
    @SerializedName("lifetime")
    LIFETIME("lifetime", R.string.nip05_tier_lifetime, R.string.nip05_tier_lifetime_hint);

    companion object {
        fun fromWire(w: String?): Tier? = entries.firstOrNull { it.wire == w }
    }
}

/** Stato di una entry lato server. */
enum class EntryStatus {
    @SerializedName("free") FREE,
    @SerializedName("pending") PENDING,
    @SerializedName("active") ACTIVE,
    @SerializedName("grace") GRACE,
    @SerializedName("revoked") REVOKED,
}

// --- Body delle richieste firmate (serializzati con Gson disableHtmlEscaping) --

data class ReserveBody(
    val name: String,
    @SerializedName("pubkey_hex") val pubkeyHex: String,
    val tier: Tier,
)

data class RenewBody(val name: String, val tier: Tier)

data class NameBody(val name: String)

data class RevokeBody(val name: String, val reason: String? = null)

// --- Risposte ----------------------------------------------------------------

data class ReservePayment(
    val provider: String,
    // phoenixd: invoice reale da pagare
    val bolt11: String? = null,
    @SerializedName("amount_sat") val amountSat: Long? = null,
    @SerializedName("payment_hash") val paymentHash: String? = null,
    // stub (Lightning non configurato)
    @SerializedName("invoice_id") val invoiceId: String? = null,
    val note: String? = null,
)

data class ReserveResult(
    val name: String,
    val status: EntryStatus,
    val tier: Tier,
    @SerializedName("reserved_until") val reservedUntil: Long,
    val payment: ReservePayment,
)

/** Public endpoint deliberately hides pending/grace/revoked details. Unknown wire values remain null. */
enum class PublicNameStatus {
    @SerializedName("free") FREE,
    @SerializedName("active") ACTIVE,
    @SerializedName("taken") TAKEN,
}

data class StatusResult(
    val name: String,
    val status: PublicNameStatus?,
    @SerializedName("expires_at") val expiresAt: Long? = null,
    @SerializedName("reserved_until") val reservedUntil: Long? = null,
)

/** Una entry posseduta dal titolare loggato (da `GET /api/nip05/names`). */
data class MyName(
    val name: String,
    val status: EntryStatus,
    val tier: Tier? = null,
    @SerializedName("created_at") val createdAt: Long,
    @SerializedName("expires_at") val expiresAt: Long? = null,
    @SerializedName("grace_until") val graceUntil: Long? = null,
    @SerializedName("reserved_until") val reservedUntil: Long? = null,
)

data class MyNamesResult(val pubkey: String, val names: List<MyName> = emptyList())

data class RenewResult(
    val name: String,
    val status: EntryStatus,
    val tier: Tier,
    @SerializedName("would_expire_at") val wouldExpireAt: Long? = null,
    val payment: ReservePayment,
)

data class RestoreResult(
    val name: String,
    val status: EntryStatus,
    @SerializedName("expires_at") val expiresAt: Long? = null,
)

data class RevokeResult(
    val name: String,
    val status: EntryStatus,
    val already: Boolean? = null,
)

// --- Validazione locale (feedback immediato; il server resta la verità) -------

object Nip05Names {
    /** Normalizza la local-part: trim + lowercase (come il server). */
    fun normalize(raw: String): String = raw.trim().lowercase()

    /** True se il nome (già normalizzato) è riservato. */
    fun isReserved(name: String, policy: Nip05Policy = Nip05Policy.EMBEDDED): Boolean = name in policy.reserved

    /**
     * Validazione di formato. Ritorna un messaggio d'errore oppure null se ok.
     * Non controlla i riservati: quello è isReserved() / il server (409).
     */
    fun validate(name: String, policy: Nip05Policy = Nip05Policy.EMBEDDED): Validation = when {
        name.isEmpty() -> Validation.Error(R.string.nip05_validate_required)
        name.length < policy.minLength -> Validation.Error(R.string.nip05_validate_too_short, policy.minLength)
        name.length > policy.maxLength -> Validation.Error(R.string.nip05_validate_too_long, policy.maxLength)
        !policy.matches(name) -> Validation.Error(R.string.nip05_validate_charset)
        else -> Validation.Ok
    }

    /**
     * L'esito della validazione, come riferimento a una risorsa.
     *
     * Prima era `String?` con dentro frasi italiane: le legge l'utente nel campo
     * di testo, e questo modulo non ha un `Context` per risolverle (ne' deve
     * averlo). Il conteggio dei caratteri e' un ARGOMENTO del template, non un
     * numero incollato nella frase: cambia la lingua, non il numero.
     */
    sealed interface Validation {
        data object Ok : Validation
        data class Error(@StringRes val messageRes: Int, val argomento: Int? = null) : Validation
    }
}

/** npub dell'account di servizio Flectos (mittente dei reminder; anti-phishing). */
const val FLECTOS_SERVICE_NPUB =
    "npub192jvran3a7vvsvmzlschugz75hrnup6hhxg503llwaathnaw3w4qrmz4st"
