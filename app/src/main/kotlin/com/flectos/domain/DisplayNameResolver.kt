package com.flectos.domain

import com.flectos.data.local.entities.ProfileEntity
import com.flectos.domain.crypto.NpubUtils

object DisplayNameResolver {
    /**
     * Priorità: nickname locale → display_name NIP-01 → name NIP-01
     *           → nip05 (solo se non esplicitamente fallito) → npub abbreviata.
     */
    fun resolve(nickname: String?, profile: ProfileEntity?, pubkeyHex: String): String =
        nickname?.ifBlank { null }
            ?: profile?.displayName?.ifBlank { null }
            ?: profile?.name?.ifBlank { null }
            ?: profile?.nip05?.ifBlank { null }?.takeIf { profile.nip05Verified != false }
            ?: NpubUtils.npubShort(pubkeyHex)
}
