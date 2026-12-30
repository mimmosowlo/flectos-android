package com.flectos.data.remote

import android.util.Base64
import com.flectos.domain.crypto.Nip17
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Nip96Uploader @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val nip17: Nip17
) {
    private val gson = GsonBuilder().disableHtmlEscaping().create()
    // Endpoint configurato dall'utente: consente LAN/VPN mesh ma blocca i redirect
    // per non inoltrare Authorization: Nostr ad altri host.
    private val uploadClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    companion object {
        const val SERVER = "https://nostr.build/api/v2/upload/files"
        private const val MAX_RESPONSE_BYTES = 1_048_576L // 1 MiB cap anti-OOM
    }

    suspend fun upload(
        bytes: ByteArray,
        mimeType: String,
        fileName: String,
        serverUrl: String = SERVER
    ): String = withContext(Dispatchers.IO) {
            val payloadHash = sha256Hex(bytes)
            val authEvent = nip17.createNip98AuthEventAny(serverUrl, "POST", payloadHash)
            val authJson = gson.toJson(authEvent)
            val authB64 = Base64.encodeToString(authJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

            val reqBody = bytes.toRequestBody(mimeType.toMediaTypeOrNull())
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", fileName, reqBody)
                .build()

            val request = Request.Builder()
                .url(serverUrl)
                .header("Authorization", "Nostr $authB64")
                .post(multipart)
                .build()

            uploadClient.newCall(request).execute().use { response ->
                val rawBody = response.body.source().let { src ->
                    src.request(MAX_RESPONSE_BYTES + 1)
                    if (src.buffer.size > MAX_RESPONSE_BYTES) {
                        throw Exception("Server response too large (>1 MiB)")
                    }
                    src.readUtf8()
                }
                if (!response.isSuccessful) {
                    val body = rawBody.take(200)
                    throw Exception("Upload failed: ${response.code} — $body")
                }
                if (rawBody.isEmpty()) {
                    throw Exception("Empty server response after HTTP ${response.code}")
                }
                val json = JSONObject(rawBody)

                // nostr.build v2: { data: [{ url: '...' }] }
                val fromData = json.optJSONArray("data")
                    ?.takeIf { it.length() > 0 }
                    ?.getJSONObject(0)
                    ?.optString("url")
                if (!fromData.isNullOrBlank() && isValidUrl(fromData)) return@withContext fromData

                // fallback: { tags: [["url","..."]] } o { nip94_event: { tags: [...] } }
                val tags = json.optJSONArray("tags")
                    ?: json.optJSONObject("nip94_event")?.optJSONArray("tags")
                if (tags != null) {
                    for (i in 0 until tags.length()) {
                        val tag = tags.getJSONArray(i)
                        if (tag.optString(0) == "url") {
                            val url = tag.optString(1)
                            if (isValidUrl(url)) return@withContext url
                        }
                    }
                }
                throw Exception("Server response without a valid URL: ${json.toString().take(200)}")
            }
        }

    private fun isValidUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try {
            URI(url).scheme == "https"
        } catch (_: Exception) { false }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
