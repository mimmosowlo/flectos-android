package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Utente bloccato localmente. La tabella vive nel DB per-account (SQLCipher), quindi
 * è già cifrata at-rest e partizionata per identità — niente da pubblicare sui relay
 * (parità con la scelta web: non riveliamo chi blocchiamo). Il sync cifrato NIP-51
 * kind:10000 resta un opt-in per una fase successiva.
 */
@Entity(tableName = "blocked_users")
data class BlockedUserEntity(
    @PrimaryKey val pubkey: String,
    val blockedAt: Long
)
