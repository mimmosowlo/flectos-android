package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Cache locale del kind:0 (NIP-01 metadata) di un contatto.
 *
 * Tutti i campi opzionali sono null se assenti dal kind:0 ricevuto. `fetchedAt`
 * permette di gestire un TTL ed evitare di rifetchare profili appena visti.
 *
 * `nip05Verified`:
 *  - null  → non ancora verificato in questa cache
 *  - true  → `.well-known/nostr.json` ha confermato la mappatura name → pubkey
 *  - false → verifica negativa (domain down, name assente, pubkey diversa)
 *
 * `nip05VerifiedAt` è il timestamp dell'ultima verifica per applicare un TTL
 * separato da `fetchedAt` (la verifica HTTP costa più di un fetch relay).
 */
@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey val pubkey: String,
    val name: String? = null,
    val displayName: String? = null,
    val picture: String? = null,
    val about: String? = null,
    val nip05: String? = null,
    val nip05Verified: Boolean? = null,
    val nip05VerifiedAt: Long = 0,
    val fetchedAt: Long = 0
)
