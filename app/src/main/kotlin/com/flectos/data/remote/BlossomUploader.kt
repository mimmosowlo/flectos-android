package com.flectos.data.remote

import android.util.Base64
import com.flectos.domain.crypto.MediaCrypto
import com.flectos.domain.crypto.Nip17
import com.flectos.util.leggiCorpoConTetto
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Un upload Blossom non riuscito, con la CAUSA separata dal messaggio.
 *
 * Il messaggio è per l'utente; [status] è per il codice che deve DECIDERE. La
 * differenza conta: il Drive carica un file da GB in decine di chunk, e un guasto
 * transitorio (rete che cade, 5xx, 429) va ritentato, mentre un 402 o un 413 no —
 * ripetere la stessa richiesta darebbe lo stesso esito bruciando centinaia di MB.
 * Portare la causa nel testo del messaggio significherebbe deciderlo con una
 * `contains("402")`, cioè nel posto sbagliato.
 *
 * `status == null` significa che la richiesta non è nemmeno partita (`IOException`:
 * rete assente, DNS, timeout): è il caso più ritentabile di tutti.
 */
class BlossomUploadException(
    message: String,
    val status: Int?,
    /** Solo sul 429: secondi chiesti dal server prima di riprovare. */
    val retryAfterSec: Long? = null,
    /** Corpo grezzo (troncato) della risposta HTTP per mappare i codici API. */
    val responseBody: String? = null,
) : Exception(message)

/** Esito della verifica HEAD leggera sulla presenza di un blob remoto. */
enum class MediaAvailability { EXISTS, MISSING, UNKNOWN }

/** Download fallito con assenza definitiva del blob sul server (HTTP 404/410). */
class MediaNotFoundException(val statusCode: Int) : Exception("Media download failed: $statusCode")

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
    // Endpoint configurati manualmente dall'utente (upload/delete): consente LAN/VPN mesh,
    // ma blocca i redirect per non inoltrare Authorization: Nostr ad altri host.
    private val userEndpointClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    // Fetch verso URL potenzialmente fornite da peer (download/checkExists): DNS pubblico
    // e redirect manuali solo HTTPS (max 3 hop, validati a ogni hop da PublicIpDns).
    private val peerClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .dns(PublicIpDns)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(HttpsSafeRedirectInterceptor(maxRedirects = 3))
            .build()
    }

    companion object {
        // Allineato a RelayRepository.DEFAULT_BLOSSOM_SERVER e al sito: il Blossom di
        // Flectos. Un server di terzi non conosce l'utente e rifiuta l'upload.
        const val DEFAULT_SERVER = "https://flectos.com/blossom"
        private const val MAX_ERROR_BODY_BYTES = 64L * 1024L
        private const val MAX_UPLOAD_RESPONSE_BYTES = 256L * 1024L
        private const val MAX_RETRY_AFTER_SEC = 86_400L
        private val HEX64_RE = Regex("^[0-9a-f]{64}$")

        /**
         * Tetto per un singolo media scaricato in memoria. Generoso rispetto a
         * ciò che l'app carica davvero e comunque lontano dall'esaurire l'heap
         * di un dispositivo moderno. Senza, `body.bytes()` leggeva qualunque
         * cosa l'host indicato dal mittente decidesse di mandare.
         */
        const val MAX_MEDIA_BYTES: Long = 100L * 1024 * 1024
    }

    /** Carica il ciphertext (PUT <server>/upload) e restituisce l'URL https del blob. */
    suspend fun upload(
        cipherBytes: ByteArray,
        serverUrl: String = DEFAULT_SERVER,
        onProgress: ((Int) -> Unit)? = null,
    ): String =
        withContext(Dispatchers.IO) {
            val xHash = mediaCrypto.sha256Hex(cipherBytes)
            val authEvent = nip17.createBlossomAuthEventAny(xHash, serverUrl)
            val authB64 = Base64.encodeToString(gson.toJson(authEvent).toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val endpoint = serverUrl.trimEnd('/') + "/upload"

            val mediaType = "application/octet-stream".toMediaTypeOrNull()
            val reqBody: RequestBody = if (onProgress != null) {
                ProgressByteArrayRequestBody(cipherBytes, mediaType, onProgress)
            } else {
                cipherBytes.toRequestBody(mediaType)
            }
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Nostr $authB64")
                .put(reqBody)
                .build()

            // `execute()` può fallire SENZA risposta (rete assente, DNS, timeout):
            // è il guasto più ritentabile di tutti, e va distinto da un rifiuto
            // del server. Un `IOException` grezzo lo confonderebbe con il resto.
            val response = try {
                userEndpointClient.newCall(request).execute()
            } catch (e: IOException) {
                throw BlossomUploadException(e.message ?: "rete non raggiungibile", status = null)
            }

            response.use { res ->
                if (!res.isSuccessful) {
                    val body = runCatching {
                        leggiCorpoConTetto(res.body, MAX_ERROR_BODY_BYTES, "Blossom error").toString(Charsets.UTF_8)
                    }.getOrDefault("").take(200)
                    throw BlossomUploadException(
                        "Blossom upload failed: ${res.code} — $body",
                        status = res.code,
                        retryAfterSec = if (res.code == 429) retryAfterSecondi(res) else null,
                        responseBody = body,
                    )
                }
                val bodyStr = leggiCorpoConTetto(res.body, MAX_UPLOAD_RESPONSE_BYTES, "Blossom upload").toString(Charsets.UTF_8)
                // BUD-02: blob descriptor { url, sha256, size, type, ... }
                val url = JSONObject(bodyStr).optString("url")
                if (!isValidUrl(url)) {
                    throw BlossomUploadException("Blossom response without a valid URL: ${bodyStr.take(200)}", status = res.code)
                }
                url
            }
        }

    /**
     * Elimina un blob (BUD-02, `DELETE /<sha256>`) con auth firmata.
     *
     * Serve a liberare i chunk di un upload fallito in modo DEFINITIVO: senza,
     * restano su R2 a consumare la quota dell'utente per un file che non esiste.
     * 404 è tollerato (già assente = l'obiettivo è raggiunto), e il fallimento
     * non è mai un errore da propagare: chi chiama sta già gestendo un guasto
     * più grave, e una cancellazione mancata non deve nasconderlo.
     */
    suspend fun delete(sha256: String, serverUrl: String = DEFAULT_SERVER): Boolean = withContext(Dispatchers.IO) {
        val cleanSha = sha256.trim().lowercase()
        if (!HEX64_RE.matches(cleanSha)) return@withContext false
        val authEvent = nip17.createBlossomVerbAuthAny("delete", cleanSha, serverUrl)
        val authB64 = Base64.encodeToString(gson.toJson(authEvent).toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val request = Request.Builder()
            .url(serverUrl.trimEnd('/') + "/" + cleanSha)
            .header("Authorization", "Nostr $authB64")
            .delete()
            .build()
        runCatching { userEndpointClient.newCall(request).execute().use { it.isSuccessful || it.code == 404 } }
            .getOrDefault(false)
    }

    /**
     * Secondi da aspettare secondo `Retry-After`.
     *
     * L'header ammette due forme — secondi (`Retry-After: 120`) o data HTTP — e i
     * server di terzi usano l'una o l'altra: leggerne solo una significherebbe
     * interpretare una data come un numero e rinunciare ad aspettare proprio
     * quando il server ha detto quanto. Senza header si ripiega su un valore
     * breve: un 429 esiste, e trattarlo come "riprova subito" è la cosa peggiore.
     */
    private fun retryAfterSecondi(res: Response, def: Long = 60L): Long {
        val raw = res.header("Retry-After")?.trim().orEmpty()
        if (raw.isEmpty()) return def
        raw.toLongOrNull()?.let { return it.coerceIn(1L, MAX_RETRY_AFTER_SEC) }
        val quando = runCatching {
            ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull() ?: return def
        val mancantiMs = quando - System.currentTimeMillis()
        return ((mancantiMs + 999) / 1000).coerceIn(1L, MAX_RETRY_AFTER_SEC)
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
        if (!isValidUrl(url)) throw Exception("Media URL not valid or not https")
        val request = Request.Builder()
            .url(url)
            .header("Referrer-Policy", "no-referrer")
            .get()
            .build()
        val response = peerClient.newCall(request).execute()
        response.use { r ->
            if (r.code == 404 || r.code == 410) throw MediaNotFoundException(r.code)
            if (!r.isSuccessful) throw Exception("Media download failed: ${r.code}")
            val body = r.body
            // Fast-reject sulla lunghezza dichiarata, quando c'è.
            if (body.contentLength() > maxBytes) {
                throw Exception("Media too large (${body.contentLength()} bytes)")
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
                    if (totale > maxBytes) throw Exception("Media too large (over $maxBytes bytes)")
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        }
    }

    /**
     * Verifica leggera (HEAD, zero body, no-referrer, FORCE_NETWORK) se un blob
     * esiste ancora sul server. Restituisce [MediaAvailability.MISSING] SOLO su
     * assenza definitiva (URL non https, HTTP 404 o 410); errori di rete/offline/
     * timeout/405/5xx danno [MediaAvailability.UNKNOWN] per non nascondere mai
     * media validi quando il dispositivo e' offline.
     */
    suspend fun checkExists(url: String): MediaAvailability = withContext(Dispatchers.IO) {
        if (!isValidUrl(url)) return@withContext MediaAvailability.MISSING
        val probeClient = peerClient.newBuilder()
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url(url)
            .head()
            .header("Referrer-Policy", "no-referrer")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .build()
        runCatching {
            probeClient.newCall(request).execute().use { r ->
                when {
                    r.isSuccessful -> MediaAvailability.EXISTS
                    r.code == 404 || r.code == 410 -> MediaAvailability.MISSING
                    else -> MediaAvailability.UNKNOWN
                }
            }
        }.getOrDefault(MediaAvailability.UNKNOWN)
    }

    private fun isValidUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try { URI(url).scheme == "https" } catch (_: Exception) { false }
    }
}

private class ProgressByteArrayRequestBody(
    private val bytes: ByteArray,
    private val mediaType: MediaType?,
    private val onProgress: (Int) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType? = mediaType
    override fun contentLength(): Long = bytes.size.toLong()
    override fun writeTo(sink: BufferedSink) {
        val total = bytes.size
        if (total == 0) {
            onProgress(100)
            return
        }
        val chunkSize = 16 * 1024
        var offset = 0
        var lastPct = -1
        while (offset < total) {
            val count = minOf(chunkSize, total - offset)
            sink.write(bytes, offset, count)
            offset += count
            val pct = ((offset.toLong() * 100L) / total.toLong()).toInt().coerceIn(0, 100)
            if (pct != lastPct) {
                lastPct = pct
                onProgress(pct)
            }
        }
    }
}
