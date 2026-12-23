package com.flectos.data.repository

import com.flectos.data.local.DraftDao
import com.flectos.data.local.entities.DraftEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bozze locali per conversazione/gruppo salvate nel database Room cifrato
 * (SQLCipher). Lo scope dedicato garantisce che il flush in `onDispose` non
 * venga cancellato dalla chiusura del `viewModelScope`.
 */
@Singleton
class DraftRepository @Inject constructor(
    private val draftDao: DraftDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun get(conversationId: String): String {
        if (conversationId.isBlank()) return ""
        return draftDao.get(conversationId).orEmpty()
    }

    fun observeAll(): Flow<Map<String, String>> =
        draftDao.observeAll().map { rows ->
            rows.filter { it.text.isNotBlank() }.associate { it.conversationId to it.text }
        }

    fun saveAsync(conversationId: String, text: String) {
        if (conversationId.isBlank()) return
        scope.launch {
            runCatching {
                if (text.isBlank()) {
                    draftDao.delete(conversationId)
                } else {
                    draftDao.upsert(
                        DraftEntity(
                            conversationId = conversationId,
                            text = text,
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                }
            }
        }
    }

    suspend fun delete(conversationId: String) {
        if (conversationId.isBlank()) return
        draftDao.delete(conversationId)
    }
}
