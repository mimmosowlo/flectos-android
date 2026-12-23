package com.flectos.data.repository

import android.util.Log
import com.flectos.data.local.OutboxDao
import com.flectos.data.local.entities.OutboxEntity
import com.flectos.data.remote.DeliveryTraceStore
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.RelayStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Stato di invio di un messaggio proprio ancora nella coda di uscita. */
enum class SendState { SENDING, FAILED }

/**
 * Regole della coda di uscita, pure e quindi verificabili.
 */
object OutboxPolicy {
    /**
     * Oltre questo tempo senza un OK il messaggio si mostra "non inviato".
     * Un relay sano risponde in meno di un secondo; con una rete lenta e la
     * scoperta dei DM-relay del destinatario servono alcuni secondi, non decine.
     */
    const val FAILED_AFTER_MS = 15_000L

    /**
     * Un messaggio appena creato e' gia' in volo: ripubblicarlo subito non serve.
     * Conta dalla creazione (o dall'ultimo "Riprova"), non dall'ultimo tentativo:
     * le riprove automatiche seguono le riconnessioni dei relay e il ritorno in
     * primo piano, e ripubblicare e' idempotente.
     */
    const val RETRY_MIN_AGE_MS = 5_000L

    fun stateOf(createdAtMs: Long, nowMs: Long): SendState =
        if (nowMs - createdAtMs < FAILED_AFTER_MS) SendState.SENDING else SendState.FAILED

    fun dueForRetry(createdAtMs: Long, nowMs: Long): Boolean = nowMs - createdAtMs >= RETRY_MIN_AGE_MS

    /** Accettato se almeno un relay ha risposto OK al gift wrap per il destinatario. */
    fun accepted(outcomes: List<Boolean>): Boolean = outcomes.any { it }
}

/**
 * La coda di uscita dei messaggi diretti (vedi [OutboxEntity]).
 *
 * Toglie un messaggio dalla coda appena un relay accetta il gift wrap per il
 * destinatario, e ripubblica quelli rimasti quando un relay si connette, quando
 * l'app torna in primo piano, o su richiesta dell'utente ("Riprova").
 */
@Singleton
class OutboxRepository @Inject constructor(
    /** Lazy: i DAO lanciano finche' il database non e' aperto. */
    private val outboxDao: dagger.Lazy<OutboxDao>,
    private val wsClient: NostrWebSocketClient,
    private val deliveryTrace: DeliveryTraceStore,
    /** Lazy: MessageRepository scrive nella coda, qui la si ripubblica attraverso di lui. */
    private val messageRepository: dagger.Lazy<MessageRepository>,
    /** Lazy, come sopra, per i messaggi di gruppo. */
    private val groupRepository: dagger.Lazy<GroupRepository>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /**
     * messageId -> createdAt (ms) dei messaggi in coda. Un messaggio di gruppo ha
     * piu' righe (una per evento): resta qui finche' ne rimane una.
     */
    private val _pending = MutableStateFlow<Map<String, Long>>(emptyMap())
    val pending: StateFlow<Map<String, Long>> = _pending.asStateFlow()

    /**
     * Logout: si ferma e dimentica lo stato. Il contenuto della tabella lo
     * svuota il logout stesso (OutboxDao.clearAll).
     */
    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        _pending.value = emptyMap()
    }

    /** Avviata da RelaySession, a database aperto. Idempotente. */
    @Synchronized
    @OptIn(FlowPreview::class)
    fun start() {
        if (job?.isActive == true) return
        val dao = outboxDao.get()
        job = scope.launch {
            launch {
                dao.observe().collect { rows ->
                    _pending.value = rows.groupBy { it.messageId }.mapValues { (_, r) -> r.minOf { it.createdAt } }
                }
            }
            // OK di un relay: il messaggio e' consegnato almeno li', fuori dalla coda.
            launch {
                combine(dao.observe(), deliveryTrace.traces) { rows, traces ->
                    rows.filter { row -> OutboxPolicy.accepted(traces[row.recipientEventId]?.sent?.map { it.ok }.orEmpty()) }
                }
                    .filter { it.isNotEmpty() }
                    .collect { done ->
                        done.forEach { dao.deleteByRecipientEvent(it.recipientEventId) }
                        Log.d(TAG, "${done.size} messaggi accettati da un relay: fuori dalla coda")
                    }
            }
            // Un relay in piu' connesso: e' il momento di riprovare. Debounce perche'
            // all'avvio se ne connettono parecchi uno dopo l'altro.
            launch {
                wsClient.relayStatuses
                    .map { s -> s.values.count { it == RelayStatus.CONNECTED } }
                    .distinctUntilChanged()
                    .debounce(1_500)
                    .collect { connected -> if (connected > 0) flush() }
            }
        }
    }

    /** Ripubblica i messaggi in coda abbastanza vecchi da non essere ancora in volo. */
    fun flush() {
        scope.launch {
            val now = System.currentTimeMillis()
            // Prima si toglie cio' che non deve piu' partire (eliminati, effimeri
            // scaduti): senza, un effimero inviato offline spariva dalla chat alla
            // scadenza ma veniva ripubblicato a ogni riconnessione.
            runCatching { outboxDao.get().pruneStale(now - OutboxPolicy.RETRY_MIN_AGE_MS, now / 1000) }
            val rows = runCatching { outboxDao.get().all() }.getOrDefault(emptyList())
            rows.filter { OutboxPolicy.dueForRetry(it.createdAt, now) }.forEach { republish(it) }
        }
    }

    /** "Riprova" dell'utente: subito, senza aspettare l'eta' minima. */
    fun retry(messageId: String) {
        scope.launch {
            outboxDao.get().restartClock(messageId, System.currentTimeMillis())
            outboxDao.get().findAll(messageId).forEach { republish(it) }
        }
    }

    private suspend fun republish(row: OutboxEntity) {
        outboxDao.get().countAttempt(row.messageId, row.recipientEventId)
        runCatching {
            if (row.groupId == null) messageRepository.get().republish(row)
            else groupRepository.get().republishGroupEvent(row)
        }
            .onFailure { Log.w(TAG, "ripubblicazione fallita: ${it.message}") }
    }

    private companion object { const val TAG = "Outbox" }
}
