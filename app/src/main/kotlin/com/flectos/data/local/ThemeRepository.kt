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

enum class ThemePreference { SYSTEM, LIGHT, DARK }

private val Context.themeDataStore: DataStore<Preferences>
    by preferencesDataStore(name = "flectos_theme")

@Singleton
class ThemeRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private val KEY = stringPreferencesKey("theme_preference")
    }

    fun getTheme(): Flow<ThemePreference> = context.themeDataStore.data.map { prefs ->
        when (prefs[KEY]) {
            ThemePreference.LIGHT.name -> ThemePreference.LIGHT
            ThemePreference.DARK.name  -> ThemePreference.DARK
            else                       -> ThemePreference.SYSTEM
        }
    }

    suspend fun setTheme(pref: ThemePreference) {
        context.themeDataStore.edit { it[KEY] = pref.name }
    }
}
