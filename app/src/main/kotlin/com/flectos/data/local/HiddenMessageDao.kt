package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flectos.data.local.entities.HiddenMessageEntity

@Dao
interface HiddenMessageDao {
    @Upsert
    suspend fun upsert(entity: HiddenMessageEntity)

    /** True se QUESTA identità ha eliminato in locale il messaggio con questo id. */
    @Query("SELECT EXISTS(SELECT 1 FROM hidden_messages WHERE messageId = :messageId AND ownerPubkey = :owner)")
    suspend fun isHidden(messageId: String, owner: String): Boolean

    @Query("DELETE FROM hidden_messages")
    suspend fun clearAll()

    // Backup: dump/restore wholesale.
    @Query("SELECT * FROM hidden_messages")
    suspend fun getAll(): List<HiddenMessageEntity>

    @Upsert
    suspend fun upsertAll(rows: List<HiddenMessageEntity>)
}
