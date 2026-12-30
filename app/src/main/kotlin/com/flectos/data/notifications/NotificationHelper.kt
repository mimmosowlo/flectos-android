package com.flectos.data.notifications

import com.flectos.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.annotation.StringRes
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import com.flectos.data.local.BiometricRepository
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.RelayRepository
import com.flectos.data.push.NotificationContent
import com.flectos.data.push.PushSettings
import com.flectos.domain.crypto.KeyManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@Singleton
class NotificationHelper internal constructor(
    private val context: Context,
    private val pushSettings: PushSettings,
) {
    private var relayRepository: RelayRepository? = null
    private var keyManager: KeyManager? = null
    private var databaseHolder: DatabaseHolder? = null
    private var appState: AppStateTracker? = null
    private var biometricRepository: BiometricRepository? = null

    @Inject
    constructor(
        @ApplicationContext context: Context,
        pushSettings: PushSettings,
        relayRepository: RelayRepository,
        keyManager: KeyManager,
        databaseHolder: DatabaseHolder,
        appState: AppStateTracker,
        biometricRepository: BiometricRepository,
    ) : this(context, pushSettings) {
        this.relayRepository = relayRepository
        this.keyManager = keyManager
        this.databaseHolder = databaseHolder
        this.appState = appState
        this.biometricRepository = biometricRepository
    }

    internal fun isEffectivelyLocked(): Boolean =
        appState?.isEffectivelyLocked(biometricEnabled = biometricRepository?.isConfiguredCached() == true) == true
    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_SERVICE  = "service"
        const val SERVICE_NOTIFICATION_ID = 1001
        const val SUMMARY_NOTIFICATION_ID = 1000
        const val WAKE_NOTIFICATION_ID = 1002
        const val TEST_NOTIFICATION_ID = 1003
        private const val WAKE_TAG = "push_wake"
        private const val TEST_TAG = "push_test"
        const val EXTRA_OPEN_CHAT = "open_chat"
        // Usato come conversationId per le notifiche Amber-pending: non è una
        // pubkey hex valida quindi handleNotificationIntent lo scarta e l'app
        // si apre sulla lista conversazioni invece di una chat vuota.
        const val AMBER_PENDING_ID = "amber_pending"
        private const val GROUP_KEY_MESSAGES = "com.flectos.MESSAGES"
        private const val MAX_HISTORY_PER_CONVERSATION = 8
        private val PUBKEY_REGEX = Regex("^[0-9a-f]{64}$")
        private val GROUP_ID_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        fun isValidPubkey(id: String): Boolean = PUBKEY_REGEX.matches(id)
        fun isValidGroupId(id: String): Boolean = GROUP_ID_REGEX.matches(id)
        internal fun notificationIdFor(conversationId: String): Int =
            conversationId.hashCode() and 0x7fffffff
    }

    private data class CachedNotifMessage(
        val text: String,
        val timestampMs: Long,
        val senderName: String,
        val senderKey: String?,
    )

    private data class CachedConversation(
        val level: NotificationContent,
        val messages: List<CachedNotifMessage>,
    )

    private val conversationHistory = ConcurrentHashMap<String, CachedConversation>()

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val accentColor: Int get() = context.getColor(R.color.notification_accent)

    // Contatore monotonico di notifiche reali mostrate da questa sessione di processo.
    // Usato da PushWakeHandler per sapere se una sveglia FCM/UnifiedPush ha gia'
    // prodotto una notifica vera senza dover mostrare il fallback generico.
    private val _messageNotificationCount = AtomicLong(0L)
    val messageNotificationCount: Long get() = _messageNotificationCount.get()

    /** Crea i due channel. Idempotente: può essere chiamata più volte. */
    fun ensureChannels() {
        val messages = NotificationChannel(
            CHANNEL_MESSAGES,
            context.getString(R.string.conv_messages_header),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.notif_channel_messages_desc)
            enableVibration(true)
            enableLights(true)
            // SECURITY: contenuto messaggio MAI mostrato sulla lock screen.
            // L'utente sblocca → poi vede il body dentro l'app.
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        val service = NotificationChannel(
            CHANNEL_SERVICE,
            context.getString(R.string.notif_channel_service),
            NotificationManager.IMPORTANCE_LOW   // silenzioso, nessun suono
        ).apply {
            description = context.getString(R.string.notif_channel_service_desc)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(messages)
        manager.createNotificationChannel(service)
    }

    /** Notifica persistente richiesta dal Foreground Service. */
    fun buildServiceNotification(): Notification =
        NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setContentTitle(context.getString(R.string.notif_service_title))
            .setContentText(context.getString(R.string.notif_service_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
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
    /**
     * Overload per chi il corpo lo ha come RISORSA e non come frase.
     *
     * Un repository non ha un `Context` e non deve averlo, ma sa quale frase
     * vuole mostrare: passando l'id, la frase si risolve qui — con la lingua
     * giusta al momento della notifica — senza dare al livello dati una
     * dipendenza dalle risorse.
     */
    fun showMessageNotification(
        conversationId: String,
        senderName: String,
        @StringRes bodyRes: Int
    ) = showMessageNotification(conversationId, senderName, context.getString(bodyRes))

    /** Overload per chi ha come risorsa ANCHE il titolo (es. "Nuovo messaggio"). */
    fun showMessageNotification(
        conversationId: String,
        @StringRes senderNameRes: Int,
        @StringRes bodyRes: Int
    ) = showMessageNotification(
        conversationId,
        context.getString(senderNameRes),
        context.getString(bodyRes)
    )

    /**
     * [preview] e' il testo del messaggio: si mostra SOLO se l'utente ha scelto
     * "nome e testo" (Impostazioni → Notifiche). Di default resta fuori, come
     * e' sempre stato. Con "nessun dettaglio" sparisce anche il nome.
     */
    fun showMessageNotification(
        conversationId: String,
        senderName: String,
        body: String = context.getString(R.string.notif_new_message),
        preview: String? = null,
        attachment: Boolean = false,
        isGroup: Boolean = isValidGroupId(conversationId),
        messageSenderName: String? = null,
        messageSenderKey: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        if (isEffectivelyLocked()) {
            showWakeNotification()
            return
        }
        val activePubkey = keyManager?.getPublicKeyHex()
        if (activePubkey != null && relayRepository?.isMutedBlocking(activePubkey, conversationId) == true) {
            return
        }

        pruneDismissedHistory()
        val notification = buildMessageNotification(
            conversationId = conversationId,
            senderName = senderName,
            body = body,
            preview = preview,
            attachment = attachment,
            isGroup = isGroup,
            messageSenderName = messageSenderName,
            messageSenderKey = messageSenderKey,
            timestampMs = timestampMs,
        )

        // Tag = conversationId → una notifica per conversazione (le nuove sostituiscono).
        manager.notify(conversationId, notificationIdFor(conversationId), notification)
        _messageNotificationCount.incrementAndGet()
        updateMessageSummary()
    }

    internal fun buildMessageNotification(
        conversationId: String,
        senderName: String,
        body: String = context.getString(R.string.notif_new_message),
        preview: String? = null,
        attachment: Boolean = false,
        isGroup: Boolean = isValidGroupId(conversationId),
        messageSenderName: String? = null,
        messageSenderKey: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
        canUseQuickActions: Boolean = databaseHolder?.isReady() == true && !isEffectivelyLocked(),
        canReply: Boolean = keyManager?.isExternalSignerLogin() != true,
    ): Notification {
        val level = pushSettings.content.value
        val appName = context.getString(R.string.app_name)
        val genericBody = context.getString(R.string.notif_new_message)

        // Un gruppo senza nome (invito arrivato senza `&name=`) arriva qui con la
        // stringa vuota: un titolo vuoto in una notifica e' peggio di un titolo
        // generico, perche' non si capisce nemmeno da cosa arriva.
        val shown = notificationText(
            level, senderName, body,
            preview = if (attachment) context.getString(R.string.notif_preview_attachment) else preview,
            appName = appName,
            genericBody = genericBody,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setContentTitle(shown.first)
            .setContentText(shown.second)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            // SECURITY: doppia difesa. Il channel ha già VISIBILITY_SECRET, ma su
            // alcune ROM/launcher questa flag è ignorata se non impostata sul builder.
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setGroup(GROUP_KEY_MESSAGES)
            .setWhen(timestampMs)
            .setShowWhen(true)
            .setContentIntent(openAppIntent(conversationId))

        val isRealConversation = isValidPubkey(conversationId) || isValidGroupId(conversationId)
        if (isRealConversation) {
            val entrySenderName = when {
                level == NotificationContent.NOTHING -> appName
                isGroup -> (messageSenderName ?: senderName).ifBlank { appName }
                else -> shown.first
            }
            val entrySenderKey = if (level == NotificationContent.NOTHING) {
                null
            } else {
                messageSenderKey ?: conversationId
            }
            val entry = CachedNotifMessage(
                text = shown.second,
                timestampMs = timestampMs,
                senderName = entrySenderName,
                senderKey = entrySenderKey,
            )
            val updated = conversationHistory.compute(conversationId) { _, prev ->
                if (level == NotificationContent.NAME_AND_TEXT && prev != null && prev.level == level) {
                    CachedConversation(level, (prev.messages + entry).takeLast(MAX_HISTORY_PER_CONVERSATION))
                } else {
                    CachedConversation(level, listOf(entry))
                }
            }!!
            val me = Person.Builder()
                .setName(context.getString(R.string.chat_you))
                .setKey("self")
                .build()
            val messagingStyle = NotificationCompat.MessagingStyle(me)
            if (level != NotificationContent.NOTHING && isGroup) {
                messagingStyle.setConversationTitle(shown.first)
                messagingStyle.setGroupConversation(true)
            } else {
                messagingStyle.setGroupConversation(false)
            }
            for (m in updated.messages) {
                val senderPerson = Person.Builder()
                    .setName(m.senderName)
                    .apply {
                        if (m.senderKey != null) {
                            setKey(m.senderKey)
                            setImportant(true)
                        }
                    }
                    .build()
                messagingStyle.addMessage(m.text, m.timestampMs, senderPerson)
            }
            builder.setStyle(messagingStyle)
        }

        // Azioni rapide ("Rispondi" + "Segna come letto") solo su conversazioni reali
        // (DM/gruppo) e solo quando il DB non è bloccato dalla biometria.
        // Con signer esterno (Amber) omettiamo Rispondi: firmare in background
        // richiederebbe l'apertura interattiva di Amber.
        if (canUseQuickActions && isRealConversation) {
            if (canReply) {
                val remoteInput = RemoteInput.Builder(NotificationActionReceiver.KEY_TEXT_REPLY)
                    .setLabel(context.getString(R.string.notif_action_reply_hint))
                    .build()
                builder.addAction(
                    NotificationCompat.Action.Builder(
                        R.drawable.ic_notification,
                        context.getString(R.string.notif_action_reply),
                        replyIntent(conversationId),
                    )
                        .addRemoteInput(remoteInput)
                        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                        .setShowsUserInterface(false)
                        .setAllowGeneratedReplies(false)
                        .build()
                )
            }
            builder.addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_notification,
                    context.getString(R.string.notif_action_mark_read),
                    markAsReadIntent(conversationId),
                )
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
                    .setShowsUserInterface(false)
                    .build()
            )
        }

        return builder.build()
    }

    /**
     * "Hai nuovi messaggi", senza nomi: per quando una sveglia push arriva ma
     * l'app non puo' leggere (database bloccato dalla biometrica, servizio
     * negato dal sistema). Una sola, che si sostituisce a se stessa.
     */
    fun showWakeNotification() {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.notif_new_messages_generic))
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(openAppIntent(null))
            .build()
        manager.notify(WAKE_TAG, WAKE_NOTIFICATION_ID, notification)
    }

    /** Cancella la notifica di una specifica conversazione e aggiorna il riepilogo. */
    fun cancelMessageNotification(conversationId: String) {
        conversationHistory.remove(conversationId)
        manager.cancel(conversationId, notificationIdFor(conversationId))
        updateMessageSummary()
    }

    /** Rimuove dalla cronologia in memoria le chat la cui notifica non e' piu' attiva (es. swipe). */
    internal fun pruneDismissedHistory() {
        val activeTags = runCatching {
            manager.activeNotifications
                .filter {
                    it.notification.group == GROUP_KEY_MESSAGES &&
                        (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
                .mapNotNull { it.tag }
                .toSet()
        }.getOrNull() ?: return
        conversationHistory.keys.removeIf { it !in activeTags }
    }

    /** Svuota la cronologia in memoria usata da MessagingStyle (es. cambio privacy). */
    fun clearHistory() {
        conversationHistory.clear()
    }

    /**
     * Cancella solo le notifiche messaggio attive e il riepilogo, preservando servizio e chiamate.
     * Ritorna il numero di notifiche messaggio reali (escluso il riepilogo) rimosse.
     */
    fun cancelActiveMessageNotifications(): Int {
        conversationHistory.clear()
        val messageNotifs = runCatching {
            manager.activeNotifications.filter {
                it.notification.group == GROUP_KEY_MESSAGES
            }
        }.getOrNull() ?: emptyList()
        val realCount = messageNotifs.count {
            (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
        }
        messageNotifs.forEach { manager.cancel(it.tag, it.id) }
        manager.cancel(SUMMARY_NOTIFICATION_ID)
        return realCount
    }

    /** Svuota la cronologia in memoria e cancella tutte le notifiche attive. */
    fun clearAll() {
        conversationHistory.clear()
        manager.cancelAll()
    }

    /** Rimuove l'eventuale notifica generica di sveglia quando l'utente apre l'app. */
    fun cancelWakeNotification() {
        manager.cancel(WAKE_TAG, WAKE_NOTIFICATION_ID)
    }

    /** Notifica esplicita di conferma per il test push 1-tap dalle Impostazioni. */
    fun showTestPushNotification() {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.notif_test_push_body))
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent(null))
            .build()
        manager.notify(TEST_TAG, TEST_NOTIFICATION_ID, notification)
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
            .setColor(accentColor)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(
                context.resources.getQuantityString(
                    R.plurals.notif_summary,
                    messageNotifs.size,
                    messageNotifs.size
                )
            )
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

    private fun markAsReadIntent(conversationId: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_MARK_READ
            putExtra(NotificationActionReceiver.EXTRA_CONVERSATION_ID, conversationId)
        }
        return PendingIntent.getBroadcast(
            context,
            (conversationId + ":mark_read").hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun replyIntent(conversationId: String): PendingIntent {
        // Explicit Intent + FLAG_MUTABLE (necessario su Android 12+ affinché il
        // sistema inietti il testo RemoteInput negli extras; sicuro su Android 14+
        // perché l'Intent è esplicito verso il nostro BroadcastReceiver interno).
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_REPLY
            putExtra(NotificationActionReceiver.EXTRA_CONVERSATION_ID, conversationId)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(
            context,
            (conversationId + ":reply").hashCode(),
            intent,
            flags,
        )
    }
}

/**
 * Titolo e testo di una notifica secondo il livello scelto. Pura, per i test.
 * Il testo del messaggio passa solo con NAME_AND_TEXT e solo se c'e'.
 */
internal fun notificationText(
    level: NotificationContent,
    senderName: String,
    body: String,
    preview: String?,
    appName: String,
    genericBody: String,
): Pair<String, String> = when (level) {
    NotificationContent.NOTHING -> appName to genericBody
    NotificationContent.NAME_ONLY -> senderName.ifBlank { appName } to body
    NotificationContent.NAME_AND_TEXT ->
        senderName.ifBlank { appName } to (preview?.trim()?.takeIf { it.isNotEmpty() }?.take(PREVIEW_MAX) ?: body)
}

private const val PREVIEW_MAX = 200
