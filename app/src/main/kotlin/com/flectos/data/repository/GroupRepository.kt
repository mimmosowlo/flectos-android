package com.flectos.data.repository

import com.flectos.domain.contact.ContactInput
import com.flectos.domain.contact.ContactInputParser
import android.content.Context
import android.util.Log
import com.flectos.util.eliminaMediaDecifrati
import dagger.hilt.android.qualifiers.ApplicationContext
import com.flectos.data.local.GroupDao
import com.flectos.data.local.MessageDao
import com.flectos.data.local.SavedContactDao
import com.flectos.data.local.entities.DeletedMessageEntity
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupKeyEntity
import com.flectos.data.local.entities.GroupMemberEntity
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.local.entities.PendingGroupInviteEntity
import com.flectos.data.notifications.AppStateTracker
import com.flectos.R
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.remote.routeGroupGiftWraps
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.Nip05Verifier
import com.flectos.domain.crypto.GroupCryptoService
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.groups.evaluateIncomingGroupKey
import com.flectos.domain.groups.GroupKeyLocalState
import com.flectos.domain.groups.GroupKeyRejectReason
import com.flectos.domain.groups.GroupKeyVerdict
import com.flectos.domain.groups.RosterMember
import com.flectos.domain.groups.planInviteBootstrap
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import androidx.annotation.StringRes
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "GroupRepo"

@Singleton
class GroupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val wsClient: NostrWebSocketClient,
    private val groupDao: GroupDao,
    private val messageDao: MessageDao,
    // Rubrica: serve al bootstrap di un `group_invite` per sapere se l'invitante e'
    // un contatto salvato (FL-03). Un contatto = gruppo confermato subito, nessun
    // badge; uno sconosciuto = gruppo non confermato finche' il titolare non decide.
    private val savedContactDao: SavedContactDao,
    private val keyManager: KeyManager,
    private val nip17: Nip17,
    private val groupCrypto: GroupCryptoService,
    private val notificationHelper: NotificationHelper,
    private val appState: AppStateTracker,
    private val nip05Verifier: Nip05Verifier,
    private val leftGroups: LeftGroupsRepository,
    private val reactionRepository: ReactionRepository,
    private val pinnedMessageRepository: PinnedMessageRepository,
    private val draftRepository: DraftRepository,
    private val deliveryTrace: com.flectos.data.remote.DeliveryTraceStore,
    private val deletedMessageDao: com.flectos.data.local.DeletedMessageDao,
    private val hiddenMessageDao: com.flectos.data.local.HiddenMessageDao,
    private val dmRelayRepository: DmRelayRepository,
    private val pendingInvites: PendingGroupInviteRepository,
    private val declinedInvites: DeclinedGroupInvitesStore,
    private val replaceableSync: ReplaceableSyncStore,
    private val rosterUpdates: GroupRosterUpdates,
    private val outboxDao: com.flectos.data.local.OutboxDao,
    private val profileDao: com.flectos.data.local.ProfileDao,
    private val contactDao: com.flectos.data.local.ContactDao,
) {

    /**
     * Risolve npub, nostr:npub, nprofile, hex o NIP-05 (nome@dominio) in pubkey
     * hex lowercase, o null. Le regole sono quelle di [ContactInputParser].
     */
    suspend fun resolvePubkeyInput(input: String): String? =
        when (val parsed = ContactInputParser.parse(input)) {
            is ContactInput.Pubkey -> parsed.hex
            is ContactInput.Nip05 -> nip05Verifier.lookup(parsed.address)
            is ContactInput.GroupInvite, null -> null
        }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Piano A1 — stessa logica di MessageRepository.routeToRecipient: i gift wrap
     * Tipo A (chiave di gruppo, invito, join_request) sono wrap NIP-17 1:1 come i
     * DM, quindi soffrono lo stesso bug. Relay propri subito, DM-relay del
     * destinatario (cache o discovery in background) in più.
     */
    /** True se il gift wrap è indirizzato a NOI (tag #p con la nostra pubkey). */
    /**
     * Elimina SOLO per sé un messaggio di gruppo. Il tombstone va scritto prima: il
     * gift wrap resta sui relay e senza di esso il messaggio tornava alla prima
     * ri-consegna.
     */
    suspend fun deleteMessageLocally(messageId: String) {
        val me = keyManager.getPublicKeyHex()
        if (me != null) {
            hiddenMessageDao.upsert(com.flectos.data.local.entities.HiddenMessageEntity(messageId, me))
            // Anche il rumorId, e serve davvero: i PROPRI messaggi di gruppo vengono
            // salvati all'invio con id = rumorId, mentre l'eco che torna dai relay
            // sarebbe salvata con l'id del gift wrap. Due id per lo stesso messaggio
            // — nascondendone uno solo, il proprio messaggio riappariva mentre quello
            // altrui (che ha un id solo) restava nascosto.
            messageDao.findById(messageId)?.rumorId?.takeIf { it != messageId }?.let { r ->
                hiddenMessageDao.upsert(com.flectos.data.local.entities.HiddenMessageEntity(r, me))
            }
        }
        messageDao.deleteMessage(messageId)
        eliminaMediaDecifrati(context, listOf(messageId))
        // Eliminato prima che partisse: non deve partire piu'.
        outboxDao.delete(messageId)
    }

    /** True se QUESTA identità ha eliminato in locale il messaggio con questo id. */
    private suspend fun isHiddenLocally(messageId: String): Boolean {
        val me = keyManager.getPublicKeyHex() ?: return false
        return hiddenMessageDao.isHidden(messageId, me)
    }

    private fun routeToRecipient(toRecipient: NostrEvent, recipientPubkeyHex: String) {
        // skipOwnInbox DERIVATO dal destinatario, non assunto. Verso un ALTRO va
        // escluso: la nostra inbox lo rifiuterebbe comunque, ma prima vedrebbe il suo
        // pubkey nel tag #p. Verso NOI STESSI (payload di controllo diretti agli altri
        // nostri dispositivi) l'inbox è invece la destinazione giusta — anzi l'unica
        // con retention garantita. Col valore fisso a true un wrap per sé saltava
        // proprio la via che doveva prendere. Vedi publish(skipOwnInbox).
        val myPubkey = keyManager.getPublicKeyHex()
        val forMe = myPubkey != null && recipientPubkeyHex.equals(myPubkey, ignoreCase = true)
        wsClient.publish(toRecipient, skipOwnInbox = !forMe)
        val cachedRelays = dmRelayRepository.cachedRelaysOrEmpty(recipientPubkeyHex)
        if (cachedRelays.isNotEmpty()) {
            scope.launch { wsClient.publishTo(toRecipient, cachedRelays, skipAlreadyInPool = true) }
        } else {
            scope.launch {
                val discovered = dmRelayRepository.fetchDmRelays(recipientPubkeyHex)
                if (discovered.isNotEmpty()) wsClient.publishTo(toRecipient, discovered, skipAlreadyInPool = true)
            }
        }
    }

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    // Serializza anche i null: usato per i payload che portano la foto del gruppo,
    // così "picture": null = foto rimossa (l'admin manda sempre il valore corrente).
    private val gsonNulls: Gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()

    private val _joinRequests = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val joinRequests: StateFlow<Map<String, List<String>>> = _joinRequests.asStateFlow()

    // Fix #3: buffer dei kind:1060 arrivati prima che gruppo+group key fossero
    // disponibili. Vengono riprocessati al salvataggio della key, invece di
    // restare invisibili fino al re-fetch since=0 del riavvio app.
    private val pendingGroupEvents = ConcurrentHashMap<String, MutableList<NostrEvent>>()

    init {
        observeGroupEvents()
    }

    // ── Query reactive ───────────────────────────────────────────────────────────

    fun getGroups(): Flow<List<GroupEntity>> = groupDao.getAllGroups()

    fun observeMemberCounts(): Flow<Map<String, Int>> =
        groupDao.observeMemberCounts().map { rows -> rows.associate { it.groupId to it.count } }

    suspend fun getGroupById(groupId: String): GroupEntity? = groupDao.getGroupById(groupId)

    suspend fun getMembersForGroup(groupId: String): List<GroupMemberEntity> =
        groupDao.getMembersForGroup(groupId)

    // ── Gestione messaggi di gruppo Tipo A (NIP-17 gift wrap) ───────────────────

    /**
     * Chiamato da MessageRepository quando unwrapGiftWrapAny restituisce groupId != null.
     * Salva il messaggio di gruppo Tipo A in messageDao e aggiorna lastMessageAt/unreadCount.
     */
    suspend fun handleGroupGiftWrapUnwrapped(
        eventId: String,
        groupId: String,
        senderPubkey: String,
        content: String,
        createdAt: Long,
        rumorId: String?,
        replyToId: String?,
        replyToContent: String?,
        replyToIsOwn: Boolean?,
        isOwn: Boolean,
        file: Nip17.FileMeta? = null,
        expiresAt: Long? = null       // NIP-40: effimeri Tipo A
    ) {
        // Controllo pin/unpin Tipo A: intercettato prima di salvare o bufferizzare come messaggio.
        if (file == null) {
            val ctrl = GroupCryptoService.parseControl(content)
            if (ctrl?.ctrl == "pin" && ctrl.pinned != null) {
                val grpForPin = groupDao.getGroupById(groupId)
                val myPubkey = keyManager.getPublicKeyHex()
                val membersForPin = groupDao.getMembersForGroup(groupId)
                val allowed = grpForPin != null && !grpForPin.removed && !grpForPin.unconfirmed &&
                    (senderPubkey.equals(myPubkey, ignoreCase = true) ||
                        membersForPin.any { it.pubkey.equals(senderPubkey, ignoreCase = true) })
                if (allowed) {
                    pinnedMessageRepository.applyPin(groupId, ctrl.target, ctrl.pinned, createdAt, senderPubkey)
                }
                return
            }
        }

        val cached = messageDao.findById(eventId)
        if (cached != null && cached.rumorId != null) return

        // Eco del nostro stesso invio: la copia locale c'è già, salvata da
        // saveOwnGroupMessage con id = rumorId. I gift wrap hanno un id per
        // destinatario, quindi findById(eventId) sopra non la trova mai — senza questo
        // controllo ogni messaggio inviato comparirebbe due volte.
        if (rumorId != null && messageDao.getMessageByRumorIdInConversation(groupId, rumorId) != null) return

        // Eliminato in locale: senza questa guardia tornerebbe alla ri-consegna.
        // Si controllano ENTRAMBI gli id perche' il mittente salva con id = rumorId
        // e l'eco arriverebbe con l'id del gift wrap.
        if (isHiddenLocally(eventId)) return
        if (rumorId != null && isHiddenLocally(rumorId)) return

        // Gate membership Tipo A. Qui non c'è group key da possedere: il rumor arriva
        // dentro un gift wrap indirizzato a NOI, quindi chiunque conosca il groupId
        // (che viaggia nei link d'invito) potrebbe scriverci dentro. Un espulso non
        // riceve più i wrap dagli altri, ma può ancora scrivere direttamente a noi.
        // I payload di controllo (group_key, group_invite, join_request) non hanno il
        // tag ["g"] e non passano di qui.
        val grp = groupDao.getGroupById(groupId)
        when (evaluateGroupSender(
            senderPubkey, groupDao.getMembersForGroup(groupId), keyManager.getPublicKeyHex(),
            grp?.membersProvisional == true,
            groupUnconfirmed = grp?.unconfirmed == true,
        )) {
            SenderVerdict.DEFER -> {
                bufferPendingGroupRumor(PendingGroupRumor(
                    eventId, groupId, senderPubkey, content, createdAt, rumorId,
                    replyToId, replyToContent, replyToIsOwn, isOwn, file, expiresAt
                ))
                return
            }
            SenderVerdict.REJECT -> {
                Log.d(TAG, "rumor di gruppo da mittente non membro ignorato: ${senderPubkey.take(8)}")
                return
            }
            SenderVerdict.ACCEPT -> {}
        }

        // kind:15: l'URL del ciphertext è nel content, chiave/nonce/hash/MIME nei tag.
        messageDao.insert(MessageEntity(
            id = eventId,
            conversationId = groupId,
            groupId = groupId,
            senderPubkey = senderPubkey,
            content = if (file != null) "" else content,
            createdAt = createdAt,
            isOwn = isOwn,
            mediaUrl = if (file != null) content else null,
            mediaType = file?.let { com.flectos.util.SafeMime.mediaCategory(it.fileType) },
            mediaKey = file?.decryptionKey,
            mediaNonce = file?.decryptionNonce,
            mediaHash = file?.hash,
            mediaMime = file?.fileType,
            mediaName = file?.fileName,
            mediaSize = file?.size,
            rumorId = rumorId,
            replyToId = replyToId,
            replyToContent = replyToContent,
            replyToIsOwn = replyToIsOwn,
            expiresAt = expiresAt
        ))

        val prevLastAt = groupDao.getGroupById(groupId)?.lastMessageAt ?: 0L
        groupDao.updateLastMessageAt(groupId, createdAt)
        if (isOwn) {
            // Sync cross-device: un proprio messaggio recente (es. inviato da Web)
            // azzera il badge non letti e rimuove eventuali notifiche pendenti del gruppo.
            if (createdAt >= prevLastAt) {
                groupDao.clearUnread(groupId)
                notificationHelper.cancelMessageNotification(groupId)
            }
        } else if (appState.shouldNotify(groupId)) {
            groupDao.incrementUnread(groupId)
            val groupName = groupDao.getGroupById(groupId)?.name ?: groupId
            val memberName = resolveMemberDisplayName(senderPubkey)
            notificationHelper.showMessageNotification(
                conversationId = groupId,
                senderName = groupName,
                preview = content,
                attachment = file != null,
                isGroup = true,
                messageSenderName = memberName,
                messageSenderKey = senderPubkey,
            )
        }
    }

    // ── Ricezione messaggi Tipo B (kind:1060) ───────────────────────────────────

    private fun observeGroupEvents() {
        wsClient.events
            .onEach { event ->
                when (event.kind) {
                    1060 -> handleGroupEvent(event)
                    39100 -> handleGroupMetadata(event)
                    39101 -> handleGroupMemberList(event)
                }
            }
            .launchIn(scope)
    }

    private suspend fun handleGroupEvent(event: NostrEvent) {
        // Il tag ["g", groupId] identifica il gruppo
        val groupId = event.tags.firstOrNull { it.firstOrNull() == "g" }?.getOrNull(1) ?: return
        // NIP-40: scadenza dell'evento kind:1060 (effimeri Tipo B). Già scaduto → scarta.
        val expiresAt = event.tags.firstOrNull { it.firstOrNull() == "expiration" }?.getOrNull(1)?.toLongOrNull()
        if (expiresAt != null && expiresAt <= System.currentTimeMillis() / 1000) return
        val group = groupDao.getGroupById(groupId)
        if (group != null && group.groupType != "large") return
        val keys = groupDao.getAllGroupKeys(groupId)
        if (group == null || keys.isEmpty()) {
            // Se l'utente è uscito dal gruppo, scarta invece di bufferizzare: il
            // tombstone impedisce di salvare la group key, quindi il messaggio
            // resterebbe in memoria indefinitamente in attesa di un flush che non
            // arriva mai.
            val me = keyManager.getPublicKeyHex()
            if (group == null && me != null && leftGroups.isLeft(me, groupId)) return
            // Gruppo o group key non ancora disponibili (la group key arriva via DM
            // kind:1059 su un flusso separato): bufferizza e riprocessa al
            // salvataggio della key, invece di scartare il messaggio.
            bufferPendingGroupEvent(groupId, event)
            return
        }

        val pubHex = keyManager.getPublicKeyHex() ?: return
        val cached = messageDao.findById(event.id)
        if (cached != null) return
        // Eliminato in locale: senza questa guardia tornerebbe alla ri-consegna.
        if (isHiddenLocally(event.id)) return

        // Prova tutte le versioni di chiave (più recente prima): dopo una rotazione
        // i messaggi vecchi sono cifrati con una versione precedente. Se l'evento
        // dichiara la versione (tag ["v", n]) la prova per prima.
        val taggedVer = event.tags.firstOrNull { it.firstOrNull() == "v" }?.getOrNull(1)?.toIntOrNull()
        val ordered = if (taggedVer != null) keys.sortedByDescending { it.keyVersion == taggedVer } else keys
        var content: String? = null
        for (k in ordered) {
            try { content = groupCrypto.decryptGroupEvent(event, k.keyHex); break } catch (_: Exception) {}
        }
        if (content == null) {
            Log.e(TAG, "Decrypt kind:1060 fallito con tutte le versioni di chiave ${event.id}")
            return
        }

        // Gate membership Tipo B. Decifrare prova solo il POSSESSO di una group key:
        // un espulso che l'ha conservata continuerebbe a scrivere nel gruppo. Va
        // PRIMA degli envelope di controllo, altrimenti un non-membro potrebbe
        // comunque piazzare reazioni o cancellare messaggi.
        when (evaluateGroupSender(event.pubkey, groupDao.getMembersForGroup(groupId), pubHex, group.membersProvisional)) {
            SenderVerdict.DEFER -> { bufferPendingGroupEvent(groupId, event); return }
            SenderVerdict.REJECT -> {
                Log.d(TAG, "kind:1060 da mittente non membro ignorato: ${event.pubkey.take(8)}")
                return
            }
            SenderVerdict.ACCEPT -> {}
        }

        // Controllo Tipo B: reazioni/delete veicolati come kind:1060 con content =
        // envelope di controllo. Intercettati PRIMA di trattarli come messaggio.
        val ctrl = groupCrypto.parseGroupControl(content)
        if (ctrl != null) {
            if (ctrl.ctrl == "reaction") {
                if (ctrl.emoji != null) reactionRepository.setReaction(ctrl.target, event.pubkey, ctrl.emoji, event.createdAt)
            } else if (ctrl.ctrl == "delete") {
                // Elimina per tutti: solo l'AUTORE del messaggio target può eliminarlo.
                val target = messageDao.findById(ctrl.target)
                if (target != null && target.senderPubkey == event.pubkey) {
                    messageDao.deleteMessage(target.id)
                    eliminaMediaDecifrati(context, listOf(target.id))
                }
                deletedMessageDao.upsert(DeletedMessageEntity(ctrl.target, event.pubkey))
            } else if (ctrl.ctrl == "pin" && ctrl.pinned != null) {
                if (!group.removed && !group.unconfirmed) {
                    pinnedMessageRepository.applyPin(groupId, ctrl.target, ctrl.pinned, event.createdAt, event.pubkey)
                }
            }
            return
        }

        // Tombstone Tipo B: un kind:1060 già eliminato dal suo autore non va ri-mostrato
        // quando i relay lo ri-consegnano (i messaggi Tipo B si salvano con id=event.id).
        // FL-37: il tombstone di un estraneo per lo stesso id non può né sopprimere né
        // cancellare il fatto registrato dall'autore (chiave rumorId + deleter).
        if (deletedMessageDao.isDeletedBy(event.id, event.pubkey)) return

        // Il content decifrato è testo semplice o l'envelope media { url, file }.
        val parsed = groupCrypto.parseGroupContent(content)
        val fileMeta = parsed.file
        val isOwn = event.pubkey == pubHex
        messageDao.insert(MessageEntity(
            id = event.id,
            conversationId = groupId,
            groupId = groupId,
            senderPubkey = event.pubkey,
            content = parsed.text,
            createdAt = event.createdAt,
            isOwn = isOwn,
            mediaUrl = parsed.url,
            mediaType = fileMeta?.let { com.flectos.util.SafeMime.mediaCategory(it.fileType) },
            mediaKey = fileMeta?.decryptionKey,
            mediaNonce = fileMeta?.decryptionNonce,
            mediaHash = fileMeta?.hash,
            mediaMime = fileMeta?.fileType,
            mediaName = fileMeta?.fileName,
            mediaSize = fileMeta?.size,
            expiresAt = expiresAt
        ))

        val prevLastAt = group.lastMessageAt
        groupDao.updateLastMessageAt(groupId, event.createdAt)
        if (isOwn) {
            if (event.createdAt >= prevLastAt) {
                groupDao.clearUnread(groupId)
                notificationHelper.cancelMessageNotification(groupId)
            }
        } else if (appState.shouldNotify(groupId)) {
            groupDao.incrementUnread(groupId)
            val memberName = resolveMemberDisplayName(event.pubkey)
            notificationHelper.showMessageNotification(
                conversationId = groupId,
                senderName = group.name,
                preview = parsed.text,
                attachment = parsed.url != null,
                isGroup = true,
                messageSenderName = memberName,
                messageSenderKey = event.pubkey,
            )
        }
    }

    /**
     * Rumor Tipo A in attesa della lista membri. Separato da pendingGroupEvents
     * perché quelli sono kind:1060 grezzi che si riprocessano con handleGroupEvent,
     * mentre qui il gift wrap è già stato scartato: ribufferizzare l'evento
     * originale significherebbe rifare unwrap e decifratura per nulla.
     */
    private data class PendingGroupRumor(
        val eventId: String,
        val groupId: String,
        val senderPubkey: String,
        val content: String,
        val createdAt: Long,
        val rumorId: String?,
        val replyToId: String?,
        val replyToContent: String?,
        val replyToIsOwn: Boolean?,
        val isOwn: Boolean,
        val file: Nip17.FileMeta?,
        val expiresAt: Long?
    )

    private val pendingGroupRumors = ConcurrentHashMap<String, MutableList<PendingGroupRumor>>()

    /**
     * Buffer DoS-protection (audit #16): senza cap un attaccante può usare infiniti
     * groupId per riempire la memoria con kind:1060 o rumor Tipo A destinati a
     * gruppi che non esistono (la group key non arriva mai → i messaggi restano
     * qui indefinitamente in attesa di un flush che non arriverà mai). Allineato al
     * web (commit `7834564`): cap per-gruppo 200 (eviction FIFO del più vecchio)
     * + cap totale 2000 (scarta il nuovo).
     *
     * Entrambi i buffer (rumor Tipo A + kind:1060) condividono lo stesso cap TOTALE
     * tramite [pendingTotalSize]: un attaccante che switchasse tra i due per
     * raddoppiare lo spazio a sua disposizione troverebbe comunque il limite.
     */
    private val pendingTotalSize = java.util.concurrent.atomic.AtomicInteger(0)
    private val pendingMaxPerGroup = 200
    private val pendingMaxTotal = 2000

    private fun bufferPendingGroupRumor(r: PendingGroupRumor) {
        val list = pendingGroupRumors.getOrPut(r.groupId) { Collections.synchronizedList(mutableListOf()) }
        synchronized(list) {
            // Dedup prima del cap: l'evento potrebbe essere già qui da un retry
            // dei relay, e non vogliamo che il duplicato conteggi due volte.
            if (list.any { it.eventId == r.eventId }) return@synchronized
            // Cap totale prima di aggiungere: un attaccante non può superare 2000
            // eventi tra TUTTI i gruppi, anche cambiando groupId.
            if (pendingTotalSize.get() >= pendingMaxTotal) {
                Log.w(TAG, "Pending rumor scartato (cap totale $pendingMaxTotal raggiunto): ${r.eventId.take(8)}")
                return@synchronized
            }
            // Cap per-gruppo: eviction FIFO del più vecchio. Il pattern della
            // chat è "arrivi in ordine" → i più vecchi sono anche i meno utili
            // da rivalutare.
            while (list.size >= pendingMaxPerGroup) {
                // Anche l'evento scartato esce dal totale (audit 2026-12-05,
                // A-SEC-11): prima il contatore restava gonfiato per sempre, e
                // a forza di scarti raggiungeva il tetto globale bloccando il
                // buffer di TUTTI i gruppi.
                list.removeAt(0)
                pendingTotalSize.decrementAndGet()
            }
            list.add(r)
            pendingTotalSize.incrementAndGet()
        }
    }

    /** Riprocessa i rumor Tipo A bufferizzati, ora che la lista membri è nota. */
    private suspend fun flushPendingGroupRumors(groupId: String) {
        val buffered = pendingGroupRumors.remove(groupId) ?: return
        val snapshot = synchronized(buffered) { buffered.toList() }
        pendingTotalSize.addAndGet(-snapshot.size)
        if (snapshot.isEmpty()) return
        Log.d(TAG, "Riprocesso ${snapshot.size} rumor Tipo A bufferizzati per $groupId")
        snapshot.forEach {
            handleGroupGiftWrapUnwrapped(
                eventId = it.eventId, groupId = it.groupId, senderPubkey = it.senderPubkey,
                content = it.content, createdAt = it.createdAt, rumorId = it.rumorId,
                replyToId = it.replyToId, replyToContent = it.replyToContent,
                replyToIsOwn = it.replyToIsOwn, isOwn = it.isOwn, file = it.file,
                expiresAt = it.expiresAt
            )
        }
    }

    private fun bufferPendingGroupEvent(groupId: String, event: NostrEvent) {
        val list = pendingGroupEvents.getOrPut(groupId) { Collections.synchronizedList(mutableListOf()) }
        synchronized(list) {
            if (list.any { it.id == event.id }) return@synchronized
            if (pendingTotalSize.get() >= pendingMaxTotal) {
                Log.w(TAG, "Pending kind:1060 scartato (cap totale $pendingMaxTotal raggiunto): ${event.id.take(8)}")
                return@synchronized
            }
            while (list.size >= pendingMaxPerGroup) {
                // Anche l'evento scartato esce dal totale (audit 2026-12-05,
                // A-SEC-11): prima il contatore restava gonfiato per sempre, e
                // a forza di scarti raggiungeva il tetto globale bloccando il
                // buffer di TUTTI i gruppi.
                list.removeAt(0)
                pendingTotalSize.decrementAndGet()
            }
            list.add(event)
            pendingTotalSize.incrementAndGet()
        }
    }

    /** Riprocessa i kind:1060 bufferizzati per un gruppo, ora che la key è disponibile. */
    private suspend fun flushPendingGroupEvents(groupId: String) {
        val buffered = pendingGroupEvents.remove(groupId) ?: return
        val snapshot = synchronized(buffered) { buffered.toList() }
        pendingTotalSize.addAndGet(-snapshot.size)
        if (snapshot.isEmpty()) return
        Log.d(TAG, "Riprocesso ${snapshot.size} kind:1060 bufferizzati per $groupId")
        snapshot.forEach { handleGroupEvent(it) }
    }

    private suspend fun handleGroupMetadata(event: NostrEvent) {
        val groupId = event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1) ?: return
        val group = groupDao.getGroupById(groupId) ?: return
        if (group.groupType != "large" || group.unconfirmed) return
        val currentKey = groupDao.getCurrentGroupKey(groupId)
        try {
            val json = if (currentKey != null) {
                groupCrypto.decryptGroupMessage(event.content, currentKey.keyHex)
            } else event.content

            @Suppress("UNCHECKED_CAST")
            val meta = gson.fromJson(json, Map::class.java) as Map<String, Any>
            // Applica i metadata SOLO se il publisher è admin del gruppo
            // (anti-spoofing: un membro qualsiasi non può riscrivere nome/foto).
            if (groupDao.getMembersForGroup(groupId).none { it.pubkey == event.pubkey && it.role == "admin" }) return
            // Anti-rollback: un relay malevolo può ri-servire una vecchia versione
            // firmata del metadata (audit F4, parità web replaceableSyncStore).
            // Chiave UNICA per gruppo, senza autore: la LWW cross-admin è la
            // semantica NIP-01 — lo stato finale dipende solo dal created_at massimo.
            val metaKey = replaceableSync.groupKey(groupId, 39100)
            if (!replaceableSync.shouldApply(metaKey, event.createdAt)) {
                Log.d(TAG, "39100 rollback ignorato per $groupId (created_at=${event.createdAt})")
                return
            }
            // picture presente (anche null) = valore autorevole dall'admin (null = rimossa);
            // chiave assente (client vecchio) = invariata.
            // HTTPS-only come in createGroup e nel group_invite: un http:// dell'admin
            // finirebbe in AsyncImage in chiaro (A-SEC-11).
            val newPicture = if (meta.containsKey("picture")) (meta["picture"] as? String)?.takeIf { it.startsWith("https://") } else group.picture
            groupDao.upsertGroup(
                group.copy(
                    name = (meta["name"] as? String) ?: group.name,
                    picture = newPicture
                )
            )
            // mark DOPO apply: una scrittura fallita non deve bloccare la
            // ri-valutazione di una ri-consegna (cfr. commento kimi_fix.md §2).
            replaceableSync.markApplied(metaKey, event.createdAt)
        } catch (e: Exception) {
            Log.e(TAG, "Metadata gruppo ${groupId} non decifrabile: ${e.message}")
        }
    }

    private suspend fun handleGroupMemberList(event: NostrEvent) {
        val groupId = event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1) ?: return
        val group = groupDao.getGroupById(groupId) ?: return
        if (group.groupType != "large" || group.unconfirmed) return
        val currentKey = groupDao.getCurrentGroupKey(groupId)
        try {
            val json = if (currentKey != null) {
                groupCrypto.decryptGroupMessage(event.content, currentKey.keyHex)
            } else event.content

            @Suppress("UNCHECKED_CAST")
            val data = gson.fromJson(json, Map::class.java) as Map<String, Any>

            @Suppress("UNCHECKED_CAST")
            val memberList = data["members"] as? List<Map<String, String>> ?: return
            val keyVersion = (data["keyVersion"] as? Double)?.toInt() ?: 0

            // Applica la lista SOLO se il publisher è admin del gruppo (anti-spoofing).
            if (groupDao.getMembersForGroup(groupId).none { it.pubkey == event.pubkey && it.role == "admin" }) {
                Log.w(TAG, "39101 da non-admin ${event.pubkey.take(8)} ignorato per $groupId")
                return
            }

            // Anti-rollback: una vecchia versione firmata della member list, ri-servita
            // da un relay, annullerebbe una rimozione (audit F4). Chiave UNICA per
            // gruppo, senza autore — vedi replaceableSyncStore.kimi_fix.md.
            val listKey = replaceableSync.groupKey(groupId, 39101)
            if (!replaceableSync.shouldApply(listKey, event.createdAt)) {
                Log.d(TAG, "39101 rollback ignorato per $groupId (created_at=${event.createdAt})")
                return
            }

            val members = memberList.map { m ->
                GroupMemberEntity(
                    groupId = groupId,
                    pubkey = m["pubkey"] ?: return,
                    role = m["role"] ?: "member",
                    addedAt = System.currentTimeMillis() / 1000
                )
            }
            // Atomico: fra il DELETE e l'INSERT il gruppo resterebbe senza membri,
            // e un crash lì in mezzo lascerebbe la lista vuota per sempre.
            groupDao.replaceMembers(groupId, members)
            // Lista confermata da un admin noto: il gate puo' smettere di mettere in
            // attesa. PRIMA del flush, o i messaggi appena sbloccati verrebbero
            // rivalutati col flag ancora attivo e ri-differiti.
            groupDao.setMembersProvisional(groupId, false)

            // La lista era la condizione mancante per i messaggi in DEFER: svuota i
            // buffer qui, non a fine funzione — sotto ci sono `?: return` che
            // salterebbero il flush e lascerebbero i messaggi in attesa per sempre.
            flushPendingGroupEvents(groupId)
            flushPendingGroupRumors(groupId)

            // Aggiorna myRole in GroupEntity
            val myPubkey = keyManager.getPublicKeyHex() ?: return
            val myRole = members.firstOrNull { it.pubkey == myPubkey }?.role ?: return
            groupDao.getGroupById(groupId)?.let { g ->
                groupDao.upsertGroup(g.copy(myRole = myRole))
            }
            Log.d(TAG, "Lista membri aggiornata per $groupId (keyVersion=$keyVersion)")
            // mark DOPO apply riuscito: una scrittura fallita non deve bloccare
            // una ri-consegna (cfr. commento kimi_fix.md §2).
            replaceableSync.markApplied(listKey, event.createdAt)
        } catch (e: Exception) {
            Log.e(TAG, "Lista membri ${groupId} non decifrabile: ${e.message}")
        }
    }

    // ── Subscription ─────────────────────────────────────────────────────────────

    suspend fun subscribeToGroupMessages() {
        val groupIds = groupDao.getAllGroups().first().map { it.groupId }
        if (groupIds.isEmpty()) return
        wsClient.subscribe(
            "group-msgs-${keyManager.getPublicKeyHex()?.take(8) ?: "x"}",
            mapOf("kinds" to listOf(1060, 39100, 39101), "#g" to groupIds, "since" to 0L)
        )
    }

    fun unsubscribeFromGroupMessages() {
        val subId = "group-msgs-${keyManager.getPublicKeyHex()?.take(8) ?: "x"}"
        wsClient.unsubscribe(subId)
    }

    // ── Creazione e gestione gruppi ──────────────────────────────────────────────

    suspend fun createGroup(
        name: String,
        picture: String? = null,
        memberPubkeys: List<String>,
        groupType: String,    // "small" | "large"
        access: String        // "closed" | "open"
    ): GroupEntity {
        // SECURITY: HTTPS-only sulla picture (vedi updateGroupMetadata per il razionale).
        // Symmetrico col check sul kind:0 picture (ProfileRepository.handleKind0). Il
        // picker Blossom produce HTTPS per costruzione, ma il campo è libero e va validato
        // qui per chiunque chiami createGroup direttamente (es. test, integrazioni future).
        require(picture == null || picture.startsWith("https://")) {
            "L'immagine del gruppo deve usare https://"
        }
        val myPubkey = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val groupId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis() / 1000
        val allMembers = (memberPubkeys + myPubkey).distinct()
        val rosterTimestamp = if (groupType == "small") reserveRosterTimestamp(groupId) else null

        val group = GroupEntity(
            groupId = groupId,
            name = name,
            picture = picture,
            groupType = groupType,
            access = access,
            myRole = "admin",
            createdAt = now
        )
        groupDao.upsertGroup(group)
        groupDao.upsertMembers(allMembers.map { pk ->
            GroupMemberEntity(
                groupId = groupId,
                pubkey = pk,
                role = if (pk == myPubkey) "admin" else "member",
                addedAt = now
            )
        })

        recordLocalRoster(groupId, rosterTimestamp)
        if (groupType == "large") {
            // Tipo B: genera group key e distribuiscila a tutti i membri via NIP-17
            val keyBytes = groupCrypto.generateGroupKey()
            val keyHex = groupCrypto.groupKeyToHex(keyBytes)
            groupDao.upsertGroupKey(GroupKeyEntity(groupId, 1, keyHex, now))
            distributeGroupKey(groupId, name, keyHex, 1, allMembers, myPubkey)
        } else {
            // Tipo A: nessuna chiave di gruppo
            notifyMembersJoined(groupId, name, memberPubkeys, myPubkey, rosterTimestamp)
        }

        return group
    }

    /** Aggiorna nome/foto del gruppo (solo admin) e propaga ai membri. */
    suspend fun updateGroupMetadata(groupId: String, name: String, picture: String?) {
        val myPubkey = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val group = groupDao.getGroupById(groupId) ?: error("Gruppo non trovato")
        require(group.myRole == "admin" && !group.unconfirmed) { "Solo gli admin possono modificare il gruppo" }
        val newName = name.trim().ifBlank { group.name }

        // SECURITY: HTTPS-only sulla picture (difesa in profondità sopra NetworkSecurityConfig,
        // simmetrico con ProfileRepository.handleKind0). Accettare uno schema `http://` o
        // arbitrario (`javascript:`, `data:`…) darebbe un vettore di XSS/mixed-content —
        // l'immagine è renderizzata in Surface/Image e l'eventuale redirect di `http://`
        // può essere intercettato da un attaccante sulla stessa rete. I Blob Blossom
        // (NIP-96) sono HTTPS per costruzione; il campo URL è libero in UI e va validato qui.
        require(picture == null || picture.startsWith("https://")) {
            "L'immagine del gruppo deve usare https://"
        }

        val updated = group.copy(name = newName, picture = picture)
        // Il signer può rifiutare o cambiare il timestamp. Per il Tipo B firma
        // PRIMA di mutare Room: un rifiuto non deve sembrare una modifica riuscita.
        if (group.groupType == "large") {
            val prepared = prepareGroupMetadata(updated)
            check(keyManager.getPublicKeyHex() == myPubkey) { "Identity changed while signing" }
            check(replaceableSync.shouldApply(replaceableSync.groupKey(groupId, 39100), prepared.event.createdAt)) {
                "A newer group update arrived while signing"
            }
            check(groupDao.updatePreparedLargeGroupMetadata(groupId, newName, picture,
                group.name, group.picture, prepared.keyVersion) == 1) { "Group changed while signing" }
            replaceableSync.markApplied(replaceableSync.groupKey(groupId, 39100), prepared.event.createdAt)
            check(keyManager.getPublicKeyHex() == myPubkey) { "Identity changed while signing" }
            wsClient.publish(prepared.event)
        } else {
            val rosterTimestamp = reserveRosterTimestamp(groupId)
            groupDao.upsertGroup(updated)
            recordLocalRoster(groupId, rosterTimestamp)
            // Tipo A: ri-manda il group_invite (nome/foto/lista) a tutti i membri.
            val recipients = groupDao.getMembersForGroup(groupId).map { it.pubkey }.filter { it != myPubkey }
            notifyMembersJoined(groupId, newName, recipients, myPubkey, rosterTimestamp)
        }
    }

    private data class PreparedGroupMetadata(val event: NostrEvent, val keyVersion: Int)

    /** Prepara il kind:39100 senza modificare Room né pubblicare nulla. */
    private suspend fun prepareGroupMetadata(group: GroupEntity): PreparedGroupMetadata {
        val groupId = group.groupId
        val key = groupDao.getCurrentGroupKey(groupId) ?: error("Nessuna group key")
        val metadataJson = gsonNulls.toJson(mapOf(
            "groupId" to groupId,
            "name" to group.name,
            "picture" to group.picture,
            "keyVersion" to key.keyVersion
        ))
        return PreparedGroupMetadata(
            groupCrypto.buildAndSignAddressableEvent(39100, groupId, key.keyHex, metadataJson,
                replaceableSync.nextIssuedRoster(replaceableSync.groupKey(groupId, 39100), System.currentTimeMillis() / 1000)),
            key.keyVersion,
        )
    }

    suspend fun addMember(groupId: String, newPubkey: String) {
        val myPubkey = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val group = groupDao.getGroupById(groupId) ?: error("Gruppo non trovato")
        require(group.myRole == "admin" && !group.unconfirmed) { "Solo gli admin possono aggiungere membri" }

        val rosterTimestamp = if (group.groupType == "small") reserveRosterTimestamp(groupId) else null
        val now = System.currentTimeMillis() / 1000
        groupDao.upsertMember(GroupMemberEntity(groupId, newPubkey, "member", now))
        recordLocalRoster(groupId, rosterTimestamp)

        if (group.groupType == "large") {
            // F-14 — confine dello storico all'ingresso.
            //
            // Consegnare la chiave CORRENTE a chi entra gli dà, in un colpo solo,
            // tutto ciò che è stato scritto dall'ultima rotazione: i kind:1060
            // stanno sui relay pubblici e la sottoscrizione parte da `since: 0`.
            // Con l'uscita che ora ruota (F-07), era il lato opposto rimasto
            // scoperto — e non lo si diceva né a chi entra né a chi c'era già.
            //
            // Si ruota, così il nuovo arrivato riceve una chiave che non ha mai
            // cifrato nulla. Non un filtro lato client: quello sarebbe cosmetico,
            // perché con la chiave in mano si interrogano i relay per conto
            // proprio. È un confine crittografico.
            //
            // MA SOLO PER I GRUPPI CHIUSI. In un gruppo aperto l'adesione è
            // automatica (join_request → addMember senza intervento umano):
            // ruotare a ogni ingresso significherebbe che N richieste da N chiavi
            // usa-e-getta costano 2N² gift wrap all'admin. Chiuderei un problema
            // di riservatezza aprendone uno di amplificazione, e dove entra
            // chiunque lo storico non è comunque un segreto.
            if (group.access != "open") {
                // Il nuovo membro è già nella lista (upsertMember sopra), quindi
                // la rotazione consegna la chiave nuova a lui e a tutti gli altri.
                // Le versioni precedenti restano solo a chi le aveva: per loro lo
                // storico non si perde.
                val destinatari = groupDao.getMembersForGroup(groupId).map { it.pubkey }
                rotateGroupKey(groupId, group.name, destinatari, myPubkey)
            } else {
                val key = groupDao.getCurrentGroupKey(groupId) ?: error("Nessuna group key")
                distributeGroupKey(groupId, group.name, key.keyHex, key.keyVersion, listOf(newPubkey), myPubkey)
            }
        } else {
            // Tipo A: re-notifica TUTTI i membri (esistenti + nuovo) con la lista
            // completa aggiornata, non solo il nuovo. Altrimenti i vecchi non
            // conoscono il nuovo e i loro messaggi non gli arrivano.
            val recipients = groupDao.getMembersForGroup(groupId).map { it.pubkey }.filter { it != myPubkey }
            notifyMembersJoined(groupId, group.name, recipients, myPubkey, rosterTimestamp)
        }
    }

    suspend fun removeMember(groupId: String, pubkey: String) {
        val myPubkey = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val group = groupDao.getGroupById(groupId) ?: error("Gruppo non trovato")
        require(group.myRole == "admin" && !group.unconfirmed) { "Solo gli admin possono rimuovere membri" }

        // Reserve before mutation: a bad clock/failed persistence must not leave
        // a local removal whose remote roster cannot be emitted.
        val rosterTimestamp = reserveRosterTimestamp(groupId)
        groupDao.removeMember(groupId, pubkey)
        if (group.groupType == "small") recordLocalRoster(groupId, rosterTimestamp)

        if (group.groupType == "large") {
            // Rotazione chiave: genera nuova key e redistribuisci ai restanti
            val remaining = groupDao.getMembersForGroup(groupId).map { it.pubkey }
            rotateGroupKey(groupId, group.name, remaining, myPubkey)
        } else {
            // Tipo A: senza group key da ruotare, la rimozione vive solo nella lista
            // membri — e finche' i RESTANTI non ricevono quella aggiornata continuano
            // a wrappare ogni messaggio anche per l'espulso, che seguita a leggere il
            // gruppo mentre l'admin lo crede fuori. Non e' un ritardo di sync: senza
            // questa propagazione non succede mai.
            //
            // Destinatari presi DOPO groupDao.removeMember, quindi l'espulso non c'e'
            // gia' piu'. Chi riceve applica la lista replace-style e smette di
            // scrivergli (vedi handleGroupInviteReceived, ramo `existing`).
            //
            // Noi stessi INCLUSI, a differenza di addMember/updateGroupMetadata: un
            // altro nostro dispositivo con la lista vecchia continuerebbe a scrivere
            // all'espulso, rimettendo in piedi lo stesso guasto da un'altra parte.
            // routeToRecipient ora lascia passare all'inbox i wrap per se' (6f5a810).
            val recipients = groupDao.getMembersForGroup(groupId).map { it.pubkey }
            notifyMembersJoined(groupId, group.name, recipients, myPubkey, rosterTimestamp)
        }

        // Avvisa CHI e' stato rimosso. Senza, il suo client continua a mostrargli il
        // gruppo: scrive, il messaggio parte, gli altri lo scartano in silenzio e lui
        // non vede alcun errore. Vale per entrambi i tipi — nel Tipo B la rotazione
        // della chiave lo taglia fuori ma non glielo dice.
        notifyRemoved(groupId, pubkey, myPubkey, rosterTimestamp)
    }

    /** Payload `group_removed` all'ex membro (gift wrap NIP-17, come group_invite). */
    private suspend fun notifyRemoved(groupId: String, removedPubkey: String, myPubkey: String, timestamp: Long) {
        val payload = gsonNulls.toJson(mapOf(
            "type" to "group_removed",
            "groupId" to groupId
        ))
        val pair = nip17.createGiftWrapsAny(payload, myPubkey, removedPubkey, rumorCreatedAt = timestamp)
        routeToRecipient(pair.toRecipient, removedPubkey)
    }

    /**
     * Chiamato da MessageRepository quando arriva un DM con type="group_removed".
     *
     * Accettato SOLO da un admin del gruppo, con lo stesso controllo del group_invite:
     * altrimenti chiunque potrebbe buttarti fuori da un gruppo mandandoti un messaggio.
     * Il gruppo e lo storico restano; cambia solo `removed`, che blocca l'invio.
     */
    suspend fun handleGroupRemovedReceived(groupId: String, senderPubkey: String, createdAt: Long) {
        val group = groupDao.getGroupById(groupId) ?: return
        if (group.groupType == "small") {
            val me = keyManager.getPublicKeyHex() ?: return
            val members = groupDao.getMembersForGroup(groupId).map { RosterMember(it.pubkey, it.role) }
            rosterUpdates.receive(groupId, members, senderPubkey, group.name, group.picture,
                createdAt, versioned = false, myPubkey = me, removed = true)
            return
        }
        if (group.unconfirmed) return
        val isFromAdmin = groupDao.getMembersForGroup(groupId)
            .any { it.pubkey.equals(senderPubkey, ignoreCase = true) && it.role == "admin" }
        if (!isFromAdmin) {
            Log.w(TAG, "group_removed da non-admin ${senderPubkey.take(8)} ignorato per $groupId")
            return
        }
        if (group.removed) return
        groupDao.setRemoved(groupId, true)
        // La nostra pubkey esce anche dalla lista locale: cosi' non ci wrappiamo piu'
        // messaggi da soli e il conteggio membri smette di contarci.
        keyManager.getPublicKeyHex()?.let { groupDao.removeMember(groupId, it) }
        Log.d(TAG, "Rimossi dal gruppo $groupId da ${senderPubkey.take(8)}")
    }

    suspend fun leaveGroup(groupId: String) {
        val myPubkey = keyManager.getPublicKeyHex() ?: return
        val group = groupDao.getGroupById(groupId)
        val admins = groupDao.getMembersForGroup(groupId)
            .filter { it.role == "admin" && !it.pubkey.equals(myPubkey, ignoreCase = true) }
            .map { it.pubkey }

        // Persist the local decision before notifying others or removing data.
        // An unreadable tombstone store must leave this action retryable.
        leftGroups.markLeft(myPubkey, groupId)

        // Avvisa gli admin PRIMA di cancellare tutto in locale: dopo non
        // sapremmo più né chi sono né che il gruppo esisteva.
        //
        // Perché serve: uscire era un'operazione puramente locale. Nessuno veniva
        // informato, e in un Tipo B la chiave del gruppo NON veniva ruotata —
        // quindi chi se ne andava continuava a leggere ogni messaggio successivo,
        // per sempre, semplicemente ascoltando i kind:1060 pubblici sui relay.
        // Nessun segnale ai membri rimasti. Il meccanismo di rotazione esiste già
        // ed è quello della rimozione da parte di un admin: mancava solo il filo
        // che lo collega all'uscita volontaria.
        //
        // Best-effort: se la pubblicazione fallisce si esce comunque — restare
        // dentro un gruppo che si è deciso di lasciare sarebbe peggio. La
        // rotazione manuale resta disponibile in GroupInfoPanel.
        if (group != null && admins.isNotEmpty()) {
            runCatching {
                val payload = gsonNulls.toJson(mapOf(
                    "type" to "group_leave",
                    "groupId" to groupId
                ))
                for (admin in admins) {
                    val pair = nip17.createGiftWrapsAny(payload, myPubkey, admin)
                    routeToRecipient(pair.toRecipient, admin)
                }
            }.onFailure { Log.w(TAG, "Avviso di uscita non inviato agli admin di $groupId: ${it.message}") }
        }

        // Tombstone PRIMA della cancellazione locale: impedisce che il replay
        // dell'invito/chiave dai relay ricrei il gruppo al re-sync (vedi
        // LeftGroupsRepository). Si azzera solo con un re-join esplicito via link.
        groupDao.removeMember(groupId, myPubkey)
        groupDao.deleteGroup(groupId)
        messageDao.deleteConversation(groupId)
        pinnedMessageRepository.deleteConversation(groupId)
        draftRepository.delete(groupId)
        // Usciti: quello che era ancora in coda non deve partire piu'.
        outboxDao.deleteGroup(groupId)
    }

    /**
     * Un membro ci comunica che sta uscendo (`type = "group_leave"`).
     *
     * Lo gestisce solo l'admin, e la risposta è la stessa della rimozione: il
     * membro esce dalla lista e, nel Tipo B, la chiave viene ruotata escludendolo.
     * Senza rotazione l'ex membro continuerebbe a decifrare tutto il traffico
     * successivo — è esattamente la proprietà (post-compromise security) che la
     * rotazione serve a dare.
     *
     * Non serve verificare che il mittente sia admin: sta parlando di SE STESSO,
     * e l'unica cosa che può ottenere è farsi togliere. Il controllo che conta è
     * l'opposto — che non possa far uscire QUALCUN ALTRO — ed è garantito dal
     * fatto che la pubkey usata è quella del seal verificato, non un campo del
     * payload.
     */
    suspend fun handleGroupLeaveReceived(groupId: String, leaverPubkey: String) {
        val group = groupDao.getGroupById(groupId) ?: return
        if (group.unconfirmed) return
        if (group.myRole != "admin") return
        val myPubkey = keyManager.getPublicKeyHex() ?: return
        if (leaverPubkey.equals(myPubkey, ignoreCase = true)) return
        if (groupDao.getMembersForGroup(groupId).none { it.pubkey.equals(leaverPubkey, ignoreCase = true) }) {
            return // già fuori: eco di un relay o richiesta duplicata
        }

        val rosterTimestamp = if (group.groupType == "small") reserveRosterTimestamp(groupId) else null
        groupDao.removeMember(groupId, leaverPubkey)
        recordLocalRoster(groupId, rosterTimestamp)
        Log.d(TAG, "group_leave: ${leaverPubkey.take(8)} è uscito da $groupId")

        val remaining = groupDao.getMembersForGroup(groupId).map { it.pubkey }
        if (group.groupType == "large") {
            runCatching { rotateGroupKey(groupId, group.name, remaining, myPubkey) }
                .onFailure { Log.w(TAG, "Rotazione dopo group_leave fallita: ${it.message}") }
        } else {
            // Tipo A: nessuna chiave da ruotare, ma i restanti devono smettere di
            // wrappare i messaggi anche per chi è uscito.
            runCatching { notifyMembersJoined(groupId, group.name, remaining, myPubkey, rosterTimestamp) }
                .onFailure { Log.w(TAG, "Propagazione lista dopo group_leave fallita: ${it.message}") }
        }
    }

    suspend fun markGroupRead(groupId: String) {
        groupDao.clearUnread(groupId)
        notificationHelper.cancelMessageNotification(groupId)
    }

    // ── Invio messaggi ───────────────────────────────────────────────────────────

    /**
     * Salva la PROPRIA copia di un messaggio di gruppo Tipo A, prima di pubblicarlo.
     *
     * `id = rumorId` e non l'id di un gift wrap: i wrap hanno un id diverso per ogni
     * destinatario, quindi nessuno di loro identifica il messaggio. Il rumorId sì, ed
     * è anche ciò su cui handleGroupGiftWrapUnwrapped riconosce l'eco per scartarla.
     */
    private suspend fun saveOwnGroupMessage(
        groupId: String,
        myPubkey: String,
        content: String,
        /** Tipo A: il rumorId. Tipo B: l'id del kind:1060, che e' gia' noto qui. */
        id: String,
        /** null nel Tipo B: non c'e' rumor, l'evento e' firmato in chiaro. */
        rumorId: String?,
        replyToId: String?,
        expiresAt: Long?,
        file: Nip17.FileMeta? = null
    ) {
        val now = System.currentTimeMillis() / 1000
        // Anteprima del messaggio citato, risolta qui come fa MessageRepository in
        // ricezione. Serve perche' ora l'eco viene scartata: senza, la PROPRIA
        // risposta resterebbe senza il testo citato mentre agli altri arriva intero.
        // Tipo A cita per rumorId, Tipo B per id del kind:1060: si prova l'uno e si
        // ricade sull'altro.
        var replyToContent: String? = null
        var replyToIsOwn: Boolean? = null
        if (replyToId != null) {
            val cited = messageDao.getMessageByRumorIdInConversation(groupId, replyToId)
                ?: messageDao.findConversationMessage(groupId, replyToId)
            if (cited != null) {
                replyToContent = cited.content.ifBlank { cited.mediaUrl ?: "" }
                    .take(100).takeIf { it.isNotEmpty() }
                replyToIsOwn = cited.isOwn
            }
        }
        messageDao.insert(MessageEntity(
            id = id,
            conversationId = groupId,
            groupId = groupId,
            senderPubkey = myPubkey,
            content = if (file != null) "" else content,
            createdAt = now,
            isOwn = true,
            mediaUrl = if (file != null) content else null,
            mediaType = file?.let { com.flectos.util.SafeMime.mediaCategory(it.fileType) },
            mediaKey = file?.decryptionKey,
            mediaNonce = file?.decryptionNonce,
            mediaHash = file?.hash,
            mediaMime = file?.fileType,
            mediaName = file?.fileName,
            mediaSize = file?.size,
            rumorId = rumorId,
            replyToId = replyToId,
            replyToContent = replyToContent,
            replyToIsOwn = replyToIsOwn,
            expiresAt = expiresAt
        ))
        groupDao.updateLastMessageAt(groupId, now)
    }

    /**
     * Coda di uscita, gruppo piccolo: una riga per gift wrap (uno per membro). Il
     * messaggio risulta inviato quando un relay ha accettato ciascuno di essi.
     */
    private suspend fun enqueueGiftWraps(groupId: String, messageId: String, wraps: List<NostrEvent>) {
        val now = System.currentTimeMillis()
        wraps.forEach { wrap ->
            val recipient = wrap.tags.firstOrNull { it.firstOrNull() == "p" }?.getOrNull(1) ?: return@forEach
            outboxDao.insert(com.flectos.data.local.entities.OutboxEntity(
                messageId = messageId, recipientPubkey = recipient, recipientEventId = wrap.id,
                recipientEventJson = gson.toJson(wrap), selfEventJson = null, createdAt = now, groupId = groupId,
            ))
        }
    }

    /** Coda di uscita, gruppo grande: un solo kind:1060, senza destinatario. */
    private suspend fun enqueueGroupEvent(groupId: String, messageId: String, event: NostrEvent) {
        outboxDao.insert(com.flectos.data.local.entities.OutboxEntity(
            messageId = messageId, recipientPubkey = "", recipientEventId = event.id,
            recipientEventJson = gson.toJson(event), selfEventJson = null,
            createdAt = System.currentTimeMillis(), groupId = groupId,
        ))
    }

    /**
     * Ripubblica un evento di gruppo rimasto in coda, sullo stesso percorso del
     * primo invio. Idempotente: i relay deduplicano per id.
     */
    internal fun republishGroupEvent(row: com.flectos.data.local.entities.OutboxEntity) {
        val event = gson.fromJson(row.recipientEventJson, NostrEvent::class.java)
        if (row.recipientPubkey.isEmpty()) wsClient.publish(event)
        else routeToRecipient(event, row.recipientPubkey)
    }

    suspend fun sendGroupMessage(groupId: String, content: String, replyToId: String? = null, expiration: Long? = null) {
        val group = groupDao.getGroupById(groupId) ?: error("Gruppo non trovato")
        val myPubkey = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        // Rimossi dal gruppo: l'invio e' bloccato. La UI disabilita gia' il campo,
        // questo copre le altre vie (reazioni, media, chiamate diverse dalla schermata).
        if (group.removed) error("Non fai piu' parte di questo gruppo")
        check(!group.unconfirmed) { "Group confirmation required" }

        if (group.groupType == "small") {
            val members = groupDao.getMembersForGroup(groupId).map { it.pubkey }
            val sent = nip17.createGroupGiftWrapsAny(content, groupId, members, myPubkey, replyToId, expiration = expiration)
            // Copia locale PRIMA di pubblicare, come fa il sito. Senza, il messaggio
            // esisteva solo quando l'eco tornava dai relay: fino ad allora era una
            // bolla in memoria di Compose (GroupChatScreen.optimisticText) che spariva
            // uscendo dalla schermata, e col tondino di attesa per tutto il giro.
            // La chat 1:1 salvava gia' cosi'; solo i gruppi no.
            saveOwnGroupMessage(groupId, myPubkey, content, sent.rumorId, sent.rumorId, replyToId, expiration)
            enqueueGiftWraps(groupId, sent.rumorId, sent.wraps)
            val primaryWrap = sent.wraps.firstOrNull { w ->
                w.tags.any { it.firstOrNull() == "p" && it.getOrNull(1) != myPubkey }
            } ?: sent.wraps.firstOrNull()
            primaryWrap?.let { deliveryTrace.alias(sent.rumorId, it.id) }
            // Un wrap per membro: mandarli TUTTI alla propria inbox le rivelerebbe
            // l'elenco dei destinatari di ogni messaggio di gruppo — peggio del caso
            // 1:1. Ci va solo quello indirizzato a noi, che è anche l'unico che
            // accetterebbe.
            routeGroupGiftWraps(sent.wraps, ::routeToRecipient)
        } else {
            val key = groupDao.getCurrentGroupKey(groupId) ?: error("Nessuna group key")
            val event = groupCrypto.buildAndSignGroupEvent(content, groupId, key.keyHex, key.keyVersion, expiration)
            // Stessa ragione del Tipo A. Qui l'id e' gia' noto (l'evento e' firmato in
            // locale), quindi l'eco cade sul dedup findById di handleGroupEvent.
            saveOwnGroupMessage(groupId, myPubkey, content, event.id, null, replyToId, expiration)
            enqueueGroupEvent(groupId, event.id, event)
            wsClient.publish(event)
        }
    }

    /**
     * Reazione a un messaggio di gruppo. Tipo A (small): kind:7 wrappato a tutti i
     * membri (target = rumorId). Tipo B (large): envelope di controllo dentro un
     * kind:1060 cifrato con la group key (target = id del messaggio kind:1060).
     * Vedi docs/wire-format.md.
     */
    suspend fun sendGroupReaction(groupId: String, targetId: String, emoji: String) {
        val group = groupDao.getGroupById(groupId) ?: return
        check(!group.unconfirmed && !group.removed) { "Group confirmation required" }
        val myPubkey = keyManager.getPublicKeyHex() ?: return
        if (group.groupType == "small") {
            val members = groupDao.getMembersForGroup(groupId).map { it.pubkey }
            val wraps = nip17.createGroupControlGiftWrapsAny(
                7, emoji, groupId, members, myPubkey, listOf(listOf("e", targetId))
            )
            routeGroupGiftWraps(wraps, ::routeToRecipient)
        } else {
            val key = groupDao.getCurrentGroupKey(groupId) ?: error("Nessuna group key")
            val envelope = groupCrypto.encodeGroupControl("reaction", targetId, emoji)
            val event = groupCrypto.buildAndSignGroupEvent(envelope, groupId, key.keyHex, key.keyVersion)
            wsClient.publish(event)
        }
    }

    /**
     * Fissa o sfissa un messaggio di gruppo. Tipo A (small): rumor kind:14 con
     * envelope __flectosCtrl pin wrappato a tutti i membri (target = rumorId).
     * Tipo B (large): envelope __flectosCtrl pin dentro kind:1060 (target = id).
     * Nessun tag expiration.
     */
    suspend fun toggleGroupPin(groupId: String, targetId: String, desiredPinned: Boolean? = null) {
        val cleanTarget = targetId.trim()
        if (cleanTarget.isEmpty()) return
        val group = groupDao.getGroupById(groupId) ?: return
        check(!group.unconfirmed && !group.removed) { "Group confirmation required" }
        val myPubkey = keyManager.getPublicKeyHex() ?: return
        val existing = pinnedMessageRepository.get(groupId, cleanTarget)
        val nextPinned = desiredPinned ?: !(existing?.pinned == true)
        val ts = PinnedMessageRepository.nextTimestamp(existing)
        val envelope = GroupCryptoService.encodePinControl(cleanTarget, nextPinned)
        if (group.groupType == "small") {
            val members = groupDao.getMembersForGroup(groupId).map { it.pubkey }
            val wraps = nip17.createGroupControlGiftWrapsAny(
                kind = 14,
                content = envelope,
                groupId = groupId,
                memberPubkeys = members,
                senderPubkeyHex = myPubkey,
                extraTags = emptyList(),
                createdAt = ts,
            )
            pinnedMessageRepository.applyPin(groupId, cleanTarget, nextPinned, ts, myPubkey)
            routeGroupGiftWraps(wraps, ::routeToRecipient)
        } else {
            val key = groupDao.getCurrentGroupKey(groupId) ?: error("Nessuna group key")
            val event = groupCrypto.buildAndSignGroupEvent(
                content = envelope,
                groupId = groupId,
                groupKeyHex = key.keyHex,
                keyVersion = key.keyVersion,
                expiration = null,
                createdAt = ts,
            )
            pinnedMessageRepository.applyPin(groupId, cleanTarget, nextPinned, ts, myPubkey)
            wsClient.publish(event)
        }
    }

    /**
     * Elimina per tutti in un gruppo (best-effort, NIP-09). Tipo A: kind:5 wrappato a
     * tutti i membri (target = rumorId). Tipo B: envelope di controllo delete in un
     * kind:1060 (target = id del messaggio). Rimuove subito la copia locale + tombstone.
     */
    suspend fun sendGroupDeleteForEveryone(groupId: String, targetId: String, targetMessageId: String) {
        val group = groupDao.getGroupById(groupId) ?: return
        check(!group.unconfirmed && !group.removed) { "Group confirmation required" }
        val myPubkey = keyManager.getPublicKeyHex() ?: return
        if (group.groupType == "small") {
            val members = groupDao.getMembersForGroup(groupId).map { it.pubkey }
            val wraps = nip17.createGroupControlGiftWrapsAny(
                5, "", groupId, members, myPubkey, listOf(listOf("e", targetId))
            )
            deletedMessageDao.upsert(DeletedMessageEntity(targetId, myPubkey))
            messageDao.deleteMessage(targetMessageId)
            eliminaMediaDecifrati(context, listOf(targetMessageId))
            routeGroupGiftWraps(wraps, ::routeToRecipient)
        } else {
            val key = groupDao.getCurrentGroupKey(groupId) ?: error("Nessuna group key")
            val envelope = groupCrypto.encodeGroupControl("delete", targetId)
            val event = groupCrypto.buildAndSignGroupEvent(envelope, groupId, key.keyHex, key.keyVersion)
            deletedMessageDao.upsert(DeletedMessageEntity(targetId, myPubkey))
            messageDao.deleteMessage(targetMessageId)
            eliminaMediaDecifrati(context, listOf(targetMessageId))
            wsClient.publish(event)
        }
    }

    /**
     * Invio media E2E in un gruppo. Il file è già cifrato e caricato su Blossom
     * (dal ViewModel): qui viaggia solo l'URL del ciphertext + i FileMeta.
     * Tipo A → rumor kind:15 (chiave nei tag cifrati). Tipo B → envelope { url,
     * file } dentro il content cifrato del kind:1060. Il messaggio proprio viene
     * salvato all'eco del relay (come i messaggi di testo di gruppo).
     */
    suspend fun sendGroupMediaMessage(groupId: String, url: String, file: Nip17.FileMeta, expiration: Long? = null) {
        val group = groupDao.getGroupById(groupId) ?: error("Gruppo non trovato")
        val myPubkey = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        // Rimossi dal gruppo: l'invio e' bloccato. La UI disabilita gia' il campo,
        // questo copre le altre vie (reazioni, media, chiamate diverse dalla schermata).
        if (group.removed) error("Non fai piu' parte di questo gruppo")
        check(!group.unconfirmed) { "Group confirmation required" }

        if (group.groupType == "small") {
            val members = groupDao.getMembersForGroup(groupId).map { it.pubkey }
            val sent = nip17.createGroupGiftWrapsAny(url, groupId, members, myPubkey, file = file, expiration = expiration)
            saveOwnGroupMessage(groupId, myPubkey, url, sent.rumorId, sent.rumorId, null, expiration, file)
            enqueueGiftWraps(groupId, sent.rumorId, sent.wraps)
            val primaryWrap = sent.wraps.firstOrNull { w ->
                w.tags.any { it.firstOrNull() == "p" && it.getOrNull(1) != myPubkey }
            } ?: sent.wraps.firstOrNull()
            primaryWrap?.let { deliveryTrace.alias(sent.rumorId, it.id) }
            routeGroupGiftWraps(sent.wraps, ::routeToRecipient)
        } else {
            val key = groupDao.getCurrentGroupKey(groupId) ?: error("Nessuna group key")
            val envelope = groupCrypto.encodeGroupFileContent(url, file)
            val event = groupCrypto.buildAndSignGroupEvent(envelope, groupId, key.keyHex, key.keyVersion, expiration)
            saveOwnGroupMessage(groupId, myPubkey, url, event.id, null, null, expiration, file)
            enqueueGroupEvent(groupId, event.id, event)
            wsClient.publish(event)
        }
    }

    // ── Gestione payload di controllo (group_key / group_invite / join_request) ──

    /**
     * Chiamato da MessageRepository quando arriva un DM con type="group_key".
     *
     * Security gate (parità web `fix/group-key-injection`, 27 lug 2026):
     * prima di persistere la chiave si delega a [evaluateIncomingGroupKey]
     * (modulo puro in `domain.groups.GroupKeyTrust`). Senza questo gate un
     * estraneo potrebbe iniettare una keyVersion altissima con una chiave
     * propria: da quel momento la vittima cifra i messaggi in uscita con la
     * chiave dell'attaccante (MITM persistente, anche dopo reload). Variante:
     * sovrascrittura di una versione esistente → storico illeggibile.
     *
     * Esiti:
     *  - Accept: salva chiave, crea il gruppo se non esiste, flush dei buffer.
     *  - Reject(reason): log + drop. Non salva niente.
     *  - PendingInvite: gruppo sconosciuto da non-self → tabella
     *    `pending_group_invites` per consenso utente (Accept/Decline).
     */
    suspend fun handleGroupKeyReceived(
        groupId: String,
        groupName: String?,
        picture: String?,
        keyHex: String,
        keyVersion: Int,
        senderPubkey: String,
        access: String? = null
    ) {
        if (!UUID_RE.matches(groupId)) {
            Log.d(TAG, "group_key ignorata: id non valido")
            return
        }
        val me = keyManager.getPublicKeyHex()
        // Se l'utente è uscito da questo gruppo, ignora il replay della chiave dai
        // relay (i gift wrap kind:1059 non scadono subito): senza questa guardia il
        // gruppo riappare al re-sync. Si azzera solo con un re-join esplicito via link.
        if (me != null && leftGroups.isLeft(me, groupId)) {
            Log.d(TAG, "group_key ignorata: $groupId nel tombstone (uscito)")
            return
        }
        // L'utente ha rifiutato in precedenza: il replay dell'invito va ignorato
        // anche se il sender nel frattempo cambia (chiunque può forgiare un
        // gift wrap da un groupId noto — anche un admin "legittimo" se la chiave
        // è trapelata). Si azzera solo con un re-join esplicito via link.
        if (me != null && declinedInvites.isDeclined(me, groupId)) {
            Log.d(TAG, "group_key ignorata: $groupId nel tombstone (invito rifiutato)")
            return
        }

        val existing = groupDao.getGroupById(groupId)
        // Tipo A e Tipo B non si convertono attraverso payload remoti. I ruoli
        // bootstrap non possono autorizzare la prima chiave di uno sconosciuto.
        if (existing != null && (existing.groupType != "large" || existing.unconfirmed)) return
        val localState = GroupKeyLocalState(
            groupExists = existing != null,
            senderIsAdmin = groupDao.getMembersForGroup(groupId)
                .any { it.pubkey.equals(senderPubkey, ignoreCase = true) && it.role == "admin" },
            knownKeyVersions = groupDao.getAllGroupKeys(groupId).map { it.keyVersion },
            myPubkey = me,
            groupConfirmed = existing?.unconfirmed != true,
            groupType = existing?.groupType ?: "large",
        )

        when (val verdict = evaluateIncomingGroupKey(
            payload = com.flectos.domain.groups.IncomingGroupKeyPayload(groupId, keyHex, keyVersion),
            senderPubkey = senderPubkey,
            localState = localState,
        )) {
            GroupKeyVerdict.Accept -> applyGroupKey(groupId, groupName, picture, keyHex, keyVersion, senderPubkey, access)
            is GroupKeyVerdict.Reject -> {
                Log.w(TAG, "group_key rifiutata per $groupId (v$keyVersion): ${verdict.reason}")
            }
            GroupKeyVerdict.PendingInvite -> {
                Log.d(TAG, "group_key pending-invite per $groupId da ${senderPubkey.take(8)}")
                pendingInvites.upsert(PendingGroupInviteEntity(
                    groupId = groupId,
                    senderPubkey = senderPubkey,
                    groupName = groupName,
                    picture = picture?.takeIf { it.startsWith("https://") },
                    keyHex = keyHex,
                    keyVersion = keyVersion,
                    access = access,
                    receivedAt = System.currentTimeMillis() / 1000,
                ))
            }
        }
    }

    /**
     * Salva la group key e crea il gruppo se non esiste. Usato sia dal flusso
     * diretto (handleGroupKeyReceived con verdict Accept) sia dalla conferma
     * utente di un invito pendente (acceptPendingInvite).
     *
     * Estratto per non duplicare la logica di "salva + crea + flush" tra i due
     * percorsi: la differenza tra loro è solo il trust gate a monte.
     */
    private suspend fun applyGroupKey(
        groupId: String,
        groupName: String?,
        picture: String?,
        keyHex: String,
        keyVersion: Int,
        senderPubkey: String,
        access: String?,
    ) {
        val existing = groupDao.getGroupById(groupId)
        if (existing != null && (existing.groupType != "large" || existing.unconfirmed)) return
        val now = System.currentTimeMillis() / 1000
        groupDao.upsertGroupKey(GroupKeyEntity(groupId, keyVersion, keyHex, now))
        if (groupDao.getGroupById(groupId) == null) {
            // SECURITY: HTTPS-only sulla picture anche qui (vedi handleGroupInviteReceived
            // per il razionale: un admin malevolo potrebbe iniettare un URL http://).
            val safePicture = picture?.takeIf { it.startsWith("https://") }
            groupDao.upsertGroup(GroupEntity(
                groupId = groupId,
                name = groupName.orEmpty(),
                picture = safePicture,
                groupType = "large",
                // Accesso reale dal payload (retrocompat: invito vecchio senza campo → "closed").
                access = if (access == "open") "open" else "closed",
                myRole = "member",
                createdAt = now,
                // Conosciamo solo chi ci ha mandato la chiave e noi stessi: degli
                // altri membri non sappiamo nulla finche' non arriva il kind:39101
                // dell'admin. I loro messaggi vanno messi in attesa, non rifiutati.
                membersProvisional = true
            ))
            groupDao.upsertMember(GroupMemberEntity(groupId, senderPubkey, "admin", now))
            keyManager.getPublicKeyHex()?.let { myPubkey ->
                groupDao.upsertMember(GroupMemberEntity(groupId, myPubkey, "member", now))
            }
            subscribeToGroupMessages()
        }
        // Fix #3: ora che gruppo+key esistono, riprocessa i kind:1060 arrivati prima.
        flushPendingGroupEvents(groupId)
        // Con il gruppo nasce anche la lista membri minima (admin + noi), quindi i
        // rumor Tipo A fermi in DEFER possono essere rivalutati.
        flushPendingGroupRumors(groupId)
        Log.d(TAG, "group_key applicata per $groupId (v$keyVersion)")
    }

    /** Accetta un invito pendente (chiamato dalla UI dopo il consenso utente). */
    suspend fun acceptPendingInvite(groupId: String, senderPubkey: String): Boolean {
        val me = keyManager.getPublicKeyHex() ?: return false
        val pending = pendingInvites.get(groupId, senderPubkey) ?: return false
        val existing = groupDao.getGroupById(groupId)
        if (existing != null) {
            if (existing.groupType != "large" || existing.unconfirmed) return false
            val verdict = evaluateIncomingGroupKey(
                com.flectos.domain.groups.IncomingGroupKeyPayload(groupId, pending.keyHex, pending.keyVersion),
                senderPubkey,
                GroupKeyLocalState(true, groupDao.getMembersForGroup(groupId).any {
                    it.pubkey == senderPubkey && it.role == "admin"
                }, groupDao.getAllGroupKeys(groupId).map { it.keyVersion }, me),
            )
            if (verdict != GroupKeyVerdict.Accept) return false
        }
        // L'utente ha confermato: libera il tombstone declined, rimuovi il pending,
        // applica la chiave. Nessun re-check del modulo: la conferma esplicita è
        // il consenso che sostituisce il trust gate.
        declinedInvites.clearDeclined(me, groupId)
        pendingInvites.delete(groupId, senderPubkey)
        applyGroupKey(
            groupId = pending.groupId,
            groupName = pending.groupName,
            picture = pending.picture,
            keyHex = pending.keyHex,
            keyVersion = pending.keyVersion,
            senderPubkey = pending.senderPubkey,
            access = pending.access,
        )
        return true
    }

    /** Rifiuta un invito pendente (chiamato dalla UI). Persistente: replay ignorato. */
    suspend fun declinePendingInvite(groupId: String, senderPubkey: String) {
        val me = keyManager.getPublicKeyHex() ?: return
        // Persist the replay decision before removing its pending UI record.
        // If encryption/storage fails, keep the invitation available for retry.
        declinedInvites.markDeclined(me, groupId)
        pendingInvites.delete(groupId, senderPubkey)
        Log.d(TAG, "Invito rifiutato: $groupId da ${senderPubkey.take(8)}")
    }

    /**
     * Chiamato da MessageRepository quando arriva un DM con type="group_invite" (Tipo A).
     *
     * [createdAt] e' il `created_at` del RUMOR (firmato dall'autore): e' l'ordine
     * della timeline del roster, condivisa col kind:39101 (FL-12). [payloadDeclaresVersion]
     * dice se il payload dichiara `rosterVersion`, cioe' se arriva da un client
     * aggiornato: vedi ROSTER_VERSION_REQUIRED in GroupRosterTrustPolicy.kt.
     */
    suspend fun handleGroupInviteReceived(
        groupId: String,
        groupName: String?,
        picture: String?,
        incomingMembers: List<Map<String, String>>?,
        senderPubkey: String,
        access: String? = null,
        createdAt: Long,
        payloadDeclaresVersion: Boolean = false,
    ) {
        val now = System.currentTimeMillis() / 1000
        // L'id del gruppo è un UUID: qualunque altra cosa viene da un client rotto o
        // da qualcuno che prova a occupare id a caso (audit 2026-12-05, A-SEC-7).
        // Solo minuscolo, come lo generano web e Android. Convertirlo non servirebbe:
        // i messaggi del gruppo porterebbero comunque l'id originale.
        if (!UUID_RE.matches(groupId)) {
            Log.d(TAG, "group_invite ignorato: id non valido")
            return
        }
        // Senza identita' attiva non c'e' niente da decidere: ne' il self-invite ne'
        // la provvisorieta' hanno un termine di paragone. Non e' un caso che si
        // presenta con un DM che siamo riusciti a decifrare.
        val myPubkey = keyManager.getPublicKeyHex() ?: return
        // SECURITY: HTTPS-only sulla picture anche quando arriva da un group_invite
        // (gift wrap NIP-17). Il gift wrap è firmato dall'admin del gruppo, ma
        // accettare un URL http:// memorizzato nel DB e poi renderizzato in
        // AsyncImage aprirebbe un vettore di mixed-content e intercettazione
        // sulla stessa rete. Coerente con createGroup/updateGroupMetadata. Se il
        // valore è non-HTTPS (o nullo), lo scartiamo e teniamo quello locale.
        val safePicture = picture?.takeIf { it.startsWith("https://") }
        // Come group_key: ignora il replay dell'invito se l'utente è uscito dal gruppo.
        if (leftGroups.isLeft(myPubkey, groupId)) {
            Log.d(TAG, "group_invite ignorato: $groupId nel tombstone (uscito)")
            return
        }

        // Lista membri COMPLETA dall'invito (validata). Nei gruppi Tipo A ogni
        // messaggio è un gift wrap per-membro: senza la lista completa un membro
        // non conosce tutti gli altri e i suoi messaggi non gli arrivano.
        val hex64 = Regex("^[0-9a-fA-F]{64}$")
        val parsed: List<RosterMember>? = incomingMembers?.mapNotNull { m ->
            val pk = m["pubkey"]?.takeIf { it.matches(hex64) }?.lowercase() ?: return@mapNotNull null
            RosterMember(pk, if (m["role"] == "admin") "admin" else "member")
        }?.takeIf { it.isNotEmpty() }

        val existing = groupDao.getGroupById(groupId)
        if (existing != null && existing.groupType != "small") return
        if (existing == null) {
            // La lista dichiarata dall'invitante viene ACCETTATA. Il tentativo di
            // non fidarsene (fix F3) e' stato rimosso il 2026-08-27 dopo la verifica
            // su produzione: non proteggeva - il bootstrap rende l'invitante admin
            // nella lista locale, e il ramo `existing` accetta qualsiasi lista da un
            // admin, quindi bastava un SECONDO group_invite per far applicare quella
            // fabbricata - e rompeva ogni gruppo nuovo, perche' il gate scartava i
            // messaggi di tutti i membri veri tranne l'invitante.
            //
            // FL-03 (audit 2026-09-21): quello che NON si accetta piu' e' l'AUTORITA'
            // che quella lista si attribuisce da sola. Un `role: "admin"` scritto
            // dentro il DM di uno sconosciuto non e' una nomina: il gruppo nasce NON
            // confermato, nessun admin dichiarato puo' riscriverne il roster, e il
            // titolare vede un badge con un tap per confermare (GroupChatScreen). Se
            // l'invitante e' gia' un contatto salvato, o e' un nostro altro
            // dispositivo, il gruppo nasce confermato: la frizione sta solo dove sta
            // il rischio.
            val plan = planInviteBootstrap(
                declared = parsed,
                inviterPubkey = senderPubkey,
                myPubkey = myPubkey,
                inviterIsKnownContact = savedContactDao.isSaved(senderPubkey.lowercase()),
            )
            val members = plan.members.map { GroupMemberEntity(groupId, it.pubkey, it.role, now) }
            val myRole = members.firstOrNull { it.pubkey == myPubkey }?.role ?: "member"
            // SECURITY: usa safePicture (HTTPS-only) al posto di picture grezzo.
            groupDao.upsertGroup(GroupEntity(
                groupId = groupId,
                name = groupName.orEmpty(),
                picture = safePicture,
                groupType = "small",
                // Accesso reale dal payload (retrocompat: invito vecchio senza campo → "closed").
                access = if (access == "open") "open" else "closed",
                myRole = myRole,
                createdAt = now,
                // Provvisoria SOLO se la lista non e' arrivata: se c'e', e' completa
                // e il gate puo' lavorare subito.
                membersProvisional = plan.membersProvisional,
                unconfirmed = !plan.confirmed,
            ))
            groupDao.upsertMembers(members)
            // FL-12: il roster iniziale occupa la SUA posizione nella timeline del
            // gruppo, la stessa chiave del kind:39101. Senza, il primo aggiornamento
            // non avrebbe un termine di confronto e il replay dell'invito originale
            // potrebbe essere riapplicato.
            // Mai una data nel futuro come punto di partenza: bloccherebbe ogni
            // aggiornamento vero del roster fino a quella data (A-SEC-7).
            replaceableSync.markApplied(replaceableSync.groupKey(groupId, 39101), minOf(createdAt, now))
            Log.d(TAG, "group_invite: gruppo $groupId creato (${members.size} membri, unconfirmed=${!plan.confirmed})")
        } else if (existing.removed) {
            // Siamo stati rimossi da questo gruppo: gli inviti VECCHI restano sui
            // relay e vengono ri-consegnati. Applicarli rimetterebbe la lista membri
            // com'era prima della rimozione, in contraddizione con l'avviso mostrato
            // in chat. Stessa logica del tombstone leftGroups per chi esce da solo.
            Log.d(TAG, "group_invite ignorato: rimossi da $groupId")
        } else if (parsed != null) {
            // Mantiene un candidato durevole prima del consenso; dopo il consenso
            // applica solo gli update admin più recenti, compresi quelli legacy.
            rosterUpdates.receive(groupId, parsed, senderPubkey, groupName, safePicture,
                createdAt, payloadDeclaresVersion, myPubkey)
        }

        // Il group_invite è, per i Tipo A, l'unica fonte della lista membri: appena
        // arriva vanno rivalutati i messaggi rimasti in DEFER. Senza, un messaggio
        // legittimo giunto prima dell'invito resterebbe invisibile.
        flushPendingGroupEvents(groupId)
        flushPendingGroupRumors(groupId)
    }

    /**
     * FL-03: il titolare conferma un gruppo nato da un `group_invite` di uno
     * sconosciuto. Da qui la lista dichiarata diventa AUTOREVOLE (i suoi admin
     * possono aggiornare il roster e distribuire chiavi). E' l'unico effetto del
     * tap "Conferma" in chat: la chat era gia' usabile, i messaggi arrivavano lo
     * stesso.
     */
    suspend fun confirmGroup(groupId: String) {
        val me = keyManager.getPublicKeyHex() ?: return
        if (rosterUpdates.confirm(groupId, me)) {
            flushPendingGroupEvents(groupId)
            flushPendingGroupRumors(groupId)
            Log.d(TAG, "gruppo $groupId confermato dall'utente")
        }
    }

    /** Chiamato da MessageRepository quando arriva un DM con type="join_request". */
    suspend fun handleJoinRequestReceived(groupId: String, requesterPubkey: String) {
        val group = groupDao.getGroupById(groupId) ?: return
        if (group.unconfirmed) return
        if (group.myRole != "admin") return
        // Già membro (richiesta duplicata / eco relay) → ignora.
        if (groupDao.getMembersForGroup(groupId).any { it.pubkey == requesterPubkey }) return

        if (group.access == "open") {
            // Gruppo APERTO: approvazione automatica, senza intervento dell'admin.
            // addMember consegna al richiedente la group key (Tipo B) o l'invito con
            // la lista membri (Tipo A) in un gift wrap cifrato → l'ingresso resta
            // istantaneo anche senza la key nel link.
            runCatching { addMember(groupId, requesterPubkey) }
                .onFailure {
                    // Se l'auto-approvazione fallisce, ricadi sulla coda manuale
                    // invece di perdere la richiesta.
                    Log.w(TAG, "auto-approvazione gruppo aperto fallita: ${it.message}")
                    addJoinRequest(groupId, requesterPubkey)
                }
            return
        }

        // Gruppo CHIUSO: coda di approvazione manuale.
        addJoinRequest(groupId, requesterPubkey)
        if (appState.shouldNotify(groupId)) {
            notificationHelper.showMessageNotification(
                conversationId = groupId,
                senderName = group.name,
                bodyRes = R.string.group_join_request_body
            )
        }
        Log.d(TAG, "join_request ricevuta per $groupId da ${requesterPubkey.take(8)}")
    }

    fun addJoinRequest(groupId: String, pubkey: String) {
        _joinRequests.update { current ->
            val existing = current[groupId] ?: emptyList()
            if (pubkey in existing) current else current + (groupId to (existing + pubkey))
        }
    }

    fun removeJoinRequest(groupId: String, pubkey: String) {
        _joinRequests.update { current ->
            val updated = (current[groupId] ?: return@update current).filter { it != pubkey }
            if (updated.isEmpty()) current - groupId else current + (groupId to updated)
        }
    }

    // ── Helper privati ───────────────────────────────────────────────────────────

    private suspend fun resolveMemberDisplayName(pubkeyHex: String): String {
        val nickname = runCatching { contactDao.getContactOnce(pubkeyHex)?.nickname }.getOrNull()
        val profile = runCatching { profileDao.getProfileOnce(pubkeyHex) }.getOrNull()
        return com.flectos.domain.DisplayNameResolver.resolve(nickname, profile, pubkeyHex)
    }

    private suspend fun distributeGroupKey(
        groupId: String,
        groupName: String,
        keyHex: String,
        keyVersion: Int,
        recipients: List<String>,
        senderPubkey: String
    ) {
        val grp = groupDao.getGroupById(groupId)
        val keyPayload = gsonNulls.toJson(mapOf(
            "type" to "group_key",
            "groupId" to groupId,
            "groupName" to groupName,
            "picture" to grp?.picture,
            "keyHex" to keyHex,
            "keyVersion" to keyVersion,
            "access" to (grp?.access ?: "closed")
        ))
        for (recipient in recipients) {
            val pair = nip17.createGiftWrapsAny(keyPayload, senderPubkey, recipient)
            routeToRecipient(pair.toRecipient, recipient)
            wsClient.publish(pair.toSelf)
        }
    }

    private suspend fun rotateGroupKey(
        groupId: String,
        groupName: String,
        members: List<String>,
        adminPubkey: String
    ) {
        val keyBytes = groupCrypto.generateGroupKey()
        val keyHex = groupCrypto.groupKeyToHex(keyBytes)
        val now = System.currentTimeMillis() / 1000
        val existing = groupDao.getCurrentGroupKey(groupId)
        val newVersion = (existing?.keyVersion ?: 0) + 1
        groupDao.upsertGroupKey(GroupKeyEntity(groupId, newVersion, keyHex, now))
        distributeGroupKey(groupId, groupName, keyHex, newVersion, members, adminPubkey)
    }

    /** Local state is authoritative immediately; it must not wait for its relay echo. */
    private suspend fun recordLocalRoster(groupId: String, timestamp: Long?) {
        if (timestamp != null) replaceableSync.markApplied(replaceableSync.groupKey(groupId, 39101), timestamp)
    }

    private suspend fun reserveRosterTimestamp(groupId: String): Long =
        replaceableSync.nextIssuedRoster(replaceableSync.groupKey(groupId, 39101), System.currentTimeMillis() / 1000)

    private suspend fun notifyMembersJoined(
        groupId: String,
        groupName: String,
        recipients: List<String>,
        senderPubkey: String,
        reservedTimestamp: Long? = null,
    ) {
        // La lista membri COMPLETA (con ruoli) viaggia nel payload: così ogni
        // membro conosce tutti gli altri e può scrivergli (wrap per-membro Tipo A).
        val allMembers = groupDao.getMembersForGroup(groupId)
        val grp = groupDao.getGroupById(groupId)
        val timestamp = reservedTimestamp ?: reserveRosterTimestamp(groupId)
        val payload = gsonNulls.toJson(mapOf(
            "type" to "group_invite",
            "groupId" to groupId,
            "groupName" to groupName,
            "picture" to grp?.picture,
            "access" to (grp?.access ?: "closed"),
            "members" to allMembers.map { mapOf("pubkey" to it.pubkey, "role" to it.role) },
            // Marcatore di compatibilità. Anche i payload legacy confrontano
            // il created_at del rumor con la baseline prima dell'adozione.
            "rosterVersion" to timestamp
        ))
        for (member in recipients) {
            val pair = nip17.createGiftWrapsAny(payload, senderPubkey, member, rumorCreatedAt = timestamp)
            routeToRecipient(pair.toRecipient, member)
        }
    }

    // ── Invito tramite link (interoperabile col sito web) ────────────────────────
    //
    // Formato identico a generateInviteLink/GroupJoinPage del web (HashRouter):
    //   https://flectos.com/#/group/join?id=<uuid>&name=<enc>&admin=<hex>[&key=<hex>]
    // La `key` è presente solo per gruppi aperti Tipo B (chiunque abbia il link entra
    // direttamente). Per i gruppi chiusi si invia invece una join_request all'admin.

    sealed class JoinResult {
        // Niente `Joined`: l'adesione a un gruppo non e' mai immediata. Il link
        // porta una richiesta all'admin (`RequestSent`), e l'ingresso avviene
        // quando l'admin la accetta e arriva la group key — un evento che
        // succede altrove e piu' tardi, non in questa funzione. Il ramo
        // esisteva, non veniva mai costruito, e il suo testo e' rimasto per
        // mesi una frase che nessuno poteva leggere.
        data class RequestSent(val name: String) : JoinResult()
        /**
         * Il motivo per cui l'adesione non e' riuscita, come RISORSA.
         *
         * Era una `String`, e il chiamante la mostrava in una `Toast`: una frase
         * scritta qui dentro resta nella lingua del momento in cui il repository
         * l'ha composta, e il livello dati non ha (e non deve avere) un `Context`.
         * Con un id, e' il punto che la mostra a risolverla, con la sua lingua.
         * Vedi `LoginUiState.Error` per la stessa scelta.
         */
        data class Error(@StringRes val messageRes: Int) : JoinResult()
    }

    private data class InviteParams(
        val groupId: String,
        val name: String,
        val admin: String?,
        val key: String?
    )

    /** Costruisce il link d'invito condivisibile per [groupId]. Null se il gruppo non esiste. */
    suspend fun buildInviteLink(groupId: String): String? {
        val group = groupDao.getGroupById(groupId) ?: return null
        val sb = StringBuilder("https://flectos.com/#/group/join?id=").append(group.groupId)
        sb.append("&name=").append(URLEncoder.encode(group.name, "UTF-8"))
        keyManager.getPublicKeyHex()?.let { sb.append("&admin=").append(it) }
        // PRIVACY: la group key NON viaggia più nel link (&key=). Un URL finisce in
        // cronologia/screenshot/preview: chiunque lo vedesse leggeva TUTTI i messaggi.
        // Ora anche i gruppi aperti passano dal flusso join_request → l'admin
        // auto-approva e la chiave arriva in un gift wrap NIP-17 cifrato per il nuovo
        // membro. joinGroupViaLink resta compatibile coi vecchi link contenenti &key.
        return sb.toString()
    }

    /** Consuma un link d'invito: aderisce (Tipo B aperto) o invia join_request (chiuso). */
    suspend fun joinGroupViaLink(url: String): JoinResult {
        val p = parseInviteLink(url)
            ?: return JoinResult.Error(R.string.group_link_invalid)
        val myPubkey = keyManager.getPublicKeyHex()
            ?: return JoinResult.Error(R.string.group_join_login_required)
        val now = System.currentTimeMillis() / 1000

        // Re-join esplicito via link (intento dell'utente): azzera l'eventuale
        // tombstone così l'invito/chiave torna ad essere accettato dagli handler.
        // Va fatto PRIMA del branching aperto/chiuso: per i gruppi chiusi l'admin
        // risponderà con un group_invite/group_key che altrimenti il tombstone
        // bloccherebbe (vedi LeftGroupsRepository).
        leftGroups.clearLeft(myPubkey, p.groupId)

        // I vecchi link portavano la chiave del gruppo nell'URL (`&key=`).
        // Emetterli era già stato tolto; ACCETTARLI no, ed era il lato che
        // contava: la chiave arrivava da chi aveva scritto il link, veniva
        // scritta come versione 1 senza passare da `evaluateIncomingGroupKey`,
        // senza verificare che il mittente fosse un admin e senza chiedere
        // niente all'utente. Un tap su un link e ci si ritrovava dentro un
        // "gruppo" di cui l'attaccante possiede la chiave: legge in chiaro
        // tutto ciò che ci scrivi (i kind:1060 sono pubblici sui relay) e ci
        // inietta messaggi che il client mostra come conversazione vera.
        //
        // Il flusso sostitutivo esiste ed è quello sotto: join_request →
        // l'admin approva → la chiave arriva dentro un gift wrap.
        if (p.key != null && p.admin == null) {
            return JoinResult.Error(R.string.group_invite_format_old)
        }

        // Gruppo chiuso: invia una join_request DM all'admin.
        if (p.admin != null) {
            if (p.admin == myPubkey) return JoinResult.Error(R.string.group_already_admin)
            val payload = gson.toJson(mapOf(
                "type" to "join_request",
                "groupId" to p.groupId,
                "groupName" to p.name
            ))
            val pair = nip17.createGiftWrapsAny(payload, myPubkey, p.admin)
            routeToRecipient(pair.toRecipient, p.admin)
            Log.d(TAG, "join_request inviata all'admin ${p.admin} per ${p.groupId}")
            return JoinResult.RequestSent(p.name)
        }

        return JoinResult.Error(R.string.group_link_incomplete)
    }

    private fun parseInviteLink(url: String): InviteParams? {
        val q = url.indexOf('?')
        if (q == -1) return null
        val params = url.substring(q + 1).split("&").mapNotNull { kv ->
            val eq = kv.indexOf('=')
            if (eq <= 0) null
            else kv.substring(0, eq) to runCatching {
                URLDecoder.decode(kv.substring(eq + 1), "UTF-8")
            }.getOrDefault(kv.substring(eq + 1))
        }.toMap()

        val groupId = params["id"]?.lowercase()?.takeIf { UUID_RE.matches(it) } ?: return null
        val name = params["name"]?.takeIf { it.isNotBlank() } ?: groupId.take(8)
        val admin = params["admin"]?.lowercase()?.takeIf { HEX64_RE.matches(it) }
        val key = params["key"]?.lowercase()?.takeIf { HEX64_RE.matches(it) }
        return InviteParams(groupId, name, admin, key)
    }

    companion object {
        private val UUID_RE =
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        private val HEX64_RE = Regex("^[0-9a-f]{64}$")
    }
}
