package com.flectos.data.local

import android.app.Application
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.flectos.util.TestAndroidKeyStoreRule
import java.io.File
import kotlinx.coroutines.flow.first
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
class RelayRepositoryEncryptionTest {

    @get:Rule
    val keyStoreRule = TestAndroidKeyStoreRule()

    @Test
    fun `migrates legacy flectos_settings datastore to encrypted store and keeps isMutedBlocking working PRIV-11`() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.deleteSharedPreferences(RelayRepository.PREFS_NAME_ENC)
        RelayRepository.deleteLegacyDataStoreFiles(ctx)

        val owner = "a".repeat(64)
        val peer = "b".repeat(64)
        val customRelay = "wss://private-relay.example"
        val idLabel = RelayRepository.etichettaIdentita(owner)

        ctx.legacySettingsDataStore.edit {
            it[stringSetPreferencesKey("relay_list")] = setOf(customRelay)
            it[intPreferencesKey("relay_list_version")] = RelayRepository.RELAY_LIST_VERSION
            it[booleanPreferencesKey("show_external_avatars")] = true
            it[stringSetPreferencesKey("muted_chats_$idLabel")] = setOf(peer)
            it[stringPreferencesKey("inbox_host")] = "wss://my-inbox.example"
        }
        val legacyFile = RelayRepository.legacyDataStoreFile(ctx)
        assertTrue(legacyFile.exists())

        val repo = RelayRepository(ctx, KeystoreSecretCrypto())
        assertEquals(listOf(customRelay), repo.relays.first())
        assertTrue(repo.showExternalAvatars.first())
        assertEquals("wss://my-inbox.example", repo.inboxHost.first())
        assertTrue(repo.isMutedBlocking(owner, peer))
        assertFalse(legacyFile.exists())

        val encXml = File(File(ctx.applicationInfo.dataDir, "shared_prefs"), "flectos_settings_enc.xml").readText()
        assertFalse(encXml.contains(peer))
        assertFalse(encXml.contains("private-relay.example"))
        assertFalse(encXml.contains("my-inbox.example"))
    }
}
