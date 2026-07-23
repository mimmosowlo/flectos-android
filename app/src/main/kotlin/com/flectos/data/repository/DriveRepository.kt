package com.flectos.data.repository

import com.flectos.data.remote.BlossomUploader
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.crypto.DriveCrypto
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.MediaCrypto
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.drive.DriveChunk
import com.flectos.domain.drive.DriveEntry
import com.flectos.domain.drive.DriveManifest
import com.flectos.domain.drive.addEntry
import com.flectos.domain.drive.emptyManifest
import com.flectos.domain.drive.removeEntry
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private const val DRIVE_BLOSSOM_SERVER = "https://flectos.com/blossom"
private const val CHUNK_SIZE = 32 * 1024 * 1024 // 32 MiB (< cap per-blob 100 MiB del server)
private const val POINTER_KIND = 30078
private const val POINTER_D = "flectos/drive"
private val HEX64 = Regex("^[0-9a-f]{64}$")

data class DrivePointer(val sha256: String, val server: String)

/** Esito del caricamento del manifest (distingue "nessuna DB-key" da errore). */
sealed interface ManifestLoad {
    data class Ok(val manifest: DriveManifest, val sha: String?) : ManifestLoad
    object NoKey : ManifestLoad // signer esterno (Amber/NIP-46): serve l'escrow (incremento 2)
    data class Error(val message: String) : ManifestLoad
}

/**
 * Drive cifrato (Fase Drive), INTEROPERABILE col web. Il manifest è un blob Blossom
 * cifrato con la DB-key; un pointer NIP-78 (kind:30078 d=flectos/drive) indica il
 * manifest corrente. I file sono spezzati in chunk da 32 MiB, ciascuno cifrato con
 * una chiave per-file e caricato come blob Blossom (indirizzato per SHA-256).
 *
 * Incremento 1: solo login a chiave (DB-key deterministica). Signer esterni →
 * [ManifestLoad.NoKey] finché non aggiungiamo l'escrow.
 */
@Singleton
class DriveRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val blossomUploader: BlossomUploader,
    private val mediaCrypto: MediaCrypto,
    private val driveCrypto: DriveCrypto,
    private val gson: Gson,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** true se possiamo derivare la DB-key (login a chiave). */
    fun hasDbKey(): Boolean = keyManager.getPrivateKeyHex() != null

    private fun dbKey(): ByteArray? = keyManager.getPrivateKeyHex()?.let { driveCrypto.deriveDbKey(it) }

    suspend fun loadManifest(): ManifestLoad = withContext(Dispatchers.IO) {
        val key = dbKey() ?: return@withContext ManifestLoad.NoKey
        val ptr = fetchPointer() ?: return@withContext ManifestLoad.Ok(emptyManifest(), null)
        val blob = runCatching { blossomUploader.download("${ptr.server.trimEnd('/')}/${ptr.sha256}") }.getOrNull()
            ?: return@withContext ManifestLoad.Error("Manifest non scaricabile.")
        val plain = runCatching { driveCrypto.decryptBytes(blob, key) }.getOrNull()
            ?: return@withContext ManifestLoad.Error("Manifest non decifrabile.")
        val m = runCatching { gson.fromJson(String(plain, Charsets.UTF_8), DriveManifest::class.java) }.getOrNull()
            ?: return@withContext ManifestLoad.Error("Manifest corrotto.")
        ManifestLoad.Ok(m, ptr.sha256)
    }

    suspend fun saveManifest(m: DriveManifest) = withContext(Dispatchers.IO) {
        val key = dbKey() ?: throw IllegalStateException("Il Drive richiede il login a chiave.")
        val json = gson.toJson(m)
        val blob = driveCrypto.encryptBytes(json.toByteArray(Charsets.UTF_8), key)
        val sha = mediaCrypto.sha256Hex(blob)
        blossomUploader.upload(blob, DRIVE_BLOSSOM_SERVER)
        publishPointer(DrivePointer(sha, DRIVE_BLOSSOM_SERVER))
    }

    /**
     * Carica un file spezzandolo in chunk (memoria ~ un chunk alla volta): ogni chunk
     * è cifrato con la chiave per-file e caricato su Blossom. Poi salva il manifest.
     */
    suspend fun uploadFile(
        input: InputStream,
        fileSize: Long,
        name: String,
        mime: String,
        current: DriveManifest,
        onProgress: (done: Int, total: Int) -> Unit,
    ): DriveManifest = withContext(Dispatchers.IO) {
        dbKey() ?: throw IllegalStateException("Il Drive richiede il login a chiave.")
        val fileKey = driveCrypto.generateFileKey()
        val total = maxOf(1, ((fileSize + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt())
        val chunks = ArrayList<DriveChunk>(total)
        input.use { ins ->
            val buf = ByteArray(CHUNK_SIZE)
            var idx = 0
            while (true) {
                val n = readFully(ins, buf)
                if (n <= 0) break
                val slice = if (n == buf.size) buf else buf.copyOf(n)
                val enc = driveCrypto.encryptBytes(slice, fileKey)
                blossomUploader.upload(enc, DRIVE_BLOSSOM_SERVER)
                chunks.add(DriveChunk(mediaCrypto.sha256Hex(enc), enc.size.toLong()))
                idx++
                onProgress(idx, total)
                if (n < buf.size) break
            }
        }
        val entry = DriveEntry(
            id = UUID.randomUUID().toString(),
            name = name,
            folder = "/",
            size = fileSize,
            mime = mime,
            createdAt = System.currentTimeMillis() / 1000,
            key = driveCrypto.keyToB64(fileKey),
            chunks = chunks,
        )
        val updated = current.addEntry(entry)
        saveManifest(updated)
        updated
    }

    /** Scarica un file streammando i chunk decifrati su `out` (niente file intero in RAM). */
    suspend fun downloadFile(
        entry: DriveEntry,
        out: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val fileKey = driveCrypto.keyFromB64(entry.key)
        entry.chunks.forEachIndexed { i, ch ->
            val enc = blossomUploader.download("$DRIVE_BLOSSOM_SERVER/${ch.sha256}")
            out.write(driveCrypto.decryptBytes(enc, fileKey))
            onProgress(i + 1, entry.chunks.size)
        }
        out.flush()
    }

    /** Rimuove il file dal manifest (i blob orfani si liberano con "Libera spazio"). */
    suspend fun deleteFile(id: String, current: DriveManifest): DriveManifest = withContext(Dispatchers.IO) {
        val updated = current.removeEntry(id)
        saveManifest(updated)
        updated
    }

    // --- Pointer NIP-78 -------------------------------------------------------

    private suspend fun fetchPointer(): DrivePointer? {
        val myPub = keyManager.getPublicKeyHex() ?: return null
        val subId = "drive-ptr-${myPub.take(8)}"
        var best: NostrEvent? = null
        val job = wsClient.events
            .filter { it.kind == POINTER_KIND && it.pubkey == myPub && it.tags.any { t -> t.getOrNull(0) == "d" && t.getOrNull(1) == POINTER_D } }
            .onEach { e -> if (best == null || e.createdAt > best!!.createdAt) best = e }
            .launchIn(scope)
        wsClient.subscribe(
            subId,
            mapOf("kinds" to listOf(POINTER_KIND), "authors" to listOf(myPub), "#d" to listOf(POINTER_D), "limit" to 1),
        )
        delay(3500)
        wsClient.unsubscribe(subId)
        job.cancel()
        val ev = best ?: return null
        val json = runCatching { nip17.nip44DecryptSelfAny(ev.content) }.getOrNull() ?: return null
        return parsePointer(json)
    }

    private suspend fun publishPointer(p: DrivePointer) {
        val content = nip17.nip44EncryptSelfAny(
            gson.toJson(mapOf("sha256" to p.sha256.lowercase(), "server" to p.server)),
        )
        val ev = nip17.signEventAny(POINTER_KIND, content, listOf(listOf("d", POINTER_D)))
        wsClient.publish(ev)
    }

    private fun parsePointer(json: String): DrivePointer? {
        val o = runCatching { gson.fromJson(json, Map::class.java) }.getOrNull() ?: return null
        val sha = (o["sha256"] as? String)?.lowercase() ?: return null
        val server = (o["server"] as? String) ?: return null
        if (!HEX64.matches(sha) || server.isBlank()) return null
        return DrivePointer(sha, server)
    }

    private fun readFully(ins: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val r = ins.read(buf, off, buf.size - off)
            if (r < 0) break
            off += r
        }
        return off
    }
}
