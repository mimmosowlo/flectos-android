package com.flectos.data.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.flectos.data.local.BackgroundDbOpener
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
    @Inject lateinit var backgroundDbOpener: BackgroundDbOpener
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
                executeNotificationAction(
                    isPubkey = isPubkey,
                    replyText = replyText,
                    openDbIfAllowed = { backgroundDbOpener.openIfAllowed() },
                    ensureRelayConnected = {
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
                    },
                    sendDm = { messageRepository.get().sendMessage(it, conversationId) },
                    sendGroup = { groupRepository.get().sendGroupMessage(conversationId, it) },
                    markDmRead = { readStatusRepository.markAsRead(conversationId) },
                    markGroupRead = { groupDao.get().clearUnread(conversationId) },
                    cancelNotification = { notificationHelper.cancelMessageNotification(conversationId) },
                    onLocked = {
                        notificationHelper.cancelActiveMessageNotifications()
                        notificationHelper.showWakeNotification()
                    },
                )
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

internal suspend fun executeNotificationAction(
    isPubkey: Boolean,
    replyText: String?,
    openDbIfAllowed: suspend () -> Boolean,
    ensureRelayConnected: suspend () -> Unit,
    sendDm: suspend (String) -> Unit,
    sendGroup: suspend (String) -> Unit,
    markDmRead: suspend () -> Unit,
    markGroupRead: suspend () -> Unit,
    cancelNotification: () -> Unit,
    onLocked: () -> Unit = {},
): Boolean {
    if (!openDbIfAllowed()) {
        onLocked()
        return false
    }
    if (replyText != null) {
        ensureRelayConnected()
        if (isPubkey) {
            runCatching { sendDm(replyText) }
            markDmRead()
        } else {
            runCatching { sendGroup(replyText) }
            runCatching { markGroupRead() }
        }
    } else {
        if (isPubkey) {
            markDmRead()
        } else {
            runCatching { markGroupRead() }
        }
    }
    cancelNotification()
    return true
}
