package com.flectos.data.local

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
        private val KEY_ENABLED        = booleanPreferencesKey("biometric_lock_enabled")
        private val KEY_ENC_PASSPHRASE = stringPreferencesKey("biometric_enc_passphrase_b64")
        private val KEY_ENC_IV         = stringPreferencesKey("biometric_enc_iv_b64")
    }

    @Volatile private var cachedEnabled: Boolean = false
    @Volatile private var cachedHasPassphrase: Boolean = false
    @Volatile private var cacheWarmed: Boolean = false

    fun isCacheWarmed(): Boolean = cacheWarmed

    fun isConfiguredCached(): Boolean = cachedEnabled && cachedHasPassphrase

    val isEnabled: Flow<Boolean> = context.biometricDataStore.data
        .map { prefs ->
            val enabled = prefs[KEY_ENABLED] ?: false
            cachedEnabled = enabled
            cachedHasPassphrase = prefs[KEY_ENC_PASSPHRASE] != null && prefs[KEY_ENC_IV] != null
            cacheWarmed = true
            enabled
        }

    suspend fun setEnabled(enabled: Boolean) {
        context.biometricDataStore.edit { prefs -> prefs[KEY_ENABLED] = enabled }
        cachedEnabled = enabled
        cacheWarmed = true
    }

    /** Salva la passphrase del DB cifrata con la chiave biometrica AndroidKeyStore. */
    suspend fun setEncryptedPassphrase(ciphertext: ByteArray, iv: ByteArray) {
        context.biometricDataStore.edit { prefs ->
            prefs[KEY_ENC_PASSPHRASE] = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
            prefs[KEY_ENC_IV]         = Base64.encodeToString(iv, Base64.NO_WRAP)
        }
        cachedHasPassphrase = true
        cacheWarmed = true
    }

    /** Restituisce (ciphertext, iv) o null se non presenti. */
    suspend fun getEncryptedPassphrase(): Pair<ByteArray, ByteArray>? {
        val prefs = context.biometricDataStore.data.first()
        val ct = prefs[KEY_ENC_PASSPHRASE]?.let { Base64.decode(it, Base64.NO_WRAP) }
        val iv = prefs[KEY_ENC_IV]?.let    { Base64.decode(it, Base64.NO_WRAP) }
        cachedEnabled = prefs[KEY_ENABLED] ?: false
        cachedHasPassphrase = ct != null && iv != null
        cacheWarmed = true
        if (ct == null || iv == null) return null
        return Pair(ct, iv)
    }

    suspend fun clearEncryptedPassphrase() {
        context.biometricDataStore.edit { prefs ->
            prefs.remove(KEY_ENC_PASSPHRASE)
            prefs.remove(KEY_ENC_IV)
        }
        cachedHasPassphrase = false
        cacheWarmed = true
    }
}
