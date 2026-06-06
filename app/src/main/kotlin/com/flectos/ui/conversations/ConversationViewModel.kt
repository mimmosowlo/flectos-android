package com.flectos.ui.conversations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.MessageDao
import com.flectos.data.local.ReadStatusRepository
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.RelayStatus
import com.flectos.data.repository.ContactRepository
import com.flectos.data.repository.MessageRepository
import com.flectos.data.repository.ProfileRepository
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
    val isOwn: Boolean,
    val unreadCount: Int = 0
)

data class MessageSearchResult(
    val messageId: String,
    val conversationId: String,
    val content: String,
    val createdAt: Long,
    val isOwn: Boolean
)

@HiltViewModel
class ConversationViewModel @Inject constructor(
    private val repository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val profileRepository: ProfileRepository,
    private val wsClient: NostrWebSocketClient,
    private val keyManager: KeyManager,
    private val relayRepository: RelayRepository,
    private val messageDao: MessageDao,
    private val readStatusRepository: ReadStatusRepository
) : ViewModel() {

    private val _conversations = MutableStateFlow<List<ConversationItem>>(emptyList())
    val conversations: StateFlow<List<ConversationItem>> = _conversations

    /**
     * Mostra solo i relay configurati dall'utente (non i DISCOVERY_RELAYS interni).
     * Reattivo: si aggiorna sia quando l'utente cambia i relay nelle impostazioni
     * sia quando lo stato di connessione cambia.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val relayStatuses: StateFlow<Map<String, RelayStatus>> = relayRepository.relays
        .flatMapLatest { userRelays ->
            wsClient.relayStatuses.map { allStatuses ->
                allStatuses.filterKeys { it in userRelays }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val nicknames: StateFlow<Map<String, String>> = contactRepository.getAllNicknames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val publicKey: String? get() = keyManager.getPublicKeyHex()

    /**
     * Mappa pubkey → profilo NIP-01 (nome/picture/nip05/verificato). Costruita
     * reattivamente dall'insieme corrente dei contatti: ogni volta che cambia
     * la lista delle conversazioni, ri-sottoscriviamo a `getProfiles(pubkeys)`.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val profiles: StateFlow<Map<String, ProfileEntity>> = _conversations
        .map { convs -> convs.map { it.contactPubkey }.distinct() }
        .distinctUntilChanged()
        .flatMapLatest { pubkeys ->
            if (pubkeys.isEmpty()) flowOf(emptyMap())
            else profileRepository.getProfiles(pubkeys)
                .map { list -> list.associateBy { it.pubkey } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    init {
        loadConversations()
        observeConversationsForProfileSub()
        connectAndSubscribe()
    }

    private fun loadConversations() {
        // combine() accetta lambda suspend: possiamo chiamare messageDao.countUnread
        // (suspend) direttamente nel blocco senza operatori aggiuntivi.
        combine(
            repository.getConversations(),
            readStatusRepository.getAllLastRead()
        ) { messages, lastRead ->
            messages.map { msg ->
                val since = lastRead[msg.conversationId] ?: 0L
                val unread = messageDao.countUnread(msg.conversationId, since)
                ConversationItem(
                    contactPubkey = msg.conversationId,
                    lastMessage = msg.content.take(60),
                    lastTimestamp = msg.createdAt,
                    isOwn = msg.isOwn,
                    unreadCount = unread
                )
            }
        }
        .onEach { _conversations.value = it }
        .launchIn(viewModelScope)
    }

    /**
     * Quando l'insieme dei contatti cambia, aggiorna la subscription kind:0
     * tracciando i nuovi authors. ProfileRepository è idempotente: se l'insieme
     * non cambia non riemette la REQ.
     */
    private fun observeConversationsForProfileSub() {
        _conversations
            .map { it.map { c -> c.contactPubkey }.toSet() }
            .distinctUntilChanged()
            .onEach { contacts ->
                profileRepository.setTrackedContacts(contacts, keyManager.getPublicKeyHex())
            }
            .launchIn(viewModelScope)
    }

    private fun connectAndSubscribe() {
        val pubkey = keyManager.getPublicKeyHex() ?: return
        // Registra la subscription PRIMA di connettere i relay (FIX S55).
        viewModelScope.launch { repository.subscribeToMessages(pubkey) }
        // Osserva i relay reattivamente: ogni volta che l'utente li modifica
        // dalle impostazioni, DataStore emette → wsClient.updateRelays aggiorna
        // le connessioni. La prima emissione stabilisce la connessione iniziale.
        relayRepository.relays
            .onEach { relays -> wsClient.updateRelays(relays) }
            .launchIn(viewModelScope)
    }

    fun npubShort(pubkey: String): String = runCatching {
        val npub = Bech32.encode("npub", pubkey)
        "${npub.take(10)}…${npub.takeLast(6)}"
    }.getOrElse { "${pubkey.take(8)}…${pubkey.takeLast(6)}" }

    /**
     * Ordine di precedenza per il nome visualizzato:
     *  1. Nickname locale (manualmente impostato dall'utente)
     *  2. display_name dal kind:0
     *  3. name dal kind:0
     *  4. npub abbreviata
     */
    fun displayName(pubkey: String): String {
        val nick = nicknames.value[pubkey]?.ifBlank { null }
        if (nick != null) return nick
        val profile = profiles.value[pubkey]
        return profile?.displayName?.ifBlank { null }
            ?: profile?.name?.ifBlank { null }
            ?: npubShort(pubkey)
    }

    fun setNickname(pubkey: String, nickname: String) {
        viewModelScope.launch { contactRepository.setNickname(pubkey, nickname) }
    }

    fun deleteConversation(pubkey: String) {
        viewModelScope.launch { repository.deleteConversation(pubkey) }
    }

    private val _messageSearchResults = MutableStateFlow<List<MessageSearchResult>>(emptyList())
    val messageSearchResults: StateFlow<List<MessageSearchResult>> = _messageSearchResults

    fun searchInMessages(query: String) {
        viewModelScope.launch {
            val results = messageDao.searchMessages(query)
            _messageSearchResults.value = results.map {
                MessageSearchResult(it.id, it.conversationId, it.content, it.createdAt, it.isOwn)
            }
        }
    }

    fun clearMessageSearch() {
        _messageSearchResults.value = emptyList()
    }

    override fun onCleared() {
        super.onCleared()
        publicKey?.let { repository.unsubscribe(it) }
    }
}
