package com.flectos.domain.crypto

import android.net.Uri
import com.google.gson.annotations.SerializedName

data class Nip46Request(
    @SerializedName("id")     val id: String,
    @SerializedName("method") val method: String,
    @SerializedName("params") val params: List<String>
)

data class Nip46Response(
    @SerializedName("id")     val id: String,
    @SerializedName("result") val result: String?,
    @SerializedName("error")  val error: String?
)

data class BunkerUri(
    val pubkey: String,
    val relay: String,
    val secret: String?
) {
    companion object {
        fun parse(input: String): BunkerUri? = runCatching {
            val trimmed = input.trim()
            if (!trimmed.startsWith("bunker://")) return null
            val uri = Uri.parse(trimmed)
            val pubkey = uri.host?.lowercase() ?: return null
            if (!pubkey.matches(Regex("^[0-9a-f]{64}$"))) return null
            // Solo wss:// (audit 2026-12-05, A-SEC-10): sul canale del bunker passano
            // le richieste di firma, e in chiaro chiunque sulla rete le vedrebbe.
            val relay = uri.getQueryParameter("relay")?.takeIf { it.startsWith("wss://", ignoreCase = true) } ?: return null
            BunkerUri(pubkey = pubkey, relay = relay, secret = uri.getQueryParameter("secret"))
        }.getOrNull()
    }
}
