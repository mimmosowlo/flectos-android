package com.flectos.data.backup

import android.util.Log
import com.flectos.data.local.RelayRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.RelayStatus
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Puntatore NIP-78 (kind:30078 addressable) per il backup corrente.
 * Stesso pattern di `DriveRepository.fetchPointer`/`publishPointer`.
 *
 * Formato del content (cifrato NIP-44 verso sé):
 *   { "sha256": "<hex64>", "server": "<blossom base url>", "size": <int>,
 *     "createdAt": <epoch sec>, "dbVersion": <int>, "formatVersion": <int> }
 *
 * `d-tag`: "flectos/backup" (replaceable per (pubkey, d), quindi un nuovo
 * backup sovrascrive il precedente puntatore).
 *
 * Pubblicazione e lettura sono entrambe best-effort: nessuna retry, timeout
 * breve. Il backup vero e proprio è su Blossom (immutabile, indirizzato per
 * SHA-256); il puntatore è solo "dov'è l'ultimo".
 */
@Singleton
class BackupPointerService @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val okHttpClient: okhttp3.OkHttpClient,
    private val gson: Gson
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val TAG = "BackupPtr"
        const val POINTER_KIND = 30078
        const val POINTER_D = "flectos/backup"
        // Stesso budget del Drive: 3.5s sono sufficienti per un singolo
        // relay utente. I DISCOVERY_RELAYS non hanno i nostri kind:30078.
        private const val FETCH_WAIT_MS = 3_500L
        private const val EOSE_QUORUM = 2
        private val HEX64 = Regex("^[0-9a-f]{64}$", RegexOption.IGNORE_CASE)
    }

    data class Pointer(
        val sha256: String,
        val server: String,
        val size: Long,
        val createdAt: Long,
        val dbVersion: Int,
        val formatVersion: Int
    )

    /** Pubblica il puntatore (kind:30078 d="flectos/backup") cifrato verso sé. */
    suspend fun publish(p: Pointer) {
        val content = nip17.nip44EncryptSelfAny(gson.toJson(
            mapOf(
                "sha256" to p.sha256.lowercase(),
                "server" to p.server,
                "size" to p.size,
                "createdAt" to p.createdAt,
                "dbVersion" to p.dbVersion,
                "formatVersion" to p.formatVersion
            )
        ))
        val ev = nip17.signEventAny(POINTER_KIND, content, listOf(listOf("d", POINTER_D)))
        wsClient.publish(ev)
        // Ancora comune col web (getBackupRelays): il puntatore va anche sui relay
        // di default, cosi' l'altro client lo trova anche se le due liste relay
        // non coincidono, o se qui l'utente ha tolto i default.
        wsClient.publishTo(ev, RelayRepository.DEFAULT_RELAYS, skipAlreadyInPool = true)
        Log.d(TAG, "Puntatore backup pubblicato: sha=${p.sha256.take(12)}… dbVersion=${p.dbVersion}")
    }

    suspend fun fetchLatest(): Pointer? {
        val myPub = keyManager.getPublicKeyHex() ?: return null
        val subId = "backup-ptr-${myPub.take(8)}"
        val best = AtomicReference<NostrEvent?>(null)
        val eoseCount = AtomicInteger(0)
        val eventsJob = wsClient.rawEvents
            .filter { isPointerOf(it, myPub) }
            .onEach { e -> best.updateAndGet { cur -> if (cur == null || e.createdAt > cur.createdAt) e else cur } }
            .launchIn(scope)
        val eoseJob = wsClient.subEvents
            .filter { it is NostrWebSocketClient.SubEvent.Eose && it.subId == subId }
            .onEach { eoseCount.incrementAndGet() }
            .launchIn(scope)
        val filter = mapOf(
            "kinds" to listOf(POINTER_KIND),
            "authors" to listOf(myPub),
            "#d" to listOf(POINTER_D),
            "limit" to 1
        )
        wsClient.subscribe(subId, filter)
        // In parallelo, l'ancora comune col web: i relay di default che non sono
        // fra quelli dell'utente (vedi publish).
        val anchorJob = scope.launch {
            wsClient.fetchEphemeral(RelayRepository.DEFAULT_RELAYS, filter, "backup-ptr")
                .filter { isPointerOf(it, myPub) }
                .forEach { e -> best.updateAndGet { cur -> if (cur == null || e.createdAt > cur.createdAt) e else cur } }
        }
        val quorum = minOf(
            EOSE_QUORUM,
            wsClient.relayStatuses.value.count { it.value == RelayStatus.CONNECTED }.coerceAtLeast(1)
        )
        withTimeoutOrNull(FETCH_WAIT_MS) {
            while (best.get() == null && eoseCount.get() < quorum) delay(40)
            // Si aspetta anche l'ancora: un puntatore trovato prima solo sui relay
            // dell'utente puo' essere piu' VECCHIO di quello sui default.
            anchorJob.join()
        }
        anchorJob.cancel()
        wsClient.unsubscribe(subId)
        eventsJob.cancel()
        eoseJob.cancel()
        val ev = best.get() ?: return null
        val json = runCatching { nip17.nip44DecryptSelfAny(ev.content) }.getOrNull() ?: return null
        return parse(json)
    }

    private fun isPointerOf(e: NostrEvent, myPub: String) =
        e.kind == POINTER_KIND && e.pubkey == myPub &&
            e.tags.any { t -> t.getOrNull(0) == "d" && t.getOrNull(1) == POINTER_D }

    /** Cancella un blob di backup precedente (BUD-02). Best-effort. */
    suspend fun deleteBlob(server: String, sha256: String) {
        val cleanServer = server.trim().trimEnd('/')
        if (!cleanServer.startsWith("https://", ignoreCase = true) || !HEX64.matches(sha256)) return
        val auth = nip17.createBlossomVerbAuthAny("delete", sha256, cleanServer)
        val authB64 = android.util.Base64.encodeToString(
            gson.toJson(auth).toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
        )
        val url = "$cleanServer/${sha256.lowercase()}"
        val req = okhttp3.Request.Builder()
            .url(url)
            .header("Authorization", "Nostr $authB64")
            .delete()
            .build()
        runCatching {
            okHttpClient.newCall(req).execute().use { /* drain */ }
        }
    }

    private fun parse(json: String): Pointer? {
        val o = runCatching { gson.fromJson(json, Map::class.java) }.getOrNull() ?: return null
        val sha = (o["sha256"] as? String)?.lowercase() ?: return null
        val server = (o["server"] as? String) ?: return null
        val size = (o["size"] as? Number)?.toLong() ?: return null
        val createdAt = (o["createdAt"] as? Number)?.toLong() ?: return null
        val dbVersion = (o["dbVersion"] as? Number)?.toInt() ?: return null
        val fmtVersion = (o["formatVersion"] as? Number)?.toInt() ?: 1
        if (!HEX64.matches(sha) || server.isBlank()) return null
        return Pointer(sha, server, size, createdAt, dbVersion, fmtVersion)
    }
}
