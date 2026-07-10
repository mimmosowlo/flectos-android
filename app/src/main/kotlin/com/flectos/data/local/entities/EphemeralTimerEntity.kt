package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Timer dei messaggi effimeri (NIP-40) per conversazione (peer). `seconds` = durata di
 * scadenza (0 = disattivato). `updatedAt` = created_at REALE del rumor di controllo che
 * ha impostato il timer: i control message arrivano fuori ordine dai relay, quindi si
 * applica solo il più recente (evita il flap al reload). Parità web (ephemeralTimerStore).
 */
@Entity(tableName = "ephemeral_timers")
data class EphemeralTimerEntity(
    @PrimaryKey val peerPubkey: String,
    val seconds: Int,
    val updatedAt: Long
)
