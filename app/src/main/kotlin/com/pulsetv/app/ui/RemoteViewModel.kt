package com.pulsetv.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pulsetv.app.BuildConfig
import com.pulsetv.app.coordinator.AdbAction
import com.pulsetv.app.coordinator.ExtraControlAction
import com.pulsetv.app.coordinator.FoldSecondaryTab
import com.pulsetv.app.coordinator.PairingAction
import com.pulsetv.app.coordinator.PreferenceAction
import com.pulsetv.app.coordinator.RemoteCoordinatorPort
import com.pulsetv.app.coordinator.RemoteTab
import com.pulsetv.app.coordinator.ShortcutAction
import com.pulsetv.app.coordinator.TvUiEvent
import com.pulsetv.app.update.GithubReleaseUpdateChecker
import com.pulsetv.app.update.ReleaseUpdateChecker
import com.pulsetv.app.update.UpdateCheckUiState
import com.pulsetv.core.data.DefaultAppShortcuts
import com.pulsetv.core.data.ThemeMode
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local ephemeral UI chrome state merged with reactive coordinator state. */
private data class LocalUiChrome(
    val activeTab: RemoteTab = RemoteTab.BASIC,
    val foldSecondaryTab: FoldSecondaryTab = FoldSecondaryTab.QUICK_APPS,
    val touchpadOverride: Boolean? = null,
    val advancedSearchQuery: String = "",
    val showKeyboardSheet: Boolean = false,
    val showSettingsSheet: Boolean = false,
    val showPairingSheet: Boolean = false,
    val showAdbWarningDialog: Boolean = false,
    val rawKeycodeInput: String = "",
    val rawKeycodeError: String? = null,
    val shortcutEditorError: String? = null,
    val updateCheckState: UpdateCheckUiState = UpdateCheckUiState.Idle
)

/**
 * Pure unidirectional data flow (UDF) ViewModel bridging [RemoteCoordinatorPort] and Compose UI.
 *
 * Keeps all business decisions testable on the JVM via injectable [RemoteCoordinatorPort].
 */
class RemoteViewModel(
    private val coordinator: RemoteCoordinatorPort,
    private val onUnhandledError: (Throwable) -> Unit = {},
    private val updateChecker: ReleaseUpdateChecker = GithubReleaseUpdateChecker()
) : ViewModel() {
    private val actionExceptionHandler =
        CoroutineExceptionHandler { _, throwable ->
            onUnhandledError(throwable)
        }
    private val localChrome = MutableStateFlow(LocalUiChrome())

    val events: SharedFlow<TvUiEvent> = coordinator.events

    val uiState: StateFlow<RemoteUiState> =
        combine(coordinator.state, localChrome) { coord, chrome ->
            RemoteUiState(
                profile = coord.profile,
                profiles = coord.profiles,
                sessionState = coord.sessionState,
                telemetry = coord.telemetry,
                networkRoute = coord.networkRoute,
                vaultHealth = coord.vaultHealth,
                preferences = coord.preferences,
                appShortcuts = coord.appShortcuts,
                discoveryState = coord.discoveryState,
                pairingState = coord.pairingState,
                adbState = coord.adbState,
                clientCertFingerprintHex = coord.clientCertFingerprintHex,
                isSmartWaking = coord.isSmartWaking,
                sleepTimerRemainingSec = coord.sleepTimerRemainingSec,
                activeTab = chrome.activeTab,
                foldSecondaryTab = chrome.foldSecondaryTab,
                touchpadMode = chrome.touchpadOverride ?: coord.preferences.defaultTouchpadMode,
                advancedSearchQuery = chrome.advancedSearchQuery,
                showKeyboardSheet = chrome.showKeyboardSheet,
                showSettingsSheet = chrome.showSettingsSheet,
                showPairingSheet = chrome.showPairingSheet,
                showAdbWarningDialog = chrome.showAdbWarningDialog,
                rawKeycodeInput = chrome.rawKeycodeInput,
                rawKeycodeError = chrome.rawKeycodeError,
                shortcutEditorError = chrome.shortcutEditorError,
                updateCheckState = chrome.updateCheckState
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue =
                coordinator.state.value.let { coord ->
                    RemoteUiState(
                        profile = coord.profile,
                        profiles = coord.profiles,
                        sessionState = coord.sessionState,
                        telemetry = coord.telemetry,
                        networkRoute = coord.networkRoute,
                        vaultHealth = coord.vaultHealth,
                        preferences = coord.preferences,
                        appShortcuts = coord.appShortcuts,
                        discoveryState = coord.discoveryState,
                        pairingState = coord.pairingState,
                        adbState = coord.adbState,
                        clientCertFingerprintHex = coord.clientCertFingerprintHex,
                        isSmartWaking = coord.isSmartWaking,
                        sleepTimerRemainingSec = coord.sleepTimerRemainingSec,
                        touchpadMode = coord.preferences.defaultTouchpadMode
                    )
                }
        )

    /** Handles UI chrome changes such as tabs, sheets, search query, and touchpad toggle. */
    fun onChromeAction(action: UiChromeAction) {
        when (action) {
            is UiChromeAction.SelectTab -> localChrome.update { it.copy(activeTab = action.tab) }
            is UiChromeAction.SelectFoldTab -> localChrome.update { it.copy(foldSecondaryTab = action.tab) }
            UiChromeAction.ToggleTouchpad -> {
                val current =
                    localChrome.value.touchpadOverride ?: coordinator.state.value.preferences.defaultTouchpadMode
                localChrome.update { it.copy(touchpadOverride = !current) }
            }
            is UiChromeAction.SetTouchpadMode ->
                localChrome.update {
                    it.copy(activeTab = RemoteTab.BASIC, touchpadOverride = action.enabled)
                }
            is UiChromeAction.UpdateSearchQuery -> localChrome.update { it.copy(advancedSearchQuery = action.query) }
            is UiChromeAction.SetKeyboardSheetVisible ->
                localChrome.update { it.copy(showKeyboardSheet = action.visible) }
            is UiChromeAction.SetSettingsSheetVisible ->
                localChrome.update { it.copy(showSettingsSheet = action.visible) }
            is UiChromeAction.SetPairingSheetVisible ->
                localChrome.update { it.copy(showPairingSheet = action.visible) }
            is UiChromeAction.UpdateRawKeycode ->
                localChrome.update { it.copy(rawKeycodeInput = action.value, rawKeycodeError = null) }
            UiChromeAction.DismissAdbWarning ->
                localChrome.update { it.copy(showAdbWarningDialog = false) }
            UiChromeAction.ClearShortcutError ->
                localChrome.update { it.copy(shortcutEditorError = null) }
        }
    }

    fun sendKey(
        keyCode: Int,
        direction: KeyDirection = KeyDirection.SHORT
    ) {
        launchAction { coordinator.sendKey(keyCode, direction) }
    }

    fun triggerSmartPower() {
        launchAction { coordinator.triggerSmartPower() }
    }

    fun sendWolPacket() {
        launchAction { coordinator.sendWolPacket() }
    }

    fun sendRawKeycode(longPress: Boolean) {
        val raw = localChrome.value.rawKeycodeInput.trim()
        val parsed = raw.toIntOrNull()
        if (parsed == null || parsed !in TvKeyCodes.MIN_KEY_CODE..TvKeyCodes.MAX_KEY_CODE) {
            localChrome.update {
                it.copy(
                    rawKeycodeError =
                        "Enter a number between ${TvKeyCodes.MIN_KEY_CODE} and ${TvKeyCodes.MAX_KEY_CODE}."
                )
            }
            return
        }
        localChrome.update { it.copy(rawKeycodeError = null) }
        if (!longPress) {
            sendKey(parsed, KeyDirection.SHORT)
            return
        }
        launchAction {
            val started = coordinator.sendKey(parsed, KeyDirection.START_LONG)
            if (started) {
                try {
                    delay(RAW_LONG_PRESS_MS)
                } finally {
                    withContext(NonCancellable) {
                        coordinator.sendKey(parsed, KeyDirection.END_LONG)
                    }
                }
            }
        }
    }

    fun launchAppLink(uri: String) {
        launchAction { coordinator.launchAppLink(uri) }
    }

    fun sendText(text: String) {
        launchAction { coordinator.sendText(text) }
    }

    fun sendTextAndEnter(text: String) {
        launchAction {
            if (coordinator.sendText(text)) {
                delay(TEXT_SUBMIT_DELAY_MS)
                coordinator.sendKey(TvKeyCodes.ENTER, KeyDirection.SHORT)
            }
        }
    }

    fun startDiscovery(explicitSubnetScan: Boolean) {
        coordinator.startDiscovery(explicitSubnetScan)
    }

    fun dispatchPairing(action: PairingAction) {
        launchAction { coordinator.dispatchPairing(action) }
    }

    fun performAdbAction(action: AdbAction) {
        launchAction { coordinator.performAdbAction(action) }
    }

    fun performExtraAction(action: ExtraControlAction) {
        launchAction { coordinator.performExtraAction(action) }
    }

    /** Handles preference changes while enforcing the mandatory ADB security warning gate. */
    fun updatePreference(action: PreferenceAction) {
        if (action is PreferenceAction.SetEnableAdbControls && action.enabled) {
            if (!coordinator.state.value.preferences.adbWarningAccepted) {
                localChrome.update { it.copy(showAdbWarningDialog = true) }
                return
            }
        }
        launchAction {
            coordinator.updatePreference(action)
            if (action is PreferenceAction.AcceptAdbWarningAndEnable) {
                localChrome.update { it.copy(showAdbWarningDialog = false) }
            }
        }
    }

    fun confirmAdbSecurityWarning() {
        updatePreference(PreferenceAction.AcceptAdbWarningAndEnable(accepted = true))
    }

    fun updateThemeMode(mode: ThemeMode) {
        updatePreference(PreferenceAction.SetThemeMode(mode))
    }

    fun manageShortcut(action: ShortcutAction) {
        val validationError =
            when (action) {
                is ShortcutAction.Add -> validateShortcutFields(action.label, action.uri)
                is ShortcutAction.Update -> validateShortcutFields(action.label, action.uri)
                is ShortcutAction.Delete, is ShortcutAction.PinToTop -> null
            }
        if (validationError != null) {
            localChrome.update { it.copy(shortcutEditorError = validationError) }
            return
        }
        localChrome.update { it.copy(shortcutEditorError = null) }
        launchAction {
            val result = coordinator.manageShortcut(action)
            result.exceptionOrNull()?.let { err ->
                localChrome.update {
                    it.copy(shortcutEditorError = err.message ?: "Could not save shortcut.")
                }
            }
        }
    }

    fun updateProfileNetwork(
        staticIp: String?,
        macAddress: String?
    ) {
        launchAction { coordinator.updateProfileNetwork(staticIp, macAddress) }
    }

    fun resetVaultOrPairing(resetCorruptedVault: Boolean) {
        launchAction {
            coordinator.resetVaultOrPairing(resetCorruptedVault)
            if (resetCorruptedVault || coordinator.state.value.profile == null) {
                localChrome.update { it.copy(showPairingSheet = true) }
            }
        }
    }

    /** Checks the official GitHub Releases endpoint for a newer signed APK build. */
    fun checkForUpdates(
        installedVersionName: String = BuildConfig.VERSION_NAME,
        installedGitSha: String = BuildConfig.GIT_SHA
    ) {
        if (localChrome.value.updateCheckState is UpdateCheckUiState.Checking) return
        localChrome.update { it.copy(updateCheckState = UpdateCheckUiState.Checking) }
        launchAction {
            val nextState = updateChecker.checkLatest(installedVersionName, installedGitSha)
            localChrome.update { it.copy(updateCheckState = nextState) }
        }
    }

    private fun launchAction(block: suspend CoroutineScope.() -> Unit) {
        viewModelScope.launch(actionExceptionHandler, block = block)
    }

    private fun validateShortcutFields(
        label: String,
        uri: String
    ): String? =
        when {
            label.trim().isEmpty() -> "Shortcut name cannot be empty."
            !DefaultAppShortcuts.isValidAppLinkUri(uri.trim()) ->
                "Enter a valid deep-link URI (e.g. plex://) or package name (e.g. com.example.tv)."
            else -> null
        }

    companion object {
        private const val STOP_TIMEOUT_MS: Long = 5_000L
        private const val RAW_LONG_PRESS_MS: Long = 650L
        private const val TEXT_SUBMIT_DELAY_MS: Long = 120L

        /** Creates a [ViewModelProvider.Factory] injecting [coordinator]. */
        fun factory(coordinator: RemoteCoordinatorPort): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(RemoteViewModel::class.java)) {
                        "Unknown ViewModel class: ${modelClass.name}"
                    }
                    return RemoteViewModel(coordinator) as T
                }
            }
    }
}

/** Ephemeral UI chrome intents handled locally inside [RemoteViewModel]. */
sealed interface UiChromeAction {
    data class SelectTab(
        val tab: RemoteTab
    ) : UiChromeAction

    data class SelectFoldTab(
        val tab: FoldSecondaryTab
    ) : UiChromeAction

    data object ToggleTouchpad : UiChromeAction

    data class SetTouchpadMode(
        val enabled: Boolean
    ) : UiChromeAction

    data class UpdateSearchQuery(
        val query: String
    ) : UiChromeAction

    data class SetKeyboardSheetVisible(
        val visible: Boolean
    ) : UiChromeAction

    data class SetSettingsSheetVisible(
        val visible: Boolean
    ) : UiChromeAction

    data class SetPairingSheetVisible(
        val visible: Boolean
    ) : UiChromeAction

    data class UpdateRawKeycode(
        val value: String
    ) : UiChromeAction

    data object DismissAdbWarning : UiChromeAction

    data object ClearShortcutError : UiChromeAction
}
