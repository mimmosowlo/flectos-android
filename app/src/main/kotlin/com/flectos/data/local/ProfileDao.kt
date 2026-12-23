package com.flectos.data.local

import androidx.room.*
import com.flectos.data.local.entities.ProfileEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {

    @Query("SELECT * FROM profiles WHERE pubkey = :pubkey")
    fun getProfile(pubkey: String): Flow<ProfileEntity?>

    @Query("SELECT * FROM profiles WHERE pubkey IN (:pubkeys)")
    fun getProfiles(pubkeys: List<String>): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles WHERE pubkey = :pubkey")
    suspend fun getProfileOnce(pubkey: String): ProfileEntity?

    @Upsert
    suspend fun upsert(profile: ProfileEntity)

    // Backup: dump e bulk restore.
    @Query("SELECT * FROM profiles")
    suspend fun getAll(): List<ProfileEntity>

    @Upsert
    suspend fun upsertAll(rows: List<ProfileEntity>)

    /**
     * Verifica NIP-05 indipendente dal fetch del kind:0: aggiorna solo i campi
     * di verifica, preservando il resto del profilo già in cache.
     */
    @Query("UPDATE profiles SET nip05Verified = :verified, nip05VerifiedAt = :at WHERE pubkey = :pubkey")
    suspend fun updateNip05Verified(pubkey: String, verified: Boolean, at: Long)

    @Query("DELETE FROM profiles")
    suspend fun clearAll()
}
