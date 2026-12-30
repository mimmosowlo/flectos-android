package com.flectos.ui.contacts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.R
import com.flectos.data.local.RelayRepository
import com.flectos.data.remote.Nip05Verifier
import com.flectos.data.repository.ContactRepository
import com.flectos.data.repository.ProfileRepository
import com.flectos.data.repository.SavedContactRepository
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.crypto.Bech32
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ContactsViewModel @Inject constructor(
    private val savedContactRepository: SavedContactRepository,
    private val profileRepository: ProfileRepository,
    private val contactRepository: ContactRepository,
    private val relayRepository: RelayRepository,
    private val nip05Verifier: Nip05Verifier,
) : ViewModel() {

    data class ContactRow(val pubkey: String, val displayName: String, val pictureUrl: String?)

    val showExternalAvatars: StateFlow<Boolean> = relayRepository.showExternalAvatars
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /**
     * L'errore e' un RIFERIMENTO a una stringa, non una frase gia' scritta.
     *
     * Una frase risolta qui resterebbe nella lingua di quando e' stata
     * prodotta: cambiando lingua con l'errore a schermo, l'errore non
     * cambierebbe. Vedi la nota su `LoginUiState.Error`.
     */
    private val _adding = MutableStateFlow(false)
    val adding: StateFlow<Boolean> = _adding

    private val _addError = MutableStateFlow<Int?>(null)
    val addError: StateFlow<Int?> = _addError

    val contacts: StateFlow<List<ContactRow>> = savedContactRepository.contacts()
        .flatMapLatest { saved ->
            if (saved.isEmpty()) flowOf(emptyList())
            else combine(
                profileRepository.getProfiles(saved.map { it.pubkey }),
                contactRepository.getAllNicknames()
            ) { profiles, nicknames ->
                val pmap = profiles.associateBy { it.pubkey }
                saved.map { s ->
                    ContactRow(
                        pubkey = s.pubkey,
                        displayName = DisplayNameResolver.resolve(nicknames[s.pubkey], pmap[s.pubkey], s.pubkey),
                        pictureUrl = pmap[s.pubkey]?.picture
                    )
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun clearAddError() { _addError.value = null }

    /** Aggiunge un contatto da npub / hex / NIP-05 (nome@dominio). */
    fun addContact(input: String, onAdded: () -> Unit = {}) {
        if (_adding.value) return
        viewModelScope.launch {
            _adding.value = true
            _addError.value = null
            try {
                val t = input.trim()
                val pubkey: String? = when {
                    t.matches(Regex("^[0-9a-fA-F]{64}$")) -> t.lowercase()
                    t.startsWith("npub1") -> runCatching { Bech32.decode(t).takeIf { it.length == 64 } }.getOrNull()
                    t.contains("@") -> nip05Verifier.lookup(t)
                    else -> null
                }
                if (pubkey == null) {
                    _addError.value = R.string.contacts_add_invalid
                    return@launch
                }
                savedContactRepository.save(pubkey)
                onAdded()
            } finally {
                _adding.value = false
            }
        }
    }

    fun removeContact(pubkey: String) {
        viewModelScope.launch { savedContactRepository.remove(pubkey) }
    }
}
