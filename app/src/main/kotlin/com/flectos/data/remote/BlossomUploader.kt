package com.flectos.data.remote

import android.util.Base64
import com.flectos.domain.crypto.MediaCrypto
import com.flectos.domain.crypto.Nip17
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Upload/Download di blob su un server Blossom (BUD-01/02). Usato per i MEDIA
 * CIFRATI: i server NIP-96 processano i media e rifiutano il ciphertext
 * octet-stream (nostr.build 500, nostrcheck.me 400), Blossom memorizza blob
 * opachi indirizzati per SHA-256. Auth: evento kind:24242 firmato dal signer.
 */
@Singleton
class BlossomUploader @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val nip17: Nip17,
    private val mediaCrypto: MediaCrypto
) {
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    companion object {
        // Allineato a RelayRepository.DEFAULT_BLOSSOM_SERVER e al sito: il Blossom di
        // Flectos. Un server di terzi non conosce l'utente e rifiuta l'upload.
        const val DEFAULT_SERVER = "https://flectos.com/blossom"
    }

    /** Carica il ciphertext (PUT <server>/upload) e restituisce l'URL https del blob. */
    suspend fun upload(cipherBytes: ByteArray, serverUrl: String = DEFAULT_SERVER): String =
        withContext(Dispatchers.IO) {
            val xHash = mediaCrypto.sha256Hex(cipherBytes)
            val authEvent = nip17.createBlossomAuthEventAny(xHash)
            val authB64 = Base64.encodeToString(gson.toJson(authEvent).toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val endpoint = serverUrl.trimEnd('/') + "/upload"

            val reqBody = cipherBytes.toRequestBody("application/octet-stream".toMediaTypeOrNull())
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Nostr $authB64")
                .put(reqBody)
                .build()

            val response = okHttpClient.newCall(request).execute()
            if (!response.isSuccessful) {
                val body = response.body?.string()?.take(200) ?: ""
                throw Exception("Upload Blossom fallito: ${response.code} — $body")
            }
            val bodyStr = response.body?.string()
                ?: throw Exception("Risposta Blossom vuota dopo HTTP ${response.code}")
            // BUD-02: blob descriptor { url, sha256, size, type, ... }
            val url = JSONObject(bodyStr).optString("url")
            if (!isValidUrl(url)) throw Exception("Risposta Blossom senza URL valido: ${bodyStr.take(200)}")
            url
        }

    /** Scarica il ciphertext dal blob URL. Nessun referrer (non leaka l'origine chat). */
    suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Referrer-Policy", "no-referrer")
            .get()
            .build()
        val response = okHttpClient.newCall(request).execute()
        if (!response.isSuccessful) throw Exception("Download media fallito: ${response.code}")
        response.body?.bytes() ?: throw Exception("Corpo download vuoto")
    }

    private fun isValidUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try { URI(url).scheme == "https" } catch (_: Exception) { false }
    }
}
