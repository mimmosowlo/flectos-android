package com.flectos.data.local.entities

import androidx.room.Entity

/**
 * Tombstone di un messaggio eliminato "per tutti" (NIP-09 kind:5 wrappato). Il gift
 * wrap del messaggio originale resta sui relay e verrebbe ri-consegnato al reload:
 * il tombstone lo sopprime al suo arrivo. `deleterPubkey` = autore del kind:5; un
 * messaggio si sopprime solo se il suo autore coincide col richiedente (un peer non
 * può far sparire messaggi che non ha scritto lui). Parità web (deletedMessagesStore).
 *
 * FL-37 (audit 2026-09-21): la chiave è COMPOSTA — (rumorId, deleterPubkey) — e non
 * il solo rumorId. Con la chiave singola l'@Upsert della DAO è last-writer-wins: il
 * kind:5 di un ESTRANO per lo stesso rumorId (l'id viaggia nei tag `e` di risposte e
 * inoltri, quindi chiunque lo conosca può inviarlo) sovrascriveva il fatto
 * registrato dall'autore; da lì in poi il controllo "il deleter è l'autore?" non
 * scattava più e il messaggio eliminato RICOMPARIVA alla ri-consegna del gift wrap.
 * Qui ogni richiedente ha la sua riga, quindi il fatto dell'autore non è
 * cancellabile da nessuno. L'alternativa a chiave singola "first-writer-wins"
 * avrebbe il difetto opposto — un estraneo registra per primo e impedisce alla
 * cancellazione vera di funzionare (pre-avvelenamento) — ed è per questo che il
 * fatto va memorizzato INTERO invece di ridurlo a un vincitore.
 */
@Entity(tableName = "deleted_messages", primaryKeys = ["rumorId", "deleterPubkey"])
data class DeletedMessageEntity(
    val rumorId: String,
    val deleterPubkey: String
)
