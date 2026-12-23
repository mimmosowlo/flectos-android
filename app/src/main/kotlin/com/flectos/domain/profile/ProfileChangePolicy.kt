package com.flectos.domain.profile

/** Apparent identity fields derived from a contact's Nostr kind:0 profile. */
enum class IdentityField { NAME, PICTURE, NIP05 }

/** Single field transition kept with its original pre-change value. */
data class IdentityFieldChange(
    val field: IdentityField,
    val before: String,
    val after: String,
)

/** Unacknowledged identity change alert persisted per (owner, contact). */
data class PendingIdentityChange(
    val changes: List<IdentityFieldChange>,
    val detectedAt: Long,
)

/** Minimal kind:0 snapshot used for identity-change comparisons. */
data class ProfileSnapshot(
    val name: String?,
    val displayName: String?,
    val picture: String?,
    val nip05: String?,
)

/**
 * Pure detection and merging rules for contact apparent-identity changes
 * (mirrors Web `src/lib/nostr/profileChange.ts` and `identityChangeStore.ts`).
 */
object ProfileChangePolicy {

    fun visibleName(snapshot: ProfileSnapshot): String =
        (snapshot.displayName?.takeIf { it.isNotBlank() } ?: snapshot.name.orEmpty()).trim()

    private fun clean(value: String?): String = value?.trim().orEmpty()

    private fun sameValue(field: IdentityField, a: String, b: String): Boolean =
        when (field) {
            IdentityField.NAME, IdentityField.NIP05 -> a.equals(b, ignoreCase = true)
            IdentityField.PICTURE -> a == b
        }

    /**
     * Detects meaningful transitions from [previous] to [next].
     * Ignores initial loads (`null` or empty -> value), disappearances (value -> empty),
     * and case/whitespace-only differences in name or NIP-05.
     */
    fun detect(previous: ProfileSnapshot?, next: ProfileSnapshot): List<IdentityFieldChange> {
        if (previous == null) return emptyList()
        val out = mutableListOf<IdentityFieldChange>()

        val nameBefore = visibleName(previous)
        val nameAfter = visibleName(next)
        if (nameBefore.isNotEmpty() && nameAfter.isNotEmpty() && !sameValue(IdentityField.NAME, nameBefore, nameAfter)) {
            out.add(IdentityFieldChange(IdentityField.NAME, nameBefore, nameAfter))
        }

        val pictureBefore = clean(previous.picture)
        val pictureAfter = clean(next.picture)
        if (pictureBefore.isNotEmpty() && pictureAfter.isNotEmpty() && !sameValue(IdentityField.PICTURE, pictureBefore, pictureAfter)) {
            out.add(IdentityFieldChange(IdentityField.PICTURE, pictureBefore, pictureAfter))
        }

        val nip05Before = clean(previous.nip05)
        val nip05After = clean(next.nip05)
        if (nip05Before.isNotEmpty() && nip05After.isNotEmpty() && !sameValue(IdentityField.NIP05, nip05Before, nip05After)) {
            out.add(IdentityFieldChange(IdentityField.NIP05, nip05Before, nip05After))
        }

        return out
    }

    /**
     * Merges [incoming] transitions into [existing] while preserving the FIRST
     * observed `before` value for each field (so rapid back-to-back updates cannot
     * hide the original identity). If a field reverts to its original value, it is
     * cleared from the pending alert.
     */
    fun merge(
        existing: PendingIdentityChange?,
        incoming: List<IdentityFieldChange>,
        nowMs: Long,
    ): PendingIdentityChange? {
        if (incoming.isEmpty()) return existing
        val map = LinkedHashMap<IdentityField, IdentityFieldChange>()
        existing?.changes?.forEach { map[it.field] = it }
        for (change in incoming) {
            val originalBefore = map[change.field]?.before ?: change.before
            if (sameValue(change.field, originalBefore, change.after)) {
                map.remove(change.field)
            } else {
                map[change.field] = IdentityFieldChange(change.field, originalBefore, change.after)
            }
        }
        return if (map.isEmpty()) null else PendingIdentityChange(map.values.toList(), nowMs)
    }
}
