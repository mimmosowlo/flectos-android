package com.flectos.data.notifications

import com.flectos.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.absoluteValue

@Singleton
class NotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_SERVICE  = "service"
        const val SERVICE_NOTIFICATION_ID = 1001
        const val SUMMARY_NOTIFICATION_ID = 1000
        const val EXTRA_OPEN_CHAT = "open_chat"
        // Usato come conversationId per le notifiche Amber-pending: non è una
        // pubkey hex valida quindi handleNotificationIntent lo scarta e l'app
        // si apre sulla lista conversazioni invece di una chat vuota.
        const val AMBER_PENDING_ID = "amber_pending"
        private const val GROUP_KEY_MESSAGES = "com.flectos.MESSAGES"
    }

    private val manager = context.getSystemService(NotificationManager::class.java)

    /** Crea i due channel. Idempotente: può essere chiamata più volte. */
    fun ensureChannels() {
        val messages = NotificationChannel(
            CHANNEL_MESSAGES,
            "Messaggi",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notifiche per i nuovi messaggi ricevuti"
            enableVibration(true)
            enableLights(true)
            // SECURITY: contenuto messaggio MAI mostrato sulla lock screen.
            // L'utente sblocca → poi vede il body dentro l'app.
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        val service = NotificationChannel(
            CHANNEL_SERVICE,
            "Servizio in background",
            NotificationManager.IMPORTANCE_LOW   // silenzioso, nessun suono
        ).apply {
            description = "Mantiene FLECTOS connesso per ricevere i messaggi"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(messages)
        manager.createNotificationChannel(service)
    }

    /** Notifica persistente richiesta dal Foreground Service. */
    fun buildServiceNotification(): Notification =
        NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setContentTitle("FLECTOS attivo")
            .setContentText("In ascolto di nuovi messaggi")
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent(null))
            .build()

    /**
     * Mostra una notifica per un nuovo messaggio.
     * [conversationId] = pubkey del mittente (o destinatario reale): usato come tag
     * per raggruppare e per aprire la chat giusta al tap.
     * [senderName] = nome del mittente (display_name/name dal profilo NIP-01, oppure
     * npub abbreviata se il profilo non è ancora in cache).
     *
     * PRIVACY: il contenuto del messaggio NON viene mai incluso nella notifica.
     * App con BIND_NOTIFICATION_LISTENER_SERVICE potrebbero leggere il body;
     * mostriamo solo "Nuovo messaggio" per non vanificare la cifratura E2E.
     */
    fun showMessageNotification(
        conversationId: String,
        senderName: String,
        body: String = "Nuovo messaggio"
    ) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return

        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setContentTitle(senderName)
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            // SECURITY: doppia difesa. Il channel ha già VISIBILITY_SECRET, ma su
            // alcune ROM/launcher questa flag è ignorata se non impostata sul builder.
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setGroup(GROUP_KEY_MESSAGES)
            .setContentIntent(openAppIntent(conversationId))
            .build()

        // Tag = conversationId → una notifica per conversazione (le nuove sostituiscono).
        manager.notify(conversationId, conversationId.hashCode().absoluteValue, notification)
        updateMessageSummary()
    }

    private fun updateMessageSummary() {
        val messageNotifs = manager.activeNotifications.filter {
            it.notification.group == GROUP_KEY_MESSAGES &&
            (it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) == 0
        }
        if (messageNotifs.size < 2) {
            manager.cancel(SUMMARY_NOTIFICATION_ID)
            return
        }
        val summary = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Flectos")
            .setContentText("${messageNotifs.size} nuovi messaggi")
            .setGroup(GROUP_KEY_MESSAGES)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(openAppIntent(null))
            .build()
        manager.notify(null, SUMMARY_NOTIFICATION_ID, summary)
    }

    private fun openAppIntent(conversationId: String?): PendingIntent {
        val intent = Intent(context, Class.forName("com.flectos.MainActivity")).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (conversationId != null) putExtra(EXTRA_OPEN_CHAT, conversationId)
        }
        val requestCode = conversationId?.hashCode() ?: 0
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
