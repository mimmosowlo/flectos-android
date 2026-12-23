package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Rubrica: contatto salvato esplicitamente (parità web contactsStore). Distinto dai
 * nickname (ContactEntity): un contatto può essere salvato senza avere un nickname e
 * viceversa. Locale nel DB per-account (SQLCipher); NON usa una contact list NIP-02
 * kind:3 (pubblica) — il grafo sociale resta privato. Sync cifrato NIP-51 kind:30000
 * = fase successiva.
 */
@Entity(tableName = "saved_contacts")
data class SavedContactEntity(
    @PrimaryKey val pubkey: String,
    val savedAt: Long
)
