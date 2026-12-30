package com.flectos.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.R
import com.flectos.util.ErroreUi
import com.flectos.data.local.MessageDao
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupMemberEntity
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.remote.Nip96Uploader
import com.flectos.data.repository.ContactRepository
import com.flectos.data.repository.GroupRepository
import com.flectos.data.repository.ProfileRepository
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.flectos.util.MAX_ATTACHMENT_BYTES
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class GroupViewModel @Inject constructor(
    private val groupRepository: GroupRepository,
    private val messageDao: MessageDao,
    private val keyManager: KeyManager,
    private val nip96: Nip96Uploader,
    private val relayRepository: RelayRepository,
    private val mediaCrypto: com.flectos.domain.crypto.MediaCrypto,
    private val blossom: com.flectos.data.remote.BlossomUploader,
    private val profileRepository: ProfileRepository,
    private val contactRepository: ContactRepository,
    private val blockRepository: com.flectos.data.repository.BlockRepository,
    private val savedContactRepository: com.flectos.data.repository.SavedContactRepository,
    private val reactionRepository: com.flectos.data.repository.ReactionRepository,
    private val pinnedMessageRepository: com.flectos.data.repository.PinnedMessageRepository,
    private val draftRepository: com.flectos.data.repository.DraftRepository,
    private val deliveryTrace: com.flectos.data.remote.DeliveryTraceStore,
    private val ephemeralTimerRepository: com.flectos.data.repository.EphemeralTimerRepository,
    private val outbox: com.flectos.data.repository.OutboxRepository,
    private val messageRepository: com.flectos.data.repository.MessageRepository,
    private val identityChangeRepository: com.flectos.data.repository.IdentityChangeRepository,
) : ViewModel() {

    /** Stato di invio dei propri messaggi di gruppo ancora in coda (vedi ChatViewModel). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val sendStates: StateFlow<Map<String, com.flectos.data.repository.SendState>> = outbox.pending
        .flatMapLatest { pending ->
            if (pending.isEmpty()) flowOf(emptyMap())
            else flow {
                while (true) {
                    val now = System.currentTimeMillis()
                    emit(pending.mapValues { com.flectos.data.repository.OutboxPolicy.stateOf(it.value, now) })
                    kotlinx.coroutines.delay(2_000)
                }
            }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Segna manualmente un gruppo come letto (es. dal menu elenco chat). */
    fun markGroupRead(groupId: String) {
        viewModelScope.launch { groupRepository.markGroupRead(groupId) }
    }

    /** "Riprova" su un messaggio di gruppo non inviato. */
    fun retrySend(messageId: String) = outbox.retry(messageId)

    suspend fun loadDraft(groupId: String): String = draftRepository.get(groupId)
    fun saveDraft(groupId: String, text: String) = draftRepository.saveAsync(groupId, text)

    val deliveryTraces = deliveryTrace.traces
    fun deliveryTraceFor(
        messageId: String,
        all: Map<String, com.flectos.data.remote.DeliveryTrace>,
    ) = deliveryTrace.traceFor(messageId, all)

    /** Pubkey dell'identità attiva. Serve al numero di sicurezza nel dialog profilo. */
    val myPublicKey: String? get() = keyManager.getPublicKeyHex()

    // ── Lista gruppi ─────────────────────────────────────────────────────────────

    val groups: StateFlow<List<GroupEntity>> = groupRepository.getGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val groupMemberCounts: StateFlow<Map<String, Int>> = groupRepository.observeMemberCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val candidateContactsForGroup: StateFlow<List<Pair<String, String>>> = combine(
        savedContactRepository.contactPubkeys(),
        messageRepository.getConversations(),
        contactRepository.getAllNicknames(),
        blockRepository.blockedPubkeys(),
    ) { saved, msgs, nicknames, blocked ->
        val me = keyManager.getPublicKeyHex()
        val pubkeys = (saved + msgs.map { it.conversationId })
            .filter { it != me && it !in blocked }
            .distinct()
        pubkeys.map { pk -> pk to nicknames[pk] }
    }.flatMapLatest { pairs ->
        val pubkeys = pairs.map { it.first }
        if (pubkeys.isEmpty()) {
            flowOf(emptyList())
        } else {
            profileRepository.getProfiles(pubkeys).map { profileList ->
                val profileMap = profileList.associateBy { it.pubkey }
                pairs.map { (pk, nick) ->
                    pk to DisplayNameResolver.resolve(nick, profileMap[pk], pk)
                }.sortedBy { it.second.lowercase() }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val conversationsForForward: StateFlow<List<Pair<String, String>>> = combine(
        messageRepository.getConversations(),
        contactRepository.getAllNicknames(),
        blockRepository.blockedPubkeys(),
    ) { msgs, nicknames, blocked ->
        msgs.filter { it.conversationId !in blocked }
            .map { it.conversationId to nicknames[it.conversationId] }
    }.flatMapLatest { pairs ->
        val pubkeys = pairs.map { it.first }
        if (pubkeys.isEmpty()) {
            flowOf(pairs.map { (pk, nick) -> pk to DisplayNameResolver.resolve(nick, null, pk) })
        } else {
            profileRepository.getProfiles(pubkeys).map { profileList ->
                val profileMap = profileList.associateBy { it.pubkey }
                pairs.map { (pk, nick) ->
                    pk to DisplayNameResolver.resolve(nick, profileMap[pk], pk)
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun forwardMessageToContact(msg: MessageEntity, targetPubkey: String) {
        viewModelScope.launch {
            try {
                val url = msg.mediaUrl
                if (url != null) {
                    val file = if (msg.mediaKey != null && msg.mediaNonce != null && msg.mediaHash != null) {
                        com.flectos.domain.crypto.Nip17.FileMeta(
                            fileType = msg.mediaMime ?: "application/octet-stream",
                            decryptionKey = msg.mediaKey,
                            decryptionNonce = msg.mediaNonce,
                            hash = msg.mediaHash,
                            size = msg.mediaSize,
                            fileName = msg.mediaName,
                        )
                    } else null
                    messageRepository.sendMediaMessage(url, msg.mediaType ?: "file", targetPubkey, file)
                } else {
                    messageRepository.sendMessage(msg.content, targetPubkey)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "forwardMessageToContact error", e)
                _groupActionError.value = ErroreUi(R.string.chat_error_forward)
            }
        }
    }

    fun forwardMessageToGroup(msg: MessageEntity, targetGroupId: String) {
        viewModelScope.launch {
            try {
                val url = msg.mediaUrl
                if (url != null) {
                    val file = if (msg.mediaKey != null && msg.mediaNonce != null && msg.mediaHash != null) {
                        com.flectos.domain.crypto.Nip17.FileMeta(
                            fileType = msg.mediaMime ?: "application/octet-stream",
                            decryptionKey = msg.mediaKey,
                            decryptionNonce = msg.mediaNonce,
                            hash = msg.mediaHash,
                            size = msg.mediaSize,
                            fileName = msg.mediaName,
                        )
                    } else null
                    if (file != null) groupRepository.sendGroupMediaMessage(targetGroupId, url, file)
                    else groupRepository.sendGroupMessage(targetGroupId, url)
                } else {
                    groupRepository.sendGroupMessage(targetGroupId, msg.content)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "forwardMessageToGroup error", e)
                _groupActionError.value = ErroreUi(R.string.chat_error_forward)
            }
        }
    }

    // ── Stato chat di gruppo attiva ───────────────────────────────────────────────

    private val _activeGroupId = MutableStateFlow<String?>(null)

    val activeGroup: StateFlow<GroupEntity?> = _activeGroupId
        .flatMapLatest { groupId ->
            if (groupId == null) flowOf(null)
            else groupRepository.getGroups().map { list -> list.firstOrNull { it.groupId == groupId } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val groupsForForward: StateFlow<List<Pair<String, String>>> = combine(
        groups,
        _activeGroupId,
    ) { list, activeId ->
        list.filter { it.groupId != activeId && !it.unconfirmed && !it.removed }
            .map { it.groupId to it.name }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val historyController = ChatHistoryController(messageDao, viewModelScope)
    val history = historyController.state
    val historyMissing = historyController.missing
    fun dismissHistoryMissing() = historyController.dismissMissing()
    fun latestMessages() = historyController.latest()
    fun extendOlderMessages() = historyController.extendOlder()
    fun extendNewerMessages() = historyController.extendNewer()
    fun resumeHistoryFollowing() = historyController.resumeFollowing()
    fun pauseHistoryFollowing() = historyController.pauseFollowing()
    fun jumpToMessage(wireId: String) = historyController.jump(wireId)

    suspend fun searchInConversation(query: String): List<MessageEntity> {
        val groupId = _activeGroupId.value ?: return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return messageDao.searchInConversation(groupId, q)
    }

    suspend fun loadConversationMedia(): List<MessageEntity> {
        val groupId = _activeGroupId.value ?: return emptyList()
        val owner = keyManager.getPublicKeyHex().orEmpty()
        val nowSec = System.currentTimeMillis() / 1000L
        val candidates = messageDao.getMediaForConversation(groupId, owner, nowSec)
        return filterAvailableConversationMedia(candidates) { blossom.checkExists(it) }
    }

    private val _members = MutableStateFlow<List<GroupMemberEntity>>(emptyList())
    val members: StateFlow<List<GroupMemberEntity>> = _members

    // Nomi visualizzati dei membri con l'ordine UNICO (nickname → display_name →
    // name → nip05 → npub) via DisplayNameResolver. Profili dalla cache locale;
    // se un membro non ha profilo/nickname → npub abbreviata (mai hex grezzo).
    private val _memberProfiles: StateFlow<Map<String, ProfileEntity>> = _members
        .flatMapLatest { members ->
            if (members.isEmpty()) flowOf(emptyList())
            else profileRepository.getProfiles(members.map { it.pubkey })
        }
        .map { list -> list.associateBy { it.pubkey } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val memberNames: StateFlow<Map<String, String>> = combine(
        _members, _memberProfiles, contactRepository.getAllNicknames()
    ) { members, profiles, nicknames ->
        members.associate { m ->
            m.pubkey to DisplayNameResolver.resolve(nicknames[m.pubkey], profiles[m.pubkey], m.pubkey)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // Esposti per il ProfileDialog (click sul nome mittente → profilo del membro).
    val memberProfiles: StateFlow<Map<String, ProfileEntity>> get() = _memberProfiles
    val memberNicknames: StateFlow<Map<String, String>> =
        contactRepository.getAllNicknames()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val showExternalAvatars: StateFlow<Boolean> = relayRepository.showExternalAvatars
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val compressPhotos: StateFlow<Boolean> = relayRepository.compressPhotos
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // Block/mute: set delle pubkey bloccate + toggle (per il ProfileDialog di un membro).
    val blockedPubkeys: StateFlow<Set<String>> = blockRepository.blockedPubkeys()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val verifiedPubkeys: StateFlow<Set<String>> =
        (keyManager.getPublicKeyHex()?.let { relayRepository.verifiedContacts(it) } ?: flowOf(emptySet()))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    fun toggleVerified(peerPubkey: String) {
        val pk = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch { relayRepository.toggleVerifiedContact(pk, peerPubkey) }
    }

    fun observePendingIdentityChange(peerPubkey: String): Flow<com.flectos.domain.profile.PendingIdentityChange?> =
        keyManager.getPublicKeyHex()?.let { pk ->
            identityChangeRepository.observePending(pk, peerPubkey)
        } ?: flowOf(null)

    fun acknowledgeIdentityChange(peerPubkey: String) {
        val pk = keyManager.getPublicKeyHex() ?: return
        identityChangeRepository.acknowledge(pk, peerPubkey)
    }

    fun toggleBlock(pubkey: String) {
        viewModelScope.launch {
            if (blockRepository.isBlocked(pubkey)) blockRepository.unblock(pubkey)
            else blockRepository.block(pubkey)
        }
    }

    // Rubrica: set dei contatti salvati + toggle (per il ProfileDialog di un membro).
    val savedContactPubkeys: StateFlow<Set<String>> = savedContactRepository.contactPubkeys()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    fun toggleSaveContact(pubkey: String) {
        viewModelScope.launch {
            if (savedContactRepository.isSaved(pubkey)) savedContactRepository.remove(pubkey)
            else savedContactRepository.save(pubkey)
        }
    }

    // Reazioni di gruppo (Tipo A). Ricezione già gestita dal dispatch kind:7 (per rumorId).
    val reactions: StateFlow<Map<String, Map<String, com.flectos.data.repository.ReactionRepository.Entry>>> =
        reactionRepository.reactions

    // targetId: Tipo A → rumorId; Tipo B → id del messaggio kind:1060 (il chiamante
    // passa quello giusto in base al tipo di gruppo, coerente col dispatch in ricezione).
    fun sendReaction(targetId: String, emoji: String) {
        val groupId = _activeGroupId.value ?: return
        val myPubkey = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch {
            reactionRepository.setReaction(targetId, myPubkey, emoji, System.currentTimeMillis() / 1000)
            try { groupRepository.sendGroupReaction(groupId, targetId, emoji) }
            catch (e: Exception) { android.util.Log.e("GroupViewModel", "Reaction failed (${e::class.java.simpleName})") }
        }
    }

    val pinnedMessages: StateFlow<List<com.flectos.data.local.PinnedMessageRow>> = _activeGroupId
        .flatMapLatest { groupId ->
            if (groupId == null) flowOf(emptyList())
            else pinnedMessageRepository.observeResolvedForConversation(groupId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pinnedTargetIds: StateFlow<Set<String>> = _activeGroupId
        .flatMapLatest { groupId ->
            if (groupId == null) flowOf(emptySet())
            else pinnedMessageRepository.observePinnedTargetIds(groupId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    fun togglePin(targetId: String, desiredPinned: Boolean? = null) {
        val groupId = _activeGroupId.value ?: return
        viewModelScope.launch {
            try { groupRepository.toggleGroupPin(groupId, targetId, desiredPinned) }
            catch (e: Exception) { android.util.Log.e("GroupViewModel", "Pin failed (${e::class.java.simpleName})") }
        }
    }

    /** Elimina per tutti (best-effort): Tipo A usa rumorId, Tipo B l'id del messaggio. */
    fun deleteForEveryone(message: MessageEntity) {
        val groupId = _activeGroupId.value ?: return
        val isSmall = activeGroup.value?.groupType == "small"
        val targetId = if (isSmall) message.rumorId else message.id
        if (targetId == null) return
        viewModelScope.launch {
            try { groupRepository.sendGroupDeleteForEveryone(groupId, targetId, message.id) }
            catch (e: Exception) { android.util.Log.e("GroupViewModel", "Delete-for-everyone failed (${e::class.java.simpleName})") }
        }
    }

    /** Elimina solo la copia locale del messaggio. */
    fun deleteMessage(messageId: String) {
        viewModelScope.launch { groupRepository.deleteMessageLocally(messageId) }
    }

    // Messaggi effimeri di gruppo (NIP-40): timer LOCALE per-gruppo (0 = off). Ogni
    // membro imposta la scadenza dei PROPRI invii; ogni messaggio porta la sua
    // expiration, quindi scade per tutti. Nessun control sync multi-recipient.
    val ephemeralSeconds: StateFlow<Int> = _activeGroupId
        .flatMapLatest { groupId ->
            if (groupId == null) flowOf(0)
            else ephemeralTimerRepository.secondsFlow(groupId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun setEphemeralTimer(seconds: Int) {
        val groupId = _activeGroupId.value ?: return
        viewModelScope.launch {
            ephemeralTimerRepository.setTimer(groupId, seconds, System.currentTimeMillis() / 1000)
        }
    }

    fun purgeExpired() {
        viewModelScope.launch { messageDao.deleteExpired(System.currentTimeMillis() / 1000) }
    }

    /** Scadenza assoluta (epoch s) per un nuovo invio nel gruppo, o null se timer off. */
    private suspend fun groupExpiration(groupId: String): Long? {
        val seconds = ephemeralTimerRepository.secondsOnce(groupId)
        return if (seconds > 0) System.currentTimeMillis() / 1000 + seconds else null
    }

    val joinRequests: StateFlow<List<String>> = _activeGroupId
        .flatMapLatest { groupId ->
            if (groupId == null) flowOf(emptyList())
            else groupRepository.joinRequests.map { map -> map[groupId] ?: emptyList() }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // ── Azioni ───────────────────────────────────────────────────────────────────

    fun openGroup(groupId: String, initialMessageId: String? = null) {
        _activeGroupId.value = groupId
        historyController.open(groupId, initialMessageId)
        viewModelScope.launch {
            groupRepository.markGroupRead(groupId)
            keyManager.getPublicKeyHex()?.let { relayRepository.clearManualUnreadConversation(it, groupId) }
            _members.value = groupRepository.getMembersForGroup(groupId)
        }
    }

    fun closeGroup() {
        _activeGroupId.value = null
        historyController.close()
        _members.value = emptyList()
    }

    fun sendMessage(content: String, replyToId: String? = null) {
        val groupId = _activeGroupId.value ?: return
        historyController.latest()
        viewModelScope.launch {
            try {
                groupRepository.sendGroupMessage(groupId, content, replyToId, groupExpiration(groupId))
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "sendMessage fallito: ${e::class.java.simpleName}")
                _groupActionError.value = ErroreUi(R.string.chat_error_send, e.message)
            }
        }
    }

    private val _uploading = kotlinx.coroutines.flow.MutableStateFlow(false)
    val uploading: StateFlow<Boolean> = _uploading
    private val _uploadProgress = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    val uploadProgress: StateFlow<Int?> = _uploadProgress
    // Descrittore, non frase: vedi `ErroreUi` e `LoginUiState.Error`.
    private val _uploadError = kotlinx.coroutines.flow.MutableStateFlow<ErroreUi?>(null)
    val uploadError: StateFlow<ErroreUi?> = _uploadError
    private val _uploadOfferUpgrade = kotlinx.coroutines.flow.MutableStateFlow(false)
    val uploadOfferUpgrade: StateFlow<Boolean> = _uploadOfferUpgrade
    private val _pendingUnstrippedAttachment = kotlinx.coroutines.flow.MutableStateFlow<PendingUnstrippedAttachment?>(null)
    val pendingUnstrippedAttachment: StateFlow<PendingUnstrippedAttachment?> = _pendingUnstrippedAttachment
    fun clearUploadError() {
        _uploadError.value = null
        _uploadOfferUpgrade.value = false
    }
    fun reportAttachmentError(error: ErroreUi) {
        _uploadOfferUpgrade.value = false
        _uploadError.value = error
    }
    fun cancelSendUnstripped() {
        _pendingUnstrippedAttachment.value = null
    }
    fun confirmSendUnstripped() {
        val pending = _pendingUnstrippedAttachment.value ?: return
        _pendingUnstrippedAttachment.value = null
        sendMedia(
            bytes = pending.bytes,
            mimeType = pending.mimeType,
            fileName = pending.fileName,
            compressOverride = pending.compress,
            stripMetadata = false,
            allowUnstrippedFallback = true,
        )
    }

    /** Invio media E2E in un gruppo: cifra → Blossom → kind:15 (A) o envelope 1060 (B). */
    fun sendMedia(
        bytes: ByteArray,
        mimeType: String,
        fileName: String,
        compressOverride: Boolean? = null,
        stripMetadata: Boolean = true,
        allowUnstrippedFallback: Boolean = false,
    ) {
        val groupId = _activeGroupId.value ?: run {
            reportAttachmentError(ErroreUi(R.string.chat_upload_failed_unknown))
            return
        }
        if (_uploading.value) return
        if (bytes.size.toLong() > MAX_ATTACHMENT_BYTES) {
            reportAttachmentError(ErroreUi(R.string.chat_attachment_too_large))
            return
        }
        historyController.latest()
        viewModelScope.launch {
            _uploading.value = true; _uploadProgress.value = 0
            _uploadError.value = null; _uploadOfferUpgrade.value = false
            try {
                val compressEnabled = compressOverride ?: relayRepository.compressPhotos.first()
                val enc = withContext(Dispatchers.Default) {
                    val prepared = com.flectos.util.ImageCompressor.prepareForUpload(
                        bytes = bytes,
                        mimeType = mimeType,
                        compress = compressEnabled,
                        stripMetadata = stripMetadata,
                    )
                    if (!allowUnstrippedFallback && com.flectos.util.requiresUnstrippedE2eeConfirmation(
                            originalMime = mimeType,
                            stripRequested = stripMetadata,
                            metadataStripped = prepared.metadataStripped,
                        )
                    ) {
                        return@withContext null
                    }
                    val effectiveName = if (prepared.compressed) {
                        val base = fileName.substringBeforeLast('.', fileName).ifBlank { "photo" }
                        "$base.jpg"
                    } else {
                        fileName
                    }
                    mediaCrypto.encrypt(prepared.bytes, prepared.mimeType, effectiveName)
                }
                if (enc == null) {
                    _pendingUnstrippedAttachment.value = PendingUnstrippedAttachment(
                        bytes = bytes,
                        mimeType = mimeType,
                        fileName = fileName,
                        compress = compressEnabled,
                    )
                    return@launch
                }
                val blossomUrl = relayRepository.blossomServer.first()
                val url = blossom.upload(enc.ciphertext, blossomUrl) { pct -> _uploadProgress.value = pct }
                groupRepository.sendGroupMediaMessage(groupId, url, enc.meta, groupExpiration(groupId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "sendMedia failed (${e::class.java.simpleName})")
                // Il motivo VERO invece di un generico "controlla la connessione":
                // quel messaggio ha nascosto per giorni un 401 del server Blossom
                // (default sbagliato), mandando l'utente a cercare un problema di
                // rete che non c'era. Troncato: è un messaggio d'errore, non un log.
                val mapped = BlossomUploadErrorMapper.mapUploadException(e)
                _uploadError.value = mapped.error
                _uploadOfferUpgrade.value = mapped.offerStorageUpgrade
            } finally {
                _uploading.value = false
                _uploadProgress.value = null
            }
        }
    }

    /** Media E2EE: scarica il ciphertext, verifica l'integrità e decifra (per la bolla). */
    suspend fun decryptMediaBytes(message: com.flectos.data.local.entities.MessageEntity): ByteArray {
        val url = message.mediaUrl ?: throw MediaDecryptException(R.string.chat_media_missing)
        val key = message.mediaKey ?: throw MediaDecryptException(R.string.chat_media_not_encrypted)
        val nonce = message.mediaNonce ?: throw MediaDecryptException(R.string.chat_media_nonce_missing)
        val ciphertext = blossom.download(url)
        return mediaCrypto.decrypt(ciphertext, key, nonce, message.mediaHash)
    }

    /** Creazione del gruppo in corso: il pulsante si disabilita e la schermata resta aperta. */
    private val _creating = MutableStateFlow(false)
    val creating: StateFlow<Boolean> = _creating

    /** Creazione fallita: prima finiva solo nel log, e l'utente non vedeva niente. */
    private val _createError = MutableStateFlow(false)
    val createError: StateFlow<Boolean> = _createError

    /**
     * Gruppo appena creato, finché la schermata non ci è entrata.
     *
     * Uno stato e non una callback: la lambda catturava il NavController, e dopo
     * una rotazione (o col NavHost smontato dal blocco) il ViewModel sopravvive
     * ma quel NavController no.
     */
    private val _createdGroupId = MutableStateFlow<String?>(null)
    val createdGroupId: StateFlow<String?> = _createdGroupId

    fun consumeCreatedGroup() { _createdGroupId.value = null }

    /**
     * Crea il gruppo e valorizza [createdGroupId] SOLO a lavoro finito.
     *
     * Prima la schermata si chiudeva subito dopo aver lanciato la creazione, e
     * chiudendosi distruggeva questo ViewModel: `viewModelScope` veniva
     * cancellato a metà, fra la scrittura nel database e l'invio degli inviti
     * (audit 2026-12-05, A-UX-2). Con la rete lenta il gruppo nasceva senza
     * membri, o non nasceva affatto.
     */
    fun createGroup(
        name: String,
        picture: String? = null,
        memberPubkeys: List<String>,
        groupType: String,
        access: String,
    ) {
        if (_creating.value || _createdGroupId.value != null) return
        _creating.value = true
        _createError.value = false
        viewModelScope.launch {
            try {
                val group = groupRepository.createGroup(name, picture, memberPubkeys, groupType, access)
                openGroup(group.groupId)
                _createdGroupId.value = group.groupId
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "createGroup failed (${e::class.java.simpleName})")
                _createError.value = true
            } finally {
                _creating.value = false
            }
        }
    }

    fun addMember(pubkey: String) {
        val groupId = _activeGroupId.value ?: return
        viewModelScope.launch {
            try {
                groupRepository.addMember(groupId, pubkey)
                _members.value = groupRepository.getMembersForGroup(groupId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "addMember failed (${e::class.java.simpleName})")
                _groupActionError.value = ErroreUi(R.string.group_action_save_failed)
            }
        }
    }

    /** Risolve npub/hex/NIP-05 in pubkey hex (async: il NIP-05 richiede rete). */
    fun resolveMember(input: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            onResult(groupRepository.resolvePubkeyInput(input))
        }
    }

    private val _uploadingPicture = MutableStateFlow(false)
    val uploadingPicture: StateFlow<Boolean> = _uploadingPicture

    /** Carica un'immagine via NIP-96 e restituisce l'URL (foto del gruppo). */
    fun uploadGroupPicture(bytes: ByteArray, mimeType: String, fileName: String, onResult: (String?) -> Unit) {
        if (_uploadingPicture.value) { onResult(null); return }
        viewModelScope.launch {
            _uploadingPicture.value = true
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
                    android.util.Log.w("GroupViewModel", "upload foto bloccato: metadati non rimossi o SVG")
                    onResult(null)
                    return@launch
                }
                val serverUrl = relayRepository.uploadServer.first()
                val uploadName = if (
                    prepared.mimeType == "image/jpeg" &&
                    !fileName.endsWith(".jpg", ignoreCase = true) &&
                    !fileName.endsWith(".jpeg", ignoreCase = true)
                ) {
                    fileName.substringBeforeLast('.', fileName) + ".jpg"
                } else {
                    fileName
                }
                onResult(nip96.upload(prepared.bytes, prepared.mimeType, uploadName, serverUrl))
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "Group photo upload failed (${e::class.java.simpleName})")
                onResult(null)
            } finally {
                _uploadingPicture.value = false
            }
        }
    }

    private val metadataUpdateState = GroupMetadataUpdateState()
    val metadataUpdateError = metadataUpdateState.error
    fun clearMetadataUpdateError() = metadataUpdateState.dismissError()

    /** Aggiorna nome/foto del gruppo attivo (solo admin) e propaga ai membri. */
    fun updateGroupMetadata(name: String, picture: String?) {
        val groupId = _activeGroupId.value ?: return
        viewModelScope.launch {
            metadataUpdateState.update {
                groupRepository.updateGroupMetadata(groupId, name, picture)
            }
        }
    }

    fun removeMember(pubkey: String) {
        val groupId = _activeGroupId.value ?: return
        viewModelScope.launch {
            try {
                groupRepository.removeMember(groupId, pubkey)
                _members.value = groupRepository.getMembersForGroup(groupId)
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "removeMember failed (${e::class.java.simpleName})")
            }
        }
    }

    fun approveJoinRequest(pubkey: String) {
        val groupId = _activeGroupId.value ?: return
        viewModelScope.launch {
            try {
                groupRepository.addMember(groupId, pubkey)
                groupRepository.removeJoinRequest(groupId, pubkey)
                _members.value = groupRepository.getMembersForGroup(groupId)
            } catch (e: Exception) {
                android.util.Log.e("GroupViewModel", "approveJoinRequest failed (${e::class.java.simpleName})")
            }
        }
    }

    fun rejectJoinRequest(pubkey: String) {
        val groupId = _activeGroupId.value ?: return
        groupRepository.removeJoinRequest(groupId, pubkey)
    }

    private val _groupActionError = MutableStateFlow<ErroreUi?>(null)
    val groupActionError: StateFlow<ErroreUi?> = _groupActionError
    fun clearGroupActionError() { _groupActionError.value = null }

    fun leaveGroup(onLeft: () -> Unit = {}) {
        val groupId = _activeGroupId.value ?: return
        viewModelScope.launch {
            try {
                groupRepository.leaveGroup(groupId)
                closeGroup()
                onLeft()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _groupActionError.value = ErroreUi(R.string.group_action_save_failed) }
        }
    }

    /**
     * FL-03: conferma un gruppo nato dall'invito di uno sconosciuto. E' l'unico
     * effetto del tap "Conferma": da qui gli admin della lista dichiarata possono
     * riscrivere il roster e distribuire chiavi. La chat era gia' usabile, i
     * messaggi arrivavano lo stesso.
     */
    fun confirmGroup() {
        val groupId = _activeGroupId.value ?: return
        viewModelScope.launch {
            groupRepository.confirmGroup(groupId)
            if (_activeGroupId.value == groupId) {
                _members.value = groupRepository.getMembersForGroup(groupId)
            }
        }
    }

    /** Costruisce il link d'invito per il gruppo aperto/attivo e lo restituisce via callback. */
    fun buildInviteLink(groupId: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { groupRepository.buildInviteLink(groupId) }.getOrNull())
        }
    }

    /** Consuma un link d'invito incollato dall'utente. */
    fun joinViaLink(url: String, onResult: (GroupRepository.JoinResult) -> Unit) {
        viewModelScope.launch {
            val res = runCatching { groupRepository.joinGroupViaLink(url) }
                .getOrElse { GroupRepository.JoinResult.Error(R.string.group_join_error) }
            onResult(res)
        }
    }

    val publicKey: String? get() = keyManager.getPublicKeyHex()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun onCleared() {
        super.onCleared()
        closeGroup()
    }
}
