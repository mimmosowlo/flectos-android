package com.flectos.data.push

import android.content.Context
import android.util.Log
import com.flectos.data.local.BackgroundDbOpener
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.remote.NostrWebSocketService
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cosa fare quando arriva una sveglia push (Google o UnifiedPush). La sveglia
 * non dice niente: ne' chi scrive ne' cosa. L'app accende per poco il servizio,
 * scarica dai relay, decifra in locale e notifica come farebbe da aperta.
 *
 * Se non puo' farlo, mostra una notifica generica invece di tacere: con il
 * blocco biometrico acceso il database resta chiuso finche' l'utente non lo
 * sblocca, e anche il sistema puo' negare l'avvio del servizio.
 */
@Singleton
class PushWakeHandler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: PushSettings,
    private val keyManager: KeyManager,
    private val appState: AppStateTracker,
    private val dbOpener: BackgroundDbOpener,
    private val notificationHelper: NotificationHelper,
) {
    suspend fun onWake(isCall: Boolean) {
        if (!keyManager.hasKeys()) return
        // Sveglia arrivata dopo che l'utente ha cambiato idea: la registrazione
        // vecchia si toglie dal server al prossimo sync, intanto si ignora.
        if (settings.mode.value == PushMode.OFF) return
        // App aperta: i relay sono gia' collegati, la UI ha gia' tutto.
        if (appState.isForeground) return

        if (!dbOpener.openIfAllowed()) {
            Log.d(TAG, "sveglia con database chiuso: notifica generica")
            notificationHelper.showWakeNotification()
            return
        }
        if (!NostrWebSocketService.wake(context, isCall)) notificationHelper.showWakeNotification()
    }

    private companion object { const val TAG = "PushWake" }
}
