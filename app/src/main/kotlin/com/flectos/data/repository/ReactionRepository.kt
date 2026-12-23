package com.flectos.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reazioni (NIP-25 kind:7) in-memory, NON persistite: si ricostruiscono dai gift wrap
 * ri-sincronizzati dai relay (durata best-effort, accettabile per un'emoji). Parità col
 * web (reactionStore). Chiave = rumorId del messaggio target; per ogni messaggio l'ultima
 * reazione per autore. Ordinamento per created_at REALE del rumor: i gift wrap arrivano
 * fuori ordine, quindi si applica solo se ts >= a quello registrato (evita che una
 * reazione vecchia sovrascriva quella nuova quando l'autore la cambia).
 */
@Singleton
class ReactionRepository @Inject constructor() {

    data class Entry(val emoji: String, val ts: Long)

    // rumorId -> (senderPubkey -> Entry)
    private val _reactions = MutableStateFlow<Map<String, Map<String, Entry>>>(emptyMap())
    val reactions: StateFlow<Map<String, Map<String, Entry>>> = _reactions.asStateFlow()

    fun setReaction(rumorId: String, sender: String, emoji: String, ts: Long) {
        _reactions.update { current ->
            val forRumor = current[rumorId] ?: emptyMap()
            val prev = forRumor[sender]
            if (prev != null && ts < prev.ts) return@update current
            if (prev != null && prev.emoji == emoji && prev.ts == ts) return@update current
            current + (rumorId to (forRumor + (sender to Entry(emoji, ts))))
        }
    }

    fun reset() {
        _reactions.value = emptyMap()
    }
}
