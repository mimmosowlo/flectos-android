package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flectos.data.local.entities.DeletedMessageEntity

@Dao
interface DeletedMessageDao {
    @Upsert
    suspend fun upsert(entity: DeletedMessageEntity)

    /** Autore del kind:5 che ha chiesto l'eliminazione di questo rumorId, o null. */
    @Query("SELECT deleterPubkey FROM deleted_messages WHERE rumorId = :rumorId")
    suspend fun deleterOf(rumorId: String): String?
}
