package com.flectos.ui.nip05

import com.flectos.domain.model.EntryStatus
import com.flectos.domain.model.MyName
import com.flectos.domain.model.PublicNameStatus
import com.flectos.domain.model.StatusResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

enum class Nip05PollingResult { ACTIVATED, EXPIRED, TIMED_OUT, OWNERSHIP_UNCONFIRMED }

/** Public taken/unknown/error responses are pending observations, never credit.
 * Injected wait makes the actual polling loop testable without network/clocks.
 */
suspend fun pollNip05Payment(
    targetExpiry: Long?,
    expectsLifetime: Boolean,
    getStatus: suspend () -> StatusResult,
    getOwnedName: suspend () -> MyName?,
    attempts: Int = 320,
    wait: suspend () -> Unit = { delay(3_000) },
): Nip05PollingResult {
    repeat(attempts) {
        wait()
        val status = try { getStatus() }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { return@repeat }
        fun reached(expiry: Long?) = if (expectsLifetime) expiry == null
            else targetExpiry == null || expiry == null || expiry >= targetExpiry
        if (status.status == PublicNameStatus.ACTIVE && reached(status.expiresAt)) {
            // Public ACTIVE says nothing about ownership. Only the signed names
            // endpoint can prove credit to this identity and the promised term.
            val owned = try { getOwnedName() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { return@repeat }
            if (owned == null) return Nip05PollingResult.OWNERSHIP_UNCONFIRMED
            if (owned.status == EntryStatus.ACTIVE && reached(owned.expiresAt)) return Nip05PollingResult.ACTIVATED
        }
        if (status.status == PublicNameStatus.FREE) return Nip05PollingResult.EXPIRED
    }
    return Nip05PollingResult.TIMED_OUT
}
