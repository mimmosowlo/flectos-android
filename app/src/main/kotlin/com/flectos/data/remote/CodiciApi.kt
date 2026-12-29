package com.flectos.data.remote

import android.content.Context
import com.flectos.R
import com.google.gson.JsonParser

/**
 * I codici d'errore dell'API di flectos.com, tradotti.
 *
 * Il server risponde `{"error": "<CODICE>", "dettaglio": "<valore>"}` e non piu'
 * una frase: la lingua la sceglie chi legge. Qui il codice diventa la stringa
 * che l'utente vede, nella lingua dell'app.
 *
 * PERCHE' UNA MAPPA E NON `getIdentifier`. Risolvere `"api_" + codice` a runtime
 * sarebbe una riga sola e funzionerebbe in debug. In release
 * `optimizeReleaseResources` accorcia i nomi delle risorse e `getIdentifier`
 * tornerebbe 0 — cioe' il difetto comparirebbe SOLO nell'APK che si pubblica.
 * Con la mappa il riferimento e' un `R.string.` vero: il compilatore lo lega, e
 * lo shrinker sa che la risorsa serve.
 *
 * PERCHE' NON UN `enum`. L'elenco e' il CONTRATTO del server, non il nostro: il
 * server puo' aggiungere un codice prima che l'app lo conosca. Una mappa
 * risponde `null` a un codice nuovo e il chiamante mostra comunque qualcosa; un
 * `enum` con `valueOf` lancerebbe.
 *
 * Il gemello e' `src/lib/api/errori.ts` nel repo del sito, e le frasi sono le
 * stesse alla lettera: un utente che apre il sito e l'app deve leggere la
 * stessa cosa per lo stesso errore. Quando il sito aggiunge un codice, qui
 * servono due righe — la stringa e la voce di questa mappa — e finche' non ci
 * sono l'app mostra il codice grezzo invece di una frase inventata.
 */
object CodiciApi {

    private val RISORSA: Map<String, Int> = mapOf(
        "ACCOUNT_CONFIRM_REQUIRED" to R.string.api_account_confirm_required,
        "ACCOUNT_CONFIRM_WARNING" to R.string.api_account_confirm_warning,
        "ACCOUNT_EXPORT_NOTE_BLOBS" to R.string.api_account_export_note_blobs,
        "ACCOUNT_EXPORT_NOTE_INBOX" to R.string.api_account_export_note_inbox,
        "ACCOUNT_EXPORT_NOTE_MESSAGES" to R.string.api_account_export_note_messages,
        "ACCOUNT_EXPORT_NOTE_PUSH" to R.string.api_account_export_note_push,
        "ACCOUNT_EXPORT_RATE_LIMITED" to R.string.api_account_export_rate_limited,
        "ACCOUNT_NOTE_BLOBS_SHARED" to R.string.api_account_note_blobs_shared,
        "ACCOUNT_NOTE_INBOX_EXPIRY" to R.string.api_account_note_inbox_expiry,
        "ACCOUNT_NOTE_NIP05_REVOKED" to R.string.api_account_note_nip05_revoked,
        "AUTH_BAD_KIND" to R.string.api_auth_bad_kind,
        "AUTH_BAD_SIGNATURE" to R.string.api_auth_bad_signature,
        "AUTH_EVENT_UNDECODABLE" to R.string.api_auth_event_undecodable,
        "AUTH_MALFORMED" to R.string.api_auth_malformed,
        "AUTH_METHOD_MISMATCH" to R.string.api_auth_method_mismatch,
        "AUTH_MISSING_HEADER" to R.string.api_auth_missing_header,
        "AUTH_PAYLOAD_MISMATCH" to R.string.api_auth_payload_mismatch,
        "AUTH_PUBKEY_MISMATCH" to R.string.api_auth_pubkey_mismatch,
        "AUTH_REPLAY" to R.string.api_auth_replay,
        "AUTH_STALE" to R.string.api_auth_stale,
        "AUTH_URL_MISMATCH" to R.string.api_auth_url_mismatch,
        "BLOSSOM_AUTH_BAD_KIND" to R.string.api_blossom_auth_bad_kind,
        "BLOSSOM_AUTH_BAD_SIGNATURE" to R.string.api_blossom_auth_bad_signature,
        "BLOSSOM_AUTH_BLOB_MISMATCH" to R.string.api_blossom_auth_blob_mismatch,
        "BLOSSOM_AUTH_EVENT_UNDECODABLE" to R.string.api_blossom_auth_event_undecodable,
        "BLOSSOM_AUTH_EXPIRATION_TOO_FAR" to R.string.api_blossom_auth_expiration_too_far,
        "BLOSSOM_AUTH_EXPIRED" to R.string.api_blossom_auth_expired,
        "BLOSSOM_AUTH_MALFORMED" to R.string.api_blossom_auth_malformed,
        "BLOSSOM_AUTH_MISSING_EXPIRATION" to R.string.api_blossom_auth_missing_expiration,
        "BLOSSOM_AUTH_MISSING_HEADER" to R.string.api_blossom_auth_missing_header,
        "BLOSSOM_AUTH_SERVER_MISMATCH" to R.string.api_blossom_auth_server_mismatch,
        "BLOSSOM_AUTH_VERB_MISMATCH" to R.string.api_blossom_auth_verb_mismatch,
        "BLOSSOM_FREE_TIER_FULL" to R.string.api_blossom_free_tier_full,
        "BLOSSOM_UPLOAD_RATE_LIMITED" to R.string.api_blossom_upload_rate_limited,
        "ENTITLEMENT_ALREADY_ACTIVE" to R.string.api_entitlement_already_active,
        "ENTITLEMENT_NOT_FOUND" to R.string.api_entitlement_not_found,
        "ENTITLEMENT_NOT_RENEWABLE_FREE" to R.string.api_entitlement_not_renewable_free,
        "ENTITLEMENT_SERVICE_INVALID" to R.string.api_entitlement_service_invalid,
        "ENTITLEMENT_STATUS_NOT_RENEWABLE" to R.string.api_entitlement_status_not_renewable,
        "ENTITLEMENT_TIER_INVALID" to R.string.api_entitlement_tier_invalid,
        "NIP05_ADMIN_ONLY" to R.string.api_nip05_admin_only,
        "NIP05_NAME_CHARSET" to R.string.api_nip05_name_charset,
        "NIP05_NAME_EMPTY" to R.string.api_nip05_name_empty,
        "NIP05_NAME_NOT_FOUND" to R.string.api_nip05_name_not_found,
        "NIP05_NAME_RESERVED" to R.string.api_nip05_name_reserved,
        "NIP05_NAME_TAKEN" to R.string.api_nip05_name_taken,
        "NIP05_NAME_TOO_LONG" to R.string.api_nip05_name_too_long,
        "NIP05_NAME_TOO_SHORT" to R.string.api_nip05_name_too_short,
        "NIP05_NOT_RENEWABLE_LIFETIME" to R.string.api_nip05_not_renewable_lifetime,
        "NIP05_NOT_REVOKED" to R.string.api_nip05_not_revoked,
        "NIP05_PUBKEY_INVALID" to R.string.api_nip05_pubkey_invalid,
        "NIP05_RECLAIM_EXPIRED" to R.string.api_nip05_reclaim_expired,
        "NIP05_RENEW_NOT_OWNER" to R.string.api_nip05_renew_not_owner,
        "NIP05_RESERVE_RATE_LIMITED" to R.string.api_nip05_reserve_rate_limited,
        "NIP05_RESTORE_NOT_OWNER" to R.string.api_nip05_restore_not_owner,
        "NIP05_REVOKE_NOT_OWNER" to R.string.api_nip05_revoke_not_owner,
        "NIP05_STATUS_NOT_RENEWABLE" to R.string.api_nip05_status_not_renewable,
        "NIP05_TIER_INVALID" to R.string.api_nip05_tier_invalid,
        "NIP05_TOO_MANY_PENDING" to R.string.api_nip05_too_many_pending,
        "INVOICE_CREATION_PAUSED" to R.string.api_invoice_creation_paused,
        "PAY_TIER_NOT_PURCHASABLE" to R.string.api_pay_tier_not_purchasable,
        "PAY_UNAVAILABLE" to R.string.api_pay_unavailable,
        "PUSH_SUBSCRIPTION_INVALID" to R.string.api_push_subscription_invalid,
        "REQUEST_BODY_INVALID" to R.string.api_request_body_invalid,
        "REQUEST_ENDPOINT_REQUIRED" to R.string.api_request_endpoint_required,
        "REQUEST_NAME_AND_PUBKEY_REQUIRED" to R.string.api_request_name_and_pubkey_required,
        "REQUEST_NAME_REQUIRED" to R.string.api_request_name_required,
        "TURN_CREDENTIALS_RATE_LIMITED" to R.string.api_turn_credentials_rate_limited,
        "PUSH_REGISTER_RATE_LIMITED" to R.string.api_push_register_rate_limited,
        "ACCOUNT_DELETE_RATE_LIMITED" to R.string.api_account_delete_rate_limited,
    )

    /** La risorsa di un codice, o `null` se il codice non e' fra quelli noti. */
    fun risorsa(codice: String): Int? = RISORSA[codice]

    /**
     * I codici che l'app sa tradurre.
     *
     * Esposto per il test che confronta questa mappa con le stringhe `api_*`
     * del dizionario: senza, si puo' aggiungere una stringa e dimenticare la
     * riga di mappa (la frase esisterebbe e non verrebbe mai usata) o il
     * contrario (una riga che punta a una risorsa cancellata non compila, ma
     * una mappa che copre meno stringhe di quante ce ne sono non se ne accorge
     * nessuno).
     */
    val codici: Set<String> get() = RISORSA.keys

    /**
     * La frase da mostrare per un corpo d'errore dell'API.
     *
     * `null` quando il corpo non e' un JSON con un `error`: il chiamante ha
     * gia' un ripiego (lo stato HTTP) e non gliene si impone un altro.
     *
     * Un codice SCONOSCIUTO non diventa una frase generica: si mostra com'e'.
     * E' la stessa scelta del sito, e la ragione e' che un codice che il client
     * non conosce e' un difetto vero — l'unico modo di accorgersene e' che
     * arrivi sotto gli occhi di qualcuno invece di essere cancellato da un
     * «si e' verificato un errore».
     */
    data class ApiErrorCode(
        val code: String,
        val resId: Int?,
        val detail: String?,
    )

    /**
     * Estrae codice e dettaglio opzionale da un corpo JSON `{"error":"...","dettaglio":"..."}`
     * senza richiedere un `Context`, così i ViewModel e i test JVM possono mappare gli errori.
     */
    fun estrai(corpo: String?): ApiErrorCode? {
        if (corpo.isNullOrBlank()) return null
        val (codice, dettaglio) = runCatching {
            val o = JsonParser.parseString(corpo).asJsonObject
            o.get("error")?.asString to o.get("dettaglio")?.asString
        }.getOrNull() ?: return null
        if (codice.isNullOrBlank()) return null
        return ApiErrorCode(
            code = codice,
            resId = risorsa(codice),
            detail = dettaglio?.takeIf { it.isNotBlank() },
        )
    }

    fun messaggio(context: Context, corpo: String?): String? {
        val parsed = estrai(corpo) ?: return null
        val res = parsed.resId ?: return parsed.code
        // `getString(res, dettaglio)` su una frase SENZA segnaposto ignora
        // l'argomento: non serve sapere quali codici ne hanno uno.
        return if (parsed.detail == null) context.getString(res)
        else context.getString(res, parsed.detail)
    }
}
