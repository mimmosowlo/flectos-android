package com.flectos.ui.drive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.repository.DriveRepository
import com.flectos.data.repository.ManifestLoad
import com.flectos.domain.drive.DriveEntry
import com.flectos.domain.drive.DriveManifest
import com.flectos.domain.drive.allFolders
import com.flectos.domain.drive.filesIn
import com.flectos.domain.drive.normFolder
import com.flectos.domain.drive.subfolders
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

sealed interface DriveUiState {
    object Loading : DriveUiState
    data class Ready(val folder: String, val subfolders: List<String>, val files: List<DriveEntry>) : DriveUiState
    data class Error(val message: String) : DriveUiState
}

/** File decifrato in cache pronto per l'anteprima in-app. */
data class PreviewData(val file: java.io.File, val category: String, val name: String, val mime: String)

@HiltViewModel
class DriveViewModel @Inject constructor(
    private val driveRepository: DriveRepository,
    private val messageRepository: com.flectos.data.repository.MessageRepository,
    private val nip05Verifier: com.flectos.data.remote.Nip05Verifier,
    private val relayRepository: com.flectos.data.local.RelayRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<DriveUiState>(DriveUiState.Loading)
    val state: StateFlow<DriveUiState> = _state.asStateFlow()

    /** Messaggio di avanzamento (upload/download/op) o null se inattivo. */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    /** Id dei file selezionati (multi-selezione). Vuoto = modalità normale. */
    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    /** File aperto in anteprima (decifrato in cache) o null. */
    private val _preview = MutableStateFlow<PreviewData?>(null)
    val preview: StateFlow<PreviewData?> = _preview.asStateFlow()

    private var manifest: DriveManifest? = null
    private var currentFolder = "/"

    init { load() }

    /**
     * Decifra il file in un file di cache e apre l'anteprima in-app (immagine, video,
     * audio, PDF, testo) — parità web. Tipi non supportati: apertura con app esterna.
     */
    fun openPreview(entry: DriveEntry, cacheDir: java.io.File) {
        viewModelScope.launch {
            _busy.value = "Apro…"
            runCatching {
                val dir = java.io.File(cacheDir, "drive_preview").apply { mkdirs() }
                val safe = entry.name.filter { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }
                    .takeLast(64).ifEmpty { "file" }
                val f = java.io.File(dir, safe)
                java.io.FileOutputStream(f).use { out -> driveRepository.downloadFile(entry, out) { _, _ -> } }
                PreviewData(f, categoryOf(entry.mime, entry.name), entry.name, entry.mime.ifBlank { "application/octet-stream" })
            }.onSuccess { _busy.value = null; _preview.value = it }
                .onFailure { _busy.value = null; _state.value = DriveUiState.Error(it.message ?: "Anteprima non riuscita.") }
        }
    }

    fun closePreview() { _preview.value = null }

    private fun categoryOf(mime: String, name: String): String {
        val m = mime.lowercase()
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            m.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic") -> "image"
            m.startsWith("video/") || ext in setOf("mp4", "webm", "mkv", "mov", "3gp") -> "video"
            m.startsWith("audio/") || ext in setOf("mp3", "m4a", "aac", "ogg", "wav", "opus", "flac") -> "audio"
            m == "application/pdf" || ext == "pdf" -> "pdf"
            m.startsWith("text/") || ext in setOf("txt", "md", "json", "csv", "log", "xml", "kt", "java", "js", "ts", "html", "css", "yml", "yaml") -> "text"
            else -> "other"
        }
    }

    fun toggleSelect(id: String) { _selection.update { if (id in it) it - id else it + id } }
    fun clearSelection() { _selection.value = emptySet() }

    fun bulkDelete() {
        val ids = _selection.value.takeIf { it.isNotEmpty() } ?: return
        clearSelection()
        mutate("Elimino…") { driveRepository.deleteFiles(ids, it) }
    }

    fun bulkMove(folder: String) {
        val ids = _selection.value.takeIf { it.isNotEmpty() } ?: return
        clearSelection()
        mutate("Sposto…") { driveRepository.moveFiles(ids, folder, it) }
    }

    fun load() {
        clearSelection()
        _state.value = DriveUiState.Loading
        viewModelScope.launch {
            when (val r = driveRepository.loadManifest()) {
                is ManifestLoad.Ok -> {
                    // Allegati chat → /allegati: indicizza i nuovi e applica la retention.
                    // Salva solo se qualcosa è cambiato (evita rewrite inutili del manifest).
                    val retention = runCatching { relayRepository.attachmentRetentionDays.first() }.getOrDefault(360)
                    val indexed = runCatching { driveRepository.indexChatAttachments(r.manifest) }.getOrDefault(r.manifest)
                    val purged = driveRepository.purgeExpiredAttachments(indexed, retention)
                    if (indexed !== r.manifest || purged !== indexed) {
                        runCatching { driveRepository.saveManifest(purged) }
                    }
                    manifest = purged; currentFolder = "/"; publishReady()
                }
                // Drive mai esistito: equivalente a Ok con manifest vuoto,
                // parte direttamente in Ready. È il path al primo utilizzo.
                is ManifestLoad.Absent -> {
                    manifest = com.flectos.domain.drive.emptyManifest()
                    currentFolder = "/"; publishReady()
                }
                // Anti-clobber (L4): se il puntatore è presente ma il relay non
                // l'ha ancora decifrato (o la propagazione è in corso), non
                // partiamo da vuoto — rischiamo di sovrascrivere il puntatore
                // reale al primo salvataggio. Errore esplicito, l'utente riprova.
                ManifestLoad.Unreadable -> _state.value = DriveUiState.Error(
                    "Puntatore del Drive presente ma non decifrabile. Riprova più tardi."
                )
                ManifestLoad.Offline -> _state.value = DriveUiState.Error(
                    "Relay non raggiungibili. Riprova quando sei online."
                )
                is ManifestLoad.Error -> _state.value = DriveUiState.Error(r.message)
            }
        }
    }

    private fun publishReady() {
        val m = manifest ?: return
        _state.value = DriveUiState.Ready(currentFolder, m.subfolders(currentFolder), m.filesIn(currentFolder))
    }

    // --- Navigazione cartelle -------------------------------------------------

    fun enterFolder(name: String) { clearSelection(); currentFolder = normFolder("$currentFolder/$name"); publishReady() }

    fun goUp() {
        if (currentFolder == "/") return
        clearSelection()
        currentFolder = currentFolder.substringBeforeLast('/').ifEmpty { "/" }
        publishReady()
    }

    /** Entra in una nuova cartella (vuota finché non ci carichi qualcosa). */
    fun newFolder(name: String) {
        val clean = name.trim().replace('/', '-')
        if (clean.isEmpty()) return
        currentFolder = normFolder("$currentFolder/$clean")
        publishReady()
    }

    /** Cartelle esistenti (destinazioni per "sposta"). */
    fun folders(): List<String> = manifest?.allFolders() ?: listOf("/")

    // --- Operazioni sui file --------------------------------------------------

    fun upload(input: InputStream, size: Long, name: String, mime: String) {
        val cur = manifest ?: return
        val folder = currentFolder
        viewModelScope.launch {
            _busy.value = "Carico…"
            runCatching {
                driveRepository.uploadFile(input, size, name, mime, folder, cur) { done, total ->
                    _busy.value = "Carico… $done/$total"
                }
            }.onSuccess { m -> manifest = m; publishReady() }
                .onFailure { _state.value = DriveUiState.Error(it.message ?: "Upload non riuscito.") }
            _busy.value = null
        }
    }

    fun download(entry: DriveEntry, out: OutputStream, onDone: (ok: Boolean) -> Unit) {
        viewModelScope.launch {
            _busy.value = "Scarico…"
            val ok = runCatching {
                out.use { s -> driveRepository.downloadFile(entry, s) { done, total -> _busy.value = "Scarico… $done/$total" } }
            }.isSuccess
            _busy.value = null
            onDone(ok)
        }
    }

    fun delete(entry: DriveEntry) = mutate("Elimino…", { driveRepository.deleteFile(entry.id, it) })

    fun move(entry: DriveEntry, target: String) = mutate("Sposto…", { driveRepository.moveFile(entry.id, target, it) })

    fun rename(entry: DriveEntry, newName: String) = mutate("Rinomino…", { driveRepository.renameFile(entry.id, newName.trim(), it) })

    /** Crea un link di condivisione pubblico e lo restituisce via callback. */
    fun createShare(entry: DriveEntry, onUrl: (String) -> Unit) {
        val cur = manifest ?: return
        viewModelScope.launch {
            _busy.value = "Creo il link…"
            runCatching { driveRepository.createShare(entry, cur) }
                .onSuccess { (url, m) -> manifest = m; publishReady(); onUrl(url) }
                .onFailure { _state.value = DriveUiState.Error(it.message ?: "Condivisione non riuscita.") }
            _busy.value = null
        }
    }

    /**
     * Condivide un file con un contatto (npub o NIP-05) via DM NIP-17: crea il link di
     * share e lo invia cifrato E2E nel messaggio. La chiave viaggia nel DM, non in un URL
     * pubblico. Parità web (shareSend.ts).
     */
    fun shareToContact(entry: DriveEntry, recipient: String, onResult: (ok: Boolean, error: String?) -> Unit) {
        val cur = manifest ?: return
        viewModelScope.launch {
            _busy.value = "Invio…"
            val res = runCatching {
                val pubkey = resolveRecipient(recipient)
                    ?: throw IllegalArgumentException("Destinatario non valido: usa npub… oppure nome@dominio.")
                val (url, m) = driveRepository.createShare(entry, cur)
                manifest = m; publishReady()
                messageRepository.sendMessage("📎 File condiviso dal Drive: ${entry.name}\n$url", pubkey)
            }
            _busy.value = null
            res.onSuccess { onResult(true, null) }
                .onFailure { onResult(false, it.message) }
        }
    }

    /** npub1…/hex/NIP-05 (nome@dominio) → pubkey hex lowercase, o null. */
    private suspend fun resolveRecipient(input: String): String? {
        val v = input.trim()
        if (v.isEmpty()) return null
        val hex64 = Regex("^[0-9a-fA-F]{64}$")
        return when {
            v.startsWith("npub1") -> runCatching {
                com.flectos.domain.crypto.Bech32.decode(v).takeIf { it.length == 64 }?.lowercase()
            }.getOrNull()
            v.matches(hex64) -> v.lowercase()
            v.contains('@') -> nip05Verifier.lookup(v)
            else -> null
        }
    }

    private fun mutate(busyMsg: String, op: suspend (DriveManifest) -> DriveManifest) {
        val cur = manifest ?: return
        viewModelScope.launch {
            _busy.value = busyMsg
            runCatching { op(cur) }
                .onSuccess { m -> manifest = m; publishReady() }
                .onFailure { _state.value = DriveUiState.Error(it.message ?: "Operazione non riuscita.") }
            _busy.value = null
        }
    }
}
