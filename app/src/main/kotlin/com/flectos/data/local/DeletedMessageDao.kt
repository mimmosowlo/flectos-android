package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flectos.data.local.entities.DeletedMessageEntity

@Dao
interface DeletedMessageDao {
    /** Registra il fatto "(rumorId) è stato eliminato per tutti da (deleterPubkey)". */
    @Upsert
    suspend fun upsert(entity: DeletedMessageEntity)

    /**
     * True se per questo rumorId esiste un tombstone richiesto PROPRIO da
     * [deleterPubkey] (per i messaggi: dal loro autore).
     *
     * FL-37: la domanda non è più "chi ha cancellato questo rumorId" (una sola
     * risposta, che un estraneo poteva sovrascrivere) ma "questo rumorId è stato
     * cancellato da COSTUI": su un rumorId possono coesistere più richiedenti e
     * solo il fatto dell'autore sopprime il messaggio.
     */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM deleted_messages " +
            "WHERE rumorId = :rumorId AND deleterPubkey = :deleterPubkey)"
    )
    suspend fun isDeletedBy(rumorId: String, deleterPubkey: String): Boolean

    // Backup: dump/restore wholesale.
    @Query("SELECT * FROM deleted_messages")
    suspend fun getAll(): List<DeletedMessageEntity>

    @Upsert
    suspend fun upsertAll(rows: List<DeletedMessageEntity>)

    @Query("DELETE FROM deleted_messages")
    suspend fun clearAll()
}
