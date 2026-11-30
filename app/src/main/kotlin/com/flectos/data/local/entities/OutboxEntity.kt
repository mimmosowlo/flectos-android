package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Un messaggio diretto proprio che nessun relay ha ancora accettato.
 *
 * Prima l'invio era "pubblica e dimentica": se nessun relay era connesso il gift
 * wrap restava in una coda solo in memoria, la chat mostrava comunque la spunta
 * e alla morte del processo il messaggio spariva senza che nessuno lo sapesse.
 * Qui resta finche' almeno un relay non risponde OK, e viene ripubblicato da
 * solo quando un relay si (ri)connette o l'app torna in primo piano.
 *
 * Contiene gli eventi GIA' firmati e cifrati (gift wrap NIP-59): ripubblicarli e'
 * idempotente, i relay deduplicano per id. Nessun testo in chiaro in piu' di
 * quanto c'e' gia' nella tabella dei messaggi, e il file e' comunque SQLCipher.
 *
 * Non fa parte dei backup: e' stato di invio di questo dispositivo.
 */
@Entity(tableName = "outbox", indices = [Index("recipientPubkey")])
data class OutboxEntity(
    /** id del messaggio mostrato in chat (la copia per se'). */
    @PrimaryKey val messageId: String,
    val recipientPubkey: String,
    /** id del gift wrap per il destinatario: e' il suo OK che conta. */
    val recipientEventId: String,
    val recipientEventJson: String,
    /** Copia per se' (sincronizzazione con gli altri propri dispositivi). */
    val selfEventJson: String?,
    /** Epoch millisecondi della creazione. */
    val createdAt: Long,
    val attempts: Int = 0,
)
