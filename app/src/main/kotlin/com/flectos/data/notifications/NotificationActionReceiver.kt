package com.flectos.data.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.GroupDao
import com.flectos.data.local.ReadStatusRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Gestisce l'azione rapida "Segna come letto" dalla notifica messaggio (DM o gruppo)
 * senza aprire l'app. Se il DB è bloccato dalla biometria non modifica nulla.
 */
@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {

    @Inject lateinit var readStatusRepository: ReadStatusRepository
    @Inject lateinit var databaseHolder: DatabaseHolder
    @Inject lateinit var groupDao: dagger.Lazy<GroupDao>
    @Inject lateinit var notificationHelper: NotificationHelper

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_MARK_READ) return
        val conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID) ?: return
        val isPubkey = NotificationHelper.isValidPubkey(conversationId)
        val isGroupId = NotificationHelper.isValidGroupId(conversationId)
        if (!isPubkey && !isGroupId) return
        // Con blocco biometrico attivo il DB non è aperto: non azzeriamo nulla a freddo.
        if (!databaseHolder.isReady()) return

        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                if (isPubkey) {
                    readStatusRepository.markAsRead(conversationId)
                } else {
                    runCatching { groupDao.get().clearUnread(conversationId) }
                }
                notificationHelper.cancelMessageNotification(conversationId)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_MARK_READ = "com.flectos.notif.MARK_READ"
        const val EXTRA_CONVERSATION_ID = "conversation_id"
    }
}
