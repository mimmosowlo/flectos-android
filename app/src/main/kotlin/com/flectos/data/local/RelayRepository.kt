package com.flectos.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "flectos_settings")

@Singleton
class RelayRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        val DEFAULT_RELAYS = listOf(
            "wss://relay.damus.io",
            "wss://nos.lol",
            "wss://relay.primal.net",
            "wss://relay.nostr.band"
        )
        private val RELAY_KEY = stringSetPreferencesKey("relay_list")
    }

    val relays: Flow<List<String>> = context.dataStore.data
        .map { prefs ->
            prefs[RELAY_KEY]?.toList()?.sorted() ?: DEFAULT_RELAYS
        }

    suspend fun addRelay(url: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[RELAY_KEY] ?: DEFAULT_RELAYS.toSet()
            prefs[RELAY_KEY] = current + url
        }
    }

    suspend fun removeRelay(url: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[RELAY_KEY] ?: DEFAULT_RELAYS.toSet()
            val updated = current - url
            // Non permettere lista vuota
            prefs[RELAY_KEY] = if (updated.isEmpty()) DEFAULT_RELAYS.toSet() else updated
        }
    }

    suspend fun resetToDefaults() {
        context.dataStore.edit { prefs ->
            prefs[RELAY_KEY] = DEFAULT_RELAYS.toSet()
        }
    }
}
