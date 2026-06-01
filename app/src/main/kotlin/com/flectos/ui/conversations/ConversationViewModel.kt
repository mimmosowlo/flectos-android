package com.flectos.ui.conversations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.RelayRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.RelayStatus
import com.flectos.data.repository.ContactRepository
import com.flectos.data.repository.MessageRepository
import com.flectos.domain.crypto.Bech32
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ConversationItem(
    val contactPubkey: String,
    val lastMessage: String,
    val lastTimestamp: Long,
    val isOwn: Boolean
)

@HiltViewModel
class ConversationViewModel @Inject constructor(
    private val repository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val wsClient: NostrWebSocketClient,
    private val keyManager: KeyManager,
    private val relayRepository: RelayRepository
) : ViewModel() {

    private val _conversations = MutableStateFlow<List<ConversationItem>>(emptyList())
    val conversations: StateFlow<List<ConversationItem>> = _conversations

    val relayStatuses: StateFlow<Map<String, RelayStatus>> = wsClient.relayStatuses

    val nicknames: StateFlow<Map<String, String>> = contactRepository.getAllNicknames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val publicKey: String? get() = keyManager.getPublicKeyHex()

    init {
        loadConversations()
        connectAndSubscribe()
    }

    private fun loadConversations() {
        repository.getConversations()
            .map { messages ->
                messages.map { msg ->
                    ConversationItem(
                        contactPubkey = msg.conversationId,
                        lastMessage = msg.content.take(60),
                        lastTimestamp = msg.createdAt,
                        isOwn = msg.isOwn
                    )
                }
            }
            .onEach { _conversations.value = it }
            .launchIn(viewModelScope)
    }

    private fun connectAndSubscribe() {
        val pubkey = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch {
            val relays = relayRepository.relays.first()
            // FIX S55: registra la subscription PRIMA di connettere i relay.
            repository.subscribeToMessages(pubkey)
            wsClient.updateRelays(relays)
        }
    }

    fun npubShort(pubkey: String): String = runCatching {
        val npub = Bech32.encode("npub", pubkey)
        "${npub.take(10)}…${npub.takeLast(6)}"
    }.getOrElse { "${pubkey.take(8)}…${pubkey.takeLast(6)}" }

    fun displayName(pubkey: String): String {
        val nick = nicknames.value[pubkey]
        return nick?.ifBlank { null } ?: npubShort(pubkey)
    }

    fun setNickname(pubkey: String, nickname: String) {
        viewModelScope.launch { contactRepository.setNickname(pubkey, nickname) }
    }

    fun deleteConversation(pubkey: String) {
        viewModelScope.launch { repository.deleteConversation(pubkey) }
    }

    override fun onCleared() {
        super.onCleared()
        publicKey?.let { repository.unsubscribe(it) }
    }
}
