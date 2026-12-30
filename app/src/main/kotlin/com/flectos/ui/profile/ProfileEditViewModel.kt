package com.flectos.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.RelayRepository
import com.flectos.data.remote.Nip96Uploader
import com.flectos.data.repository.ProfileRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.flectos.R
import com.flectos.util.ErroreUi

/**
 * Editor del profilo Nostr (kind:0). Pre-compila i campi dal proprio kind:0,
 * consente upload avatar/banner (NIP-96, immagini pubbliche) e pubblica
 * l'aggiornamento (merge sull'ultimo kind:0). Parità con il web.
 */
@HiltViewModel
class ProfileEditViewModel @Inject constructor(
    private val profileRepository: ProfileRepository,
    private val nip96: Nip96Uploader,
    private val relayRepository: RelayRepository,
) : ViewModel() {

    private val _initialFields = MutableStateFlow<Map<String, String>>(emptyMap())

    private val _fields = MutableStateFlow<Map<String, String>>(emptyMap())
    val fields: StateFlow<Map<String, String>> = _fields

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving

    // null | "picture" | "banner"
    private val _uploading = MutableStateFlow<String?>(null)
    val uploading: StateFlow<String?> = _uploading

    /** Descrittore, non frase: vedi `ErroreUi`. */
    private val _error = MutableStateFlow<ErroreUi?>(null)
    val error: StateFlow<ErroreUi?> = _error

    private val _saved = MutableStateFlow(false)
    val saved: StateFlow<Boolean> = _saved

    val hasUnsavedChanges: StateFlow<Boolean> = combine(_fields, _initialFields, _loading, _saved) { cur, initial, isLoading, isSaved ->
        !isLoading && !isSaved && cur != initial
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // Rispetta il gate privacy "Mostra avatar esterni": se spento, non scarica
    // foto/banner remoti dal server che li ospita; mostra solo le immagini appena
    // scelte dal telefono (in memoria locale).
    val showExternalAvatars: StateFlow<Boolean> = relayRepository.showExternalAvatars
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _localPicture = MutableStateFlow<ByteArray?>(null)
    val localPicture: StateFlow<ByteArray?> = _localPicture

    private val _localBanner = MutableStateFlow<ByteArray?>(null)
    val localBanner: StateFlow<ByteArray?> = _localBanner

    init {
        viewModelScope.launch {
            val loaded = profileRepository.getSelfProfileMeta()
            _initialFields.value = loaded
            _fields.value = loaded
            _loading.value = false
        }
    }

    fun get(key: String): String = _fields.value[key] ?: ""

    fun setField(key: String, value: String) {
        _fields.update { it + (key to value) }
    }

    fun uploadImage(bytes: ByteArray, mimeType: String, fileName: String, field: String) {
        if (_uploading.value != null) return
        viewModelScope.launch {
            _uploading.value = field; _error.value = null
            try {
                val prepared = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    com.flectos.util.ImageCompressor.prepareForUpload(
                        bytes = bytes,
                        mimeType = mimeType,
                        compress = false,
                        stripMetadata = true,
                    )
                }
                if (!com.flectos.util.isSafeForPublicImageUpload(mimeType, prepared)) {
                    _error.value = ErroreUi(R.string.profile_error_upload)
                    return@launch
                }
                val uploadName = if (
                    prepared.mimeType == "image/jpeg" &&
                    !fileName.endsWith(".jpg", ignoreCase = true) &&
                    !fileName.endsWith(".jpeg", ignoreCase = true)
                ) {
                    fileName.substringBeforeLast('.', fileName) + ".jpg"
                } else {
                    fileName
                }
                val url = nip96.upload(prepared.bytes, prepared.mimeType, uploadName, relayRepository.uploadServer.first())
                setField(field, url)
                if (field == "picture") _localPicture.value = prepared.bytes
                else if (field == "banner") _localBanner.value = prepared.bytes
            } catch (e: Exception) {
                _error.value = ErroreUi(R.string.profile_error_upload)
            } finally {
                _uploading.value = null
            }
        }
    }

    fun save() {
        if (_saving.value) return
        viewModelScope.launch {
            _saving.value = true; _error.value = null
            try {
                profileRepository.publishProfile(_fields.value)
                _saved.value = true
            } catch (e: Exception) {
                _error.value = ErroreUi(R.string.profile_error_save, e.message)
            } finally {
                _saving.value = false
            }
        }
    }

    fun reportImageReadError(error: ErroreUi) { _error.value = error }

    fun clearError() { _error.value = null }
}
