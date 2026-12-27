package com.flectos.data.push

import android.app.Activity
import android.content.Context
import com.flectos.data.remote.NostrWebSocketService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.unifiedpush.android.connector.UnifiedPush
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * I passaggi fra modalita' di notifica, in un posto solo: chi esce da una
 * modalita' viene tolto dal server e dal servizio che la reggeva, chi entra
 * viene registrato. La UI e MainActivity chiamano solo questo.
 */
@Singleton
class PushController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: PushSettings,
    private val registrar: PushRegistrar,
    private val fcm: FcmTokenSource,
) {
    private val modeMutex = Mutex()

    /** La versione play su un telefono con Google Play Services. */
    val googleAvailable: Boolean get() = fcm.available

    /** True solo quando la modalita' attiva tiene il servizio WebSocket sempre aperto (DIRECT). */
    val keepsServiceRunning: Boolean get() = settings.mode.value.keepsServiceRunning

    /** App di distribuzione UnifiedPush installate (ntfy, Sunup...). */
    fun distributors(): List<String> = UnifiedPush.getDistributors(context)

    /**
     * All'avvio dell'app con un'identita'. UnifiedPush va ri-registrato a ogni
     * avvio (lo chiede la sua documentazione: il distributore puo' aver perso la
     * registrazione); poi si riallinea il server.
     */
    suspend fun onAppStart(): PushSyncResult = modeMutex.withLock {
        val cleanupFrom = settings.pendingMigrationCleanupFrom
        if (cleanupFrom != null) {
            val current = settings.mode.value
            if (cleanupFrom == PushMode.UNIFIED_PUSH && current != PushMode.UNIFIED_PUSH) {
                runCatching { UnifiedPush.unregister(context) }
                settings.unifiedPushEndpoint = null
            }
            if (cleanupFrom == PushMode.GOOGLE && current != PushMode.GOOGLE) {
                registrar.dropFcmToken()
            }
            if (!current.keepsServiceRunning) {
                NostrWebSocketService.stop(context)
            }
            settings.clearPendingMigrationCleanup()
        }
        if (settings.mode.value == PushMode.UNIFIED_PUSH && UnifiedPush.getAckDistributor(context) != null) {
            UnifiedPush.register(context)
        }
        val result = registrar.sync()
        if (NotificationDefaultsPolicy.shouldFallbackFromGoogleOnAppStart(settings.mode.value, result)) {
            registrar.dropFcmToken()
            settings.setMode(PushMode.DIRECT)
            settings.setBatteryBannerDismissed(false)
            registrar.sync()
            NostrWebSocketService.start(context)
            return@withLock result
        }
        if (!settings.mode.value.keepsServiceRunning) {
            NostrWebSocketService.stop(context)
        }
        result
    }

    /**
     * Cambia modalita'. Per UnifiedPush serve l'Activity: se ci sono piu'
     * distributori, il sistema chiede all'utente quale usare. Ritorna lo stato
     * della registrazione, per dire all'utente cosa manca.
     */
    suspend fun changeMode(mode: PushMode, activity: Activity?): PushSyncResult = modeMutex.withLock {
        val old = settings.mode.value
        if (old == mode) return@withLock PushSyncResult.OK
        settings.setMode(mode)
        // Se si esce dalla connessione diretta, ferma subito il servizio in primo
        // piano cosi' la notifica "Flectos attivo" sparisce immediatamente senza
        // aspettare la rete (se Google fallisce e torna indietro, viene riavviato sotto).
        if (!mode.keepsServiceRunning) NostrWebSocketService.stop(context)
        if (mode == PushMode.UNIFIED_PUSH && activity != null) {
            val ok = suspendCancellableCoroutine { cont ->
                UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { cont.resume(it) }
            }
            if (ok) UnifiedPush.register(context)
        }
        // Toglie dal server la registrazione vecchia e (Google) registra la nuova.
        // Per UnifiedPush la registrazione arriva quando il distributore manda
        // l'indirizzo, in FlectosUnifiedPushService.onNewEndpoint.
        val result = registrar.sync()
        // Google non realizzabile (telefono senza Play Services, server senza
        // chiave): si torna alla modalita' di prima, invece di lasciare l'utente
        // senza notifiche convinto di averle. Un errore di rete invece no: si
        // riprova al prossimo avvio.
        if (mode == PushMode.GOOGLE && (result == PushSyncResult.NOT_AVAILABLE || result == PushSyncResult.SERVER_NOT_CONFIGURED)) {
            registrar.dropFcmToken()
            settings.setMode(old)
            registrar.sync()
            if (old.keepsServiceRunning) NostrWebSocketService.start(context)
            return@withLock result
        }
        if (old == PushMode.GOOGLE && mode != PushMode.GOOGLE) registrar.dropFcmToken()
        // UnifiedPush si smonta solo ora, a cambio riuscito: se Google fosse
        // fallito si tornerebbe a UnifiedPush, con lo stesso indirizzo.
        if (old == PushMode.UNIFIED_PUSH && mode != PushMode.UNIFIED_PUSH) {
            UnifiedPush.unregister(context)
            settings.unifiedPushEndpoint = null
        }

        if (BatteryBannerPolicy.shouldResetDismissedOnModeChange(old, mode)) {
            settings.setBatteryBannerDismissed(false)
        }

        if (mode.keepsServiceRunning) NostrWebSocketService.start(context) else NostrWebSocketService.stop(context)
        result
    }

    /** Prima di lasciare l'identita' (logout, cambio account). */
    suspend fun leaveIdentity() = registrar.deregister()

    /** Invia una notifica di test (di default con 5s di ritardo) al dispositivo corrente. */
    suspend fun sendTestPush(delaySec: Int = 5): PushTestResult = registrar.sendTestPush(delaySec)
}
