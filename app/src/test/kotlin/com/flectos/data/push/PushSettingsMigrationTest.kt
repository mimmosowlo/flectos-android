package com.flectos.data.push

import android.app.Application
import android.content.Context
import android.provider.Settings
import com.flectos.data.repository.AccountsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PushSettingsMigrationTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun pushPrefs() = context.getSharedPreferences("flectos_push", Context.MODE_PRIVATE)

    @Before
    fun clearState() {
        pushPrefs().edit().clear().commit()
        context.getSharedPreferences(PushSettings.LEGACY_KEYS_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(PushSettings.LEGACY_UI_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getDatabasePath(AccountsRepository.LEGACY_DB_NAME).delete()
    }

    @Test
    fun `nuova installazione foss e play inizializza default e abilita onboarding`() {
        val fossDecision = PushSettings.migrateIfNeeded(context, hasFcm = false)
        assertTrue(fossDecision.shouldRun)
        assertFalse(fossDecision.isUpgrade)
        assertEquals(PushMode.DIRECT, fossDecision.targetMode)
        val fossSettings = PushSettings(pushPrefs(), hasFcm = false)
        assertEquals(PushMode.DIRECT, fossSettings.mode.value)
        assertFalse(fossSettings.onboardingPromptCompleted.value)
        assertFalse(fossSettings.batteryBannerDismissed.value)
        assertNull(fossSettings.pendingMigrationCleanupFrom)

        pushPrefs().edit().clear().commit()
        val playDecision = PushSettings.migrateIfNeeded(context, hasFcm = true)
        assertTrue(playDecision.shouldRun)
        assertFalse(playDecision.isUpgrade)
        assertEquals(PushMode.GOOGLE, playDecision.targetMode)
        val playSettings = PushSettings(pushPrefs(), hasFcm = true)
        assertEquals(PushMode.GOOGLE, playSettings.mode.value)
        assertFalse(playSettings.onboardingPromptCompleted.value)
        assertNull(playSettings.pendingMigrationCleanupFrom)
    }

    @Test
    fun `upgrade foss da OFF e UNIFIED_PUSH resetta a DIRECT senza popup onboarding`() {
        val prefs = pushPrefs()
        prefs.edit().putString("mode", PushMode.OFF.name).commit()

        val fromOff = PushSettings.migrateIfNeeded(context, hasFcm = false)
        assertTrue(fromOff.isUpgrade)
        assertEquals(PushMode.DIRECT, fromOff.targetMode)
        assertEquals(PushMode.OFF, fromOff.cleanupPreviousMode)
        val settingsOff = PushSettings(pushPrefs(), hasFcm = false)
        assertEquals(PushMode.DIRECT, settingsOff.mode.value)
        assertTrue(settingsOff.onboardingPromptCompleted.value)
        assertFalse(settingsOff.batteryBannerDismissed.value)
        assertEquals(PushMode.OFF, settingsOff.pendingMigrationCleanupFrom)

        prefs.edit().clear().putString("mode", PushMode.UNIFIED_PUSH.name).commit()
        val fromUp = PushSettings.migrateIfNeeded(context, hasFcm = false)
        assertTrue(fromUp.isUpgrade)
        assertEquals(PushMode.DIRECT, fromUp.targetMode)
        assertEquals(PushMode.UNIFIED_PUSH, fromUp.cleanupPreviousMode)
        val settingsUp = PushSettings(pushPrefs(), hasFcm = false)
        assertEquals(PushMode.DIRECT, settingsUp.mode.value)
        assertTrue(settingsUp.onboardingPromptCompleted.value)
        assertEquals(PushMode.UNIFIED_PUSH, settingsUp.pendingMigrationCleanupFrom)
    }

    @Test
    fun `upgrade play da OFF DIRECT UNIFIED_PUSH resetta a GOOGLE`() {
        val prefs = pushPrefs()
        for (old in listOf(PushMode.OFF, PushMode.DIRECT, PushMode.UNIFIED_PUSH)) {
            prefs.edit().clear().putString("mode", old.name).commit()
            val decision = PushSettings.migrateIfNeeded(context, hasFcm = true)
            assertTrue(decision.isUpgrade)
            assertEquals(PushMode.GOOGLE, decision.targetMode)
            assertEquals(old, decision.cleanupPreviousMode)
            val settings = PushSettings(pushPrefs(), hasFcm = true)
            assertEquals(PushMode.GOOGLE, settings.mode.value)
            assertTrue(settings.onboardingPromptCompleted.value)
            assertEquals(old, settings.pendingMigrationCleanupFrom)
        }
    }

    @Test
    fun `upgrade rilevato solo da flectos_keys_v2 o battery_opt_asked o db`() {
        val pushPrefs = pushPrefs()
        val keyPrefs = context.getSharedPreferences(PushSettings.LEGACY_KEYS_PREFS, Context.MODE_PRIVATE)
        val uiPrefs = context.getSharedPreferences(PushSettings.LEGACY_UI_PREFS, Context.MODE_PRIVATE)

        keyPrefs.edit().putString(PushSettings.LEGACY_KEY_PUBLIC, "cipher").commit()
        assertTrue(PushSettings.migrateIfNeeded(context, hasFcm = true).isUpgrade)
        keyPrefs.edit().clear().commit()
        pushPrefs.edit().clear().commit()

        uiPrefs.edit().putBoolean(PushSettings.LEGACY_BATTERY_OPT_ASKED, true).commit()
        assertTrue(PushSettings.migrateIfNeeded(context, hasFcm = false).isUpgrade)
        uiPrefs.edit().clear().commit()
        pushPrefs.edit().clear().commit()

        val dbFile = context.getDatabasePath(AccountsRepository.LEGACY_DB_NAME)
        dbFile.parentFile?.mkdirs()
        dbFile.writeText("stub")
        assertTrue(PushSettings.migrateIfNeeded(context, hasFcm = false).isUpgrade)
        dbFile.delete()
    }

    @Test
    fun `scelta manuale dopo reset non viene sovrascritta ai riavvii`() {
        val pushPrefs = pushPrefs()
        pushPrefs.edit().putString("mode", PushMode.OFF.name).commit()

        PushSettings.migrateIfNeeded(context, hasFcm = true)
        val settingsAfterReset = PushSettings(pushPrefs(), hasFcm = true)
        assertEquals(PushMode.GOOGLE, settingsAfterReset.mode.value)

        settingsAfterReset.setMode(PushMode.OFF)
        val secondRun = PushSettings.migrateIfNeeded(context, hasFcm = true)
        assertFalse(secondRun.shouldRun)
        assertEquals(PushMode.OFF, PushSettings(pushPrefs(), hasFcm = true).mode.value)
    }

    @Test
    fun `chiusura banner batteria persiste su nuova istanza PushSettings`() {
        PushSettings.migrateIfNeeded(context, hasFcm = false)
        val first = PushSettings(pushPrefs(), hasFcm = false)
        assertFalse(first.batteryBannerDismissed.value)

        first.setBatteryBannerDismissed(true)
        val reloaded = PushSettings(pushPrefs(), hasFcm = false)
        assertTrue(reloaded.batteryBannerDismissed.value)
    }

    @Test
    fun `intent esenzione batteria rispettano policy play vs altri flavor`() {
        val playIntents = BatteryOptimizationHelper.buildExemptionIntents("com.flectos.app", flavor = "play")
        assertEquals(BatteryExemptionAction.OPEN_BATTERY_SETTINGS, BatteryOptimizationHelper.exemptionActionFor("play"))
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, playIntents.first().action)
        assertFalse(playIntents.any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })

        for (flavor in listOf("directPlay", "foss", "directFoss")) {
            val intents = BatteryOptimizationHelper.buildExemptionIntents("com.flectos.app", flavor = flavor)
            assertEquals(
                BatteryExemptionAction.REQUEST_DIRECT_EXEMPTION,
                BatteryOptimizationHelper.exemptionActionFor(flavor),
            )
            assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intents.first().action)
            assertEquals("package:com.flectos.app", intents.first().data.toString())
            assertTrue(intents.any { it.action == Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS })
        }
    }
}
