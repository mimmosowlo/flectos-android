package com.flectos.data.repository

import android.util.Log
import com.flectos.data.local.RelayRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "InboxRepo"

/**
 * Fase 4 — Inbox relay personale (NIP-17 / kind:10050).
 *
 * L'inbox è un relay per-pubkey (`<host>/<pubkeyHex>`) paid-only, con gating lato
 * server. Qui gestiamo solo il lato client:
 *  - attivazione/disattivazione persistite in [RelayRepository] (il service le legge
 *    e (dis)connette il relay via combine → updateRelays, senza riavvio);
 *  - pubblicazione della DM relay list (kind:10050) che indica ai mittenti DOVE
 *    recapitare i gift wrap;
 *  - idratazione dello stato al login (vedi reconcileFromOwnDmRelayList).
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // created_at del 10050 più recente già applicato. kind:10050 è replaceable e i
    // relay lenti possono consegnare una versione VECCHIA dopo una nuova: senza
    // questo guardiano, un 10050 antecedente all'attivazione spegnerebbe l'inbox.
    private val appliedAt = AtomicLong(0)

    // subId della REQ di riconciliazione in volo, per poterla chiudere appena il
    // 10050 arriva invece di aspettare il timeout.
    private val pendingSubId = AtomicReference<String?>(null)

    init {
        // Ascolto passivo del PROPRIO kind:10050, da qualunque subscription arrivi.
        // Necessario, non ridondante rispetto alla REQ di reconcile: `seenIds` in
        // NostrWebSocketClient lascia passare ogni event.id UNA SOLA volta, quindi
        // se il nostro 10050 è già transitato (es. per la discovery di un altro
        // client) una REQ successiva non lo ri-emetterebbe mai.
        wsClient.events
            .filter { it.kind == 10050 && it.pubkey.equals(keyManager.getPublicKeyHex(), ignoreCase = true) }
            .onEach { applyOwnDmRelayList(it) }
            .launchIn(scope)
    }

    /** URL dell'inbox per l'identità corrente, o null se nessuna pubkey. */
    suspend fun inboxUrl(): String? {
        val pub = keyManager.getPublicKeyHex() ?: return null
        val host = relayRepository.inboxHost.first()
        return RelayRepository.inboxRelayUrl(host, pub)
    }

    suspend fun activate() {
        val pub = keyManager.getPublicKeyHex() ?: return
        relayRepository.setInboxEnabled(pub, true)
        publishDmRelayList(includeInbox = true)
    }

    suspend fun deactivate() {
        val pub = keyManager.getPublicKeyHex() ?: return
        relayRepository.setInboxEnabled(pub, false)
        // Ripubblica senza inbox: i mittenti smettono di recapitare lì.
        publishDmRelayList(includeInbox = false)
    }

    /**
     * Idratazione dello stato inbox al login, dal PROPRIO kind:10050 sui relay.
     *
     * Perché non dall'entitlement come fa il web (reconcileInboxMembership): quella
     * strada costa una firma NIP-98 (kind:27235) a ogni avvio, e il kind:27235 NON è
     * fra i permessi pre-approvati in AmberSignerUtil.buildGetPublicKeyIntent → un
     * utente Amber si vedrebbe la modale del signer all'apertura dell'app. Il 10050
     * invece è pubblico: nessuna firma, stesso comportamento per chiave locale,
     * Amber e NIP-46. L'entitlement resta la fonte autorevole in Impostazioni, dove
     * il prompt è conseguenza di un gesto esplicito dell'utente (refreshInboxPlan).
     *
     * Il 10050 è anche la fonte che i MITTENTI usano per decidere dove recapitare i
     * gift wrap: idratando da lì, la vista del client coincide con il routing reale.
     *
     * Non blocca e non lancia: fire-and-forget. Se il 10050 non arriva (relay
     * irraggiungibili) NON tocca lo stato — un errore di rete non deve spegnere
     * l'inbox di chi ce l'ha.
     */
    fun reconcileFromOwnDmRelayList() {
        val pub = keyManager.getPublicKeyHex() ?: return
        scope.launch {
            runCatching { relayRepository.pruneLegacyInboxFlag() }
            // subId casuale: non deve contenere la pubkey (identificatore linkabile
            // nei log dei relay), coerente con DmRelayRepository.
            val subId = "own-dmrelay-" + UUID.randomUUID().toString().take(12).replace("-", "")
            pendingSubId.set(subId)
            wsClient.subscribe(subId, mapOf(
                "kinds" to listOf(10050),
                "authors" to listOf(pub),
                "limit" to 1,
            ))
            // La risposta la applica l'ascolto passivo in init, che chiude la REQ non
            // appena arriva. Questo è solo il tetto massimo: la sub viene emessa a
            // ogni onOpen (vedi NostrWebSocketClient.subscribe), quindi va tenuta
            // aperta finché i relay non hanno finito di connettersi — a freddo, su
            // rete mobile, può volerci parecchio più di qualche secondo.
            delay(RECONCILE_TIMEOUT_MS)
            if (pendingSubId.compareAndSet(subId, null)) wsClient.unsubscribe(subId)
        }
    }

    /** Chiude la REQ di riconciliazione appena ha dato il suo frutto. */
    private fun closeReconcileSub() {
        pendingSubId.getAndSet(null)?.let { wsClient.unsubscribe(it) }
    }

    /**
     * Applica un kind:10050 PROPRIO allo stato locale: l'inbox è attiva se e solo se
     * compare fra i suoi tag `relay`. È autorevole in ENTRAMBE le direzioni — se il
     * 10050 non la elenca, i mittenti non ci recapitano nulla, quindi tenerla accesa
     * in locale mostrerebbe un relay che non serve a niente.
     */
    private suspend fun applyOwnDmRelayList(event: NostrEvent) {
        val pub = keyManager.getPublicKeyHex() ?: return
        // Il 10050 è arrivato: la REQ di riconciliazione ha finito il suo lavoro.
        // Va chiuso PRIMA del test su createdAt, altrimenti un 10050 vecchio (che
        // esce dal ramo sotto) lascerebbe la sub aperta fino al timeout.
        closeReconcileSub()
        // Replaceable: ignora una versione non più recente di quella già applicata.
        while (true) {
            val prev = appliedAt.get()
            if (event.createdAt <= prev) return
            if (appliedAt.compareAndSet(prev, event.createdAt)) break
        }
        val host = relayRepository.inboxHost.first()
        val mine = RelayRepository.inboxRelayUrl(host, pub)
        val listed = event.tags.any { it.size >= 2 && it[0] == "relay" && it[1].equals(mine, ignoreCase = true) }
        val current = relayRepository.inboxEnabled(pub).first()
        if (listed == current) return
        Log.d(TAG, "Idratazione dal proprio kind:10050: inbox ${if (listed) "ATTIVA" else "non attiva"}")
        relayRepository.setInboxEnabled(pub, listed)
    }

    /** kind:10050 = relay utente (+ inbox se richiesto), come tag ["relay", url]. */
    private suspend fun publishDmRelayList(includeInbox: Boolean) {
        keyManager.getPublicKeyHex() ?: return
        val set = LinkedHashSet(relayRepository.relays.first())
        if (includeInbox) inboxUrl()?.let { set.add(it) }
        val tags = set.map { listOf("relay", it) }
        val event = nip17.signEventAny(10050, "", tags)
        // Ricordiamo il created_at appena pubblicato: l'evento tornerà indietro dai
        // relay e verrebbe riapplicato da applyOwnDmRelayList — inutile, ma peggio,
        // se una REQ in volo consegnasse subito dopo un 10050 PRECEDENTE, quello
        // vincerebbe. Fissando qui la soglia, gli eventi più vecchi sono scartati.
        appliedAt.set(maxOf(appliedAt.get(), event.createdAt))
        wsClient.publish(event)
    }

    private companion object {
        // Tetto massimo della REQ di riconciliazione (di norma chiude molto prima,
        // appena il 10050 arriva). Generoso di proposito: non blocca nulla e non c'è
        // fretta, mentre chiudere troppo presto su una rete mobile lenta
        // significherebbe non idratare affatto.
        const val RECONCILE_TIMEOUT_MS = 60_000L
    }
}
