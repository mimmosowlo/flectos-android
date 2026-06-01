package com.flectos.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.repository.ContactRepository
import com.flectos.data.repository.MessageRepository
import com.flectos.domain.crypto.Bech32
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val repository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val keyManager: KeyManager,
    private val appState: AppStateTracker,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    val contactPubkey: String = checkNotNull(savedStateHandle["pubkey"])

    init {
        appState.activeChat = contactPubkey
    }

    val messages: StateFlow<List<MessageEntity>> =
        repository.getMessages(contactPubkey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val myPublicKey: String? get() = keyManager.getPublicKeyHex()

    val contactNickname: StateFlow<String?> = contactRepository.getNickname(contactPubkey)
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

    fun clearError() { _sendError.value = null }

    override fun onCleared() {
        super.onCleared()
        if (appState.activeChat == contactPubkey) appState.activeChat = null
    }
}
