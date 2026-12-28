package com.flectos.data.local

import android.app.Application
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.flectos.util.TestAndroidKeyStoreRule
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CallSettingsEncryptionTest {

    @get:Rule
    val keyStoreRule = TestAndroidKeyStoreRule()

    @Test
    fun `migrates legacy flectos_calls datastore with TURN credentials to encrypted store PRIV-11`() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.deleteSharedPreferences(CallSettingsRepository.PREFS_NAME_ENC)
        CallSettingsRepository.deleteLegacyDataStoreFiles(ctx)

        val turnUrl = "turns:turn.secret.example:5349"
        val turnUser = "turn-user-42"
        val turnCred = "turn-password-secret"

        ctx.legacyCallSettingsDataStore.edit {
            it[booleanPreferencesKey("calls_enabled")] = true
            it[booleanPreferencesKey("video_calls_enabled")] = true
            it[stringPreferencesKey("calls_allow_from")] = CallsAllowFrom.EVERYONE.name
            it[booleanPreferencesKey("calls_force_relay")] = true
            it[booleanPreferencesKey("calls_relay_strangers")] = true
            it[stringPreferencesKey("calls_turn_url")] = turnUrl
            it[stringPreferencesKey("calls_turn_username")] = turnUser
            it[stringPreferencesKey("calls_turn_credential")] = turnCred
        }
        val legacyFile = CallSettingsRepository.legacyDataStoreFile(ctx)
        assertTrue(legacyFile.exists())

        val repo = CallSettingsRepository(ctx, KeystoreSecretCrypto())
        val loaded = repo.current()
        assertEquals(
            CallSettings(
                callsEnabled = true,
                videoCallsEnabled = true,
                allowFrom = CallsAllowFrom.EVERYONE,
                forceRelay = true,
                relayStrangers = true,
                turnUrl = turnUrl,
                turnUsername = turnUser,
                turnCredential = turnCred,
            ),
            loaded,
        )
        assertFalse("legacy flectos_calls.preferences_pb should be deleted", legacyFile.exists())

        val encXml = File(File(ctx.applicationInfo.dataDir, "shared_prefs"), "flectos_calls_enc.xml").readText()
        assertFalse(encXml.contains(turnUrl))
        assertFalse(encXml.contains(turnUser))
        assertFalse(encXml.contains(turnCred))
    }
}
