package com.flectos.data.notifications

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stato runtime condiviso dell'app, usato per decidere quando mostrare una notifica.
 *
 * - isForeground: true quando una Activity è visibile (ProcessLifecycleOwner).
 * - activeChat:   pubkey della conversazione attualmente aperta, o null.
 *
 * Regola notifiche (equivalente Android del guard Web `!document.hasFocus()`):
 * NON notificare se l'app è in foreground E la chat aperta è quella del messaggio.
 * In tutti gli altri casi (app chiusa/in background, oppure altra chat aperta) si notifica.
 */
@Singleton
class AppStateTracker @Inject constructor() {

    private val foreground = AtomicBoolean(false)
    private val active = AtomicReference<String?>(null)

    var isForeground: Boolean
        get() = foreground.get()
        set(value) { foreground.set(value) }

    var activeChat: String?
        get() = active.get()
        set(value) { active.set(value) }

    /** True se va mostrata una notifica per un messaggio della conversazione [conversationId]. */
    fun shouldNotify(conversationId: String): Boolean {
        // Se l'app è in primo piano e l'utente è proprio in quella chat, niente notifica.
        if (isForeground && activeChat == conversationId) return false
        return true
    }
}
