package com.flectos.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.repository.BlossomBlob
import com.flectos.data.repository.BlossomStorageRepository
import com.flectos.data.repository.DriveRepository
import com.flectos.data.repository.ManifestLoad
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.flectos.R
import com.flectos.util.ErroreUi

sealed interface StorageCleanupState {
    object Loading : StorageCleanupState
    data class Ready(val orphans: List<BlossomBlob>, val reclaimable: Long) : StorageCleanupState
    /** Il motivo, come descrittore: il dettaglio tecnico resta dov'e'. */
    data class Error(val errore: ErroreUi) : StorageCleanupState
}

/**
 * "Libera spazio": elenca i blob sul Blossom di Flectos e individua gli ORFANI
 * (non referenziati dal manifest Drive corrente: chunk di file eliminati, vecchie
 * versioni dell'indice). Solo gli orfani sono eliminabili → i file in uso e
 * l'indice corrente non si possono cancellare per errore.
 */
@HiltViewModel
class StorageCleanupViewModel @Inject constructor(
    private val blossomStorage: BlossomStorageRepository,
    private val driveRepository: DriveRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<StorageCleanupState>(StorageCleanupState.Loading)
    val state: StateFlow<StorageCleanupState> = _state.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    init { load() }

    fun load() {
        _state.value = StorageCleanupState.Loading
        viewModelScope.launch {
            when (val m = driveRepository.loadManifest()) {
                is ManifestLoad.Error -> _state.value =
                    StorageCleanupState.Error(ErroreUi(m.messageRes))
                // Stato Unreadable/Offline: senza sapere cosa è referenced non è
                // sicuro elencare orfani (potremmo suggerire l'eliminazione di
                // file in uso). Trattiamo come errore temporaneo, l'utente riprova.
                ManifestLoad.Unreadable -> _state.value =
                    StorageCleanupState.Error(ErroreUi(R.string.drive_error_pointer))
                ManifestLoad.Offline -> _state.value =
                    StorageCleanupState.Error(ErroreUi(R.string.drive_error_offline))
                // Absent = Drive mai esistito → equivalente a Ok con sha=null
                // (referenced vuoto, TUTTI i blob appaiono come orfani). È il
                // path normale al primo avvio / primo Drive, prima sicuro.
                is ManifestLoad.Absent -> {
                    val blobs = runCatching { blossomStorage.list() }.getOrDefault(emptyList())
                    _state.value = StorageCleanupState.Ready(blobs, blobs.sumOf { it.size })
                }
                is ManifestLoad.Ok -> {
                    val referenced = buildSet {
                        m.sha?.let { add(it) }
                        m.manifest.files.forEach { f -> f.chunks.forEach { add(it.sha256) } }
                        m.manifest.shares.forEach { add(it.sha) } // condivisioni attive
                    }
                    val blobs = runCatching { blossomStorage.list() }.getOrDefault(emptyList())
                    val orphans = blobs.filter { it.sha256 !in referenced }
                    _state.value = StorageCleanupState.Ready(orphans, orphans.sumOf { it.size })
                }
            }
        }
    }

    /** Elimina i blob indicati (tutti orfani/sicuri) — selezione o "elimina tutto". */
    fun deleteBlobs(blobs: List<BlossomBlob>, onDone: () -> Unit) {
        if (blobs.isEmpty()) return
        viewModelScope.launch {
            _busy.value = true
            for (b in blobs) runCatching { blossomStorage.delete(b.sha256) }
            _busy.value = false
            onDone()
            load()
        }
    }
}
