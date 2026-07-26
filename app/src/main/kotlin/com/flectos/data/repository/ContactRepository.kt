package com.flectos.data.repository

import com.flectos.data.local.ContactDao
import com.flectos.data.local.entities.ContactEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ContactRepository @Inject constructor(
    private val contactDao: ContactDao,
    private val nicknameSync: NicknameSyncRepository,
) {
    fun getNickname(pubkey: String): Flow<String?> =
        contactDao.getContact(pubkey).map { it?.nickname }

    fun getAllNicknames(): Flow<Map<String, String>> =
        contactDao.getAllContacts().map { list -> list.associate { it.pubkey to it.nickname } }

    suspend fun setNickname(pubkey: String, nickname: String) {
        val trimmed = nickname.trim()
        if (trimmed.isEmpty()) contactDao.delete(pubkey)
        else contactDao.upsert(ContactEntity(pubkey, trimmed))
        nicknameSync.push() // sync opt-in cross-device (no-op se disattivato)
    }
}
