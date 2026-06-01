package com.flectos.data.repository

import com.flectos.data.local.MessageDao
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MessageRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val messageDao: MessageDao,
    private val keyManager: KeyManager,
    private val nip17: Nip17,
    private val notificationHelper: NotificationHelper,
    private val appState: AppStateTracker
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // NIP-42 AUTH: con Amber la firma è delegata al signer (suspend → runBlocking IO).
        wsClient.authHandler = { challenge, relayUrl ->
            val pubHex = keyManager.getPublicKeyHex()
            if (pubHex != null) {
                try {
                    runBlocking(Dispatchers.IO) {
                        nip17.createAuthEventAny(challenge, relayUrl)
                    }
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

    fun getMessages(contactPubkey: String): Flow<List<MessageEntity>> =
        messageDao.getMessagesForConversation(contactPubkey)

    fun getConversations(): Flow<List<MessageEntity>> =
        messageDao.getLatestMessagePerConversation()

    suspend fun searchMessages(query: String): List<MessageEntity> =
        messageDao.searchMessages(query)

    suspend fun deleteConversation(contactPubkey: String) =
        messageDao.deleteConversation(contactPubkey)

    suspend fun deleteMessage(messageId: String) =
        messageDao.deleteMessage(messageId)

    suspend fun sendMessage(content: String, recipientPubkeyHex: String) {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna chiave pubblica")
        // createGiftWrapsAny sceglie Amber o chiave locale internamente (suspend).
        val pair = nip17.createGiftWrapsAny(
            content = content,
            senderPubkeyHex = pubHex,
            recipientPubkeyHex = recipientPubkeyHex
        )
        wsClient.publish(pair.toRecipient)
        wsClient.publish(pair.toSelf)
        messageDao.insert(MessageEntity(
            id = pair.toSelf.id,
            conversationId = recipientPubkeyHex,
            senderPubkey = pubHex,
            content = content,
            createdAt = System.currentTimeMillis() / 1000,
            isOwn = true
        ))
    }

    suspend fun subscribeToMessages(publicKey: String) {
        // NIP-01 limita subscription_id a 64 char. "dm-inbox-" (9) + 64 hex pubkey = 73
        // → strfry-based relays (nos.lol, nostr.wine, ecc.) silenziosamente droppano
        // la REQ e la subscription non si attiva. Tronchiamo a 16 char (64 bit di
        // entropia, più che sufficiente per il singolo utente locale).
        //
        // since dinamico: se il DB ha messaggi, chiedi solo ciò che è più recente
        // dell'ultimo in cache (evita di riprocessare eventi già noti). Se il DB è
        // vuoto (primo avvio o dopo reset SQLCipher), `since` è assente → il relay
        // consegna tutta la storia disponibile.
        val latest = messageDao.getLatestTimestamp()
        val filter = buildMap<String, Any> {
            put("kinds", listOf(1059))
            put("#p", listOf(publicKey))
            if (latest > 0L) put("since", latest)
        }
        wsClient.subscribe(inboxSubId(publicKey), filter)
    }

    fun unsubscribe(publicKey: String) = wsClient.unsubscribe(inboxSubId(publicKey))

    private fun inboxSubId(publicKey: String): String = "dm-inbox-${publicKey.take(16)}"

    private fun observeIncomingEvents() {
        wsClient.events
            .onEach { event -> if (event.kind == 1059) handleGiftWrap(event) }
            .launchIn(scope)
    }

    private suspend fun handleGiftWrap(event: NostrEvent) {
        val pubHex = keyManager.getPublicKeyHex() ?: return
        try {
            // unwrapGiftWrapAny sceglie Amber o chiave locale internamente (suspend).
            val unwrapped = nip17.unwrapGiftWrapAny(event)
            val conversationId = unwrapped.intendedRecipient
                ?.takeIf { unwrapped.senderPubkey == pubHex }
                ?: unwrapped.senderPubkey
            val isOwn = unwrapped.senderPubkey == pubHex
            messageDao.insert(MessageEntity(
                id = event.id,
                conversationId = conversationId,
                senderPubkey = unwrapped.senderPubkey,
                content = unwrapped.content,
                createdAt = unwrapped.createdAt,
                isOwn = isOwn
            ))
            // Notifica S59: solo messaggi altrui e solo se non stai già guardando quella chat.
            if (!isOwn && appState.shouldNotify(conversationId)) {
                notificationHelper.showMessageNotification(
                    conversationId = conversationId,
                    title = npubShort(conversationId),
                    body = unwrapped.content
                )
            }
        } catch (e: Exception) {
            android.util.Log.e("MessageRepo", "Unwrap fallito ${event.id}: ${e.message}")
            // Amber ad app chiusa: il prompt foreground non può partire e l'unwrap fallisce.
            // Per non perdere l'avviso, mostra una notifica generica senza contenuto.
            // Il messaggio resta sul relay e verrà decifrato alla riapertura dell'app.
            if (keyManager.isAmberLogin() && !appState.isForeground) {
                notificationHelper.showMessageNotification(
                    conversationId = event.id,   // tag univoco: non conosciamo il mittente reale
                    title = "Nuovo messaggio",
                    body = null
                )
            }
        }
    }

    /** npub abbreviata per il titolo della notifica. */
    private fun npubShort(pubkeyHex: String): String = runCatching {
        val npub = com.flectos.domain.crypto.Bech32.encode("npub", pubkeyHex)
        "${npub.take(10)}…${npub.takeLast(6)}"
    }.getOrElse { "${pubkeyHex.take(8)}…${pubkeyHex.takeLast(6)}" }
}
