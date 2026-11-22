package com.flectos.data.push

import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage
import javax.inject.Inject

/**
 * Riceve dal distributore UnifiedPush (ntfy, Sunup...) l'indirizzo a cui il
 * server manda le sveglie, e le sveglie stesse. Il server usa lo stesso Web Push
 * del sito, con messaggio vuoto: il contenuto qui non c'e' e non serve.
 */
@AndroidEntryPoint
class FlectosUnifiedPushService : PushService() {

    @Inject lateinit var settings: PushSettings
    @Inject lateinit var registrar: PushRegistrar
    @Inject lateinit var wakeHandler: PushWakeHandler

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val keys = endpoint.pubKeySet
        if (keys == null) {
            // Il server registra solo endpoint Web Push con le loro chiavi.
            Log.w(TAG, "endpoint UnifiedPush senza chiavi Web Push: ignorato")
            return
        }
        settings.unifiedPushEndpoint = UnifiedPushEndpoint(endpoint.url, keys.pubKey, keys.auth)
        scope.launch { registrar.sync() }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        if (settings.mode.value != PushMode.UNIFIED_PUSH) return
        scope.launch { wakeHandler.onWake(isCall = false) }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        Log.w(TAG, "registrazione UnifiedPush fallita: $reason")
        settings.unifiedPushEndpoint = null
        scope.launch { registrar.sync() }
    }

    override fun onUnregistered(instance: String) {
        settings.unifiedPushEndpoint = null
        scope.launch { registrar.sync() }
    }

    private companion object { const val TAG = "UnifiedPush" }
}
