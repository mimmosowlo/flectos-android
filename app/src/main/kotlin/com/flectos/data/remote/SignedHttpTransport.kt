package com.flectos.data.remote

import android.content.Context
import com.flectos.R
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import com.flectos.util.leggiCorpoConTetto
import okhttp3.Call
import com.flectos.util.leggiCorpoConTetto
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Serializes once, authenticates those exact UTF-8 bytes, and sends them using
 * the existing signer and OkHttp configuration. Domain repositories choose
 * their exception type; this layer does not retry purchases or alter bodies.
 */
@Singleton
class SignedHttpTransport internal constructor(
    private val calls: Call.Factory,
    private val gson: Gson,
    private val sign: suspend (String, String, String) -> NostrEvent,
    private val httpError: (String?, Int) -> String,
    private val emptyBodyError: (Int) -> String,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        client: OkHttpClient,
        nip17: Nip17,
        gson: Gson,
    ) : this(
        client, gson,
        { url, method, hash -> nip17.createNip98AuthEventAny(url, method, hash) },
        { raw, code -> CodiciApi.messaggio(context, raw) ?: context.getString(R.string.nip05_error_http, code) },
        { code -> context.getString(R.string.nip05_error_empty_response, code) },
    )

    suspend fun <T> post(
        url: String, body: Any, type: Class<T>, exception: (String, Int) -> Exception,
    ): T = withContext(Dispatchers.IO) {
        val bytes = gson.toJson(body).toByteArray(Charsets.UTF_8)
        val auth = sign(url, "POST", sha256(bytes))
        coroutineContext.ensureActive()
        val request = Request.Builder().url(url)
            .header("Authorization", authorization(auth))
            .post(bytes.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
            .build()
        execute(request, type, exception)
    }

    /** Come [post], col metodo DELETE: il server firma e verifica anche il corpo. */
    suspend fun <T> delete(
        url: String, body: Any, type: Class<T>, exception: (String, Int) -> Exception,
    ): T = withContext(Dispatchers.IO) {
        val bytes = gson.toJson(body).toByteArray(Charsets.UTF_8)
        val auth = sign(url, "DELETE", sha256(bytes))
        coroutineContext.ensureActive()
        val request = Request.Builder().url(url)
            .header("Authorization", authorization(auth))
            .delete(bytes.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
            .build()
        execute(request, type, exception)
    }

    suspend fun <T> get(
        url: String, type: Class<T>, exception: (String, Int) -> Exception,
    ): T = withContext(Dispatchers.IO) {
        val auth = sign(url, "GET", EMPTY_HASH)
        coroutineContext.ensureActive()
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .header("Authorization", authorization(auth)).get().build()
        execute(request, type, exception)
    }

    suspend fun <T> execute(
        request: Request,
        type: Class<T>,
        exception: (String, Int) -> Exception,
        maxResponseBytes: Long = DEFAULT_MAX_RESPONSE_BYTES,
    ): T = withContext(Dispatchers.IO) {
        val response = calls.newCall(request).awaitPayload(maxResponseBytes)
        val raw = response.body
        if (!response.successful) throw exception(httpError(raw, response.code), response.code)
        if (raw.isNullOrBlank()) throw exception(emptyBodyError(response.code), response.code)
        gson.fromJson(raw, type)
    }

    private fun authorization(event: NostrEvent): String =
        "Nostr " + Base64.getEncoder().encodeToString(gson.toJson(event).toByteArray(Charsets.UTF_8))

    private data class Payload(val code: Int, val successful: Boolean, val body: String?)

    private suspend fun Call.awaitPayload(maxResponseBytes: Long): Payload = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) { response.close(); return }
                // Consume while suspended so cancellation also interrupts a slow
                // body, not only the wait for response headers. Always close it,
                // including responses delivered after cancellation.
                try {
                    val payload = response.use {
                        val text = leggiCorpoConTetto(it.body, maxResponseBytes, "API response").toString(Charsets.UTF_8)
                        Payload(it.code, it.isSuccessful, text)
                    }
                    continuation.resume(payload)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }

    companion object {
        private const val DEFAULT_MAX_RESPONSE_BYTES = 2L * 1024L * 1024L
        private const val EMPTY_HASH = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
