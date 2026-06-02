package com.flectos.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.readStatusDataStore: DataStore<Preferences>
        by preferencesDataStore(name = "flectos_read_status")

/**
 * Persiste l'epoch (secondi) dell'ultima volta che l'utente ha aperto ogni
 * conversazione. Usato da ConversationViewModel per calcolare i messaggi
 * non letti e da ChatViewModel per aggiornare il timestamp all'apertura.
 *
 * Formato DataStore: stringa "pubkey1:ts1|pubkey2:ts2|…"
 * (le pubkey hex non contengono ':' né '|', quindi il formato è sicuro).
 */
@Singleton
class ReadStatusRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private val KEY = stringPreferencesKey("read_timestamps")
    }

    private fun parse(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split('|').mapNotNull { entry ->
            val idx = entry.indexOf(':')
            if (idx > 0) entry.substring(0, idx) to (entry.substring(idx + 1).toLongOrNull() ?: 0L)
            else null
        }.toMap()
    }

    private fun serialize(map: Map<String, Long>): String =
        map.entries.joinToString("|") { "${it.key}:${it.value}" }

    fun getAllLastRead(): Flow<Map<String, Long>> =
        context.readStatusDataStore.data.map { prefs -> parse(prefs[KEY]) }

    suspend fun markAsRead(pubkey: String) {
        context.readStatusDataStore.edit { prefs ->
            val current = parse(prefs[KEY]).toMutableMap()
            current[pubkey] = System.currentTimeMillis() / 1000
            prefs[KEY] = serialize(current)
        }
    }
}
