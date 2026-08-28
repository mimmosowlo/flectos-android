package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index

/**
 * Invito di gruppo in attesa di consenso esplicito (parità web
 * `declinedGroupInvitesStore`/`pendingInvitesStore`).
 *
 * Si crea quando arriva un `group_key` per un gruppo sconosciuto da un mittente
 * che non siamo noi (ramo `pending-invite` di `evaluateIncomingGroupKey`): la
 * creazione automatica del gruppo sarebbe un vettore di phishing/spam (chiunque
 * conosca un groupId — che è pubblico nei tag ["g"] dei kind:1060/39100/39101
 * — potrebbe "invitarci" a un gruppo trappola).
 *
 * Chiave composta (groupId, senderPubkey): due admin diversi per lo stesso
 * groupId generano due inviti distinti (possibile in setup multi-admin futuri).
 *
 * `keyHex` è una chiave di sessione (NIP-44 group key): non è un segreto
 * long-term, ma la tabella vive dentro SQLCipher quindi la cifratura at-rest
 * è già garantita dal DB cifrato — niente cifratura extra a livello di riga.
 */
@Entity(
    tableName = "pending_group_invites",
    primaryKeys = ["groupId", "senderPubkey"],
    // La migrazione 15→16 crea l'indice `index_pending_group_invites_receivedAt`
    // (per l'eviction FIFO sul cap). DEVE essere dichiarato anche qui: se il DB
    // ha un indice che l'@Entity non prevede, Room fallisce la validazione dello
    // schema all'apertura ("Migration didn't properly handle") e l'app crasha.
    // Il nome di default generato da Room combacia con quello della migrazione.
    indices = [Index("receivedAt")],
)
data class PendingGroupInviteEntity(
    val groupId: String,
    val senderPubkey: String,
    val groupName: String?,
    val picture: String?,
    val keyHex: String,
    val keyVersion: Int,
    val access: String?,
    val receivedAt: Long,
)
