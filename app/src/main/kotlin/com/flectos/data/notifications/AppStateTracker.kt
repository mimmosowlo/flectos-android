package com.flectos.data.notifications

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stato runtime condiviso dell'app, usato per decidere quando mostrare una notifica.
 *
 * - isForeground: true quando una Activity è visibile (ProcessLifecycleOwner).
 * - activeChat:   pubkey della conversazione attualmente aperta, o null.
 * - isAppLocked:  true quando il blocco biometrico UI è attivo.
 * - backgroundedAtElapsedMs: timestamp monotonic dell'ultima uscita in background.
 *
 * Regola notifiche (equivalente Android del guard Web `!document.hasFocus()`):
 * NON notificare se l'app è in foreground E la chat aperta è quella del messaggio.
 * In tutti gli altri casi (app chiusa/in background, oppure altra chat aperta) si notifica.
 */
@Singleton
class AppStateTracker @Inject constructor() {

    companion object {
        const val DEFAULT_LOCK_AFTER_BG_MS = 5 * 60 * 1000L
    }

    private val foreground = AtomicBoolean(false)
    private val active = AtomicReference<String?>(null)
    private val locked = AtomicBoolean(false)
    private val backgroundedAt = AtomicLong(0L)

    var isForeground: Boolean
        get() = foreground.get()
        set(value) { foreground.set(value) }

    var activeChat: String?
        get() = active.get()
        set(value) { active.set(value) }

    var isAppLocked: Boolean
        get() = locked.get()
        set(value) { locked.set(value) }

    var backgroundedAtElapsedMs: Long
        get() = backgroundedAt.get()
        set(value) { backgroundedAt.set(value) }

    /**
     * True se la sessione va considerata bloccata per azioni rapide / wake push:
     * blocco già attivo oppure timeout in background scaduto con biometrica abilitata.
     */
    fun isEffectivelyLocked(
        biometricEnabled: Boolean,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        timeoutMs: Long = DEFAULT_LOCK_AFTER_BG_MS,
    ): Boolean {
        if (!biometricEnabled) return false
        if (isAppLocked) return true
        val since = backgroundedAtElapsedMs
        return since > 0L && nowElapsedMs - since >= timeoutMs
    }

    /** True se va mostrata una notifica per un messaggio della conversazione [conversationId]. */
    fun shouldNotify(conversationId: String): Boolean {
        // Se l'app è in primo piano e l'utente è proprio in quella chat, niente notifica.
        if (isForeground && activeChat == conversationId) return false
        return true
    }
}
