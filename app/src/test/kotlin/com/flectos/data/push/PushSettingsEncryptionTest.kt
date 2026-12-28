package com.flectos.data.push

import android.app.Application
import android.content.Context
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.flectos.util.TestAndroidKeyStoreRule
import java.io.File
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
class PushSettingsEncryptionTest {

    @get:Rule
    val keyStoreRule = TestAndroidKeyStoreRule()

    @Test
    fun `migrates legacy plaintext flectos_push to encrypted store and deletes plaintext file PRIV-11`() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.deleteSharedPreferences(PushSettings.LEGACY_FILE)
        ctx.deleteSharedPreferences(PushSettings.FILE_ENC)
        val crypto = KeystoreSecretCrypto()
        val pubkey = "a".repeat(64)
        val authSecret = "super-secret-up-auth-token"
        val endpoint = "https://ntfy.example/topic123"

        ctx.getSharedPreferences(PushSettings.LEGACY_FILE, Context.MODE_PRIVATE).edit()
            .putString("mode", PushMode.UNIFIED_PUSH.name)
            .putString("content", NotificationContent.NAME_AND_TEXT.name)
            .putString("up_url", endpoint)
            .putString("up_p256dh", "p256dh-key-val")
            .putString("up_auth", authSecret)
            .putString("reg_pubkey", pubkey)
            .putString("reg_endpoint", endpoint)
            .putString("reg_fingerprint", "fp-123")
            .commit()

        val prefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        assertTrue(File(prefsDir, "flectos_push.xml").exists())

        val settings = PushSettings(ctx, hasFcm = false, keystoreCrypto = crypto)
        assertEquals(PushMode.UNIFIED_PUSH, settings.mode.value)
        assertEquals(NotificationContent.NAME_AND_TEXT, settings.content.value)
        assertEquals(UnifiedPushEndpoint(endpoint, "p256dh-key-val", authSecret), settings.unifiedPushEndpoint)
        assertEquals(PushRegistration(pubkey, endpoint, "fp-123"), settings.registration)
        assertFalse("legacy plaintext flectos_push.xml should be deleted", File(prefsDir, "flectos_push.xml").exists())

        val rawEncFile = File(prefsDir, "flectos_push_enc.xml").readText()
        assertFalse(rawEncFile.contains(pubkey))
        assertFalse(rawEncFile.contains(authSecret))
        assertFalse(rawEncFile.contains("ntfy.example"))
    }
}
