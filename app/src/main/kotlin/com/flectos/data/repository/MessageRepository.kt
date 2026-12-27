package com.flectos.data.repository

import com.flectos.data.local.BlockedDao
import com.flectos.data.local.CallHistoryDao
import com.flectos.data.local.ContactDao
import com.flectos.data.local.DeletedMessageDao
import com.flectos.data.local.HiddenMessageDao
import com.flectos.data.local.MessageDao
import com.flectos.data.local.entities.DeletedMessageEntity
import com.flectos.data.local.entities.HiddenMessageEntity
import com.flectos.data.local.ProfileDao
import com.flectos.data.local.ReadStatusRepository
import com.flectos.domain.DisplayNameResolver
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import java.util.Collections
import java.util.IdentityHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MessageRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val messageDao: MessageDao,
    private val callHistoryDao: CallHistoryDao,
    private val profileDao: ProfileDao,
    private val contactDao: ContactDao,
    private val blockedDao: BlockedDao,
    private val deletedMessageDao: DeletedMessageDao,
    private val hiddenMessageDao: HiddenMessageDao,
    private val reactionRepository: ReactionRepository,
    private val ephemeralTimerRepository: EphemeralTimerRepository,
    private val pinnedMessageRepository: PinnedMessageRepository,
    private val draftRepository: DraftRepository,
    private val muteSyncRepository: MuteSyncRepository,
    private val contactSyncRepository: ContactSyncRepository,
    private val nicknameSyncRepository: NicknameSyncRepository,
    private val keyManager: KeyManager,
    private val nip17: Nip17,
    private val notificationHelper: NotificationHelper,
    private val appState: AppStateTracker,
    private val dmRelayRepository: DmRelayRepository,
    private val deliveryTrace: com.flectos.data.remote.DeliveryTraceStore,
    private val outboxDao: com.flectos.data.local.OutboxDao,
    private val readStatusRepository: ReadStatusRepository,
    // Lazy per evitare dipendenza circolare (GroupRepository → MessageRepository transitivo via Nip17)
    private val groupRepository: dagger.Lazy<GroupRepository>,
    private val callHistorySync: dagger.Lazy<CallHistorySyncRepository>,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val processedCallTraceEventIds = object : LinkedHashMap<String, Unit>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > 500
    }

    init {
        // NIP-42 AUTH: authHandler è suspend — chiamata diretta senza runBlocking.
        wsClient.authHandler = { challenge, relayUrl ->
            val pubHex = keyManager.getPublicKeyHex()
            if (pubHex != null) {
                try {
                    nip17.createAuthEventAny(challenge, relayUrl)
                } catch (e: Exception) {
                    android.util.Log.w("MessageRepo", "AUTH fallita: ${e.message}")
                    null
                }
            } else {
                android.util.Log.w("MessageRepo", "AUTH richiesta ma nessuna pubkey caricata")
                null
            }
        }
        observeIncomingEvents()
    }

    /**
     * Piano A1 — instrada il gift wrap [toRecipient] verso il destinatario reale:
     * relay propri (immediato, come oggi) UNIONE ai suoi DM-relay (kind:10050), se
     * noti. Con cache vuota pubblica solo sui relay propri e completa la scoperta
     * in background, ripubblicando lo stesso evento (idempotente, dedup per id) sui
     * relay scoperti. La self-copy NON passa da qui: resta sui soli relay propri.
     */
    private fun routeToRecipient(
        toRecipient: NostrEvent,
        recipientPubkeyHex: String,
        /** id con cui il messaggio è salvato in chat (la copia per sé), se esiste. */
        displayedId: String? = null,
    ) {
        // Lega i due id: in chat si vede la copia per sé, ma la consegna che conta è
        // quella dell'evento diretto al destinatario. Senza, il pannello mostrerebbe
        // i propri relay e non direbbe nulla su dove è finito il messaggio per l'altro.
        displayedId?.let { deliveryTrace.alias(it, toRecipient.id) }
        // skipOwnInbox: questo gift wrap è indirizzato a un ALTRO. La nostra inbox lo
        // rifiuterebbe comunque, ma prima lo vedrebbe — e il tag #p contiene il pubkey
        // del destinatario. La self-copy invece ci va eccome: quella è per noi.
        wsClient.publish(toRecipient, skipOwnInbox = true)
        val cachedRelays = dmRelayRepository.cachedRelaysOrEmpty(recipientPubkeyHex)
        if (cachedRelays.isNotEmpty()) {
            deliveryTrace.recordDiscovery(toRecipient.id, cachedRelays, "cache")
            scope.launch { wsClient.publishTo(toRecipient, cachedRelays, skipAlreadyInPool = true) }
        } else {
            scope.launch {
                val discovered = dmRelayRepository.fetchDmRelays(recipientPubkeyHex)
                // Registrato SEMPRE, anche vuoto: "non ho pubblicato sull'inbox" e
                // "non sapevo che esistesse" sono guasti diversi, e senza questo dato
                // il pannello non li distingue.
                deliveryTrace.recordDiscovery(
                    toRecipient.id, discovered,
                    if (discovered.isEmpty()) "nessun DM-relay trovato" else "discovery",
                )
                if (discovered.isNotEmpty()) wsClient.publishTo(toRecipient, discovered, skipAlreadyInPool = true)
            }
        }
    }

    /**
     * Pubblica una coppia di gift wrap. Nel self-DM ("Messaggi salvati") i due wrap
     * coincidono: si pubblica una sola volta sui propri relay (inclusa la propria inbox).
     */
    private fun publishPair(pair: Nip17.GiftWrapPair, recipientPubkeyHex: String) {
        if (pair.toRecipient.id == pair.toSelf.id) {
            wsClient.publish(pair.toSelf)
            return
        }
        routeToRecipient(pair.toRecipient, recipientPubkeyHex, pair.toSelf.id)
        wsClient.publish(pair.toSelf)
    }

    fun getConversations(): Flow<List<MessageEntity>> =
        messageDao.getLatestMessagePerConversation()

    /** Epoch (secondi) dell'ultimo messaggio INVIATO nella conversazione, o 0. */
    suspend fun getLastSentTimestamp(contactPubkey: String): Long =
        messageDao.getLastSentTimestamp(contactPubkey)

    suspend fun searchMessages(query: String): List<MessageEntity> =
        messageDao.searchMessages(query)

    suspend fun deleteConversation(contactPubkey: String) {
        messageDao.deleteConversation(contactPubkey)
        outboxDao.deleteConversation(contactPubkey)
        callHistoryDao.deleteConversation(contactPubkey)
        runCatching { callHistorySync.get().markConversationCleared(contactPubkey) }
        pinnedMessageRepository.deleteConversation(contactPubkey)
        draftRepository.delete(contactPubkey)
    }

    /**
     * Elimina SOLO per sé. Il tombstone va scritto prima: il gift wrap resta sui
     * relay e senza di esso il messaggio tornava alla prima ri-consegna.
     */
    suspend fun deleteMessage(messageId: String) {
        val me = keyManager.getPublicKeyHex()
        if (me != null) {
            hiddenMessageDao.upsert(HiddenMessageEntity(messageId, me))
            // Anche il rumorId: qui i due id oggi coincidono, ma l'invariante e'
            // "nascondi tutti gli id sotto cui questo messaggio puo' essere
            // risalvato", non "nascondi l'id che vedo". Nei gruppi la differenza
            // c'e' eccome (vedi GroupRepository.deleteMessageLocally).
            messageDao.findById(messageId)?.rumorId?.takeIf { it != messageId }?.let { r ->
                hiddenMessageDao.upsert(HiddenMessageEntity(r, me))
            }
        }
        messageDao.deleteMessage(messageId)
        deleteDecryptedMediaFiles(listOf(messageId))
        // Eliminato prima che partisse: non deve partire piu'.
        outboxDao.delete(messageId)
    }

    private fun deleteDecryptedMediaFiles(ids: List<String>) {
        if (ids.isEmpty()) return
        val dir = java.io.File(context.cacheDir, com.flectos.util.cacheDecifrate().first())
        if (!dir.exists()) return
        val prefixes = ids.map { "$it." }.toSet()
        dir.listFiles()?.forEach { f ->
            if (prefixes.any { f.name.startsWith(it) } || f.name in ids) {
                runCatching { f.delete() }
            }
        }
    }

    /** True se QUESTA identità ha eliminato in locale il messaggio con questo id. */
    suspend fun isHiddenLocally(messageId: String): Boolean {
        val me = keyManager.getPublicKeyHex() ?: return false
        return hiddenMessageDao.isHidden(messageId, me)
    }

    /**
     * Invia una reazione (NIP-25 kind:7 wrappato) a un messaggio DM. content = emoji,
     * tag ["e", targetRumorId]. Aggiorna subito lo stato locale (ottimistico).
     */
    suspend fun sendReaction(targetRumorId: String, emoji: String, peerPubkeyHex: String) {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna chiave pubblica")
        val pair = nip17.createControlGiftWrapsAny(
            kind = 7,
            content = emoji,
            extraRumorTags = listOf(listOf("e", targetRumorId)),
            recipientPubkeyHex = peerPubkeyHex
        )
        reactionRepository.setReaction(targetRumorId, pubHex, emoji, System.currentTimeMillis() / 1000)
        publishPair(pair, peerPubkeyHex)
    }

    /**
     * Elimina per tutti (NIP-09 kind:5 wrappato): richiesta best-effort al peer di
     * cancellare la sua copia. Rimuove subito la copia locale + tombstone.
     */
    suspend fun sendDeleteForEveryone(targetRumorId: String, targetMessageId: String, peerPubkeyHex: String) {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna chiave pubblica")
        val pair = nip17.createControlGiftWrapsAny(
            kind = 5,
            content = "",
            extraRumorTags = listOf(listOf("e", targetRumorId)),
            recipientPubkeyHex = peerPubkeyHex
        )
        deletedMessageDao.upsert(DeletedMessageEntity(targetRumorId, pubHex))
        messageDao.deleteMessage(targetMessageId)
        publishPair(pair, peerPubkeyHex)
    }

    suspend fun sendMessage(
        content: String,
        recipientPubkeyHex: String,
        replyToId: String? = null,       // rumorId del messaggio citato
        replyToContent: String? = null,
        replyToIsOwn: Boolean? = null
    ) {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna chiave pubblica")
        val expiresAt = ephemeralExpiration(recipientPubkeyHex)
        val pair = nip17.createGiftWrapsAny(
            content = content,
            senderPubkeyHex = pubHex,
            recipientPubkeyHex = recipientPubkeyHex,
            replyToId = replyToId,
            expiration = expiresAt
        )
        enqueue(pair.toSelf, pair.toRecipient, recipientPubkeyHex)
        publishPair(pair, recipientPubkeyHex)
        messageDao.insert(MessageEntity(
            id = pair.toSelf.id,
            conversationId = recipientPubkeyHex,
            senderPubkey = pubHex,
            content = content,
            createdAt = System.currentTimeMillis() / 1000,
            isOwn = true,
            rumorId = pair.rumorId,
            replyToId = replyToId,
            replyToContent = replyToContent,
            replyToIsOwn = replyToIsOwn,
            expiresAt = expiresAt
        ))
    }

    /**
     * Mette il messaggio nella coda di uscita PRIMA di pubblicarlo: se il processo
     * muore a meta', o nessun relay e' raggiungibile, alla prossima connessione
     * riparte da solo (vedi OutboxRepository).
     */
    private suspend fun enqueue(toSelf: NostrEvent, toRecipient: NostrEvent, recipientPubkeyHex: String) {
        outboxDao.insert(com.flectos.data.local.entities.OutboxEntity(
            messageId = toSelf.id,
            recipientPubkey = recipientPubkeyHex,
            recipientEventId = toRecipient.id,
            recipientEventJson = gson.toJson(toRecipient),
            selfEventJson = gson.toJson(toSelf),
            createdAt = System.currentTimeMillis(),
        ))
    }

    /**
     * Ripubblica un messaggio della coda di uscita: gli stessi eventi gia' firmati,
     * sugli stessi percorsi del primo invio (pool, DM-relay del destinatario).
     * Idempotente: i relay deduplicano per id.
     */
    internal fun republish(row: com.flectos.data.local.entities.OutboxEntity) {
        val toRecipient = gson.fromJson(row.recipientEventJson, NostrEvent::class.java)
        val toSelf = row.selfEventJson?.let { gson.fromJson(it, NostrEvent::class.java) }
        if (toSelf != null && toRecipient.id == toSelf.id) {
            wsClient.publish(toSelf)
            return
        }
        routeToRecipient(toRecipient, row.recipientPubkey, row.messageId)
        toSelf?.let { wsClient.publish(it) }
    }

    /** Scadenza NIP-40 per un nuovo messaggio verso `peer` (null se il timer è off). */
    private suspend fun ephemeralExpiration(peer: String): Long? {
        val secs = ephemeralTimerRepository.secondsOnce(peer)
        return if (secs > 0) System.currentTimeMillis() / 1000 + secs else null
    }

    /**
     * Imposta il timer effimero della conversazione e lo comunica al peer con un rumor
     * di controllo (kind:14 JSON {type:ephemeral_timer, seconds}). Vedi docs/wire-format.md.
     */
    suspend fun setEphemeralTimer(peer: String, seconds: Int) {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna chiave pubblica")
        val now = System.currentTimeMillis() / 1000
        ephemeralTimerRepository.setTimer(peer, seconds, now)
        val json = """{"type":"ephemeral_timer","seconds":$seconds}"""
        val pair = nip17.createGiftWrapsAny(content = json, senderPubkeyHex = pubHex, recipientPubkeyHex = peer)
        publishPair(pair, peer)
    }

    /**
     * Fissa o sfissa un messaggio DM / Messaggi salvati tramite rumor kind:14
     * con envelope __flectosCtrl pin (nessun tag expiration).
     */
    suspend fun togglePinMessage(peer: String, targetRumorId: String, desiredPinned: Boolean? = null) {
        val cleanTarget = targetRumorId.trim()
        if (cleanTarget.isEmpty()) return
        val pubHex = keyManager.getPublicKeyHex() ?: return
        val existing = pinnedMessageRepository.get(peer, cleanTarget)
        val nextPinned = desiredPinned ?: !(existing?.pinned == true)
        val ts = PinnedMessageRepository.nextTimestamp(existing)
        val envelope = com.flectos.domain.crypto.GroupCryptoService.encodePinControl(cleanTarget, nextPinned)
        val pair = nip17.createGiftWrapsAny(
            content = envelope,
            senderPubkeyHex = pubHex,
            recipientPubkeyHex = peer,
            rumorCreatedAt = ts,
        )
        pinnedMessageRepository.applyPin(peer, cleanTarget, nextPinned, ts, pubHex)
        publishPair(pair, peer)
    }

    suspend fun sendMediaMessage(
        url: String,
        mediaType: String,
        recipientPubkeyHex: String,
        file: Nip17.FileMeta? = null,    // presente = media E2EE (kind:15)
        replyToId: String? = null,       // rumorId del messaggio citato
        replyToContent: String? = null,
        replyToIsOwn: Boolean? = null
    ) {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna chiave pubblica")
        val expiresAt = ephemeralExpiration(recipientPubkeyHex)
        // file presente → rumor kind:15 (l'URL del ciphertext è il content, chiave/
        // nonce/hash nei tag del rumor cifrato). Assente → legacy kind:14 URL in chiaro.
        val pair = nip17.createGiftWrapsAny(
            content = url,
            senderPubkeyHex = pubHex,
            recipientPubkeyHex = recipientPubkeyHex,
            replyToId = replyToId,
            file = file,
            expiration = expiresAt
        )
        enqueue(pair.toSelf, pair.toRecipient, recipientPubkeyHex)
        publishPair(pair, recipientPubkeyHex)
        messageDao.insert(MessageEntity(
            id = pair.toSelf.id,
            conversationId = recipientPubkeyHex,
            senderPubkey = pubHex,
            content = "",
            createdAt = System.currentTimeMillis() / 1000,
            isOwn = true,
            mediaUrl = url,
            mediaType = mediaType,
            mediaKey = file?.decryptionKey,
            mediaNonce = file?.decryptionNonce,
            mediaHash = file?.hash,
            mediaMime = file?.fileType,
            mediaName = file?.fileName,
            mediaSize = file?.size,
            rumorId = pair.rumorId,
            replyToId = replyToId,
            replyToContent = replyToContent,
            replyToIsOwn = replyToIsOwn,
            expiresAt = expiresAt
        ))
    }

    /** NIP-40: rimuove i messaggi effimeri scaduti. */
    suspend fun purgeExpired() {
        val now = System.currentTimeMillis() / 1000
        val expiredIds = messageDao.getExpiredIds(now)
        deleteDecryptedMediaFiles(expiredIds)
        messageDao.deleteExpired(now)
    }

    suspend fun subscribeToMessages(publicKey: String) {
        purgeExpired()
        muteSyncRepository.subscribe() // pull della mute list cifrata (no-op se sync OFF)
        contactSyncRepository.subscribe() // pull della rubrica cifrata (no-op se sync OFF)
        nicknameSyncRepository.subscribe() // pull dei soprannomi cifrati (no-op se sync OFF)
        // NIP-01 limita subscription_id a 64 char. "dm-inbox-" (9) + 64 hex pubkey = 73
        // → strfry-based relays (nos.lol, nostr.wine, ecc.) silenziosamente droppano
        // la REQ e la subscription non si attiva. Tronchiamo a 16 char (64 bit di
        // entropia, più che sufficiente per il singolo utente locale).
        //
        // since: 0 chiede ai relay tutta la storia dall'epoca. Senza since i relay
        // applicano un limite di default (tipicamente ultimi ~500 eventi o ~30 giorni)
        // che taglia le conversazioni più vecchie. Gli eventi già in cache vengono
        // scartati da handleGiftWrap (existsById) prima del decrypt, senza duplicati.
        wsClient.subscribe(inboxSubId(publicKey), mapOf(
            "kinds" to listOf(1059),
            "#p" to listOf(publicKey),
            "since" to 0L
        ))
    }

    fun unsubscribe(publicKey: String) = wsClient.unsubscribe(inboxSubId(publicKey))

    suspend fun refreshMessageSubscription(
        publicKey: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): Int {
        val subId = inboxSubId(publicKey)
        if (!wsClient.hasActiveSubscription(subId)) {
            subscribeToMessages(publicKey)
            return -1
        }
        return wsClient.refreshSubscription(subId, refreshFilter(publicKey, nowSec))
    }

    private fun observeIncomingEvents() {
        scope.launch {
            collectGiftWraps(
                events = wsClient.events,
                onGiftWrap = ::handleGiftWrap,
                onCollectorError = { e ->
                    android.util.Log.e(
                        "MessageRepo",
                        "Incoming collector error: ${e::class.java.simpleName}: ${e.message}",
                    )
                },
            )
        }
    }

    private suspend fun handleGiftWrap(event: NostrEvent) {
        try {
            val pubHex = keyManager.getPublicKeyHex() ?: return
            // Salta solo se il messaggio è già in cache E ha già il rumorId.
            // Se rumorId è null (messaggio salvato prima del fix), riprocessa
            // per recuperare rumorId e replyToId senza perdere i dati già presenti.
            val cached = messageDao.findById(event.id)
            if (cached != null && cached.rumorId != null) return
            if (synchronized(processedCallTraceEventIds) { processedCallTraceEventIds.containsKey(event.id) }) return
            // Eliminato in locale su questa identità: il gift wrap resta sui relay e
            // senza questa guardia tornerebbe alla prima ri-consegna. Vedi
            // HiddenMessageEntity — è una scelta locale, non un kind:5.
            if (isHiddenLocally(event.id)) return
            // unwrapGiftWrapAny sceglie Amber o chiave locale internamente (suspend).
            val unwrapped = nip17.unwrapGiftWrapAny(event)

            // Block locale (parità web): scarta tutto ciò che arriva da un mittente
            // bloccato — DM, gruppo Tipo A, inviti — prima di salvare o notificare.
            // Le self-copy (senderPubkey == pubHex) non vengono mai filtrate.
            if (unwrapped.senderPubkey != pubHex && blockedDao.isBlocked(unwrapped.senderPubkey)) {
                return
            }

            // NIP-40: scadenza dal tag "expiration" del gift wrap esterno. Se già
            // scaduto non lo salviamo; altrimenti lo memorizziamo per il purge.
            val expiresAt = event.tags.firstOrNull { it.firstOrNull() == "expiration" }?.getOrNull(1)?.toLongOrNull()
            if (expiresAt != null && expiresAt <= System.currentTimeMillis() / 1000) return

            // Reazione (NIP-25 kind:7): memorizza in-memory (ordinata per created_at
            // reale del rumor) e non salvare come messaggio. Vedi docs/wire-format.md.
            if (unwrapped.kind == 7) {
                val target = unwrapped.replyToId // tag "e" = rumorId del messaggio target
                if (target != null && unwrapped.content.isNotBlank()) {
                    reactionRepository.setReaction(target, unwrapped.senderPubkey, unwrapped.content, unwrapped.createdAt)
                }
                return
            }

            // Elimina per tutti (NIP-09 kind:5): SOLO l'autore del messaggio può eliminarlo.
            // Cancella la copia locale (se il target è già arrivato) e registra il tombstone
            // così non riappare quando il gift wrap del messaggio viene ri-consegnato.
            if (unwrapped.kind == 5) {
                val target = unwrapped.replyToId
                if (target != null) {
                    val existing = messageDao.getMessageByRumorId(target)
                    if (existing != null && existing.senderPubkey == unwrapped.senderPubkey) {
                        messageDao.deleteMessage(existing.id)
                    }
                    deletedMessageDao.upsert(DeletedMessageEntity(target, unwrapped.senderPubkey))
                }
                return
            }

            // Traccia chiamata persa offline (rumor kind:25056 in NIP-59): non entra
            // in `messages`, rispetta blocchi, "solo contatti" e `cleared`.
            if (unwrapped.kind == com.flectos.domain.calls.CallHistorySyncPolicy.KIND_CALL_MISSED_TRACE) {
                synchronized(processedCallTraceEventIds) { processedCallTraceEventIds[event.id] = Unit }
                if (unwrapped.groupId == null && unwrapped.senderPubkey != pubHex) {
                    callHistorySync.get().handleMissedCallTrace(
                        senderPubkey = unwrapped.senderPubkey,
                        content = unwrapped.content,
                        createdAt = unwrapped.createdAt,
                    )
                }
                return
            }

            // Soppressione all'arrivo: un messaggio già eliminato "per tutti" dal suo autore
            // (delete arrivato prima del messaggio) non va salvato/mostrato. FL-37: si chiede
            // se esiste un tombstone di QUESTO autore, non "chi ha cancellato" — quest'ultima
            // domanda ha una sola risposta, e il kind:5 di un estraneo poteva sovrascriverla.
            if (unwrapped.rumorId.isNotEmpty() &&
                deletedMessageDao.isDeletedBy(unwrapped.rumorId, unwrapped.senderPubkey)) {
                return
            }

            // Messaggio di gruppo Tipo A: delega a GroupRepository, non salvare come DM.
            if (unwrapped.groupId != null) {
                val isOwn = unwrapped.senderPubkey == pubHex
                var replyToContent: String? = null
                var replyToIsOwn: Boolean? = null
                if (unwrapped.replyToId != null) {
                    val cited = messageDao.getMessageByRumorId(unwrapped.replyToId)
                    if (cited != null) {
                        replyToContent = cited.content.ifBlank { cited.mediaUrl ?: "" }
                            .take(100).takeIf { it.isNotEmpty() }
                        replyToIsOwn = cited.isOwn
                    }
                }
                groupRepository.get().handleGroupGiftWrapUnwrapped(
                    eventId = event.id,
                    groupId = unwrapped.groupId,
                    senderPubkey = unwrapped.senderPubkey,
                    content = unwrapped.content,
                    createdAt = unwrapped.createdAt,
                    rumorId = unwrapped.rumorId.ifEmpty { null },
                    replyToId = unwrapped.replyToId,
                    replyToContent = replyToContent,
                    replyToIsOwn = replyToIsOwn,
                    isOwn = isOwn,
                    file = unwrapped.file,
                    expiresAt = expiresAt
                )
                return
            }

            // Controllo pin/unpin DM o Messaggi salvati (__flectosCtrl v1, ctrl: "pin").
            if (unwrapped.file == null) {
                val ctrl = com.flectos.domain.crypto.GroupCryptoService.parseControl(unwrapped.content)
                if (ctrl?.ctrl == "pin" && ctrl.pinned != null) {
                    val peer = if (unwrapped.senderPubkey == pubHex)
                        (unwrapped.recipientPubkey ?: unwrapped.senderPubkey) else unwrapped.senderPubkey
                    pinnedMessageRepository.applyPin(peer, ctrl.target, ctrl.pinned, unwrapped.createdAt, unwrapped.senderPubkey)
                    return
                }
            }

            // Controlla se il contenuto è un payload di controllo gruppo
            // (group_key / group_invite / join_request): gestisci e non salvare come DM.
            try {
                @Suppress("UNCHECKED_CAST")
                val payload = gson.fromJson(unwrapped.content, Map::class.java) as? Map<String, Any>
                val type = payload?.get("type") as? String
                val groupId = payload?.get("groupId") as? String
                // Timer effimero (NIP-40): il peer ha impostato/cambiato la durata. Non è
                // un messaggio da mostrare. Ordinato per created_at reale del rumor.
                if (type == "ephemeral_timer") {
                    val seconds = ((payload["seconds"] as? Double)?.toInt() ?: 0).coerceAtLeast(0)
                    val peer = if (unwrapped.senderPubkey == pubHex)
                        (unwrapped.recipientPubkey ?: unwrapped.senderPubkey) else unwrapped.senderPubkey
                    ephemeralTimerRepository.setTimer(peer, seconds, unwrapped.createdAt)
                    return
                }
                if (type != null && groupId != null) {
                    when (type) {
                        "group_key" -> {
                            val keyHex = payload["keyHex"] as? String
                            val keyVersion = (payload["keyVersion"] as? Double)?.toInt() ?: 1
                            val groupName = payload["groupName"] as? String
                            val picture = payload["picture"] as? String
                            val access = payload["access"] as? String
                            if (keyHex != null) {
                                groupRepository.get().handleGroupKeyReceived(
                                    groupId, groupName, picture, keyHex, keyVersion, unwrapped.senderPubkey, access
                                )
                                return
                            }
                        }
                        "group_invite" -> {
                            val groupName = payload["groupName"] as? String
                            val picture = payload["picture"] as? String
                            val access = payload["access"] as? String
                            @Suppress("UNCHECKED_CAST")
                            val members = payload["members"] as? List<Map<String, String>>
                            // FL-12: il payload dichiara `rosterVersion`? Un client
                            // aggiornato si': da quel momento il confronto di recency
                            // e' obbligatorio e il replay di un vecchio invito viene
                            // rifiutato. created_at del RUMOR (firmato dall'autore),
                            // non del gift wrap: e' l'ordine della timeline del roster,
                            // condivisa col kind:39101.
                            groupRepository.get().handleGroupInviteReceived(
                                groupId, groupName, picture, members, unwrapped.senderPubkey, access,
                                createdAt = unwrapped.createdAt,
                                payloadDeclaresVersion = payload["rosterVersion"] is Number,
                            )
                            return
                        }
                        "join_request" -> {
                            groupRepository.get().handleJoinRequestReceived(
                                groupId, unwrapped.senderPubkey
                            )
                            return
                        }
                        "group_removed" -> {
                            groupRepository.get().handleGroupRemovedReceived(
                                groupId, unwrapped.senderPubkey, unwrapped.createdAt
                            )
                            return
                        }
                        // Un membro comunica che sta uscendo: l'admin lo toglie
                        // dalla lista e, nel Tipo B, ruota la chiave. Senza, chi
                        // esce continua a leggere il gruppo per sempre.
                        "group_leave" -> {
                            groupRepository.get().handleGroupLeaveReceived(
                                groupId, unwrapped.senderPubkey
                            )
                            return
                        }
                    }

                    // Tipo di controllo SCONOSCIUTO: si scarta comunque.
                    //
                    // Senza questo `return`, un `when` senza ramo corrispondente
                    // cadeva nel percorso dei messaggi normali e il JSON del
                    // payload veniva salvato e MOSTRATO IN CHAT. Non è teorico:
                    // `group_leave` è appena stato aggiunto, e ogni client non
                    // ancora aggiornato che lo riceve vedrebbe comparire
                    // `{"type":"group_leave",...}` in una conversazione. Lo stesso
                    // varrà per qualunque tipo futuro.
                    //
                    // La forma `{type, groupId}` è l'involucro dei nostri payload
                    // di controllo e non di un messaggio scritto da una persona:
                    // scartarlo è la scelta giusta anche quando non sappiamo cosa
                    // farne.
                    android.util.Log.d("MessageRepo", "payload di controllo sconosciuto '$type': ignorato")
                    return
                }
            } catch (_: Exception) { }

            // Self-copy: il destinatario reale arriva dal tag "p" DEL RUMOR (cifrato),
            // estratto in unwrap. Il fallback su "intended" serve solo per gli eventi
            // storici pre-fix già sui relay — i nuovi wrap non lo contengono più.
            val conversationId = (unwrapped.recipientPubkey ?: unwrapped.intendedRecipient)
                ?.takeIf { unwrapped.senderPubkey == pubHex }
                ?: unwrapped.senderPubkey
            val isOwn = unwrapped.senderPubkey == pubHex
            // Media E2EE (kind:15): l'URL del ciphertext è nel content, chiave/nonce/
            // hash/MIME nei tag del rumor. Salviamo i campi media; il decrypt avviene
            // on-demand nella UI (consenso per i ricevuti, automatico per i propri).
            val file = unwrapped.file
            // PRIVACY (legacy in chiaro): non classificare media nei messaggi RICEVUTI.
            // Il fetch automatico rivelerebbe IP + timestamp di lettura al server del
            // mittente. L'URL resta in content come link; l'utente decide se aprirlo.
            val media = if (file == null && isOwn) detectMediaFromContent(unwrapped.content) else null
            val mediaUrl = if (file != null) unwrapped.content else media?.first
            val mediaType = if (file != null) com.flectos.util.SafeMime.mediaCategory(file.fileType) else media?.second
            val storedContent = if (file != null || media != null) "" else unwrapped.content

            // Risolve il contenuto del messaggio citato tramite il rumorId del tag "e"
            var replyToContent: String? = null
            var replyToIsOwn: Boolean? = null
            val replyToId = unwrapped.replyToId
            if (replyToId != null) {
                val cited = messageDao.getMessageByRumorId(replyToId)
                if (cited != null) {
                    replyToContent = cited.content.ifBlank { cited.mediaUrl ?: "" }
                        .take(100).takeIf { it.isNotEmpty() }
                    replyToIsOwn = cited.isOwn
                }
            }

            val savedRumorId = unwrapped.rumorId.ifEmpty { null }
            messageDao.insert(MessageEntity(
                id = event.id,
                conversationId = conversationId,
                senderPubkey = unwrapped.senderPubkey,
                content = storedContent,
                createdAt = unwrapped.createdAt,
                isOwn = isOwn,
                mediaUrl = mediaUrl,
                mediaType = mediaType,
                mediaKey = file?.decryptionKey,
                mediaNonce = file?.decryptionNonce,
                mediaHash = file?.hash,
                mediaMime = file?.fileType,
                mediaName = file?.fileName,
                mediaSize = file?.size,
                rumorId = savedRumorId,
                replyToId = replyToId,
                replyToContent = replyToContent,
                replyToIsOwn = replyToIsOwn,
                expiresAt = expiresAt
            ))

            // Aggiorna retroattivamente le risposte che citano questo messaggio ma
            // erano arrivate prima di esso (timestamp casuali NIP-59 → ordine invertito).
            if (savedRumorId != null) {
                val msgContent = storedContent
                val msgMediaUrl = mediaUrl
                val pendingReplies = messageDao.getPendingRepliesForRumorId(savedRumorId)
                for (reply in pendingReplies) {
                    messageDao.insert(reply.copy(
                        replyToContent = msgContent.ifBlank { msgMediaUrl ?: "" }
                            .take(100).takeIf { it.isNotEmpty() },
                        replyToIsOwn = isOwn
                    ))
                }
            }

            // Sync cross-device: un proprio messaggio arrivato da un altro dispositivo
            // (es. risposta inviata da Web) implica che la chat è stata letta fino a lì.
            if (isOwn) {
                readStatusRepository.markAsReadAt(conversationId, unwrapped.createdAt)
                val nowSec = System.currentTimeMillis() / 1000
                if (unwrapped.createdAt >= nowSec - 600) {
                    notificationHelper.cancelMessageNotification(conversationId)
                }
            }

            // Notifica S59: solo messaggi altrui e solo se non stai già guardando quella chat.
            if (!isOwn && appState.shouldNotify(conversationId)) {
                val senderName = getDisplayName(conversationId)
                notificationHelper.showMessageNotification(
                    conversationId, senderName, preview = storedContent, attachment = mediaUrl != null || file != null,
                )
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            handleGiftWrapFailure(event, e)
        } catch (e: Exception) {
            handleGiftWrapFailure(event, e)
        }
    }

    private fun handleGiftWrapFailure(event: NostrEvent, e: Throwable) {
        val transient = isTransientGiftWrapError(e)
        val shortId = event.id.take(8)
        android.util.Log.e(
            "MessageRepo",
            "GiftWrap failed id=$shortId transient=$transient err=${e::class.java.simpleName}: ${e.message}",
        )
        if (transient) {
            wsClient.forgetSeenEvent(event.id)
            wsClient.logRelay("dm-inbox", "giftwrap transient fail id=$shortId (${e::class.java.simpleName}) -> retryable")
        } else {
            wsClient.logRelay("dm-inbox", "giftwrap permanent fail id=$shortId (${e::class.java.simpleName})")
        }
        // Amber ad app chiusa: il prompt foreground non può partire e l'unwrap fallisce.
        // Per non perdere l'avviso, mostra una notifica generica senza contenuto.
        // Il messaggio resta sul relay e verrà decifrato alla riapertura dell'app.
        // event.pubkey è una chiave effimera NIP-17, non identifica il mittente.
        // AMBER_PENDING_ID collassa tutte le notifiche irrisolte in una sola e,
        // non essendo hex valido, handleNotificationIntent apre la lista chat
        // invece di navigare a una conversazione vuota (bug con event.id).
        runCatching {
            if (keyManager.isExternalSignerLogin() && !appState.isForeground) {
                notificationHelper.showMessageNotification(
                    NotificationHelper.AMBER_PENDING_ID,
                    com.flectos.R.string.notif_new_message,
                    com.flectos.R.string.notif_new_message
                )
            }
        }
    }

    private fun detectMediaFromContent(content: String): Pair<String, String>? {
        val url = content.trim()
        if (url.contains(' ') || url.contains('\n')) return null
        if (!url.startsWith("https://") && !url.startsWith("http://")) return null
        // Usa solo il path prima di '?' e '#' per non fallire con query string (es. ?nocache=1)
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val type = when {
            path.endsWith(".jpg") || path.endsWith(".jpeg") ||
            path.endsWith(".png") || path.endsWith(".gif") ||
            path.endsWith(".webp") || path.endsWith(".bmp") -> "image"
            path.endsWith(".mp4") || path.endsWith(".mov") ||
            path.endsWith(".avi") || path.endsWith(".mkv") -> "video"
            path.endsWith(".mp3") || path.endsWith(".wav") ||
            path.endsWith(".ogg") || path.endsWith(".m4a") ||
            path.endsWith(".aac") || path.endsWith(".flac") ||
            path.endsWith(".webm") -> "audio"
            path.endsWith(".pdf") || path.endsWith(".doc") ||
            path.endsWith(".docx") || path.endsWith(".zip") ||
            path.endsWith(".txt") -> "file"
            // nostr.build CDN senza estensione: /i/ = immagine, /av/ = audio
            url.contains("nostr.build/i/") -> "image"
            url.contains("nostr.build/av/") -> "audio"
            else -> null
        } ?: return null
        return url to type
    }

    private suspend fun getDisplayName(pubkeyHex: String): String {
        val contact = contactDao.getContactOnce(pubkeyHex)
        val profile = profileDao.getProfileOnce(pubkeyHex)
        return DisplayNameResolver.resolve(contact?.nickname, profile, pubkeyHex)
    }

    companion object {
        const val REFRESH_WINDOW_SEC = 72 * 3600L

        fun inboxSubId(publicKey: String): String = "dm-inbox-${publicKey.take(16)}"

        internal fun refreshFilter(
            publicKey: String,
            nowSec: Long = System.currentTimeMillis() / 1000L,
        ): Map<String, Any> = mapOf(
            "kinds" to listOf(1059),
            "#p" to listOf(publicKey),
            "since" to (nowSec - REFRESH_WINDOW_SEC).coerceAtLeast(0L),
        )

        /**
         * Classifies whether a gift-wrap failure is transient (safe to forget from
         * the cross-relay dedup cache and retry on refresh) or permanent (corrupt JSON,
         * invalid signature/crypto, rejected signer, etc.).
         */
        internal fun isTransientGiftWrapError(t: Throwable): Boolean {
            val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
            val chain = mutableListOf<Throwable>()
            var cur: Throwable? = t
            while (cur != null && visited.add(cur)) {
                chain.add(cur)
                cur = cur.cause
            }
            // Pass 1: permanent exclusions take precedence (e.g. MalformedJsonException extends IOException).
            for (ex in chain) {
                if (ex is com.google.gson.stream.MalformedJsonException ||
                    ex is com.google.gson.JsonSyntaxException ||
                    ex is java.security.GeneralSecurityException ||
                    ex is IllegalArgumentException ||
                    ex is com.flectos.domain.crypto.AmberCryptoProvider.AmberRejectedException ||
                    ex is com.flectos.domain.crypto.SignerResponseMismatchException
                ) {
                    return false
                }
            }
            // Pass 2: transient failures (including EOFException and Nip46TransientException via IOException).
            for (ex in chain) {
                if (ex is kotlinx.coroutines.TimeoutCancellationException ||
                    ex is java.util.concurrent.TimeoutException ||
                    ex is android.database.SQLException ||
                    ex is java.io.IOException ||
                    ex is com.flectos.domain.crypto.AmberCryptoProvider.AmberUnavailableException
                ) {
                    return true
                }
            }
            return false
        }

        /**
         * Resilient gift-wrap collector: survives per-event exceptions and internal
         * `TimeoutCancellationException`s while still propagating real parent cancellation.
         */
        internal suspend fun collectGiftWraps(
            events: Flow<NostrEvent>,
            onGiftWrap: suspend (NostrEvent) -> Unit,
            onCollectorError: (Throwable) -> Unit = {},
        ) {
            while (currentCoroutineContext().isActive) {
                try {
                    events.collect { event ->
                        if (event.kind != 1059) return@collect
                        try {
                            onGiftWrap(event)
                        } catch (e: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw e
                            onCollectorError(e)
                        } catch (e: Exception) {
                            onCollectorError(e)
                        }
                    }
                    // SharedFlow never completes normally; break if a finite Flow ends in tests.
                    break
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    onCollectorError(e)
                } catch (e: Exception) {
                    onCollectorError(e)
                }
            }
        }
    }
}
