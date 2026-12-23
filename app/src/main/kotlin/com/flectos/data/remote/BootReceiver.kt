package com.flectos.data.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.flectos.di.KeyManagerEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private const val TAG = "BootReceiver"

/**
 * Riavvia il Foreground Service dopo il reboot, se l'utente è loggato
 * e la biometrica NON è attiva.
 *
 * Se la biometrica è abilitata, il Service non può avviarsi al boot perché
 * la passphrase del DB è cifrata con una chiave hardware biometrica, non
 * decifrabile senza l'intervento fisico dell'utente. Il Service partirà da
 * MainActivity dopo che l'utente si sarà autenticato.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val ep = EntryPointAccessors
            .fromApplication(context.applicationContext, KeyManagerEntryPoint::class.java)

        if (!ep.keyManager().hasKeys()) return
        // Con le notifiche push (Google o UnifiedPush) il servizio non resta
        // acceso: e' il server a svegliare l'app quando serve.
        if (!com.flectos.data.push.PushSettings.modeOf(context).keepsServiceRunning) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Con la biometrica attiva il Service partira' da MainActivity
                // dopo lo sblocco: vedi BackgroundDbOpener.
                if (ep.backgroundDbOpener().openIfAllowed()) {
                    NostrWebSocketService.start(context.applicationContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
