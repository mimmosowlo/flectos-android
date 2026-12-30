package com.flectos.data.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Esito della pubblicazione su UN relay. */
data class RelayOutcome(
    val relay: String,
    val ok: Boolean,
    /** Motivo del rifiuto così com'è arrivato dal relay. Solo se !ok. */
    val reason: String? = null,
)

data class DeliveryTrace(
    /** Relay che hanno risposto alla pubblicazione, con l'esito. */
    val sent: List<RelayOutcome> = emptyList(),
    /** Relay da cui l'evento è ARRIVATO. */
    val seen: List<String> = emptyList(),
    /** DM-relay del destinatario trovati dalla discovery, e com'è andata. */
    val discovery: List<String>? = null,
    val discoverySource: String? = null,
    val at: Long = System.currentTimeMillis(),
)

private const val CAP = 300
private const val MAX_ALIASES = CAP * 2

/**
 * Dove è passato ogni messaggio: su quali relay è stato pubblicato e con che esito,
 * e da quali è arrivato.
 *
 * Nasce dalla stessa esigenza della diagnostica dei relay: quando qualcosa non
 * arriva, senza questo dato "il relay ha rifiutato" e "non ci abbiamo nemmeno
 * provato" sono indistinguibili — e la diagnosi si riduce a indovinare. Sul client
 * web lo stesso pannello ha risolto in un test un bug su cui si erano già sbagliate
 * tre ipotesi.
 *
 * Solo in memoria e cappato: è diagnostica, non contenuto. Si perde alla chiusura
 * dell'app, e va bene così — non aggiunge nulla da proteggere sul disco, che pure
 * sarebbe cifrato.
 */
@Singleton
class DeliveryTraceStore @Inject constructor() {

    private val _traces = MutableStateFlow<Map<String, DeliveryTrace>>(emptyMap())
    val traces: StateFlow<Map<String, DeliveryTrace>> = _traces.asStateFlow()

    /**
     * id mostrato in chat → id dell'evento davvero pubblicato verso il destinatario.
     * È un PUNTATORE risolto in lettura, non una copia: la traccia si popola quando i
     * relay rispondono, cioè dopo che l'alias è stato registrato.
     */
    private val aliases = LinkedHashMap<String, String>()

    @Synchronized
    private fun update(id: String, transform: (DeliveryTrace) -> DeliveryTrace) {
        val current = _traces.value
        val next = HashMap(current)
        next[id] = transform(current[id] ?: DeliveryTrace()).copy(at = System.currentTimeMillis())
        _traces.value = if (next.size <= CAP) next else {
            // Oltre il tetto si buttano le più vecchie invece di crescere all'infinito.
            HashMap(next.entries.sortedByDescending { it.value.at }.take(CAP).associate { it.key to it.value })
        }
    }

    /**
     * Esito su un relay. UNIONE per relay, non sostituzione: lo stesso evento viene
     * pubblicato in due riprese — prima sui relay noti, poi su quelli scoperti dopo
     * (tipicamente l'inbox del destinatario) — e sostituendo si vedrebbe solo la
     * seconda.
     */
    fun recordOutcome(eventId: String, relay: String, ok: Boolean, reason: String? = null) =
        update(eventId) { t ->
            val byRelay = LinkedHashMap(t.sent.associateBy { it.relay })
            byRelay[relay] = RelayOutcome(relay, ok, reason)
            t.copy(sent = byRelay.values.toList())
        }

    /** Relay da cui l'evento è arrivato. Si uniscono: ogni arrivo aggiunge. */
    fun recordSeen(eventId: String, relay: String) =
        update(eventId) { t -> if (relay in t.seen) t else t.copy(seen = t.seen + relay) }

    /** Esito della scoperta dei DM-relay del destinatario. Registrato anche se vuoto. */
    fun recordDiscovery(eventId: String, relays: List<String>, source: String) =
        update(eventId) { t -> t.copy(discovery = relays, discoverySource = source) }

    @Synchronized
    fun alias(displayedId: String, publishedId: String) {
        aliases.remove(displayedId)
        aliases[displayedId] = publishedId
        while (aliases.size > MAX_ALIASES) {
            val it = aliases.entries.iterator()
            if (!it.hasNext()) break
            it.next()
            it.remove()
        }
    }

    /**
     * Traccia da mostrare per un messaggio. L'ALIAS HA LA PRECEDENZA: per un messaggio
     * inviato esistono due tracce — la copia per sé, salvata proprio con l'id mostrato
     * in chat, e l'evento diretto al destinatario. Cercando prima l'id diretto
     * vincerebbe sempre la copia per sé, che è pubblicata solo sui propri relay e non
     * dice nulla su dove sia finito il messaggio per l'altro.
     */
    @Synchronized
    fun traceFor(displayedId: String, all: Map<String, DeliveryTrace>): DeliveryTrace? =
        aliases[displayedId]?.let { all[it] } ?: all[displayedId]
}
