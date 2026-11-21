package com.flectos.ui.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Contatto arrivato da fuori (link `nostr:`, Condividi da un'altra app, QR):
 * il testo da mettere nel campo "Nuova chat", gia' validato da
 * ContactInputParser e nella forma che l'utente riconosce.
 *
 * Un contenitore e non un parametro passato di schermata in schermata: lo
 * scrive MainActivity, la navigazione riporta alla home, la lista
 * conversazioni apre il dialog e lo svuota. Resta in attesa finche' l'utente
 * non ha fatto l'accesso e sbloccato l'app.
 *
 * Non avvia mai niente da solo: riempie il campo, e l'utente conferma.
 */
object IncomingContact {
    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending

    fun offer(text: String) { _pending.value = text }
    fun consume(): String? = _pending.value.also { _pending.value = null }
}
