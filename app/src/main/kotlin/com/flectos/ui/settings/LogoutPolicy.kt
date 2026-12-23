package com.flectos.ui.settings

/**
 * Decisione pura al logout (audit 2026-12-05, A-SEC-2):
 * - se non restano altri account sul telefono, si cancella anche la passphrase
 *   condivisa del DB SQLCipher e il blocco biometrico;
 * - se restano altri account, la passphrase condivisa (e l'eventuale blocco
 *   biometrico) vanno preservati per non rendere illeggibili i loro DB, e si
 *   attiva il prossimo account rimasto.
 */
internal data class LogoutPlan(
    val wipeSharedPassphrase: Boolean,
    val nextActivePubkey: String?,
)

internal object LogoutPolicy {
    fun plan(remainingPubkeys: List<String>): LogoutPlan {
        val next = remainingPubkeys.firstOrNull()
        return if (next == null) {
            LogoutPlan(wipeSharedPassphrase = true, nextActivePubkey = null)
        } else {
            LogoutPlan(wipeSharedPassphrase = false, nextActivePubkey = next)
        }
    }
}
