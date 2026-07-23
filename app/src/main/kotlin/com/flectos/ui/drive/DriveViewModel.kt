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

@HiltViewModel
class DriveViewModel @Inject constructor(
    private val driveRepository: DriveRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<DriveUiState>(DriveUiState.Loading)
    val state: StateFlow<DriveUiState> = _state.asStateFlow()

    /** Messaggio di avanzamento (upload/download/op) o null se inattivo. */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    /** Id dei file selezionati (multi-selezione). Vuoto = modalità normale. */
    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    private var manifest: DriveManifest? = null
    private var currentFolder = "/"

    init { load() }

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
                is ManifestLoad.Ok -> { manifest = r.manifest; currentFolder = "/"; publishReady() }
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
