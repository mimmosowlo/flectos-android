package com.flectos.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.biometricDataStore: DataStore<Preferences>
    by preferencesDataStore(name = "flectos_biometric")

@Singleton
class BiometricRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private val KEY_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
    }

    val isEnabled: Flow<Boolean> = context.biometricDataStore.data
        .map { prefs -> prefs[KEY_ENABLED] ?: false }

    suspend fun setEnabled(enabled: Boolean) {
        context.biometricDataStore.edit { prefs -> prefs[KEY_ENABLED] = enabled }
    }
}
