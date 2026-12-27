package com.flectos.data.push

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDefaultsPolicyTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        return dir
    }

    @Test
    fun `defaultModeFor segue il flavor`() {
        assertEquals(PushMode.GOOGLE, NotificationDefaultsPolicy.defaultModeFor(hasFcm = true))
        assertEquals(PushMode.DIRECT, NotificationDefaultsPolicy.defaultModeFor(hasFcm = false))
    }

    @Test
    fun `parseMode sanifica valori sconosciuti e GOOGLE su flavor senza FCM`() {
        assertEquals(PushMode.GOOGLE, NotificationDefaultsPolicy.parseMode(null, hasFcm = true))
        assertEquals(PushMode.DIRECT, NotificationDefaultsPolicy.parseMode(null, hasFcm = false))
        assertEquals(PushMode.GOOGLE, NotificationDefaultsPolicy.parseMode("UNKNOWN", hasFcm = true))
        assertEquals(PushMode.DIRECT, NotificationDefaultsPolicy.parseMode("UNKNOWN", hasFcm = false))
        assertEquals(PushMode.DIRECT, NotificationDefaultsPolicy.parseMode("GOOGLE", hasFcm = false))
        assertEquals(PushMode.GOOGLE, NotificationDefaultsPolicy.parseMode("GOOGLE", hasFcm = true))
        assertEquals(PushMode.OFF, NotificationDefaultsPolicy.parseMode("OFF", hasFcm = true))
        assertEquals(PushMode.UNIFIED_PUSH, NotificationDefaultsPolicy.parseMode("UNIFIED_PUSH", hasFcm = false))
    }

    @Test
    fun `nuova installazione non marca onboarding come completato e non fa cleanup`() {
        val foss = NotificationDefaultsPolicy.decideMigration(
            currentMigrationVersion = 0,
            hasFcm = false,
            storedRawMode = null,
            hasExistingPushPrefs = false,
            hasExistingKeys = false,
            hasExistingBatteryPromptPref = false,
            hasExistingDatabase = false,
        )
        assertTrue(foss.shouldRun)
        assertFalse(foss.isUpgrade)
        assertEquals(PushMode.DIRECT, foss.targetMode)
        assertFalse(foss.markOnboardingPromptCompleted)
        assertTrue(foss.resetBatteryBannerDismissed)
        assertNull(foss.cleanupPreviousMode)

        val play = NotificationDefaultsPolicy.decideMigration(
            currentMigrationVersion = 0,
            hasFcm = true,
            storedRawMode = null,
            hasExistingPushPrefs = false,
            hasExistingKeys = false,
            hasExistingBatteryPromptPref = false,
            hasExistingDatabase = false,
        )
        assertTrue(play.shouldRun)
        assertFalse(play.isUpgrade)
        assertEquals(PushMode.GOOGLE, play.targetMode)
        assertFalse(play.markOnboardingPromptCompleted)
        assertTrue(play.resetBatteryBannerDismissed)
        assertNull(play.cleanupPreviousMode)
    }

    @Test
    fun `upgrade riconosciuto da ciascuno dei quattro segnali`() {
        val signals = listOf(
            listOf(true, false, false, false),
            listOf(false, true, false, false),
            listOf(false, false, true, false),
            listOf(false, false, false, true),
        )
        for ((push, keys, battery, db) in signals) {
            val d = NotificationDefaultsPolicy.decideMigration(
                currentMigrationVersion = 0,
                hasFcm = false,
                storedRawMode = null,
                hasExistingPushPrefs = push,
                hasExistingKeys = keys,
                hasExistingBatteryPromptPref = battery,
                hasExistingDatabase = db,
            )
            assertTrue(d.shouldRun)
            assertTrue(d.isUpgrade)
            assertTrue(d.markOnboardingPromptCompleted)
            assertTrue(d.resetBatteryBannerDismissed)
            assertEquals(PushMode.DIRECT, d.targetMode)
            assertNull(d.cleanupPreviousMode)
        }
    }

    @Test
    fun `upgrade foss resetta OFF e UNIFIED_PUSH a DIRECT con cleanup`() {
        val fromOff = NotificationDefaultsPolicy.decideMigration(
            currentMigrationVersion = 0,
            hasFcm = false,
            storedRawMode = "OFF",
            hasExistingPushPrefs = true,
            hasExistingKeys = true,
            hasExistingBatteryPromptPref = false,
            hasExistingDatabase = true,
        )
        assertEquals(PushMode.DIRECT, fromOff.targetMode)
        assertEquals(PushMode.OFF, fromOff.cleanupPreviousMode)
        assertTrue(fromOff.markOnboardingPromptCompleted)

        val fromUp = NotificationDefaultsPolicy.decideMigration(
            currentMigrationVersion = 0,
            hasFcm = false,
            storedRawMode = "UNIFIED_PUSH",
            hasExistingPushPrefs = true,
            hasExistingKeys = true,
            hasExistingBatteryPromptPref = false,
            hasExistingDatabase = true,
        )
        assertEquals(PushMode.DIRECT, fromUp.targetMode)
        assertEquals(PushMode.UNIFIED_PUSH, fromUp.cleanupPreviousMode)
        assertTrue(fromUp.markOnboardingPromptCompleted)
    }

    @Test
    fun `upgrade play resetta OFF DIRECT e UNIFIED_PUSH a GOOGLE con cleanup`() {
        for (old in listOf(PushMode.OFF, PushMode.DIRECT, PushMode.UNIFIED_PUSH)) {
            val d = NotificationDefaultsPolicy.decideMigration(
                currentMigrationVersion = 0,
                hasFcm = true,
                storedRawMode = old.name,
                hasExistingPushPrefs = true,
                hasExistingKeys = true,
                hasExistingBatteryPromptPref = false,
                hasExistingDatabase = true,
            )
            assertTrue(d.shouldRun)
            assertTrue(d.isUpgrade)
            assertEquals(PushMode.GOOGLE, d.targetMode)
            assertEquals(old, d.cleanupPreviousMode)
            assertTrue(d.markOnboardingPromptCompleted)
        }
    }

    @Test
    fun `riavvio successivo non sovrascrive la scelta manuale`() {
        val d = NotificationDefaultsPolicy.decideMigration(
            currentMigrationVersion = NotificationDefaultsPolicy.CURRENT_MIGRATION_VERSION,
            hasFcm = true,
            storedRawMode = "OFF",
            hasExistingPushPrefs = true,
            hasExistingKeys = true,
            hasExistingBatteryPromptPref = true,
            hasExistingDatabase = true,
        )
        assertFalse(d.shouldRun)
        assertFalse(d.isUpgrade)
        assertEquals(PushMode.OFF, d.targetMode)
        assertFalse(d.markOnboardingPromptCompleted)
        assertFalse(d.resetBatteryBannerDismissed)
        assertNull(d.cleanupPreviousMode)
    }

    @Test
    fun `onboarding foss Android 13 chiede notifiche poi batteria solo se concesse`() {
        val first = OnboardingNotificationPromptPolicy.nextAction(
            onboardingPromptCompleted = false,
            sdkInt = 33,
            hasPostNotificationsPermission = false,
            postNotificationsRequestedThisFlow = false,
            mode = PushMode.DIRECT,
            hasFcm = false,
            isIgnoringBatteryOptimizations = false,
        )
        assertEquals(OnboardingPromptAction.REQUEST_POST_NOTIFICATIONS, first)

        val granted = OnboardingNotificationPromptPolicy.nextAction(
            onboardingPromptCompleted = false,
            sdkInt = 33,
            hasPostNotificationsPermission = true,
            postNotificationsRequestedThisFlow = true,
            mode = PushMode.DIRECT,
            hasFcm = false,
            isIgnoringBatteryOptimizations = false,
        )
        assertEquals(OnboardingPromptAction.REQUEST_BATTERY_OPTIMIZATION, granted)

        val denied = OnboardingNotificationPromptPolicy.nextAction(
            onboardingPromptCompleted = false,
            sdkInt = 33,
            hasPostNotificationsPermission = false,
            postNotificationsRequestedThisFlow = true,
            mode = PushMode.DIRECT,
            hasFcm = false,
            isIgnoringBatteryOptimizations = false,
        )
        assertEquals(OnboardingPromptAction.NONE, denied)
    }

    @Test
    fun `onboarding foss sotto Android 13 chiede direttamente batteria`() {
        val action = OnboardingNotificationPromptPolicy.nextAction(
            onboardingPromptCompleted = false,
            sdkInt = 32,
            hasPostNotificationsPermission = false,
            postNotificationsRequestedThisFlow = false,
            mode = PushMode.DIRECT,
            hasFcm = false,
            isIgnoringBatteryOptimizations = false,
        )
        assertEquals(OnboardingPromptAction.REQUEST_BATTERY_OPTIMIZATION, action)
    }

    @Test
    fun `onboarding play chiede solo POST_NOTIFICATIONS e mai batteria`() {
        val api33 = OnboardingNotificationPromptPolicy.nextAction(
            onboardingPromptCompleted = false,
            sdkInt = 33,
            hasPostNotificationsPermission = false,
            postNotificationsRequestedThisFlow = false,
            mode = PushMode.GOOGLE,
            hasFcm = true,
            isIgnoringBatteryOptimizations = false,
        )
        assertEquals(OnboardingPromptAction.REQUEST_POST_NOTIFICATIONS, api33)

        val api33Granted = OnboardingNotificationPromptPolicy.nextAction(
            onboardingPromptCompleted = false,
            sdkInt = 33,
            hasPostNotificationsPermission = true,
            postNotificationsRequestedThisFlow = true,
            mode = PushMode.GOOGLE,
            hasFcm = true,
            isIgnoringBatteryOptimizations = false,
        )
        assertEquals(OnboardingPromptAction.NONE, api33Granted)

        val api32 = OnboardingNotificationPromptPolicy.nextAction(
            onboardingPromptCompleted = false,
            sdkInt = 32,
            hasPostNotificationsPermission = false,
            postNotificationsRequestedThisFlow = false,
            mode = PushMode.GOOGLE,
            hasFcm = true,
            isIgnoringBatteryOptimizations = false,
        )
        assertEquals(OnboardingPromptAction.NONE, api32)
    }

    @Test
    fun `dopo upgrade o completamento nessun popup automatico`() {
        assertEquals(
            OnboardingPromptAction.NONE,
            OnboardingNotificationPromptPolicy.nextAction(
                onboardingPromptCompleted = true,
                sdkInt = 33,
                hasPostNotificationsPermission = false,
                postNotificationsRequestedThisFlow = false,
                mode = PushMode.DIRECT,
                hasFcm = false,
                isIgnoringBatteryOptimizations = false,
            ),
        )
    }

    @Test
    fun `banner batteria visibilita in lista chat e impostazioni e reset su cambio modalita`() {
        assertTrue(BatteryBannerPolicy.shouldShowInChatList(PushMode.DIRECT, false, false, false))
        assertFalse(BatteryBannerPolicy.shouldShowInChatList(PushMode.DIRECT, false, false, true))
        assertFalse(BatteryBannerPolicy.shouldShowInChatList(PushMode.DIRECT, false, true, false))
        assertFalse(BatteryBannerPolicy.shouldShowInChatList(PushMode.DIRECT, true, false, false))
        assertFalse(BatteryBannerPolicy.shouldShowInChatList(PushMode.GOOGLE, false, false, false))

        assertTrue(BatteryBannerPolicy.shouldShowInNotificationSettings(PushMode.DIRECT, false))
        assertFalse(BatteryBannerPolicy.shouldShowInNotificationSettings(PushMode.DIRECT, true))
        assertFalse(BatteryBannerPolicy.shouldShowInNotificationSettings(PushMode.GOOGLE, false))

        assertTrue(BatteryBannerPolicy.shouldResetDismissedOnModeChange(PushMode.GOOGLE, PushMode.DIRECT))
        assertTrue(BatteryBannerPolicy.shouldResetDismissedOnModeChange(PushMode.OFF, PushMode.DIRECT))
        assertFalse(BatteryBannerPolicy.shouldResetDismissedOnModeChange(PushMode.DIRECT, PushMode.DIRECT))
        assertFalse(BatteryBannerPolicy.shouldResetDismissedOnModeChange(PushMode.DIRECT, PushMode.OFF))
    }

    @Test
    fun `manifest sorgente mantengono isolamento REQUEST_IGNORE_BATTERY_OPTIMIZATIONS e FCM`() {
        val root = repoRoot()
        val mainManifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        val playManifest = File(root, "app/src/play/AndroidManifest.xml").readText()
        val directPlayManifest = File(root, "app/src/directPlay/AndroidManifest.xml").readText()
        val fossManifest = File(root, "app/src/foss/AndroidManifest.xml").readText()
        val directFossManifest = File(root, "app/src/directFoss/AndroidManifest.xml").readText()

        assertFalse(mainManifest.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertFalse(playManifest.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(directPlayManifest.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(fossManifest.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(directFossManifest.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(playManifest.contains("FlectosFirebaseService"))
        assertTrue(directPlayManifest.contains("FlectosFirebaseService"))
        assertFalse(fossManifest.contains("FlectosFirebaseService"))
        assertFalse(directFossManifest.contains("FlectosFirebaseService"))
    }

    @Test
    fun `shouldFallbackFromGoogleOnAppStart attiva fallback solo per GOOGLE non disponibile o 503`() {
        assertTrue(
            NotificationDefaultsPolicy.shouldFallbackFromGoogleOnAppStart(
                PushMode.GOOGLE,
                PushSyncResult.NOT_AVAILABLE,
            )
        )
        assertTrue(
            NotificationDefaultsPolicy.shouldFallbackFromGoogleOnAppStart(
                PushMode.GOOGLE,
                PushSyncResult.SERVER_NOT_CONFIGURED,
            )
        )
        assertFalse(
            NotificationDefaultsPolicy.shouldFallbackFromGoogleOnAppStart(
                PushMode.GOOGLE,
                PushSyncResult.OK,
            )
        )
        assertFalse(
            NotificationDefaultsPolicy.shouldFallbackFromGoogleOnAppStart(
                PushMode.GOOGLE,
                PushSyncResult.FAILED,
            )
        )
        assertFalse(
            NotificationDefaultsPolicy.shouldFallbackFromGoogleOnAppStart(
                PushMode.GOOGLE,
                PushSyncResult.WAITING_DISTRIBUTOR,
            )
        )
        for (mode in listOf(PushMode.DIRECT, PushMode.UNIFIED_PUSH, PushMode.OFF)) {
            for (result in PushSyncResult.entries) {
                assertFalse(
                    NotificationDefaultsPolicy.shouldFallbackFromGoogleOnAppStart(mode, result)
                )
            }
        }
    }
}
