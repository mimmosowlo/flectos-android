package com.flectos.data.local.entities

import androidx.room.Entity

/**
 * Tombstone di un messaggio eliminato SOLO PER SÉ ("Elimina", non "Elimina per tutti").
 *
 * Serve perché eliminare in locale toglieva la riga da `messages`, e basta: il gift
 * wrap resta sui relay e alla prima ri-consegna il messaggio veniva risalvato. Niente
 * diceva "questo l'avevo nascosto", quindi riappariva.
 *
 * Deliberatamente SEPARATO da [DeletedMessageEntity], che ha semantica diversa: quello
 * registra un kind:5 RICEVUTO e serve a validare che a cancellare sia stato l'autore
 * del messaggio. Qui non c'è nessun evento sui relay e nessuna autorizzazione da
 * verificare — è una scelta locale di questo dispositivo, che non deve propagarsi né
 * dare a nessun altro il potere di nascondere qualcosa.
 *
 * Chiave composta con `ownerPubkey`: il DB è per-account ma la stessa installazione
 * può ospitare più identità, e nascondere un messaggio in una non deve nasconderlo
 * nelle altre. Parità web (hiddenMessagesStore).
 */
@Entity(tableName = "hidden_messages", primaryKeys = ["messageId", "ownerPubkey"])
data class HiddenMessageEntity(
    val messageId: String,
    val ownerPubkey: String
)
