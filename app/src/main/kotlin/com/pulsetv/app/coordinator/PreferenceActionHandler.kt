package com.pulsetv.app.coordinator

import com.pulsetv.core.data.PreferencesRepository

/** Applies typed [PreferenceAction] and [ShortcutAction] mutations on [PreferencesRepository]. */
internal object PreferenceActionHandler {
    suspend fun applyPreferenceAction(
        repo: PreferencesRepository,
        action: PreferenceAction
    ): PreferenceSideEffect =
        when (action) {
            is PreferenceAction.SetThemeMode -> {
                repo.setThemeMode(action.mode)
                PreferenceSideEffect.NONE
            }
            is PreferenceAction.SetHardwareVolumeIntercept -> {
                repo.setHardwareVolumeIntercept(action.enabled)
                PreferenceSideEffect.NONE
            }
            is PreferenceAction.SetDefaultTouchpadMode -> {
                repo.setDefaultTouchpadMode(action.enabled)
                PreferenceSideEffect.NONE
            }
            is PreferenceAction.SetWidgetOpacity -> {
                repo.setWidgetOpacityPercent(action.percent)
                PreferenceSideEffect.NONE
            }
            is PreferenceAction.SetAllowVpnCustomRoute -> {
                repo.setAllowVpnCustomRoute(action.enabled)
                PreferenceSideEffect.ENSURE_SESSION
            }
            is PreferenceAction.SetEnableImeSync -> {
                repo.setEnableImeSync(action.enabled)
                PreferenceSideEffect.RECREATE_SESSION
            }
            is PreferenceAction.SetEnableAdbControls -> {
                repo.setEnableAdbControls(action.enabled)
                if (!action.enabled) PreferenceSideEffect.CLOSE_ADB else PreferenceSideEffect.NONE
            }
            is PreferenceAction.AcceptAdbWarningAndEnable -> {
                repo.setAdbWarningAccepted(action.accepted)
                repo.setEnableAdbControls(action.accepted)
                if (!action.accepted) PreferenceSideEffect.CLOSE_ADB else PreferenceSideEffect.NONE
            }
            is PreferenceAction.SetKeepScreenOn -> {
                repo.setKeepScreenOn(action.enabled)
                PreferenceSideEffect.NONE
            }
            is PreferenceAction.SetHapticFeedback -> {
                repo.setHapticFeedbackEnabled(action.enabled)
                PreferenceSideEffect.NONE
            }
            is PreferenceAction.SetFoldRemoteOnRight -> {
                repo.setFoldRemoteOnRight(action.enabled)
                PreferenceSideEffect.NONE
            }
            is PreferenceAction.SetAutoOpenKeyboard -> {
                repo.setAutoOpenKeyboardOnTvInput(action.enabled)
                PreferenceSideEffect.NONE
            }
        }

    suspend fun applyShortcutAction(
        repo: PreferencesRepository,
        action: ShortcutAction,
        onPinned: () -> Unit
    ): Result<Unit> =
        try {
            when (action) {
                is ShortcutAction.Add -> repo.addCustomShortcut(action.label, action.uri)
                is ShortcutAction.Update -> repo.updateCustomShortcut(action.id, action.label, action.uri)
                is ShortcutAction.Delete -> repo.removeCustomShortcut(action.id)
                is ShortcutAction.PinToTop -> {
                    repo.pinShortcutToTop(action.id)
                    onPinned()
                }
            }
            Result.success(Unit)
        } catch (ex: IllegalArgumentException) {
            Result.failure(ex)
        }
}

/** Side effect required in [TvRemoteCoordinator] after updating a user preference. */
internal enum class PreferenceSideEffect {
    NONE,
    ENSURE_SESSION,
    RECREATE_SESSION,
    CLOSE_ADB
}
