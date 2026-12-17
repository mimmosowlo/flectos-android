package com.flectos.data.push

import com.flectos.data.notifications.NotificationHelper
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * Sveglie da Google. Il messaggio porta solo `t`: "c" chiamata, "m" messaggio.
 * Niente testo, niente mittente: vedi `functions/lib/push/fcm.ts` sul server.
 */
@AndroidEntryPoint
class FlectosFirebaseService : FirebaseMessagingService() {

    @Inject lateinit var settings: PushSettings
    @Inject lateinit var registrar: PushRegistrar
    @Inject lateinit var wakeHandler: PushWakeHandler
    @Inject lateinit var notificationHelper: NotificationHelper

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(message: RemoteMessage) {
        if (settings.mode.value != PushMode.GOOGLE) return
        if (message.data["t"] == "test") {
            notificationHelper.showTestPushNotification()
            return
        }
        // Bloccante di proposito: Android concede l'avvio del servizio in primo
        // piano solo durante questa chiamata, non dopo che e' tornata.
        runBlocking { wakeHandler.onWake(isCall = message.data["t"] == "c") }
    }

    // Deprecato con getToken (vedi FcmModule): resta finche' si usa quello.
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onNewToken(token: String) {
        if (settings.mode.value != PushMode.GOOGLE) return
        scope.launch { registrar.sync() }
    }
}
