package com.flectos.ui.drive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.repository.DriveRepository
import com.flectos.data.repository.ManifestLoad
import com.flectos.domain.drive.DriveEntry
import com.flectos.domain.drive.DriveManifest
import com.flectos.domain.drive.filesIn
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

sealed interface DriveUiState {
    object Loading : DriveUiState
    object NoKey : DriveUiState // login con signer esterno: Drive non ancora disponibile
    data class Ready(val files: List<DriveEntry>) : DriveUiState
    data class Error(val message: String) : DriveUiState
}

@HiltViewModel
class DriveViewModel @Inject constructor(
    private val driveRepository: DriveRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<DriveUiState>(DriveUiState.Loading)
    val state: StateFlow<DriveUiState> = _state.asStateFlow()

    /** Messaggio di avanzamento (upload/download) o null se inattivo. */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private var manifest: DriveManifest? = null

    init { load() }

    fun load() {
        _state.value = DriveUiState.Loading
        viewModelScope.launch {
            when (val r = driveRepository.loadManifest()) {
                is ManifestLoad.Ok -> { manifest = r.manifest; _state.value = DriveUiState.Ready(r.manifest.filesIn("/")) }
                is ManifestLoad.NoKey -> _state.value = DriveUiState.NoKey
                is ManifestLoad.Error -> _state.value = DriveUiState.Error(r.message)
            }
        }
    }

    fun upload(input: InputStream, size: Long, name: String, mime: String) {
        val cur = manifest ?: return
        viewModelScope.launch {
            _busy.value = "Carico…"
            runCatching {
                driveRepository.uploadFile(input, size, name, mime, cur) { done, total ->
                    _busy.value = "Carico… $done/$total"
                }
            }.onSuccess { m -> manifest = m; _state.value = DriveUiState.Ready(m.filesIn("/")) }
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

    fun delete(entry: DriveEntry) {
        val cur = manifest ?: return
        viewModelScope.launch {
            runCatching { driveRepository.deleteFile(entry.id, cur) }
                .onSuccess { m -> manifest = m; _state.value = DriveUiState.Ready(m.filesIn("/")) }
                .onFailure { _state.value = DriveUiState.Error(it.message ?: "Eliminazione non riuscita.") }
        }
    }
}
