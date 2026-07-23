package com.flectos.data.repository

import com.flectos.data.local.RelayRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fase 4 — Inbox relay personale (NIP-17 / kind:10050).
 *
 * L'inbox è un relay per-pubkey (`<host>/<pubkeyHex>`) paid-only, con gating lato
 * server. Qui gestiamo solo il lato client:
 *  - attivazione/disattivazione persistite in [RelayRepository] (il service le legge
 *    e (dis)connette il relay via combine → updateRelays, senza riavvio);
 *  - pubblicazione della DM relay list (kind:10050) che indica ai mittenti DOVE
 *    recapitare i gift wrap.
 *
 * SICUREZZA/CORRETTEZZA: il 10050 elenca SEMPRE i relay normali dell'utente PIÙ
 * l'inbox (mai l'inbox da solo). Così, se l'inbox non consegna (es. piano non
 * attivo), i DM arrivano comunque dai relay normali: nessuna perdita.
 *
 * La RICEZIONE non richiede codice qui: la subscription gift-wrap (kind:1059
 * #p=self) è già inviata a ogni relay del set e NIP-42 AUTH è gestita globalmente.
 */
@Singleton
class InboxRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val relayRepository: RelayRepository,
) {
    /** URL dell'inbox per l'identità corrente, o null se nessuna pubkey. */
    suspend fun inboxUrl(): String? {
        val pub = keyManager.getPublicKeyHex() ?: return null
        val host = relayRepository.inboxHost.first()
        return RelayRepository.inboxRelayUrl(host, pub)
    }

    suspend fun activate() {
        relayRepository.setInboxEnabled(true)
        publishDmRelayList(includeInbox = true)
    }

    suspend fun deactivate() {
        relayRepository.setInboxEnabled(false)
        // Ripubblica senza inbox: i mittenti smettono di recapitare lì.
        publishDmRelayList(includeInbox = false)
    }

    /** kind:10050 = relay utente (+ inbox se richiesto), come tag ["relay", url]. */
    private suspend fun publishDmRelayList(includeInbox: Boolean) {
        keyManager.getPublicKeyHex() ?: return
        val set = LinkedHashSet(relayRepository.relays.first())
        if (includeInbox) inboxUrl()?.let { set.add(it) }
        val tags = set.map { listOf("relay", it) }
        val event = nip17.signEventAny(10050, "", tags)
        wsClient.publish(event)
    }
}
