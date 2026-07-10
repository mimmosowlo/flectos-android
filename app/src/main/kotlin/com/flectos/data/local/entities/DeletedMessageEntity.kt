package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Tombstone di un messaggio eliminato "per tutti" (NIP-09 kind:5 wrappato). Il gift
 * wrap del messaggio originale resta sui relay e verrebbe ri-consegnato al reload:
 * il tombstone lo sopprime al suo arrivo. `deleterPubkey` = autore del kind:5; un
 * messaggio si sopprime solo se il suo autore coincide col richiedente (un peer non
 * può far sparire messaggi che non ha scritto lui). Parità web (deletedMessagesStore).
 */
@Entity(tableName = "deleted_messages")
data class DeletedMessageEntity(
    @PrimaryKey val rumorId: String,
    val deleterPubkey: String
)
