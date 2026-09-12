package com.flectos.data.repository

import android.util.Log
import com.flectos.data.local.RelayRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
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

    // Chi sta aspettando di conoscere il proprio 10050 prima di ripubblicarlo.
    // Vedi awaitKnownDmRelays: senza, una pubblicazione che parte prima che il
    // 10050 sia arrivato fonderebbe con un insieme vuoto, cioè sostituirebbe.
    private val ownListWaiters = java.util.concurrent.CopyOnWriteArrayList<CompletableDeferred<Unit>>()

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

    /**
     * Accende l'inbox.
     *
     * `perVolontaDellUtente` distingue le due chiamate che prima erano
     * indistinguibili: l'utente che accende lo switch (o compra il piano), e la
     * riconciliazione automatica dell'avvio. Solo la prima cancella l'opt-out;
     * la seconda si ferma se l'utente aveva spento, invece di scavalcarlo.
     */
    suspend fun activate(perVolontaDellUtente: Boolean = true) {
        val pub = keyManager.getPublicKeyHex() ?: return
        if (!perVolontaDellUtente && relayRepository.inboxOptOut(pub).first()) {
            Log.d(TAG, "Inbox spenta dall'utente: la riconciliazione NON la riaccende")
            return
        }
        if (perVolontaDellUtente) relayRepository.setInboxOptOut(pub, false)
        relayRepository.setInboxEnabled(pub, true)
        publishDmRelayList(includeInbox = true)
    }

    suspend fun deactivate() {
        val pub = keyManager.getPublicKeyHex() ?: return
        // L'opt-out PRIMA di tutto il resto: se qualcosa piu' sotto fallisce
        // (rete assente al momento di ripubblicare il 10050), la volontà
        // dell'utente resta comunque registrata e nessuna riconciliazione la
        // scavalca al prossimo avvio.
        relayRepository.setInboxOptOut(pub, true)
        relayRepository.setInboxEnabled(pub, false)
        // Ripubblica senza inbox: i mittenti smettono di recapitare lì.
        publishDmRelayList(includeInbox = false)
    }

    /**
     * Idratazione dello stato inbox al login, dal PROPRIO kind:10050 sui relay.
     *
     * SECONDA rete, non la principale: la fonte autorevole è l'entitlement, già
     * interrogato all'avvio da ConversationViewModel.reconcileInbox(), che sa anche
     * degli abbonamenti scaduti — cosa che il 10050 non può sapere. Questa via
     * interviene quando quella fallisce: offline, server giù, bunker NIP-46 non
     * raggiungibile. Non richiede firme (il 10050 è pubblico), quindi funziona
     * identica per chiave locale, Amber e NIP-46.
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
     * Applica un kind:10050 PROPRIO allo stato locale. Può solo ACCENDERE l'inbox,
     * mai spegnerla.
     *
     * L'asimmetria è deliberata, e nasce da un bug reale: la prima versione trattava
     * il 10050 come autorevole in entrambe le direzioni. Ma `appliedAt` riparte da 0
     * a ogni avvio del processo, quindi il PRIMO 10050 ricevuto vince — e i relay
     * servono copie stantie di un replaceable. Bastava un relay con una versione
     * anteriore all'attivazione perché l'inbox venisse spenta, rimossa dal set e
     * disconnessa, un secondo dopo essere stata aggiunta.
     *
     * I due errori non costano uguale: lasciarla accesa a torto significa un relay
     * inerte in lista (il server rifiuta comunque le scritture di chi non ha il
     * piano); spegnerla a torto rompe in silenzio consegna dei messaggi e push. Con
     * rischi asimmetrici, la decisione va presa in una direzione sola.
     *
     * Spegnere resta compito di chi ha l'informazione giusta: il toggle in
     * Impostazioni e il controllo entitlement (refreshInboxPlan), che sa anche degli
     * abbonamenti scaduti — cosa che il 10050 non può sapere.
     */
    private suspend fun applyOwnDmRelayList(event: NostrEvent) {
        val pub = keyManager.getPublicKeyHex() ?: return
        // Il 10050 è arrivato: la REQ di riconciliazione ha finito il suo lavoro.
        // Va chiuso PRIMA del test su createdAt, altrimenti un 10050 vecchio (che
        // esce dal ramo sotto) lascerebbe la sub aperta fino al timeout.
        closeReconcileSub()
        // Replaceable: ignora una versione non più recente di quella già applicata.
        // La soglia sta anche su disco, così sopravvive al riavvio del processo: senza,
        // ripartirebbe da 0 e il primo evento ricevuto vincerebbe anche se anteriore
        // all'ultima scelta dell'utente. Nessun CAS: qui ci arriva un solo collector
        // (l'onEach in init), quindi le chiamate sono già serializzate.
        val threshold = maxOf(appliedAt.get(), relayRepository.inboxDmRelayListAt(pub))
        if (event.createdAt <= threshold) return
        appliedAt.set(event.createdAt)
        relayRepository.setInboxDmRelayListAt(pub, event.createdAt)
        // Memorizza i relay dichiarati: alla prossima pubblicazione andranno fusi con
        // i nostri, o cancelleremmo quelli aggiunti da un altro client (vedi
        // publishDmRelayList).
        val declared = event.tags
            .filter { it.size >= 2 && it[0] == "relay" && it[1].startsWith("wss://") }
            .map { it[1] }
            .toSet()
        if (declared.isNotEmpty()) relayRepository.setKnownDmRelays(pub, declared)
        // Sveglia chi sta aspettando di conoscere il 10050 prima di ripubblicarlo.
        ownListWaiters.forEach { it.complete(Unit) }
        val host = relayRepository.inboxHost.first()
        val mine = RelayRepository.inboxRelayUrl(host, pub)
        val listed = event.tags.any { it.size >= 2 && it[0] == "relay" && it[1].equals(mine, ignoreCase = true) }
        if (!listed) {
            Log.d(TAG, "kind:10050 senza inbox: lascio lo stato invariato (può essere una copia stantia)")
            wsClient.logRelay(mine, "idratazione: 10050 senza inbox → stato invariato")
            return
        }
        if (relayRepository.inboxEnabled(pub).first()) return
        // L'utente l'ha spenta di proposito: un 10050 che elenca ancora l'inbox
        // NON è una prova che la voglia. È anzi il caso normale subito dopo lo
        // spegnimento, perché i relay servono copie stantie della replaceable —
        // e riaccendere qui rendeva lo spegnimento inutile.
        if (relayRepository.inboxOptOut(pub).first()) {
            Log.d(TAG, "10050 elenca l'inbox ma l'utente l'ha spenta: NON la riaccendo")
            wsClient.logRelay(mine, "idratazione: inbox spenta dall'utente → ignoro")
            return
        }
        Log.d(TAG, "Idratazione dal proprio kind:10050: inbox ATTIVA")
        wsClient.logRelay(mine, "idratazione: 10050 elenca l'inbox → ATTIVATA")
        relayRepository.setInboxEnabled(pub, true)
    }

    /**
     * Relay dell'ultimo 10050 proprio, aspettando che arrivi se non lo conosciamo.
     *
     * Serve perché reconcileInbox() (ConversationViewModel) chiama activate() a OGNI
     * avvio quando l'entitlement è attivo, e activate() ripubblica il 10050: quella
     * pubblicazione corre contro la REQ che sta recuperando il 10050 esistente. Se
     * vince la pubblicazione, la fusione lavora su un insieme vuoto — cioè
     * SOSTITUISCE, ed è esattamente il bug che la fusione doveva impedire.
     *
     * Attesa breve e con timeout: se il 10050 non arriva (o non è mai esistito) si
     * pubblica comunque con quello che si sa, senza bloccare l'attivazione.
     */
    private suspend fun awaitKnownDmRelays(pub: String): Set<String> {
        relayRepository.knownDmRelays(pub).let { if (it.isNotEmpty()) return it }
        val waiter = CompletableDeferred<Unit>()
        ownListWaiters.add(waiter)
        try {
            reconcileFromOwnDmRelayList() // assicura che una REQ sia in volo
            withTimeoutOrNull(KNOWN_DM_RELAYS_WAIT_MS) { waiter.await() }
        } finally {
            ownListWaiters.remove(waiter)
        }
        return relayRepository.knownDmRelays(pub)
    }

    /**
     * kind:10050 = relay utente (+ inbox se richiesto), come tag ["relay", url].
     *
     * FONDE con i relay dell'ultimo 10050 osservato invece di sostituirli. La lista
     * relay è locale a ogni dispositivo e non viene sincronizzata: l'app e il sito ne
     * hanno di diverse. Riscrivendo il 10050 con la sola lista locale, attivare
     * l'inbox da qui cancellava i relay aggiunti sul sito, e chi scrive smetteva di
     * recapitare lì — senza alcun errore visibile.
     *
     * L'unione favorisce la consegna sulla precisione: un relay di troppo costa una
     * connessione, uno mancante costa messaggi. Rimuovere un relay resta possibile
     * dalle impostazioni del client che lo ha aggiunto.
     */
    private suspend fun publishDmRelayList(includeInbox: Boolean) {
        val pub = keyManager.getPublicKeyHex() ?: return
        val set = LinkedHashSet(relayRepository.relays.first())
        set.addAll(awaitKnownDmRelays(pub))
        val mine = inboxUrl()
        // L'inbox va gestita esplicitamente in ENTRAMBE le direzioni: la fusione
        // potrebbe reintrodurla da un 10050 precedente proprio mentre l'utente la sta
        // disattivando.
        if (mine != null) {
            set.remove(mine)
            if (includeInbox) set.add(mine)
        }
        // Cap sulla lista pubblicata, ma l'inbox non si tocca mai: è la stessa
        // trappola già vista lato lettura (DmRelayRepository).
        val capped = LinkedHashSet<String>()
        if (includeInbox && mine != null) capped.add(mine)
        for (url in set) {
            if (capped.size >= MAX_PUBLISHED_DM_RELAYS) break
            capped.add(url)
        }
        val tags = capped.map { listOf("relay", it) }
        val event = nip17.signEventAny(10050, "", tags)
        // Ricordiamo il created_at appena pubblicato: l'evento tornerà indietro dai
        // relay e verrebbe riapplicato da applyOwnDmRelayList — inutile, ma peggio,
        // se una REQ in volo consegnasse subito dopo un 10050 PRECEDENTE, quello
        // vincerebbe. Fissando qui la soglia, gli eventi più vecchi sono scartati.
        // Anche su disco: è ciò che impedisce a una copia stantia servita da un relay
        // di riaccendere l'inbox dopo che l'utente l'ha spenta e l'app è ripartita.
        appliedAt.set(maxOf(appliedAt.get(), event.createdAt))
        relayRepository.setInboxDmRelayListAt(pub, event.createdAt)
        // Quello appena pubblicato è ora l'ultimo 10050 noto: senza aggiornarlo qui,
        // una disattivazione seguita da una riattivazione rileggerebbe la vecchia
        // lista e reintrodurrebbe l'inbox che l'utente aveva appena tolto.
        relayRepository.setKnownDmRelays(pub, capped)
        wsClient.publish(event)
    }

    private companion object {
        // Tetto massimo della REQ di riconciliazione (di norma chiude molto prima,
        // appena il 10050 arriva). Generoso di proposito: non blocca nulla e non c'è
        // fretta, mentre chiudere troppo presto su una rete mobile lenta
        // significherebbe non idratare affatto.
        const val RECONCILE_TIMEOUT_MS = 60_000L

        // Tetto ai relay dichiarati nel kind:10050. La fusione con quanto pubblicato
        // da altri client può far crescere la lista; oltre un certo punto ogni
        // mittente paga connessioni in più a ogni invio. L'inbox rientra nel
        // conteggio, ma viene inserita per PRIMA: così il taglio non può mai
        // toccarla, che è l'unica garanzia che serve.
        const val MAX_PUBLISHED_DM_RELAYS = 8

        // Quanto aspettare il proprio 10050 prima di ripubblicarlo. Corto: se il
        // 10050 non esiste ancora (account nuovo) questo tempo è speso a vuoto a
        // ogni attivazione, e l'attivazione non deve sembrare bloccata.
        const val KNOWN_DM_RELAYS_WAIT_MS = 4_000L
    }
}
