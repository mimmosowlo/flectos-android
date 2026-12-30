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
        private const val CACHE_PREFS = "flectos_theme_cache"
        private const val CACHE_KEY = "theme_preference"
    }

    private val cachePrefs = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)

    private fun parseTheme(raw: String?): ThemePreference = when (raw) {
        ThemePreference.LIGHT.name -> ThemePreference.LIGHT
        ThemePreference.DARK.name  -> ThemePreference.DARK
        else                       -> ThemePreference.SYSTEM
    }

    fun getCachedTheme(): ThemePreference = parseTheme(cachePrefs.getString(CACHE_KEY, null))

    fun getTheme(): Flow<ThemePreference> = context.themeDataStore.data.map { prefs ->
        val raw = prefs[KEY]
        val theme = parseTheme(raw)
        if (cachePrefs.getString(CACHE_KEY, null) != theme.name) {
            cachePrefs.edit().putString(CACHE_KEY, theme.name).apply()
        }
        theme
    }

    suspend fun setTheme(pref: ThemePreference) {
        cachePrefs.edit().putString(CACHE_KEY, pref.name).apply()
        context.themeDataStore.edit { it[KEY] = pref.name }
    }
}
