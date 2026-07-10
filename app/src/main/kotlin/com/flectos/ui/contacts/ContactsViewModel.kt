package com.flectos.ui.contacts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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

    private val _addError = MutableStateFlow<String?>(null)
    val addError: StateFlow<String?> = _addError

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
    fun addContact(input: String) {
        viewModelScope.launch {
            _addError.value = null
            val t = input.trim()
            val pubkey: String? = when {
                t.matches(Regex("^[0-9a-fA-F]{64}$")) -> t.lowercase()
                t.startsWith("npub1") -> runCatching { Bech32.decode(t).takeIf { it.length == 64 } }.getOrNull()
                t.contains("@") -> nip05Verifier.lookup(t)
                else -> null
            }
            if (pubkey == null) {
                _addError.value = "Inserisci una npub1…, una pubkey hex o un NIP-05 (nome@dominio)"
                return@launch
            }
            savedContactRepository.save(pubkey)
        }
    }

    fun removeContact(pubkey: String) {
        viewModelScope.launch { savedContactRepository.remove(pubkey) }
    }
}
