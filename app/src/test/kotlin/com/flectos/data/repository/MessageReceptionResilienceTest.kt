package com.flectos.data.repository

import android.database.SQLException
import com.flectos.R
import com.flectos.data.remote.ForegroundRefreshPolicy
import com.flectos.data.remote.IncomingEventDispatcher
import com.flectos.data.remote.REFRESH_AFTER_BACKGROUND_MS
import com.flectos.domain.crypto.AmberCryptoProvider
import com.flectos.domain.crypto.MotivoLegame
import com.flectos.domain.crypto.Nip46TransientException
import com.flectos.domain.crypto.SignerResponseMismatchException
import com.flectos.domain.model.NostrEvent
import com.google.gson.JsonSyntaxException
import com.google.gson.stream.MalformedJsonException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.Collections
import java.util.concurrent.TimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessageReceptionResilienceTest {

    private fun fakeEvent(index: Int, kind: Int = 1059): NostrEvent = NostrEvent(
        id = "%064x".format(index),
        pubkey = "a".repeat(64),
        createdAt = 1_700_000_000L + index,
        kind = kind,
        tags = emptyList(),
        content = "payload-$index",
        sig = "b".repeat(128),
    )

    private suspend fun createRealTimeoutCancellationException(): TimeoutCancellationException {
        try {
            withTimeout(1L) { delay(500L) }
            error("expected TimeoutCancellationException")
        } catch (e: TimeoutCancellationException) {
            return e
        }
    }

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        return dir
    }

    @Test
    fun `collectGiftWraps survives internal TimeoutCancellationException and continues`() = runBlocking {
        val events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 16)
        val processed = Collections.synchronizedList(mutableListOf<String>())
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val done = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val job = scope.launch {
                MessageRepository.collectGiftWraps(
                    events = events,
                    onGiftWrap = { ev ->
                        if (ev.id == fakeEvent(1).id) {
                            withTimeout(1L) { delay(500L) }
                        }
                        processed.add(ev.id)
                        if (ev.id == fakeEvent(2).id) done.complete(Unit)
                    },
                    onCollectorError = { errors.add(it) },
                )
            }
            while (events.subscriptionCount.value == 0) delay(5)

            events.emit(fakeEvent(1))
            events.emit(fakeEvent(2))

            withTimeout(3_000L) { done.await() }
            assertTrue("collector must stay alive after internal timeout", job.isActive)
            assertEquals(listOf(fakeEvent(2).id), processed.toList())
            assertTrue("timeout error should be reported", errors.any { it is TimeoutCancellationException })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `collectGiftWraps survives per-event exceptions and ignores non-1059 events`() = runBlocking {
        val events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 16)
        val processed = Collections.synchronizedList(mutableListOf<String>())
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val done = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val job = scope.launch {
                MessageRepository.collectGiftWraps(
                    events = events,
                    onGiftWrap = { ev ->
                        if (ev.id == fakeEvent(1).id) throw SQLException("database is locked")
                        processed.add(ev.id)
                        if (ev.id == fakeEvent(3).id) done.complete(Unit)
                    },
                    onCollectorError = { errors.add(it) },
                )
            }
            while (events.subscriptionCount.value == 0) delay(5)

            events.emit(fakeEvent(1))
            events.emit(fakeEvent(99, kind = 0))
            events.emit(fakeEvent(3))

            withTimeout(3_000L) { done.await() }
            assertTrue(job.isActive)
            assertEquals(listOf(fakeEvent(3).id), processed.toList())
            assertEquals(1, errors.size)
            assertTrue(errors.first() is SQLException)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `collectGiftWraps propagates genuine parent cancellation`() = runBlocking {
        val events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 4)
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val entered = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val job = scope.launch {
                MessageRepository.collectGiftWraps(
                    events = events,
                    onGiftWrap = {
                        entered.complete(Unit)
                        delay(10_000L)
                    },
                    onCollectorError = { errors.add(it) },
                )
            }
            while (events.subscriptionCount.value == 0) delay(5)

            events.emit(fakeEvent(1))
            withTimeout(2_000L) { entered.await() }

            job.cancel(CancellationException("parent cancelled"))
            withTimeout(2_000L) { job.join() }

            assertTrue(job.isCancelled)
            assertTrue("real cancellation must not be swallowed", errors.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `IncomingEventDispatcher forget allows selective retry and drainer survives errors`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val delivered = Collections.synchronizedList(mutableListOf<String>())
            val errors = Collections.synchronizedList(mutableListOf<Throwable>())
            val thirdDone = CompletableDeferred<Unit>()
            val dmEvent = fakeEvent(10, kind = 1059)
            val profileEvent = fakeEvent(20, kind = 0)
            var firstDmAttempt = true

            val dispatcher = IncomingEventDispatcher(
                scope = scope,
                onDeliverError = { _, t -> errors.add(t) },
            ) { ev ->
                if (ev.id == dmEvent.id && firstDmAttempt) {
                    firstDmAttempt = false
                    withTimeout(1L) { delay(500L) }
                }
                delivered.add(ev.id)
                if (delivered.size == 2) thirdDone.complete(Unit)
            }

            assertTrue(dispatcher.submit(dmEvent))
            assertTrue(dispatcher.submit(profileEvent))
            withTimeout(2_000L) {
                while (errors.isEmpty() || !delivered.contains(profileEvent.id)) delay(5)
            }

            // Duplicate profile event remains suppressed.
            assertTrue(dispatcher.submit(profileEvent))
            // Forgotten DM event can be re-delivered cleanly.
            assertTrue(dispatcher.forget(dmEvent.id))
            assertTrue(dispatcher.submit(dmEvent))

            withTimeout(2_000L) { thirdDone.await() }
            delay(50L)
            assertEquals(listOf(profileEvent.id, dmEvent.id), delivered.toList())
            assertTrue(errors.any { it is TimeoutCancellationException })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `isTransientGiftWrapError classifies transient vs permanent failures accurately`() = runBlocking {
        val timeout = createRealTimeoutCancellationException()

        // Transient
        assertTrue(MessageRepository.isTransientGiftWrapError(timeout))
        assertTrue(MessageRepository.isTransientGiftWrapError(TimeoutException("timed out")))
        assertTrue(MessageRepository.isTransientGiftWrapError(SQLException("db busy")))
        assertTrue(MessageRepository.isTransientGiftWrapError(IOException("network reset")))
        assertTrue(MessageRepository.isTransientGiftWrapError(EOFException("truncated stream")))
        assertTrue(MessageRepository.isTransientGiftWrapError(Nip46TransientException("bunker timeout", timeout)))
        assertTrue(MessageRepository.isTransientGiftWrapError(AmberCryptoProvider.AmberUnavailableException("nip44_decrypt")))
        assertTrue(MessageRepository.isTransientGiftWrapError(RuntimeException("wrapped io", IOException("socket closed"))))

        // Permanent
        assertFalse(MessageRepository.isTransientGiftWrapError(MalformedJsonException("bad json")))
        assertFalse(MessageRepository.isTransientGiftWrapError(JsonSyntaxException("syntax error")))
        assertFalse(MessageRepository.isTransientGiftWrapError(IllegalArgumentException("bad event")))
        assertFalse(MessageRepository.isTransientGiftWrapError(GeneralSecurityException("bad mac")))
        assertFalse(MessageRepository.isTransientGiftWrapError(AmberCryptoProvider.AmberRejectedException("nip44_decrypt")))
        assertFalse(
            MessageRepository.isTransientGiftWrapError(
                SignerResponseMismatchException(R.string.signer_error_response_mismatch, MotivoLegame.CONTENT),
            ),
        )
        assertFalse(MessageRepository.isTransientGiftWrapError(RuntimeException("wrapped malformed", MalformedJsonException("corrupt"))))
        assertFalse(MessageRepository.isTransientGiftWrapError(IOException("wrapped malformed", MalformedJsonException("corrupt"))))
        assertFalse(MessageRepository.isTransientGiftWrapError(NullPointerException("unexpected null")))
    }

    @Test
    fun `refreshFilter uses 72h window clamped at zero`() {
        val pk = "a".repeat(64)
        val now = 1_700_500_000L
        val filter = MessageRepository.refreshFilter(pk, nowSec = now)
        assertEquals(listOf(1059), filter["kinds"])
        assertEquals(listOf(pk), filter["#p"])
        assertEquals(now - 72 * 3600L, filter["since"])

        val early = MessageRepository.refreshFilter(pk, nowSec = 100L)
        assertEquals(0L, early["since"])
    }

    @Test
    fun `ForegroundRefreshPolicy skips cold start and short background`() {
        assertFalse(ForegroundRefreshPolicy.shouldRefreshOnForeground(hadBackground = false, backgroundMs = 0L))
        assertFalse(ForegroundRefreshPolicy.shouldRefreshOnForeground(hadBackground = false, backgroundMs = 60_000L))
        assertFalse(ForegroundRefreshPolicy.shouldRefreshOnForeground(hadBackground = true, backgroundMs = REFRESH_AFTER_BACKGROUND_MS - 1L))
        assertTrue(ForegroundRefreshPolicy.shouldRefreshOnForeground(hadBackground = true, backgroundMs = REFRESH_AFTER_BACKGROUND_MS))
        assertTrue(ForegroundRefreshPolicy.shouldRefreshOnForeground(hadBackground = true, backgroundMs = 60_000L))
    }

    @Test
    fun `dm-inbox ownership belongs to RelaySession not ConversationViewModel`() {
        val vmSrc = File(repoRoot(), "app/src/main/kotlin/com/flectos/ui/conversations/ConversationViewModel.kt").readText()
        assertFalse(
            "ConversationViewModel must not unsubscribe global dm-inbox onCleared",
            vmSrc.contains("override fun onCleared()"),
        )
        assertFalse(
            "ConversationViewModel must not call repository.unsubscribe",
            vmSrc.contains("repository.unsubscribe("),
        )

        val sessionSrc = File(repoRoot(), "app/src/main/kotlin/com/flectos/data/remote/RelaySession.kt").readText()
        assertTrue(
            "RelaySession.stop() must unsubscribe dm-inbox",
            sessionSrc.contains("wsClient.unsubscribe(MessageRepository.inboxSubId(it))"),
        )
    }
}
