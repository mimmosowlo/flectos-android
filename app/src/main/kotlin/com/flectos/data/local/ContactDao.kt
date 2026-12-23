package com.flectos.data.local

import androidx.room.*
import com.flectos.data.local.entities.ContactEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ContactDao {

    @Query("SELECT * FROM contacts WHERE pubkey = :pubkey")
    fun getContact(pubkey: String): Flow<ContactEntity?>

    @Query("SELECT * FROM contacts WHERE pubkey = :pubkey")
    suspend fun getContactOnce(pubkey: String): ContactEntity?

    @Query("SELECT * FROM contacts")
    fun getAllContacts(): Flow<List<ContactEntity>>

    // Backup: variante suspend (non Flow).
    @Query("SELECT * FROM contacts")
    suspend fun getAll(): List<ContactEntity>

    @Upsert
    suspend fun upsert(contact: ContactEntity)

    // Bulk insert per il restore del backup.
    @Upsert
    suspend fun upsertAll(rows: List<ContactEntity>)

    @Query("DELETE FROM contacts WHERE pubkey = :pubkey")
    suspend fun delete(pubkey: String)

    /** Cancella TUTTI i contatti. Usato dal logout per non lasciare residui tra identità. */
    @Query("DELETE FROM contacts")
    suspend fun clearAll()
}
