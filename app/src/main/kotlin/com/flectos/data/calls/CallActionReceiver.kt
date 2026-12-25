package com.flectos.data.calls

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.flectos.data.notifications.CallNotifier
import com.flectos.domain.calls.CallManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Azioni premute sulla notifica di chiamata: rifiuta e chiudi.
 *
 * Un receiver e non il servizio, perché un PendingIntent verso un servizio si
 * risolve in `startService`, che dall'API 26 lancia se l'app è in background —
 * cioè esattamente la situazione in cui queste azioni servono. Un broadcast non
 * ha quel vincolo, e nessuna delle due azioni ha bisogno di un servizio: chiudono
 * e basta.
 *
 * "Rispondi" non passa di qui: apre l'app, perché accettare significa aprire il
 * microfono e un foreground service di quel tipo non si avvia dal background.
 */
@AndroidEntryPoint
class CallActionReceiver : BroadcastReceiver() {

    @Inject lateinit var calls: CallManager
    @Inject lateinit var ringer: CallRinger
    @Inject lateinit var callNotifier: CallNotifier

    override fun onReceive(context: Context, intent: Intent) {
        val azione = intent.action ?: return
        // goAsync: rifiutare o chiudere pubblica un evento sui relay, e senza
        // questo il processo potrebbe essere ucciso a metà — l'altro resterebbe
        // a squillare fino al timeout.
        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch {
            try {
                when (azione) {
                    ACTION_REJECT -> calls.reject()
                    ACTION_HANGUP -> calls.hangup()
                    ACTION_DISMISS_LOCKED_CALL -> {
                        ringer.stopIfLockedFallback()
                        callNotifier.cancelLockedIncomingCall()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REJECT = "com.flectos.call.REJECT"
        const val ACTION_HANGUP = "com.flectos.call.HANGUP"
        const val ACTION_DISMISS_LOCKED_CALL = "com.flectos.call.DISMISS_LOCKED"
    }
}
