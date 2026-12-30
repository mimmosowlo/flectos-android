package com.flectos.data.push

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.flectos.data.calls.CallRinger
import com.flectos.data.local.BackgroundDbOpener
import com.flectos.data.local.CallSettingsRepository
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.notifications.CallNotifier
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.NostrWebSocketService
import com.flectos.data.remote.RelaySession
import com.flectos.domain.calls.CallManager
import com.flectos.domain.calls.CallSession
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** Decisione pura di terminazione della finestra di sync di una sveglia push. */
internal enum class WakeSyncAction { CONTINUE, FINISH_SILENT, SHOW_FALLBACK }

internal object PushWakePolicy {
    const val MAX_SYNC_MS = 12_000L
    const val EOSE_GRACE_MS = 4_000L
    const val POST_NOTIFY_BURST_MS = 1_500L
    const val FALLBACK_RING_COOLDOWN_MS = 60_000L

    fun isFallbackRingAllowed(
        nowElapsedMs: Long,
        lastRingElapsedMs: Long,
        cooldownMs: Long = FALLBACK_RING_COOLDOWN_MS,
    ): Boolean {
        if (lastRingElapsedMs <= 0L) return true
        val delta = nowElapsedMs - lastRingElapsedMs
        return delta < 0L || delta >= cooldownMs
    }

    fun evaluate(
        elapsedMs: Long,
        notified: Boolean,
        notifiedElapsedMs: Long?,
        eoseSeen: Boolean,
        inboxRequired: Boolean = false,
        inboxEoseSeen: Boolean = false,
    ): WakeSyncAction {
        if (notified) {
            val sinceNotify = notifiedElapsedMs?.let { elapsedMs - it } ?: 0L
            return if (sinceNotify >= POST_NOTIFY_BURST_MS || elapsedMs >= MAX_SYNC_MS) {
                WakeSyncAction.FINISH_SILENT
            } else {
                WakeSyncAction.CONTINUE
            }
        }
        val eoseSatisfied = if (inboxRequired) inboxEoseSeen else eoseSeen
        if (eoseSatisfied && elapsedMs >= EOSE_GRACE_MS) {
            return WakeSyncAction.FINISH_SILENT
        }
        if (elapsedMs >= MAX_SYNC_MS) {
            return WakeSyncAction.SHOW_FALLBACK
        }
        return WakeSyncAction.CONTINUE
    }
}

/**
 * Cosa fare quando arriva una sveglia push (Google o UnifiedPush). La sveglia
 * non dice niente: ne' chi scrive ne' cosa.
 *
 * - Per un MESSAGGIO normale (`isCall == false`): scarica e decifra direttamente
 *   dentro la finestra concessa dal servizio push (FCM / UnifiedPush), con un
 *   breve `PARTIAL_WAKE_LOCK` — SENZA avviare `NostrWebSocketService` in primo
 *   piano, quindi senza mai mostrare la notifica persistente "Flectos attivo" e
 *   senza urtare le restrizioni Android 14–16 sui foreground service `dataSync`.
 * - Per una CHIAMATA (`isCall == true`): avvia la finestra breve del servizio
 *   per tenere vivo WebRTC fino a 60s mentre squilla.
 * - Se il DB e' bloccato dalla biometrica (o i relay non rispondono entro il
 *   timeout), mostra la notifica generica "Hai nuovi messaggi".
 */
@Singleton
class PushWakeHandler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: PushSettings,
    private val keyManager: KeyManager,
    private val appState: AppStateTracker,
    private val dbOpener: BackgroundDbOpener,
    private val notificationHelper: NotificationHelper,
    private val callNotifier: CallNotifier,
    private val callRinger: CallRinger,
    private val callSettings: CallSettingsRepository,
    private val callManager: CallManager,
    private val relaySession: RelaySession,
    private val wsClient: NostrWebSocketClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wakeMutex = Mutex()
    private val lastFallbackRingAtMs = AtomicLong(0L)

    suspend fun onWake(isCall: Boolean) {
        if (!keyManager.hasKeys()) return
        // Sveglia arrivata dopo che l'utente ha cambiato idea: la registrazione
        // vecchia si toglie dal server al prossimo sync, intanto si ignora.
        if (settings.mode.value == PushMode.OFF) return
        // App aperta: i relay sono gia' collegati, la UI ha gia' tutto.
        if (appState.isForeground) return
        if (isCall && !callSettings.current().callsEnabled) return

        wakeMutex.withLock {
            if (appState.isForeground) return
            if (!dbOpener.openIfAllowed()) {
                Log.d(TAG, "sveglia con database chiuso (isCall=$isCall): notifica di risveglio")
                if (isCall) triggerLockedIncomingFallback("db_locked") else notificationHelper.showWakeNotification()
                return
            }

            if (isCall) {
                relaySession.wakeForPush()
                val fgsStarted = NostrWebSocketService.wake(context, isCall = true)
                waitForCallInPlace(fgsStarted)
                return
            }

            syncMessageInPlace()
        }
    }

    private fun triggerLockedIncomingFallback(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (!PushWakePolicy.isFallbackRingAllowed(now, lastFallbackRingAtMs.get())) {
            wsClient.logRelay("call-wake", "call wake $reason -> fallback ring suppressed (cooldown)")
            return
        }
        lastFallbackRingAtMs.set(now)
        wsClient.logRelay("call-wake", "call wake $reason -> fallback ring")
        callNotifier.showLockedIncomingCall()
        callRinger.startIncoming(
            maxDurationMs = CallRinger.LOCKED_FALLBACK_MAX_RING_MS,
            isLockedFallback = true,
        )
    }

    /**
     * Tiene acceso il processore con un breve wake-lock dentro la finestra del
     * servizio push anche quando `startForegroundService()` sembra essere partito
     * (su Android 14-16 `startForeground()` puo' fallire dopo, e su MIUI la CPU
     * puo' andare in sospensione prima che arrivino WebSocket + AUTH + 21059).
     */
    private suspend fun waitForCallInPlace(fgsStarted: Boolean) {
        val wakeLock = runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flectos:push_call_wake")
                ?.apply {
                    setReferenceCounted(false)
                    acquire(CALL_WAKE_SYNC_MS + 3_000L)
                }
        }.getOrNull()
        wsClient.logRelay("call-wake", "call wake start fgsStarted=$fgsStarted")
        try {
            val startMs = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - startMs < CALL_WAKE_SYNC_MS) {
                if (appState.isForeground) return
                val st = callManager.state.value.status
                if (st != CallSession.State.IDLE && st != CallSession.State.ENDED) {
                    val elapsed = SystemClock.elapsedRealtime() - startMs
                    Log.d(TAG, "chiamata in arrivo agganciata in ${elapsed}ms (fgsStarted=$fgsStarted)")
                    wsClient.logRelay("call-wake", "call latched in ${elapsed}ms")
                    return
                }
                delay(POLL_STEP_MS)
            }
            triggerLockedIncomingFallback("timeout_${CALL_WAKE_SYNC_MS}ms")
        } finally {
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
        }
    }

    private suspend fun syncMessageInPlace() {
        val wakeLock = runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flectos:push_wake")
                ?.apply { acquire(PushWakePolicy.MAX_SYNC_MS + 3_000L) }
        }.getOrNull()

        val eoseSeen = AtomicBoolean(false)
        val inboxEoseSeen = AtomicBoolean(false)
        val eoseJob = scope.launch {
            wsClient.subEvents.collect { ev ->
                if (ev is NostrWebSocketClient.SubEvent.Eose && ev.subId.startsWith("dm-inbox-")) {
                    eoseSeen.set(true)
                    if (ev.relayUrl in wsClient.activeExtraRelays()) {
                        inboxEoseSeen.set(true)
                    }
                }
            }
        }

        try {
            val notifiedBefore = notificationHelper.messageNotificationCount
            if (!relaySession.wakeForPush()) {
                notificationHelper.showWakeNotification()
                return
            }

            val startMs = SystemClock.elapsedRealtime()
            var firstNotifiedElapsed: Long? = null
            while (true) {
                if (appState.isForeground) return
                // UnifiedPush arriva sempre con isCall=false (payload Web Push vuoto):
                // se durante la finestra di sync entra una chiamata (21059), promuove
                // subito a sveglia chiamata cosi' il processo non viene congelato a
                // meta' squillo e non compare il fallback "Hai nuovi messaggi".
                val callSt = callManager.state.value.status
                if (callSt != CallSession.State.IDLE && callSt != CallSession.State.ENDED) {
                    Log.d(TAG, "chiamata entrata durante sveglia push: promuovo finestra chiamata")
                    NostrWebSocketService.wake(context, isCall = true)
                    return
                }
                val elapsed = SystemClock.elapsedRealtime() - startMs
                val notified = notificationHelper.messageNotificationCount > notifiedBefore
                if (notified && firstNotifiedElapsed == null) {
                    firstNotifiedElapsed = elapsed
                }
                val inboxRequired = wsClient.activeExtraRelays().isNotEmpty()
                when (
                    PushWakePolicy.evaluate(
                        elapsedMs = elapsed,
                        notified = notified,
                        notifiedElapsedMs = firstNotifiedElapsed,
                        eoseSeen = eoseSeen.get(),
                        inboxRequired = inboxRequired,
                        inboxEoseSeen = inboxEoseSeen.get(),
                    )
                ) {
                    WakeSyncAction.CONTINUE -> delay(POLL_STEP_MS)
                    WakeSyncAction.FINISH_SILENT -> {
                        Log.d(
                            TAG,
                            "push wake completed in ${elapsed}ms (notified=$notified, eose=${eoseSeen.get()}, inboxEose=${inboxEoseSeen.get()}, inboxReq=$inboxRequired)",
                        )
                        return
                    }
                    WakeSyncAction.SHOW_FALLBACK -> {
                        Log.d(TAG, "sveglia push senza EOSE entro ${elapsed}ms: notifica generica di fallback")
                        notificationHelper.showWakeNotification()
                        return
                    }
                }
            }
        } finally {
            eoseJob.cancel()
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
        }
    }

    private companion object {
        const val TAG = "PushWake"
        const val POLL_STEP_MS = 250L
        const val CALL_WAKE_SYNC_MS = 15_000L
    }
}
