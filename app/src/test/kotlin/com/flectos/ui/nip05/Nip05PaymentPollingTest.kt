package com.flectos.ui.nip05

import com.flectos.domain.model.EntryStatus
import com.flectos.domain.model.MyName
import com.flectos.domain.model.PublicNameStatus
import com.flectos.domain.model.StatusResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Nip05PaymentPollingTest {
    private fun owned(expiry: Long? = null, status: EntryStatus = EntryStatus.ACTIVE) = MyName("alice", status, createdAt = 0, expiresAt = expiry)
    private fun status(s: PublicNameStatus?, expiry: Long? = null) = StatusResult("alice", s, expiry)

    @Test fun takenUnknownAndNetworkErrorsKeepWaitingUntilActualActivation() = runBlocking {
        var calls = 0
        val result = pollNip05Payment(null, false, {
            when (++calls) {
                1 -> status(PublicNameStatus.TAKEN)
                2 -> status(null)
                3 -> throw IllegalStateException("offline")
                else -> status(PublicNameStatus.ACTIVE, 200)
            }
        }, getOwnedName = { owned() }, attempts = 4, wait = {})
        assertEquals(Nip05PollingResult.ACTIVATED, result)
        assertEquals(4, calls)
    }

    @Test fun renewalWaitsForThePromisedExpiryRatherThanExistingActiveStatus() = runBlocking {
        var calls = 0
        val result = pollNip05Payment(300, false, {
            status(PublicNameStatus.ACTIVE, if (++calls < 3) 299 else 300)
        }, getOwnedName = { owned() }, attempts = 3, wait = {})
        assertEquals(Nip05PollingResult.ACTIVATED, result)
        assertEquals(3, calls)
    }

    @Test fun lifetimeUpgradeDoesNotActivateOnTheOldFiniteTerm() = runBlocking {
        var calls = 0
        val result = pollNip05Payment(null, true, {
            status(PublicNameStatus.ACTIVE, if (++calls == 1) 300 else null)
        }, getOwnedName = { owned() }, attempts = 2, wait = {})
        assertEquals(Nip05PollingResult.ACTIVATED, result)
        assertEquals(2, calls)
    }

    @Test fun exhaustedPendingResponsesReturnTimeoutForVisibleUiFeedback() = runBlocking {
        assertEquals(Nip05PollingResult.TIMED_OUT, pollNip05Payment(null, false, { status(PublicNameStatus.TAKEN) }, getOwnedName = { owned() }, attempts = 3, wait = {}))
        assertEquals(Nip05PollingResult.EXPIRED, pollNip05Payment(null, false, { status(PublicNameStatus.FREE) }, getOwnedName = { owned() }, attempts = 3, wait = {}))
    }

    @Test fun cancellationEscapesWithoutTimeoutOrActivation() = runBlocking {
        var calls = 0
        try {
            pollNip05Payment(null, false, { calls++; throw CancellationException("closed") }, getOwnedName = { owned() }, wait = {})
            fail("cancellation was swallowed")
        } catch (_: CancellationException) { assertEquals(1, calls) }
    }

    @Test fun publicActiveForAnotherIdentityNeverConfirmsCredit() = runBlocking {
        val result = pollNip05Payment(null, false, { status(PublicNameStatus.ACTIVE, 100) },
            getOwnedName = { null }, attempts = 1, wait = {})
        assertEquals(Nip05PollingResult.OWNERSHIP_UNCONFIRMED, result)
    }

    @Test fun authenticatedTermMustReachTheRenewalTargetToo() = runBlocking {
        var confirmations = 0
        val result = pollNip05Payment(300, false, { status(PublicNameStatus.ACTIVE, 300) },
            getOwnedName = { owned(if (++confirmations == 1) 200 else 300) }, attempts = 2, wait = {})
        assertEquals(2, confirmations)
        assertEquals(Nip05PollingResult.ACTIVATED, result)
    }

    @Test fun failedOwnershipLookupAndPendingOwnershipCannotProduceSuccess() = runBlocking {
        var confirmations = 0
        val result = pollNip05Payment(null, false, { status(PublicNameStatus.ACTIVE, 300) },
            getOwnedName = {
                if (++confirmations == 1) throw java.io.IOException("offline")
                owned(status = EntryStatus.PENDING)
            }, attempts = 2, wait = {})
        assertEquals(Nip05PollingResult.TIMED_OUT, result)
    }
}
