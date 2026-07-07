package com.flectos.domain

import com.flectos.data.local.entities.ProfileEntity
import com.flectos.domain.crypto.NpubUtils

object DisplayNameResolver {
    /**
     * Ordine UNICO (allineato al web — lib/displayName.ts):
     * nickname/etichetta → display_name NIP-01 → name NIP-01
     * → nip05 (SOLO se verificato, anti-spoofing) → npub abbreviata.
     * Mai la pubkey hex grezza. Usare SEMPRE questo resolver per i nomi da mostrare.
     */
    fun resolve(nickname: String?, profile: ProfileEntity?, pubkeyHex: String): String =
        nickname?.ifBlank { null }
            ?: profile?.displayName?.ifBlank { null }
            ?: profile?.name?.ifBlank { null }
            ?: profile?.nip05?.ifBlank { null }?.takeIf { profile.nip05Verified == true }
            ?: NpubUtils.npubShort(pubkeyHex)
}
