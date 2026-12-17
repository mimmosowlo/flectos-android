package com.flectos.data.remote

import com.flectos.domain.model.NostrEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * Regressione per la perdita di chat/messaggi sul backfill storico al primo login:
 * prima il TokenBucket (50/s) + `SharedFlow.tryEmit` (buffer 128) scartavano tutto
 * cio' che arrivava oltre i primi ~50 eventi per relay e avvelenavano `seenIds`.
 */
class NostrIncomingBackfillTest {

    private fun fakeGiftWrap(index: Int): NostrEvent = NostrEvent(
        id = "%064x".format(index),
        pubkey = "a".repeat(64),
        createdAt = 1_700_000_000L + index,
        kind = 1059,
        tags = emptyList(),
        content = "wrap-$index",
        sig = "b".repeat(128),
    )

    @Test
    fun `un burst storico di 500 eventi con consumer lento non perde nemmeno un messaggio`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val shared = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 16)
            val received = Collections.synchronizedList(mutableListOf<String>())
            val done = CompletableDeferred<Unit>()
            val total = 500

            shared
                .onEach { ev ->
                    // Simula decifratura NIP-44 + scrittura DB piu' lenta del burst di rete
                    delay(1)
                    received.add(ev.id)
                    if (received.size == total) done.complete(Unit)
                }
                .launchIn(scope)

            // Assicura che il collector sia agganciato prima di inviare il burst
            while (shared.subscriptionCount.value == 0) delay(1)

            val dispatcher = IncomingEventDispatcher(scope = scope) { ev ->
                shared.emit(ev)
            }

            // Spara 500 eventi unici nello stesso millisecondo (molto oltre i vecchi 50/s e 128 buffer)
            for (i in 1..total) {
                assertTrue("evento $i rifiutato dal dispatcher", dispatcher.submit(fakeGiftWrap(i)))
            }

            withTimeout(15_000) { done.await() }
            assertEquals(total, received.size)
            assertEquals((1..total).map { "%064x".format(it) }, received.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `duplicati da piu relay vengono consegnati una sola volta`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val received = Collections.synchronizedList(mutableListOf<String>())
            val done = CompletableDeferred<Unit>()
            val uniqueCount = 120

            val dispatcher = IncomingEventDispatcher(scope = scope) { ev ->
                received.add(ev.id)
                if (received.size == uniqueCount) done.complete(Unit)
            }

            // Simula 4 relay che inviano gli stessi 120 eventi
            repeat(4) {
                for (i in 1..uniqueCount) {
                    assertTrue(dispatcher.submit(fakeGiftWrap(i)))
                }
            }

            withTimeout(5_000) { done.await() }
            delay(50)
            assertEquals(uniqueCount, received.size)
            assertEquals(uniqueCount, received.toSet().size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `un overflow oltre il tetto anti-DoS non avvelena il dedup`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val gate = CompletableDeferred<Unit>()
            val firstStarted = CompletableDeferred<Unit>()
            val received = Collections.synchronizedList(mutableListOf<String>())
            val allDone = CompletableDeferred<Unit>()

            val dispatcher = IncomingEventDispatcher(scope = scope, capacity = 2) { ev ->
                if (ev.id == fakeGiftWrap(1).id) {
                    firstStarted.complete(Unit)
                    gate.await()
                }
                received.add(ev.id)
                if (received.size == 4) allDone.complete(Unit)
            }

            assertTrue(dispatcher.submit(fakeGiftWrap(1)))
            withTimeout(2_000) { firstStarted.await() }
            // Coda di capacita' 2: 2 e 3 riempiono il buffer; 4 va in overflow
            assertTrue(dispatcher.submit(fakeGiftWrap(2)))
            assertTrue(dispatcher.submit(fakeGiftWrap(3)))
            val overflowEvent = fakeGiftWrap(4)
            assertFalse("coda piena deve segnalare overflow", dispatcher.submit(overflowEvent))

            // Sblocchiamo il drainer: ora il retry di 4 DEVE passare (non e' stato segnato in seen)
            gate.complete(Unit)
            var accepted = false
            withTimeout(2_000) {
                while (!accepted) {
                    accepted = dispatcher.submit(overflowEvent)
                    if (!accepted) delay(5)
                }
            }

            withTimeout(2_000) { allDone.await() }
            assertEquals(
                (1..4).map { "%064x".format(it) }.toSet(),
                received.toSet()
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `reset azzera il dedup per la sessione successiva`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val received = Collections.synchronizedList(mutableListOf<String>())
            val secondSeen = CompletableDeferred<Unit>()
            val ev = fakeGiftWrap(42)

            val dispatcher = IncomingEventDispatcher(scope = scope) {
                received.add(it.id)
                if (received.size == 2) secondSeen.complete(Unit)
            }

            assertTrue(dispatcher.submit(ev))
            while (received.size < 1) delay(5)

            // Nella stessa sessione viene deduplicato
            assertTrue(dispatcher.submit(ev))
            delay(30)
            assertEquals(1, received.size)

            // Dopo reset (logout) lo stesso evento puo' essere consegnato di nuovo
            dispatcher.reset()
            assertTrue(dispatcher.submit(ev))
            withTimeout(2_000) { secondSeen.await() }
            assertEquals(2, received.size)
        } finally {
            scope.cancel()
        }
    }
}
