package com.flectos.data.push

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.flectos.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class BatteryExemptionAction {
    REQUEST_DIRECT_EXEMPTION,
    OPEN_BATTERY_SETTINGS,
}

/**
 * Resolves battery optimization status and launches the flavor-appropriate system flow:
 *  - `play`: opens system battery optimization settings (no `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
 *    permission is declared in `src/play/AndroidManifest.xml` for Google Play policy compliance).
 *  - `directPlay`, `foss`, `directFoss`: requests direct exemption with fallback to settings.
 */
object BatteryOptimizationHelper {

    private const val TAG = "BatteryOptHelper"

    fun canRequestDirectExemption(flavor: String = BuildConfig.FLAVOR): Boolean =
        flavor != "play"

    fun exemptionActionFor(flavor: String = BuildConfig.FLAVOR): BatteryExemptionAction =
        if (canRequestDirectExemption(flavor)) {
            BatteryExemptionAction.REQUEST_DIRECT_EXEMPTION
        } else {
            BatteryExemptionAction.OPEN_BATTERY_SETTINGS
        }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true

    @SuppressLint("BatteryLife")
    fun buildExemptionIntents(
        packageName: String,
        flavor: String = BuildConfig.FLAVOR,
    ): List<Intent> {
        val packageUri = Uri.fromParts("package", packageName, null)
        return when (exemptionActionFor(flavor)) {
            BatteryExemptionAction.REQUEST_DIRECT_EXEMPTION -> listOf(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
            )
            BatteryExemptionAction.OPEN_BATTERY_SETTINGS -> listOf(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
            )
        }
    }

    fun openExemptionFlow(
        context: Context,
        flavor: String = BuildConfig.FLAVOR,
    ): Boolean {
        val intents = buildExemptionIntents(context.packageName, flavor)
        for (intent in intents) {
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Try next fallback screen.
            } catch (_: SecurityException) {
                // Permission missing or activity restricted: try next fallback screen.
            }
        }
        Log.w(TAG, "Unable to open any battery optimization settings screen for flavor=$flavor")
        return false
    }
}

@Singleton
class BatteryOptimizationMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val _isIgnoring = MutableStateFlow(
        BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
    )
    val isIgnoring: StateFlow<Boolean> = _isIgnoring.asStateFlow()

    fun refresh() {
        _isIgnoring.value = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
    }
}
