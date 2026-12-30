package com.flectos.data.remote

import android.util.Log
import com.flectos.data.local.RelayRepository
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.crypto.NostrEventVerifier
import com.flectos.domain.crypto.PasskeyBlob
import com.flectos.domain.crypto.PasskeyCrypto
import com.flectos.domain.model.NostrEvent
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lettura e scrittura sui relay del backup NIP-78 della passkey (`kind:30078`,
 * tag `d = flectos-passkey-backup-v1`), formato identico al client web.
 *
 * Usa connessioni WebSocket one-shot indipendenti dal pool di sessione: in questo modo
 * funziona sia al login a freddo (prima che `NostrWebSocketService` sia avviato) sia
 * dalle Impostazioni durante l'enroll della passkey.
 */
@Singleton
class PasskeyRelayBackup @Inject constructor(
    @javax.inject.Named("websocket") private val okHttp: OkHttpClient,
    private val relayRepository: RelayRepository,
    private val nip17: Nip17,
) {
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    private companion object {
        const val TAG = "PasskeyRelayBackup"
        const val FETCH_TIMEOUT_MS = 6_000L
        const val PUBLISH_TIMEOUT_MS = 6_000L
    }

    private suspend fun targetRelays(): List<String> {
        val saved = runCatching { relayRepository.relays.first() }.getOrElse { emptyList() }
        return resolvePasskeyBackupRelays(saved)
    }

    /**
     * Scarica l'evento `kind:30078` più recente per [pubkeyHex] con tag `d = flectos-passkey-backup-v1`.
     * Verifica firma Schnorr BIP-340, autore, kind e tag `d` su ogni evento ricevuto.
     */
    suspend fun fetchBackup(pubkeyHex: String): PasskeyBlob? = withContext(Dispatchers.IO) {
        val relays = targetRelays()
        if (relays.isEmpty()) return@withContext null

        val verified = coroutineScope {
            relays.map { url ->
                async { querySingleRelay(url, pubkeyHex) }
            }.awaitAll().flatten()
        }
        val latest = verified.maxByOrNull { it.createdAt } ?: return@withContext null
        if (latest.content.isBlank()) return@withContext null
        runCatching { gson.fromJson(latest.content, PasskeyBlob::class.java) }
            .getOrNull()
            ?.takeIf { it.iv.isNotBlank() && it.ct.isNotBlank() && it.credentialId.isNotBlank() }
    }

    /**
     * Firma e pubblica il [blob] cifrato come evento NIP-78 (`kind:30078`) sui relay configurati.
     * Ritorna `true` se almeno un relay conferma `OK` con successo.
     */
    suspend fun publishBackup(
        blob: PasskeyBlob,
        pubkeyHex: String,
        privkeyHex: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val relays = targetRelays()
        if (relays.isEmpty()) return@withContext false

        val unsigned = NostrEvent(
            id = "",
            pubkey = pubkeyHex,
            createdAt = System.currentTimeMillis() / 1000L,
            kind = PasskeyCrypto.BACKUP_KIND,
            tags = listOf(listOf("d", PasskeyCrypto.BACKUP_DTAG)),
            content = gson.toJson(blob),
            sig = "",
        )
        val id = NostrEventVerifier.computeId(unsigned)
        val withId = unsigned.copy(id = id)
        val signed = withId.copy(sig = nip17.signWith(withId, privkeyHex))

        val eventFrame = JsonArray().apply {
            add("EVENT")
            add(gson.toJsonTree(signed))
        }.toString()

        val results = coroutineScope {
            relays.map { url ->
                async { publishToSingleRelay(url, signed.id, eventFrame) }
            }.awaitAll()
        }
        results.any { it }
    }

    private suspend fun querySingleRelay(url: String, pubkeyHex: String): List<NostrEvent> {
        val subId = "pk-${UUID.randomUUID().toString().take(8)}"
        val found = CopyOnWriteArrayList<NostrEvent>()
        val done = CompletableDeferred<Unit>()

        val filter = JsonObject().apply {
            add("kinds", JsonArray().apply { add(PasskeyCrypto.BACKUP_KIND) })
            add("authors", JsonArray().apply { add(pubkeyHex) })
            add("#d", JsonArray().apply { add(PasskeyCrypto.BACKUP_DTAG) })
            addProperty("limit", 5)
        }
        val reqFrame = JsonArray().apply {
            add("REQ")
            add(subId)
            add(filter)
        }.toString()

        var ws: WebSocket? = null
        try {
            ws = okHttp.newWebSocket(
                Request.Builder().url(url).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(reqFrame)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        runCatching {
                            val arr = JsonParser.parseString(text).asJsonArray
                            if (arr.size() < 2) return
                            when (arr[0].asString) {
                                "EVENT" -> {
                                    if (arr.size() >= 3 && arr[1].asString == subId) {
                                        val ev = gson.fromJson(arr[2], NostrEvent::class.java)
                                        if (isValidBackupEvent(ev, pubkeyHex)) {
                                            found.add(ev)
                                        }
                                    }
                                }
                                "EOSE", "CLOSED" -> {
                                    if (arr[1].asString == subId) done.complete(Unit)
                                }
                            }
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        done.complete(Unit)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        done.complete(Unit)
                    }
                },
            )
            withTimeoutOrNull(FETCH_TIMEOUT_MS) { done.await() }
        } catch (e: Exception) {
            Log.d(TAG, "query relay $url fallita: ${e.message}")
        } finally {
            runCatching { ws?.close(1000, null) }
        }
        return found.toList()
    }

    private suspend fun publishToSingleRelay(url: String, eventId: String, eventFrame: String): Boolean {
        val ack = CompletableDeferred<Boolean>()
        var ws: WebSocket? = null
        try {
            ws = okHttp.newWebSocket(
                Request.Builder().url(url).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(eventFrame)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        runCatching {
                            val arr = JsonParser.parseString(text).asJsonArray
                            if (arr.size() >= 3 && arr[0].asString == "OK" && arr[1].asString == eventId) {
                                ack.complete(arr[2].asBoolean)
                            }
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        ack.complete(false)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        ack.complete(false)
                    }
                },
            )
            return withTimeoutOrNull(PUBLISH_TIMEOUT_MS) { ack.await() } == true
        } catch (e: Exception) {
            Log.d(TAG, "publish relay $url fallito: ${e.message}")
            return false
        } finally {
            runCatching { ws?.close(1000, null) }
        }
    }

    internal fun isValidBackupEvent(event: NostrEvent, expectedPubkey: String): Boolean {
        if (event.kind != PasskeyCrypto.BACKUP_KIND) return false
        if (!event.pubkey.equals(expectedPubkey, ignoreCase = true)) return false
        val hasDTag = event.tags.any { it.size >= 2 && it[0] == "d" && it[1] == PasskeyCrypto.BACKUP_DTAG }
        if (!hasDTag) return false
        return NostrEventVerifier.verifyFully(event)
    }
}

/**
 * Usa i relay configurati dall'utente; ricorre ai relay di default solo quando la
 * lista locale e' vuota (login passkey a freddo su un dispositivo nuovo, PRIV-13).
 */
internal fun resolvePasskeyBackupRelays(
    saved: List<String>,
    defaults: List<String> = RelayRepository.DEFAULT_RELAYS,
): List<String> {
    val cleanSaved = saved.map { it.trim() }.filter { it.startsWith("wss://") }.distinct()
    if (cleanSaved.isNotEmpty()) return cleanSaved
    return defaults.map { it.trim() }.filter { it.startsWith("wss://") }.distinct()
}
