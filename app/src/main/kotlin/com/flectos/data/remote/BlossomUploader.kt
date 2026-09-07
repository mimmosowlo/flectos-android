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

        /**
         * Tetto per un singolo media scaricato in memoria. Generoso rispetto a
         * ciò che l'app carica davvero e comunque lontano dall'esaurire l'heap
         * di un dispositivo moderno. Senza, `body.bytes()` leggeva qualunque
         * cosa l'host indicato dal mittente decidesse di mandare.
         */
        const val MAX_MEDIA_BYTES: Long = 100L * 1024 * 1024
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
    /**
     * Scarica il ciphertext di un media.
     *
     * L'URL arriva dal `content` di un rumor, cioè da chi ha mandato il
     * messaggio: input non fidato. Mancavano due cose.
     *
     * 1. Il controllo dello schema. `isValidUrl` esisteva in questa stessa
     *    classe e veniva applicato solo alle RISPOSTE dell'upload, non a
     *    questo. Un `file://` o un `content://` qui sono una lettura locale
     *    fatta fare all'app; un http:// in chiaro è un downgrade.
     * 2. Un tetto ai byte. `body.bytes()` carica tutto in memoria: un file da
     *    qualche GB serviva un OutOfMemoryError, che il chiamante in ChatScreen
     *    NON cattura (prende `Exception`, e OOM è un `Error`). Un tap su un
     *    allegato dall'aria normale bastava a far sparire l'app.
     *
     * Resta vero che scaricare rivela il proprio IP all'host indicato dal
     * mittente: per questo il download parte solo su consenso esplicito.
     */
    suspend fun download(url: String, maxBytes: Long = MAX_MEDIA_BYTES): ByteArray = withContext(Dispatchers.IO) {
        if (!isValidUrl(url)) throw Exception("URL media non valido o non https")
        val request = Request.Builder()
            .url(url)
            .header("Referrer-Policy", "no-referrer")
            .get()
            .build()
        val response = okHttpClient.newCall(request).execute()
        response.use { r ->
            if (!r.isSuccessful) throw Exception("Download media fallito: ${r.code}")
            val body = r.body ?: throw Exception("Corpo download vuoto")
            // Fast-reject sulla lunghezza dichiarata, quando c'è.
            if (body.contentLength() > maxBytes) {
                throw Exception("Media troppo grande (${body.contentLength()} byte)")
            }
            // E comunque tetto sullo STREAM: la lunghezza dichiarata può mancare
            // (chunked) o essere una bugia.
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var totale = 0L
            body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    totale += n
                    if (totale > maxBytes) throw Exception("Media troppo grande (oltre $maxBytes byte)")
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        }
    }

    private fun isValidUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try { URI(url).scheme == "https" } catch (_: Exception) { false }
    }
}
