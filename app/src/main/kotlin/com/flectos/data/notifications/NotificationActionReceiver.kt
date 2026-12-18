package com.flectos.data.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.GroupDao
import com.flectos.data.local.ReadStatusRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.RelaySession
import com.flectos.data.remote.RelayStatus
import com.flectos.data.repository.GroupRepository
import com.flectos.data.repository.MessageRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Gestisce le azioni rapide direttamente dalla notifica messaggio (DM o gruppo)
 * senza aprire l'app:
 * - "Segna come letto" (`ACTION_MARK_READ`)
 * - "Rispondi" tramite `RemoteInput` (`ACTION_REPLY`)
 *
 * Se il DB è bloccato dalla biometria non modifica né invia nulla.
 */
@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {

    @Inject lateinit var readStatusRepository: ReadStatusRepository
    @Inject lateinit var databaseHolder: DatabaseHolder
    @Inject lateinit var groupDao: dagger.Lazy<GroupDao>
    @Inject lateinit var messageRepository: dagger.Lazy<MessageRepository>
    @Inject lateinit var groupRepository: dagger.Lazy<GroupRepository>
    @Inject lateinit var relaySession: RelaySession
    @Inject lateinit var wsClient: NostrWebSocketClient
    @Inject lateinit var notificationHelper: NotificationHelper

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != ACTION_MARK_READ && action != ACTION_REPLY) return
        val conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID) ?: return
        val isPubkey = NotificationHelper.isValidPubkey(conversationId)
        val isGroupId = NotificationHelper.isValidGroupId(conversationId)
        if (!isPubkey && !isGroupId) return
        // Con blocco biometrico attivo il DB non è aperto: nessuna lettura/scrittura a freddo.
        if (!databaseHolder.isReady()) return

        val replyText = if (action == ACTION_REPLY) {
            RemoteInput.getResultsFromIntent(intent)
                ?.getCharSequence(KEY_TEXT_REPLY)
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return
        } else null

        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                if (replyText != null) {
                    // Se l'app era in background senza relay connessi, riapri subito
                    // la sessione e attendi brevemente almeno un relay prima di inviare.
                    val hasRelay = wsClient.relayStatuses.value.values.any { it == RelayStatus.CONNECTED }
                    if (!hasRelay) {
                        relaySession.start()
                        wsClient.reconnectAllNow()
                        withTimeoutOrNull(3_000L) {
                            wsClient.relayStatuses.first { map ->
                                map.values.any { it == RelayStatus.CONNECTED }
                            }
                        }
                    }
                    if (isPubkey) {
                        runCatching { messageRepository.get().sendMessage(replyText, conversationId) }
                        readStatusRepository.markAsRead(conversationId)
                    } else {
                        runCatching { groupRepository.get().sendGroupMessage(conversationId, replyText) }
                        runCatching { groupDao.get().clearUnread(conversationId) }
                    }
                } else {
                    if (isPubkey) {
                        readStatusRepository.markAsRead(conversationId)
                    } else {
                        runCatching { groupDao.get().clearUnread(conversationId) }
                    }
                }
                notificationHelper.cancelMessageNotification(conversationId)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_MARK_READ = "com.flectos.notif.MARK_READ"
        const val ACTION_REPLY = "com.flectos.notif.REPLY"
        const val EXTRA_CONVERSATION_ID = "conversation_id"
        const val KEY_TEXT_REPLY = "key_text_reply"
    }
}
