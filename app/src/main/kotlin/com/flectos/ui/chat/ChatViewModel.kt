package com.flectos.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.ReadStatusRepository
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.repository.ContactRepository
import com.flectos.data.repository.MessageRepository
import com.flectos.data.repository.ProfileRepository
import com.flectos.domain.crypto.Bech32
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

// Sentinel: null = non ancora caricato (attendi prima di scrollare)

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val repository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val profileRepository: ProfileRepository,
    private val keyManager: KeyManager,
    private val appState: AppStateTracker,
    private val readStatusRepository: ReadStatusRepository,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    val contactPubkey: String = checkNotNull(savedStateHandle["pubkey"])
    val scrollToMessageId: String? = savedStateHandle["messageId"]

    // Epoch del momento in cui la chat è stata aperta l'ultima volta, prima
    // del markAsRead corrente. Usato da ChatScreen per il primo scroll
    // istantaneo al primo messaggio non letto.
    private val _firstUnreadTimestamp = MutableStateFlow<Long?>(null)
    val firstUnreadTimestamp: StateFlow<Long?> = _firstUnreadTimestamp

    init {
        appState.activeChat = contactPubkey
        viewModelScope.launch {
            // Leggi il lastRead PRIMA di aggiornarlo: serve per calcolare il
            // primo messaggio non letto al momento dell'apertura della chat.
            val lastRead = readStatusRepository.getAllLastRead().first()
            _firstUnreadTimestamp.value = lastRead[contactPubkey] ?: 0L

            profileRepository.setTrackedContacts(
                contactPubkeys = setOf(contactPubkey),
                mySelfPubkey = keyManager.getPublicKeyHex()
            )
            profileRepository.verifyNip05IfNeeded(contactPubkey)
            readStatusRepository.markAsRead(contactPubkey)
        }
    }

    val messages: StateFlow<List<MessageEntity>> =
        repository.getMessages(contactPubkey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val myPublicKey: String? get() = keyManager.getPublicKeyHex()

    val contactNickname: StateFlow<String?> = contactRepository.getNickname(contactPubkey)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Profilo NIP-01 del contatto (nome/picture/nip05 + verifica). Null = non ancora in cache. */
    val contactProfile: StateFlow<ProfileEntity?> = profileRepository.getProfile(contactPubkey)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val npubDisplayName: String get() = runCatching {
        val npub = Bech32.encode("npub", contactPubkey)
        "${npub.take(10)}…${npub.takeLast(6)}"
    }.getOrElse { "${contactPubkey.take(8)}…${contactPubkey.takeLast(6)}" }

    val conversationsForForward: StateFlow<List<Pair<String, String>>> = combine(
        repository.getConversations(),
        contactRepository.getAllNicknames()
    ) { msgs, nicknames ->
        msgs.filter { it.conversationId != contactPubkey }
            .map { msg ->
                val nick = nicknames[msg.conversationId]?.ifBlank { null }
                msg.conversationId to (nick ?: npubShort(msg.conversationId))
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun npubShort(pubkey: String): String = runCatching {
        val npub = Bech32.encode("npub", pubkey)
        "${npub.take(10)}…${npub.takeLast(6)}"
    }.getOrElse { "${pubkey.take(8)}…${pubkey.takeLast(6)}" }

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending

    private val _sendError = MutableStateFlow<String?>(null)
    val sendError: StateFlow<String?> = _sendError

    fun sendMessage(content: String) {
        if (content.isBlank() || _sending.value) return
        viewModelScope.launch {
            _sending.value = true; _sendError.value = null
            try { repository.sendMessage(content.trim(), contactPubkey) }
            catch (e: Exception) { _sendError.value = "Invio fallito: ${e.message}" }
            finally { _sending.value = false }
        }
    }

    fun setNickname(nickname: String) {
        viewModelScope.launch { contactRepository.setNickname(contactPubkey, nickname) }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch { repository.deleteMessage(messageId) }
    }

    fun forwardMessage(content: String, targetPubkey: String) {
        viewModelScope.launch {
            try { repository.sendMessage(content, targetPubkey) }
            catch (e: Exception) { _sendError.value = "Inoltro fallito: ${e.message}" }
        }
    }

    val initialDraft: String = savedStateHandle["draft"] ?: ""
    fun saveDraft(text: String) { savedStateHandle["draft"] = text }

    fun clearError() { _sendError.value = null }

    override fun onCleared() {
        super.onCleared()
        if (appState.activeChat == contactPubkey) appState.activeChat = null
    }
}
