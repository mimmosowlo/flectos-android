package com.flectos.domain.groups

const val ROSTER_FUTURE_TOLERANCE_SEC = 15L * 60

/** Same-second local edits must remain distinguishable to strict roster receivers. */
fun nextRosterCreatedAt(now: Long, lastApplied: Long?, lastIssued: Long?): Long {
    val next = maxOf(now, lastApplied?.let { Math.addExact(it, 1) } ?: Long.MIN_VALUE,
        lastIssued?.let { Math.addExact(it, 1) } ?: Long.MIN_VALUE)
    require(next <= Math.addExact(now, ROSTER_FUTURE_TOLERANCE_SEC)) {
        "Roster timestamp exceeds future tolerance"
    }
    return next
}
