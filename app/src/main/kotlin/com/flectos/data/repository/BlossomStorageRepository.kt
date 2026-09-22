package com.flectos.data.repository

import android.util.Base64
import com.flectos.data.local.RelayRepository
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/** Descrittore di un blob posseduto (BUD-02 list). */
data class BlossomBlob(val sha256: String, val size: Long, val type: String?, val uploaded: Long)

/**
 * Gestione dei blob sul Blossom di Flectos (list/delete, BUD-02, auth kind:24242).
 * Serve a "Libera spazio": recuperare quota dagli orfani (chunk di file eliminati,
 * vecchie versioni del manifest) senza toccare i file in uso.
 *
 * Il server è configurabile dall'utente (RelayRepository.blossomServer), stesso
 * default dei media E2E (`https://flectos.com/blossom`). Parità col web, che usa
 * `useSettingsStore.getState().blossomServer` anche per i comandi BUD-02.
 * Lettura fresca a ogni chiamata: cambiare server in Impostazioni e rilanciare
 * "Libera spazio" deve andare sul nuovo server senza riavvio app.
 */
@Singleton
class BlossomStorageRepository @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val relayRepository: RelayRepository,
    private val gson: Gson,
) {
    suspend fun list(): List<BlossomBlob> = withContext(Dispatchers.IO) {
        val pub = keyManager.getPublicKeyHex() ?: return@withContext emptyList()
        val server = relayRepository.blossomServer.first()
        val auth = nip17.createBlossomVerbAuthAny("list", null, server)
        val req = Request.Builder()
            .url("$server/list/$pub")
            .header("Authorization", authHeader(auth))
            .get().build()
        okHttpClient.newCall(req).execute().use { res ->
            val body = res.body?.string()
            if (!res.isSuccessful || body == null) return@withContext emptyList()
            parseBlobs(body)
        }
    }

    suspend fun delete(sha256: String): Boolean = withContext(Dispatchers.IO) {
        val server = relayRepository.blossomServer.first()
        val auth = nip17.createBlossomVerbAuthAny("delete", sha256, server)
        val req = Request.Builder()
            .url("$server/$sha256")
            .header("Authorization", authHeader(auth))
            .delete().build()
        okHttpClient.newCall(req).execute().use { it.isSuccessful }
    }

    private fun parseBlobs(json: String): List<BlossomBlob> = runCatching {
        JsonParser.parseString(json).asJsonArray.mapNotNull { el ->
            val o = el.asJsonObject
            val sha = o.get("sha256")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
            BlossomBlob(
                sha256 = sha,
                size = o.get("size")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
                type = o.get("type")?.takeIf { it.isJsonPrimitive }?.asString,
                uploaded = o.get("uploaded")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
            )
        }
    }.getOrDefault(emptyList())

    private fun authHeader(ev: NostrEvent): String =
        "Nostr " + Base64.encodeToString(gson.toJson(ev).toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
}
