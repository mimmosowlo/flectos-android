package com.flectos.ui.conversations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.MessageDao
import com.flectos.data.local.ReadStatusRepository
import com.flectos.data.local.countUnreadForConversations
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.entities.PendingGroupInviteEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.RelayStatus
import com.flectos.data.repository.ContactRepository
import com.flectos.data.repository.GroupRepository
import com.flectos.data.repository.MessageRepository
import com.flectos.data.repository.PendingGroupInviteRepository
import com.flectos.data.repository.ProfileRepository
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.NpubUtils
import com.flectos.R
import com.flectos.util.ErroreUi
import kotlinx.coroutines.CancellationException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ConversationItem(
    val contactPubkey: String,
    val lastMessage: String,
    val lastTimestamp: Long,
    val isOwn: Boolean,
    val unreadCount: Int = 0,
    val hasOwnMessage: Boolean = false,
    val lastCall: com.flectos.data.local.entities.CallRecordEntity? = null,
    val showCallPreview: Boolean = false,
    val hasOwnCall: Boolean = false,
)

data class MessageSearchResult(
    val messageId: String,
    val conversationId: String,
    val content: String,
    val createdAt: Long,
    val isOwn: Boolean,
    val groupId: String? = null,
    val mediaName: String? = null,
)

@HiltViewModel
class ConversationViewModel @Inject constructor(
    private val repository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val profileRepository: ProfileRepository,
    private val groupRepository: GroupRepository,
    private val wsClient: NostrWebSocketClient,
    private val callSignaling: com.flectos.data.repository.CallSignalingRepository,
    private val keyManager: KeyManager,
    private val relayRepository: RelayRepository,
    private val messageDao: MessageDao,
    private val readStatusRepository: ReadStatusRepository,
    private val inboxRepository: com.flectos.data.repository.InboxRepository,
    private val entitlementRepository: com.flectos.data.repository.EntitlementRepository,
    private val pendingInvitesRepo: PendingGroupInviteRepository,
    private val backupRepository: dagger.Lazy<com.flectos.data.backup.BackupRepository>,
    private val relaySession: com.flectos.data.remote.RelaySession,
    private val savedContactRepository: com.flectos.data.repository.SavedContactRepository,
    private val blockRepository: com.flectos.data.repository.BlockRepository,
    private val draftRepository: com.flectos.data.repository.DraftRepository,
    private val callHistoryDao: com.flectos.data.local.CallHistoryDao,
    private val pushSettings: com.flectos.data.push.PushSettings,
    private val batteryOptimizationMonitor: com.flectos.data.push.BatteryOptimizationMonitor,
) : ViewModel() {

    val pushMode: StateFlow<com.flectos.data.push.PushMode> = pushSettings.mode
    val isIgnoringBatteryOptimizations: StateFlow<Boolean> = batteryOptimizationMonitor.isIgnoring
    val batteryBannerDismissed: StateFlow<Boolean> = pushSettings.batteryBannerDismissed
    val onboardingPromptCompleted: StateFlow<Boolean> = pushSettings.onboardingPromptCompleted

    fun refreshBatteryOptimization() = batteryOptimizationMonitor.refresh()
    fun dismissBatteryBanner() = pushSettings.setBatteryBannerDismissed(true)
    fun markOnboardingPromptCompleted() = pushSettings.markOnboardingPromptCompleted()

    private val _conversations = MutableStateFlow<List<ConversationItem>>(emptyList())
    val conversations: StateFlow<List<ConversationItem>> = _conversations

    val myPubkey: String? get() = keyManager.getPublicKeyHex()

    /**
     * Mostra solo i relay configurati dall'utente (non i DISCOVERY_RELAYS interni).
     * Reattivo: si aggiorna sia quando l'utente cambia i relay nelle impostazioni
     * sia quando lo stato di connessione cambia.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val relayStatuses: StateFlow<Map<String, RelayStatus>> = combine(
        relayRepository.relays,
        // L'attivazione inbox è per-identità. La pubkey si legge una volta sola: uno
        // switch di account riavvia l'app (SettingsViewModel.switchAccount), quindi
        // questo ViewModel viene ricostruito con l'identità giusta.
        keyManager.getPublicKeyHex()?.let { relayRepository.inboxEnabled(it) } ?: flowOf(false),
        relayRepository.inboxHost,
    ) { userRelays, inboxOn, host ->
        // Includi anche l'inbox Flectos (quando attivo) tra i relay mostrati in chat:
        // il service già lo connette, quindi ne vediamo lo stato REALE. Parità web.
        val set = userRelays.toMutableSet()
        if (inboxOn) keyManager.getPublicKeyHex()?.let { set.add(RelayRepository.inboxRelayUrl(host, it)) }
        set as Set<String>
    }
        .flatMapLatest { effective ->
            wsClient.relayStatuses.map { allStatuses ->
                allStatuses.filterKeys { it in effective }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val isConnectingRelays: StateFlow<Boolean> = relayStatuses
        .map { statuses ->
            statuses.isEmpty() ||
                (statuses.values.none { it == RelayStatus.CONNECTED } &&
                    statuses.values.any { it == RelayStatus.CONNECTING })
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing

    fun refreshRelays() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                relaySession.wakeForPush()
                kotlinx.coroutines.withTimeoutOrNull(2200L) {
                    relayStatuses.first { statuses ->
                        statuses.values.any { it == RelayStatus.CONNECTED }
                    }
                    kotlinx.coroutines.delay(500L)
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    val showExternalAvatars: StateFlow<Boolean> = relayRepository.showExternalAvatars
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // Parità col web: di default TRUE (RelayRepository). Esposto come StateFlow
    // per la Compose che lo consuma in ConversationListScreen.
    val showConversationPreview: StateFlow<Boolean> = relayRepository.showConversationPreview
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val pinnedConversations: StateFlow<Set<String>> =
        (keyManager.getPublicKeyHex()?.let { relayRepository.pinnedConversations(it) } ?: flowOf(emptySet()))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val mutedConversations: StateFlow<Set<String>> =
        (keyManager.getPublicKeyHex()?.let { relayRepository.mutedConversations(it) } ?: flowOf(emptySet()))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val manualUnreadConversations: StateFlow<Set<String>> =
        (keyManager.getPublicKeyHex()?.let { relayRepository.manualUnreadConversations(it) } ?: flowOf(emptySet()))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val archivedConversations: StateFlow<Set<String>> =
        (keyManager.getPublicKeyHex()?.let { relayRepository.archivedConversations(it) } ?: flowOf(emptySet()))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val drafts: StateFlow<Map<String, String>> =
        draftRepository.observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    fun togglePinConversation(conversationId: String) {
        val pk = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch { relayRepository.togglePinnedConversation(pk, conversationId) }
    }

    fun toggleMuteConversation(conversationId: String) {
        val pk = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch { relayRepository.toggleMutedConversation(pk, conversationId) }
    }

    fun setManualUnread(conversationId: String, unread: Boolean, isGroup: Boolean = false) {
        val pk = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch {
            relayRepository.setManualUnreadConversation(pk, conversationId, unread)
            if (!unread && !isGroup) readStatusRepository.markAsRead(conversationId)
        }
    }

    fun toggleArchiveConversation(conversationId: String) {
        val pk = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch { relayRepository.toggleArchivedConversation(pk, conversationId) }
    }

    val nicknames: StateFlow<Map<String, String>> = contactRepository.getAllNicknames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val savedContactPubkeys: StateFlow<Set<String>> = savedContactRepository.contactPubkeys()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    /**
     * Inviti di gruppo in attesa di consenso (Accept/Decline). Esposti in cima alla
     * ConversationListScreen, parità web (`declinedGroupInvitesStore`). Si svuota
     * automaticamente alla decisione: l'utente accetta (group + flush) o rifiuta
     * (tombstone declinedGroupInvitesStore, replay ignorato).
     */
    val pendingGroupInvites: StateFlow<List<PendingGroupInviteEntity>> =
        pendingInvitesRepo.observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun acceptPendingInvite(groupId: String, senderPubkey: String) {
        groupAction { groupRepository.acceptPendingInvite(groupId, senderPubkey) }
    }

    fun declinePendingInvite(groupId: String, senderPubkey: String) {
        groupAction { groupRepository.declinePendingInvite(groupId, senderPubkey) }
    }

    private val _groupActionError = MutableStateFlow<ErroreUi?>(null)
    val groupActionError: StateFlow<ErroreUi?> = _groupActionError
    fun clearGroupActionError() { _groupActionError.value = null }
    private fun groupAction(action: suspend () -> Unit) {
        viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _groupActionError.value = ErroreUi(R.string.group_action_save_failed) }
        }
    }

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

    private val _availableBackup = MutableStateFlow<com.flectos.data.backup.BackupPointerService.Pointer?>(null)
    val availableBackup: StateFlow<com.flectos.data.backup.BackupPointerService.Pointer?> = _availableBackup.asStateFlow()

    private val _restoringBackup = MutableStateFlow(false)
    val restoringBackup: StateFlow<Boolean> = _restoringBackup.asStateFlow()

    private val _backupRestoreFailed = MutableStateFlow(false)
    val backupRestoreFailed: StateFlow<Boolean> = _backupRestoreFailed.asStateFlow()

    fun restoreAvailableBackup() {
        if (_restoringBackup.value) return
        val ptr = _availableBackup.value ?: return
        val pk = keyManager.getPublicKeyHex() ?: return
        _restoringBackup.value = true
        _backupRestoreFailed.value = false
        viewModelScope.launch {
            runCatching { backupRepository.get().doRestore() }
                .onSuccess {
                    runCatching { relayRepository.setBackupPromptHandledSha(pk, ptr.sha256) }
                    _availableBackup.value = null
                }
                .onFailure {
                    _backupRestoreFailed.value = true
                }
            _restoringBackup.value = false
        }
    }

    fun dismissBackupBanner() {
        val ptr = _availableBackup.value ?: return
        val pk = keyManager.getPublicKeyHex() ?: return
        _availableBackup.value = null
        _backupRestoreFailed.value = false
        viewModelScope.launch {
            runCatching { relayRepository.setBackupPromptHandledSha(pk, ptr.sha256) }
        }
    }

    init {
        loadConversations()
        observeConversationsForProfileSub()
        connectAndSubscribe()
        checkGuidedBackupRestore()
    }

    private fun checkGuidedBackupRestore() {
        val pk = keyManager.getPublicKeyHex() ?: return
        // Mai con signer esterno (Amber/NIP-46): evita prompt di decifratura non richiesti all'avvio.
        if (keyManager.isExternalSignerLogin()) return
        viewModelScope.launch {
            kotlinx.coroutines.delay(1_500L)
            val ptr = runCatching { backupRepository.get().lastBackupInfo() }.getOrNull() ?: return@launch
            val handled = runCatching { relayRepository.backupPromptHandledSha(pk) }.getOrNull()
            if (handled?.equals(ptr.sha256, ignoreCase = true) == true) return@launch
            _availableBackup.value = ptr
        }
    }

    private fun loadConversations() {
        combine(
            repository.getConversations(),
            readStatusRepository.getAllLastRead(),
            messageDao.observeConversationsWithOwnMessages(),
            blockRepository.blockedPubkeys(),
            callHistoryDao.observeAll(),
        ) { messages, lastRead, ownConvIds, blocked, calls ->
            val visible = messages.filter { it.conversationId !in blocked }
            val ownSet = ownConvIds.toSet()
            val counts = messageDao.countUnreadForConversations(
                visible.associate { it.conversationId to (lastRead[it.conversationId] ?: 0L) }
            )
            val lastSentByPeer = messageDao.getLastSentTimestamps()
                .associate { it.conversationId to it.lastSent }
            val messageSummaries = visible.map { msg ->
                com.flectos.domain.calls.CallConversationPolicy.MessageConvSummary(
                    contactPubkey = msg.conversationId,
                    lastMessage = msg.content.take(60),
                    lastMessageTimestamp = msg.createdAt,
                    isOwn = msg.isOwn,
                    unreadMessageCount = counts[msg.conversationId] ?: 0,
                    hasOwnMessage = msg.conversationId in ownSet || msg.isOwn,
                )
            }
            com.flectos.domain.calls.CallConversationPolicy.mergeConversationsWithCalls(
                messages = messageSummaries,
                calls = calls,
                lastReadByPeer = lastRead,
                lastOwnMessageAtByPeer = lastSentByPeer,
                blocked = blocked,
            ).map { row ->
                ConversationItem(
                    contactPubkey = row.contactPubkey,
                    lastMessage = row.lastMessage,
                    lastTimestamp = row.lastTimestamp,
                    isOwn = row.isOwn,
                    unreadCount = row.unreadCount,
                    hasOwnMessage = row.hasOwnMessage,
                    lastCall = row.lastCall,
                    showCallPreview = row.showCallPreview,
                    hasOwnCall = row.hasOwnCall,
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
        reconcileInbox()
        // Registra le subscription PRIMA di connettere i relay (FIX S55).
        // L'ownership della subscription dm-inbox appartiene a RelaySession
        // (chiusa solo al logout in RelaySession.stop() / disconnectAll()),
        // mai a ConversationViewModel.onCleared().
        viewModelScope.launch { repository.subscribeToMessages(pubkey) }
        // Segnalazione chiamate anche da QUI, non solo dal Service. Dall'API 35
        // un foreground service dataSync ha sei ore al giorno: esaurite quelle,
        // il Service non parte piu' e con lui spariva l'unica sottoscrizione ai
        // 21059 — nessuna chiamata sarebbe piu' arrivata, in silenzio. La
        // subscribe e' idempotente (dedup su subId e filtro identico), quindi
        // la ridondanza non costa nulla ed e' lo stesso schema gia' usato per i
        // messaggi.
        callSignaling.subscribe(pubkey)
        // Ripristina subscription kind:1060/39100/39101 per i gruppi già in DB.
        // Senza questa chiamata, dopo riavvio nessun messaggio di gruppo arriverebbe:
        // subscribeToGroupMessages() viene chiamata solo alla prima ricezione di
        // group_key/group_invite (gruppo nuovo), mai all'avvio per i gruppi esistenti.
        viewModelScope.launch { groupRepository.subscribeToGroupMessages() }
        // Osserva i relay reattivamente: ogni volta che l'utente li modifica
        // dalle impostazioni, DataStore emette → wsClient.updateRelays aggiorna
        // le connessioni. La prima emissione stabilisce la connessione iniziale.
        relayRepository.relays
            .onEach { relays -> wsClient.updateRelays(relays) }
            .launchIn(viewModelScope)
    }

    /**
     * Riconcilia l'inbox all'avvio (parità web 43b7d40): se l'entitlement inbox è
     * ATTIVO, assicura che l'inbox sia acceso e ripubblica il kind:10050 con l'inbox
     * incluso — così compare e riceve senza dover aprire le Impostazioni, e il 10050
     * non resta "clobberato" da una pubblicazione senza inbox. Best-effort.
     */
    private fun reconcileInbox() {
        viewModelScope.launch {
            val active = runCatching { entitlementRepository.status("inbox").active }.getOrNull() ?: return@launch
            // perVolontaDellUtente = false: questa e' la riconciliazione
            // automatica dell'avvio, non una scelta. Se l'utente aveva spento
            // l'inbox, activate() si ferma invece di riaccenderla -- prima
            // invece la riaccendeva a OGNI avvio e lo switch tornava indietro
            // da solo.
            if (active) runCatching { inboxRepository.activate(perVolontaDellUtente = false) }
        }
    }

    fun npubShort(pubkey: String): String = NpubUtils.npubShort(pubkey)

    fun displayName(pubkey: String): String =
        DisplayNameResolver.resolve(nicknames.value[pubkey], profiles.value[pubkey], pubkey)

    fun setNickname(pubkey: String, nickname: String) {
        viewModelScope.launch { contactRepository.setNickname(pubkey, nickname) }
    }

    fun deleteConversation(pubkey: String) {
        viewModelScope.launch {
            keyManager.getPublicKeyHex()?.let {
                relayRepository.clearManualUnreadConversation(it, pubkey)
                relayRepository.setArchivedConversation(it, pubkey, false)
            }
            repository.deleteConversation(pubkey)
        }
    }

    fun blockConversation(pubkey: String) {
        viewModelScope.launch { blockRepository.block(pubkey) }
    }

    private val _messageSearchResults = MutableStateFlow<List<MessageSearchResult>>(emptyList())
    val messageSearchResults: StateFlow<List<MessageSearchResult>> = _messageSearchResults

    fun searchInMessages(query: String) {
        viewModelScope.launch {
            val results = messageDao.searchMessages(query)
            _messageSearchResults.value = results.map {
                MessageSearchResult(it.id, it.conversationId, it.content, it.createdAt, it.isOwn, it.groupId, it.mediaName)
            }
        }
    }

    fun clearMessageSearch() {
        _messageSearchResults.value = emptyList()
    }
}
