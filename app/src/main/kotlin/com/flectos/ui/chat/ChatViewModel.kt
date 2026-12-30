package com.flectos.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import com.flectos.R
import com.flectos.util.ErroreUi
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.ReadStatusRepository
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.repository.ContactRepository
import com.flectos.data.remote.Nip96Uploader
import com.flectos.data.repository.MessageRepository
import com.flectos.data.repository.ProfileRepository
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.NpubUtils
import com.flectos.domain.crypto.SignerResponseMismatchException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.flectos.util.MAX_ATTACHMENT_BYTES
import javax.inject.Inject

// Sentinel: null = non ancora caricato (attendi prima di scrollare)

/**
 * Un media che non si puo' decifrare, con la ragione in forma di RISORSA.
 *
 * Prima erano tre `error("frase italiana")`: un'eccezione di programmazione con
 * dentro del testo utente, che arrivava a schermo perche' il chiamante fa
 * `e.message`. Stessa scelta di `LoginUiState.Error`, e stessa ragione: una
 * frase scritta nel punto in cui il guasto viene scoperto non segue la lingua
 * dell'interfaccia, e quei tre casi sono raggiungibili (un media ricevuto senza
 * chiave, o con il tag nonce mancante perche' l'altro client non l'ha scritto).
 */
class MediaDecryptException(@StringRes val messaggio: Int) : IllegalStateException()

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val repository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val profileRepository: ProfileRepository,
    private val keyManager: KeyManager,
    private val appState: AppStateTracker,
    private val deliveryTrace: com.flectos.data.remote.DeliveryTraceStore,
    private val readStatusRepository: ReadStatusRepository,
    private val savedStateHandle: SavedStateHandle,
    private val nip96: Nip96Uploader,
    private val relayRepository: RelayRepository,
    private val mediaCrypto: com.flectos.domain.crypto.MediaCrypto,
    private val blossom: com.flectos.data.remote.BlossomUploader,
    private val blockRepository: com.flectos.data.repository.BlockRepository,
    private val reactionRepository: com.flectos.data.repository.ReactionRepository,
    private val pinnedMessageRepository: com.flectos.data.repository.PinnedMessageRepository,
    private val draftRepository: com.flectos.data.repository.DraftRepository,
    private val ephemeralTimerRepository: com.flectos.data.repository.EphemeralTimerRepository,
    private val savedContactRepository: com.flectos.data.repository.SavedContactRepository,
    private val messageDao: com.flectos.data.local.MessageDao,
    private val callHistoryDao: com.flectos.data.local.CallHistoryDao,
    private val outbox: com.flectos.data.repository.OutboxRepository,
    private val notificationHelper: com.flectos.data.notifications.NotificationHelper,
    private val groupRepository: com.flectos.data.repository.GroupRepository,
    private val identityChangeRepository: com.flectos.data.repository.IdentityChangeRepository,
) : ViewModel() {

    /**
     * Stato di invio dei propri messaggi ancora senza OK da un relay: "in invio",
     * poi "non inviato" con la possibilita' di riprovare. Gli altri non compaiono
     * nella mappa, e sono consegnati ad almeno un relay.
     *
     * Ricalcolato ogni due secondi finche' c'e' qualcosa in coda: lo stato dipende
     * dal tempo trascorso, non solo da un evento.
     */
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

    /** "Riprova" su un messaggio non inviato. */
    fun retrySend(messageId: String) = outbox.retry(messageId)

    val contactPubkey: String = checkNotNull(savedStateHandle["pubkey"])
    val scrollToMessageId: String? = savedStateHandle["messageId"]

    // Epoch del momento in cui la chat è stata aperta l'ultima volta, prima
    // del markAsRead corrente. Usato da ChatScreen per il primo scroll
    // istantaneo al primo messaggio non letto.
    private val _firstUnreadTimestamp = MutableStateFlow<Long?>(null)
    val firstUnreadTimestamp: StateFlow<Long?> = _firstUnreadTimestamp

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

    val callHistory: StateFlow<List<com.flectos.data.local.entities.CallRecordEntity>> =
        callHistoryDao.observeForConversation(contactPubkey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    suspend fun searchInConversation(query: String): List<MessageEntity> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return messageDao.searchInConversation(contactPubkey, q)
    }

    suspend fun loadConversationMedia(): List<MessageEntity> {
        val owner = keyManager.getPublicKeyHex().orEmpty()
        val nowSec = System.currentTimeMillis() / 1000L
        val candidates = messageDao.getMediaForConversation(contactPubkey, owner, nowSec)
        return filterAvailableConversationMedia(candidates) { blossom.checkExists(it) }
    }

    init {
        appState.activeChat = contactPubkey
        viewModelScope.launch {
            // Confine dei non letti col principio "ultimo inviato" (come sul web):
            // il più recente tra l'ultima apertura (lastRead, letto PRIMA di aggiornarlo)
            // e il tuo ultimo messaggio INVIATO. Inviare implica aver letto ciò che
            // precede, quindi la chat si apre sul primo ricevuto dopo l'ultimo inviato.
            val lastRead = readStatusRepository.getAllLastRead().first()[contactPubkey] ?: 0L
            val lastSent = repository.getLastSentTimestamp(contactPubkey)
            _firstUnreadTimestamp.value = maxOf(lastRead, lastSent)
            historyController.open(contactPubkey, scrollToMessageId, maxOf(lastRead, lastSent))

            profileRepository.setTrackedContacts(
                contactPubkeys = setOf(contactPubkey),
                mySelfPubkey = keyManager.getPublicKeyHex()
            )
            profileRepository.verifyNip05IfNeeded(contactPubkey)
            readStatusRepository.markAsRead(contactPubkey)
            keyManager.getPublicKeyHex()?.let { relayRepository.clearManualUnreadConversation(it, contactPubkey) }
            notificationHelper.cancelMessageNotification(contactPubkey)
        }
    }

    val myPublicKey: String? get() = keyManager.getPublicKeyHex()

    val contactNickname: StateFlow<String?> = contactRepository.getNickname(contactPubkey)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Profilo NIP-01 del contatto (nome/picture/nip05 + verifica). Null = non ancora in cache. */
    val contactProfile: StateFlow<ProfileEntity?> = profileRepository.getProfile(contactPubkey)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val showExternalAvatars: StateFlow<Boolean> = relayRepository.showExternalAvatars
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val compressPhotos: StateFlow<Boolean> = relayRepository.compressPhotos
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** True se il contatto della chat è bloccato (per il toggle nel ProfileDialog). */
    val isContactBlocked: StateFlow<Boolean> = blockRepository.blockedPubkeys()
        .map { contactPubkey in it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val isContactVerified: StateFlow<Boolean> =
        (keyManager.getPublicKeyHex()?.let { pk ->
            relayRepository.verifiedContacts(pk).map { contactPubkey.lowercase() in it }
        } ?: flowOf(false))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun toggleVerified() {
        val pk = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch { relayRepository.toggleVerifiedContact(pk, contactPubkey) }
    }

    val pendingIdentityChange: StateFlow<com.flectos.domain.profile.PendingIdentityChange?> =
        (keyManager.getPublicKeyHex()?.let { pk ->
            identityChangeRepository.observePending(pk, contactPubkey)
        } ?: flowOf(null))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun acknowledgeIdentityChange() {
        val pk = keyManager.getPublicKeyHex() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            identityChangeRepository.acknowledge(pk, contactPubkey)
        }
    }

    fun toggleBlock() {
        viewModelScope.launch {
            if (blockRepository.isBlocked(contactPubkey)) blockRepository.unblock(contactPubkey)
            else blockRepository.block(contactPubkey)
        }
    }

    /** Rubrica: true se il contatto è salvato (per il toggle nel ProfileDialog). */
    val isContactSaved: StateFlow<Boolean> = savedContactRepository.contactPubkeys()
        .map { contactPubkey in it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun toggleSaveContact() {
        viewModelScope.launch {
            if (savedContactRepository.isSaved(contactPubkey)) savedContactRepository.remove(contactPubkey)
            else savedContactRepository.save(contactPubkey)
        }
    }

    val isMessageRequest: StateFlow<Boolean> = combine(
        isContactSaved,
        contactNickname,
        isContactBlocked,
        messageDao.observeHasOwnMessage(contactPubkey),
        messageDao.observeHasIncomingMessage(contactPubkey),
    ) { saved, nick, blocked, hasOwn, hasIncoming ->
        if (blocked) false
        else com.flectos.domain.chat.MessageRequestPolicy.isMessageRequest(
            contactPubkey = contactPubkey,
            myPubkey = keyManager.getPublicKeyHex(),
            savedContacts = if (saved) setOf(contactPubkey) else emptySet(),
            nicknames = if (!nick.isNullOrBlank()) mapOf(contactPubkey to nick) else emptyMap(),
            hasOwnMessage = hasOwn,
            hasIncomingMessage = hasIncoming,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun acceptMessageRequest() {
        viewModelScope.launch { savedContactRepository.save(contactPubkey) }
    }

    fun blockAndDeleteRequest(onDone: () -> Unit) {
        viewModelScope.launch {
            blockRepository.block(contactPubkey)
            repository.deleteConversation(contactPubkey)
            onDone()
        }
    }

    // Reazioni (NIP-25): mappa rumorId → (autore → {emoji, ts}) condivisa in-memory.
    val reactions: StateFlow<Map<String, Map<String, com.flectos.data.repository.ReactionRepository.Entry>>> =
        reactionRepository.reactions

    fun sendReaction(targetRumorId: String, emoji: String) {
        viewModelScope.launch { repository.sendReaction(targetRumorId, emoji, contactPubkey) }
    }

    val pinnedMessages: StateFlow<List<com.flectos.data.local.PinnedMessageRow>> =
        pinnedMessageRepository.observeResolvedForConversation(contactPubkey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pinnedTargetIds: StateFlow<Set<String>> =
        pinnedMessageRepository.observePinnedTargetIds(contactPubkey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    fun togglePin(targetRumorId: String, desiredPinned: Boolean? = null) {
        viewModelScope.launch {
            try { repository.togglePinMessage(contactPubkey, targetRumorId, desiredPinned) }
            catch (e: Exception) { android.util.Log.e("ChatViewModel", "Pin failed (${e::class.java.simpleName})") }
        }
    }

    /** Elimina per tutti (NIP-09): best-effort, richiede al peer di cancellare la copia. */
    fun deleteForEveryone(message: MessageEntity) {
        val rumorId = message.rumorId ?: return
        viewModelScope.launch { repository.sendDeleteForEveryone(rumorId, message.id, contactPubkey) }
    }

    // Messaggi effimeri (NIP-40): durata di scadenza della conversazione (0 = off).
    val ephemeralSeconds: StateFlow<Int> = ephemeralTimerRepository.secondsFlow(contactPubkey)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun setEphemeralTimer(seconds: Int) {
        viewModelScope.launch { repository.setEphemeralTimer(contactPubkey, seconds) }
    }

    fun purgeExpired() {
        viewModelScope.launch { repository.purgeExpired() }
    }

    val npubDisplayName: String get() = NpubUtils.npubShort(contactPubkey)

    private val _replyTo = MutableStateFlow<MessageEntity?>(null)
    val replyTo: StateFlow<MessageEntity?> = _replyTo

    fun setReplyTo(message: MessageEntity?) { _replyTo.value = message }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val conversationsForForward: StateFlow<List<Pair<String, String>>> = combine(
        repository.getConversations(),
        contactRepository.getAllNicknames()
    ) { msgs, nicknames ->
        msgs.filter { it.conversationId != contactPubkey }
            .map { it.conversationId to nicknames[it.conversationId] }
    }.flatMapLatest { pairs ->
        val pubkeys = pairs.map { it.first }
        if (pubkeys.isEmpty()) {
            kotlinx.coroutines.flow.flowOf(
                pairs.map { (pk, nick) -> pk to DisplayNameResolver.resolve(nick, null, pk) }
            )
        } else {
            profileRepository.getProfiles(pubkeys).map { profileList ->
                val profileMap = profileList.associateBy { it.pubkey }
                pairs.map { (pk, nick) ->
                    pk to DisplayNameResolver.resolve(nick, profileMap[pk], pk)
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val groupsForForward: StateFlow<List<Pair<String, String>>> = groupRepository.getGroups()
        .map { list -> list.filter { !it.unconfirmed && !it.removed }.map { it.groupId to it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending

    /**
     * Un errore da MOSTRARE: un template di risorsa, piu' il dettaglio se ce n'e' uno.
     *
     * `String` non basta, e non e' una questione di forma: una frase risolta qui
     * resta nella lingua di quando e' stata prodotta, e con l'app aperta in
     * un'altra lingua l'errore resterebbe indietro. Vedi `LoginUiState.Error`,
     * dove la stessa scelta e' stata presa la prima volta.
     */
    private val _sendError = MutableStateFlow<ErroreUi?>(null)
    val sendError: StateFlow<ErroreUi?> = _sendError

    fun sendMessage(content: String, replyToMessage: MessageEntity? = null) {
        if (content.isBlank() || _sending.value) return
        _replyTo.value = null
        historyController.latest()
        viewModelScope.launch {
            _sending.value = true; _sendError.value = null
            try {
                repository.sendMessage(
                    content = content.trim(),
                    recipientPubkeyHex = contactPubkey,
                    replyToId = replyToMessage?.rumorId,
                    replyToContent = replyToMessage
                        ?.let { it.content.ifBlank { it.mediaUrl } }
                        ?.take(100),
                    replyToIsOwn = replyToMessage?.isOwn
                )
            } catch (e: SignerResponseMismatchException) {
                // FL-38: il signer ha risposto con un evento diverso da quello
                // richiesto. Si mostra la frase tradotta che l'eccezione porta
                // (non `e.message`, che è il codice tecnico per il log).
                android.util.Log.e("ChatVM", "sendMessage: firma non legata alla richiesta", e)
                _sendError.value = ErroreUi(e.messaggio)
            } catch (e: Exception) {
                android.util.Log.e("ChatVM", "sendMessage error", e)
                _sendError.value = ErroreUi(R.string.chat_error_send)
            }
            finally { _sending.value = false }
        }
    }

    fun setNickname(nickname: String) {
        viewModelScope.launch { contactRepository.setNickname(contactPubkey, nickname) }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch { repository.deleteMessage(messageId) }
    }

    /**
     * Inoltra un messaggio. Un media si inoltra come media (audit 2026-12-05,
     * A-UX-10): prima si inoltrava `content`, che per un file cifrato è vuoto, e
     * arrivava un messaggio vuoto. Il ciphertext è già online: si rimandano URL e
     * chiave, nessun nuovo caricamento.
     */
    fun forwardMessage(msg: MessageEntity, targetPubkey: String) {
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
                    repository.sendMediaMessage(url, msg.mediaType ?: "file", targetPubkey, file)
                } else {
                    repository.sendMessage(msg.content, targetPubkey)
                }
            }
            catch (e: Exception) {
                android.util.Log.e("ChatVM", "forwardMessage error", e)
                _sendError.value = ErroreUi(R.string.chat_error_forward)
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
                android.util.Log.e("ChatVM", "forwardMessageToGroup error", e)
                _sendError.value = ErroreUi(R.string.chat_error_forward)
            }
        }
    }

    val initialDraft: String = savedStateHandle["draft"] ?: ""
    suspend fun loadDraft(): String = draftRepository.get(contactPubkey)
    fun saveDraft(text: String) {
        savedStateHandle["draft"] = text
        draftRepository.saveAsync(contactPubkey, text)
    }

    fun clearError() { _sendError.value = null }

    private val _uploading = MutableStateFlow(false)
    val uploading: StateFlow<Boolean> = _uploading

    private val _uploadProgress = MutableStateFlow<Int?>(null)
    val uploadProgress: StateFlow<Int?> = _uploadProgress

    private val _uploadError = MutableStateFlow<ErroreUi?>(null)
    val uploadError: StateFlow<ErroreUi?> = _uploadError

    private val _uploadOfferUpgrade = MutableStateFlow(false)
    val uploadOfferUpgrade: StateFlow<Boolean> = _uploadOfferUpgrade

    private val _pendingUnstrippedAttachment = MutableStateFlow<PendingUnstrippedAttachment?>(null)
    val pendingUnstrippedAttachment: StateFlow<PendingUnstrippedAttachment?> = _pendingUnstrippedAttachment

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

    fun sendMedia(
        bytes: ByteArray,
        mimeType: String,
        fileName: String,
        compressOverride: Boolean? = null,
        stripMetadata: Boolean = true,
        allowUnstrippedFallback: Boolean = false,
    ) {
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
                // Media E2EE: cifra il file, carica SOLO il ciphertext su Blossom
                // (i server NIP-96 rifiutano l'octet-stream); chiave/nonce/hash
                // viaggiano nei tag del rumor kind:15 (cifrato).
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
                val mediaType = com.flectos.util.SafeMime.mediaCategory(enc.meta.fileType)
                val blossomUrl = relayRepository.blossomServer.first()
                val url = blossom.upload(enc.ciphertext, blossomUrl) { pct -> _uploadProgress.value = pct }
                repository.sendMediaMessage(url, mediaType, contactPubkey, file = enc.meta)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("ChatVM", "sendMedia failed (${e::class.java.simpleName})")
                // Il motivo VERO invece di un generico "controlla la connessione":
                // quel messaggio ha nascosto per giorni un 401 del server Blossom
                // (default sbagliato), mandando l'utente a cercare un problema di
                // rete che non c'era. Troncato: e' un messaggio d'errore, non un log.
                // Il dettaglio del server si incolla nel template, non si traduce:
                // e' cio' che permette di riconoscere un 401 di Blossom invece di
                // cercare un problema di rete che non c'e'. Se non c'e' dettaglio,
                // la frase resta intera (e tradotta) invece di finire con i due punti
                // sospesi nel vuoto.
                val mapped = BlossomUploadErrorMapper.mapUploadException(e)
                _uploadError.value = mapped.error
                _uploadOfferUpgrade.value = mapped.offerStorageUpgrade
            } finally {
                _uploading.value = false
                _uploadProgress.value = null
            }
        }
    }

    fun clearUploadError() {
        _uploadError.value = null
        _uploadOfferUpgrade.value = false
    }

    fun reportAttachmentError(error: ErroreUi) {
        _uploadOfferUpgrade.value = false
        _uploadError.value = error
    }

    // ── Dettagli di consegna ────────────────────────────────────────────────────
    val deliveryTraces = deliveryTrace.traces

    /** Traccia da mostrare per il messaggio [messageId]. Vedi DeliveryTraceStore. */
    fun traceFor(messageId: String, all: Map<String, com.flectos.data.remote.DeliveryTrace>) =
        deliveryTrace.traceFor(messageId, all)

    /**
     * Media E2EE: scarica il ciphertext da Blossom, ne verifica l'integrità
     * (SHA-256 contro il tag "x") e lo decifra. Usato dalla bolla su consenso
     * (messaggi ricevuti) o subito (propri). Lancia se hash/decrypt falliscono.
     */
    suspend fun decryptMediaBytes(message: com.flectos.data.local.entities.MessageEntity): ByteArray {
        val url = message.mediaUrl ?: throw MediaDecryptException(R.string.chat_media_missing)
        val key = message.mediaKey ?: throw MediaDecryptException(R.string.chat_media_not_encrypted)
        val nonce = message.mediaNonce ?: throw MediaDecryptException(R.string.chat_media_nonce_missing)
        val ciphertext = blossom.download(url)
        return mediaCrypto.decrypt(ciphertext, key, nonce, message.mediaHash)
    }

    override fun onCleared() {
        super.onCleared()
        if (appState.activeChat == contactPubkey) appState.activeChat = null
    }
}
