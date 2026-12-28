package com.flectos.data.notifications

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import com.flectos.MainActivity
import com.flectos.R
import com.flectos.data.calls.CallActionReceiver
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.absoluteValue

/**
 * Notifiche delle chiamate.
 *
 * Separate da NotificationHelper perché rispondono a regole diverse: un canale
 * di chiamata deve poter accendere lo schermo e comparire sopra la lock screen,
 * cosa che per i messaggi è esclusa di proposito.
 *
 * Il canale è SILENZIOSO. Non è una dimenticanza: la suoneria la suona
 * CallRinger, perché un suono di sistema legato al canale non si può fermare
 * nell'istante in cui l'altro riaggancia — e una chiamata che continua a
 * squillare dopo essere finita è peggio di una che non squilla.
 */
@Singleton
class CallNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val pushSettings: com.flectos.data.push.PushSettings,
) {

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val accentColor: Int get() = context.getColor(R.color.notification_accent)

    /**
     * Con "Contenuto delle notifiche: niente" il nome di chi chiama non compare,
     * come già per i messaggi (audit 2026-12-05, A-SEC-11): sulla schermata di
     * blocco una chiamata persa diceva comunque chi era.
     */
    private fun nomeVisibile(peerName: String): String =
        if (pushSettings.content.value == com.flectos.data.push.NotificationContent.NOTHING) context.getString(R.string.app_name)
        else peerName

    fun ensureChannel() {
        val canale = NotificationChannel(
            CHANNEL_CALLS,
            context.getString(R.string.settings_calls),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.notif_channel_calls_desc)
            setShowBadge(false)
            // Suono e vibrazione li gestisce CallRinger: qui devono tacere, o si
            // sovrapporrebbero due suonerie.
            setSound(null, null)
            enableVibration(false)
            // A differenza dei messaggi, il nome di chi chiama compare sulla
            // lock screen: senza, una chiamata in arrivo sarebbe indistinguibile
            // da qualunque altra notifica e non si saprebbe se vale la pena
            // sbloccare. È un dato in meno protetto e una scelta consapevole —
            // il CONTENUTO resta comunque fuori, qui non c'è nulla da mostrare
            // oltre a un nome.
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(canale)
    }

    /**
     * Chiamata in arrivo, con intento a schermo intero.
     *
     * Il full-screen intent è ciò che porta in primo piano la schermata di
     * chiamata a telefono bloccato. Se il permesso manca (Android 14 lo concede
     * solo alle app di chiamata e sveglia) il sistema degrada da solo a notifica
     * heads-up: si vede comunque, semplicemente non si apre da sola.
     */
    fun showIncoming(peerName: String, video: Boolean, acceptToken: String) {
        ensureChannel()
        cancelLockedIncomingCall()
        notifica(INCOMING_ID, buildIncoming(peerName, video, acceptToken))
    }

    internal fun buildIncoming(peerName: String, video: Boolean, acceptToken: String): Notification {
        val callerName = nomeVisibile(peerName).ifBlank { context.getString(R.string.app_name) }
        val caller = Person.Builder()
            .setName(callerName)
            .setImportant(true)
            .build()
        val callStyle = NotificationCompat.CallStyle.forIncomingCall(
            caller,
            azione(CallActionReceiver.ACTION_REJECT),
            // "Rispondi" apre l'app invece di parlare direttamente al servizio.
            // Non è un giro inutile: dall'API 34 un foreground service di tipo
            // microphone non si può avviare dal background, e accettare significa
            // aprire il microfono. Portando prima l'app in primo piano l'avvio
            // diventa legittimo, e all'utente costa lo stesso singolo tocco.
            accettaApp(acceptToken),
        ).setIsVideo(video)

        return NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setContentTitle(
                context.getString(
                    if (video) R.string.notif_call_incoming_video else R.string.notif_call_incoming
                )
            )
            .setContentText(callerName)
            .setStyle(callStyle)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(apriApp(), true)
            .setContentIntent(apriApp())
            .build()
    }

    /** Notifica persistente della chiamata in corso, richiesta dal foreground service. */
    fun buildOngoing(peerName: String, video: Boolean): Notification =
        NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setContentTitle(
                context.getString(
                    if (video) R.string.notif_call_ongoing_video else R.string.notif_call_ongoing
                )
            )
            .setContentText(nomeVisibile(peerName))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setUsesChronometer(true)
            .setContentIntent(apriApp())
            .addAction(0, context.getString(R.string.call_hangup), azione(CallActionReceiver.ACTION_HANGUP))
            .build()

    fun cancelIncoming() {
        NotificationManagerCompat.from(context).cancel(INCOMING_ID)
        cancelLockedIncomingCall()
    }

    /**
     * Avviso ad alta priorita' quando una sveglia push di chiamata arriva ma il
     * database e' bloccato dalla biometrica (o il servizio foreground e' stato
     * negato): evita di degradare una chiamata in arrivo a un silenzioso
     * "Hai nuovi messaggi".
     */
    fun showLockedIncomingCall() {
        ensureChannel()
        notifica(LOCKED_CALL_ID, buildLockedIncomingCall())
    }

    internal fun buildLockedIncomingCall(): Notification =
        NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setContentTitle(context.getString(R.string.notif_call_incoming))
            .setContentText(context.getString(R.string.notif_call_locked_body))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setFullScreenIntent(apriApp(), true)
            .setContentIntent(apriApp())
            .setDeleteIntent(azione(CallActionReceiver.ACTION_DISMISS_LOCKED_CALL))
            .addAction(
                0,
                context.getString(R.string.common_decline),
                azione(CallActionReceiver.ACTION_DISMISS_LOCKED_CALL),
            )
            .build()

    fun cancelLockedIncomingCall() {
        NotificationManagerCompat.from(context).cancel(LOCKED_CALL_ID)
    }

    /**
     * Chiamata persa. È l'unico esito su cui l'utente potrebbe voler agire, e
     * senza notifica non ne saprebbe mai nulla: una chiamata effimera non lascia
     * traccia sui relay.
     */
    fun showMissed(peerName: String, peerPubkey: String) {
        val n = buildMissed(peerName, peerPubkey)
        // Id derivato dalla pubkey: due perse dallo stesso contatto si
        // sostituiscono invece di accumularsi.
        notifica(MISSED_BASE_ID + peerPubkey.hashCode().absoluteValue % 1000, n)
    }

    internal fun buildMissed(peerName: String, peerPubkey: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(accentColor)
            .setContentTitle(context.getString(R.string.notif_call_missed))
            .setContentText(nomeVisibile(peerName))
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setAutoCancel(true)
            .setContentIntent(apriApp(peerPubkey))
            .build()

    // ── Interni ──────────────────────────────────────────────────────────────

    // POST_NOTIFICATIONS è un permesso runtime (API 33+): lo si richiede al setup
    // della chiamata. Qui il notify è già best-effort in runCatching — se negato,
    // la SecurityException viene assorbita e la chiamata squilla comunque dentro
    // l'app. Il check statico di lint non riconosce runCatching come gestione:
    // sopprimiamo, il comportamento a runtime è già sicuro.
    @SuppressLint("MissingPermission")
    private fun notifica(id: Int, n: Notification) {
        runCatching { NotificationManagerCompat.from(context).notify(id, n) }
    }

    private fun apriApp(conversationId: String? = null): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (conversationId != null) putExtra(NotificationHelper.EXTRA_OPEN_CHAT, conversationId)
        }
        return PendingIntent.getActivity(
            context, conversationId?.hashCode() ?: 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun azione(action: String): PendingIntent {
        val intent = Intent(context, CallActionReceiver::class.java).apply { this.action = action }
        return PendingIntent.getBroadcast(
            context, action.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Apre l'app chiedendo di accettare la chiamata. Vedi il commento sull'azione.
     *
     * Il token rende l'intento non falsificabile: MainActivity è esportata, e un
     * `accept_call = true` da solo lo poteva mandare chiunque. Il PendingIntent
     * invece è opaco per le altre app — leggerne gli extra richiede il permesso
     * di sistema, che un'app normale non ha. FLAG_UPDATE_CURRENT fa sì che una
     * chiamata nuova sovrascriva il token di quella precedente.
     */
    private fun accettaApp(acceptToken: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ACCEPT_CALL, true)
            putExtra(EXTRA_ACCEPT_TOKEN, acceptToken)
        }
        return PendingIntent.getActivity(
            context, 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val CHANNEL_CALLS = "calls"
        const val EXTRA_ACCEPT_CALL = "accept_call"
        const val EXTRA_ACCEPT_TOKEN = "accept_token"
        const val INCOMING_ID = 1100
        const val ONGOING_ID = 1101
        const val LOCKED_CALL_ID = 1102
        private const val MISSED_BASE_ID = 1200
    }
}
