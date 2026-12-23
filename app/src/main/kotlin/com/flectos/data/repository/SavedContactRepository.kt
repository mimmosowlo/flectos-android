package com.flectos.data.repository

import com.flectos.data.local.SavedContactDao
import com.flectos.data.local.entities.SavedContactEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Rubrica (parità web). Contatti salvati localmente (DB per-account, SQLCipher), mai
 * pubblicati come contact list NIP-02 kind:3. Sync cifrato NIP-51 kind:30000 = fase futura.
 */
@Singleton
class SavedContactRepository @Inject constructor(
    private val dao: SavedContactDao,
    private val contactSync: ContactSyncRepository,
) {
    fun contacts(): Flow<List<SavedContactEntity>> = dao.getAll()

    fun contactPubkeys(): Flow<Set<String>> =
        dao.getAll().map { list -> list.map { it.pubkey }.toSet() }

    suspend fun isSaved(pubkey: String): Boolean = dao.isSaved(pubkey)

    suspend fun save(pubkey: String) {
        dao.upsert(SavedContactEntity(pubkey, System.currentTimeMillis() / 1000))
        contactSync.push() // sync opt-in (no-op se disattivato)
    }

    suspend fun remove(pubkey: String) {
        dao.delete(pubkey)
        contactSync.push()
    }
}
