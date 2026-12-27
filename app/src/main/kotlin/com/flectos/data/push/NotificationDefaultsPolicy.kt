package com.flectos.data.push

/**
 * Pure policies for flavor default push mode, one-time upgrade migration,
 * post-onboarding permission prompts, and battery optimization banner visibility.
 */
object NotificationDefaultsPolicy {

    const val CURRENT_MIGRATION_VERSION = 1

    fun defaultModeFor(hasFcm: Boolean): PushMode =
        if (hasFcm) PushMode.GOOGLE else PushMode.DIRECT

    fun parseMode(raw: String?, hasFcm: Boolean): PushMode {
        val parsed = PushMode.entries.firstOrNull { it.name == raw } ?: return defaultModeFor(hasFcm)
        return if (parsed == PushMode.GOOGLE && !hasFcm) PushMode.DIRECT else parsed
    }

    fun shouldFallbackFromGoogleOnAppStart(
        mode: PushMode,
        result: PushSyncResult,
    ): Boolean = mode == PushMode.GOOGLE &&
        (result == PushSyncResult.NOT_AVAILABLE || result == PushSyncResult.SERVER_NOT_CONFIGURED)

    data class MigrationDecision(
        val shouldRun: Boolean,
        val isUpgrade: Boolean,
        val targetMode: PushMode,
        val markOnboardingPromptCompleted: Boolean,
        val resetBatteryBannerDismissed: Boolean,
        val cleanupPreviousMode: PushMode?,
    )

    fun decideMigration(
        currentMigrationVersion: Int,
        hasFcm: Boolean,
        storedRawMode: String?,
        hasExistingPushPrefs: Boolean,
        hasExistingKeys: Boolean,
        hasExistingBatteryPromptPref: Boolean,
        hasExistingDatabase: Boolean,
    ): MigrationDecision {
        if (currentMigrationVersion >= CURRENT_MIGRATION_VERSION) {
            return MigrationDecision(
                shouldRun = false,
                isUpgrade = false,
                targetMode = parseMode(storedRawMode, hasFcm),
                markOnboardingPromptCompleted = false,
                resetBatteryBannerDismissed = false,
                cleanupPreviousMode = null,
            )
        }

        val targetMode = defaultModeFor(hasFcm)
        val isUpgrade = hasExistingKeys || hasExistingPushPrefs || hasExistingBatteryPromptPref || hasExistingDatabase
        if (!isUpgrade) {
            return MigrationDecision(
                shouldRun = true,
                isUpgrade = false,
                targetMode = targetMode,
                markOnboardingPromptCompleted = false,
                resetBatteryBannerDismissed = true,
                cleanupPreviousMode = null,
            )
        }

        val previousMode = PushMode.entries.firstOrNull { it.name == storedRawMode } ?: PushMode.DIRECT
        return MigrationDecision(
            shouldRun = true,
            isUpgrade = true,
            targetMode = targetMode,
            markOnboardingPromptCompleted = true,
            resetBatteryBannerDismissed = true,
            cleanupPreviousMode = previousMode.takeIf { it != targetMode },
        )
    }
}

enum class OnboardingPromptAction {
    NONE,
    REQUEST_POST_NOTIFICATIONS,
    REQUEST_BATTERY_OPTIMIZATION,
}

object OnboardingNotificationPromptPolicy {

    const val POST_NOTIFICATIONS_MIN_SDK = 33

    fun nextAction(
        onboardingPromptCompleted: Boolean,
        sdkInt: Int,
        hasPostNotificationsPermission: Boolean,
        postNotificationsRequestedThisFlow: Boolean,
        mode: PushMode,
        hasFcm: Boolean,
        isIgnoringBatteryOptimizations: Boolean,
    ): OnboardingPromptAction {
        if (onboardingPromptCompleted) return OnboardingPromptAction.NONE
        if (sdkInt >= POST_NOTIFICATIONS_MIN_SDK &&
            !hasPostNotificationsPermission &&
            !postNotificationsRequestedThisFlow
        ) {
            return OnboardingPromptAction.REQUEST_POST_NOTIFICATIONS
        }
        val notifAllowed = sdkInt < POST_NOTIFICATIONS_MIN_SDK || hasPostNotificationsPermission
        return if (!hasFcm &&
            mode == PushMode.DIRECT &&
            notifAllowed &&
            !isIgnoringBatteryOptimizations
        ) {
            OnboardingPromptAction.REQUEST_BATTERY_OPTIMIZATION
        } else {
            OnboardingPromptAction.NONE
        }
    }
}

object BatteryBannerPolicy {

    fun shouldShowInChatList(
        mode: PushMode,
        isIgnoringBatteryOptimizations: Boolean,
        dismissed: Boolean,
        onboardingDialogVisible: Boolean = false,
    ): Boolean = mode == PushMode.DIRECT &&
        !isIgnoringBatteryOptimizations &&
        !dismissed &&
        !onboardingDialogVisible

    fun shouldShowInNotificationSettings(
        mode: PushMode,
        isIgnoringBatteryOptimizations: Boolean,
    ): Boolean = mode == PushMode.DIRECT && !isIgnoringBatteryOptimizations

    fun shouldResetDismissedOnModeChange(
        oldMode: PushMode,
        newMode: PushMode,
    ): Boolean = oldMode != PushMode.DIRECT && newMode == PushMode.DIRECT
}
