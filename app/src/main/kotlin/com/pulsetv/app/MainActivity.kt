package com.pulsetv.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pulsetv.app.ui.RemoteViewModel
import com.pulsetv.app.ui.UiChromeAction
import com.pulsetv.app.ui.screens.PulseTvApp
import com.pulsetv.app.ui.theme.PulseTvTheme
import com.pulsetv.app.ui.theme.isPulseTvDarkTheme
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.RemoteSessionState
import com.pulsetv.core.protocol.TvKeyCodes

/**
 * Main host activity enabling edge-to-edge theming, adaptive foldable sizing, coordinator lifecycle
 * hooks, static launcher shortcuts, optional keep-screen-on, and hardware Volume button interception.
 */
class MainActivity : ComponentActivity() {
    private val viewModel: RemoteViewModel by viewModels {
        RemoteViewModel.factory(PulseTvApplication.from(this).coordinator)
    }

    private var activeLongVolumeKeyCode: Int? = null

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handleLauncherShortcutIntent(intent)
        }
        enableEdgeToEdge()
        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val useDark = isPulseTvDarkTheme(uiState.preferences.themeMode)
            val keepScreenOn = uiState.preferences.keepScreenOn
            LaunchedEffect(useDark) {
                val barStyle =
                    if (useDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }
            LaunchedEffect(keepScreenOn) {
                if (keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            val windowSizeClass = calculateWindowSizeClass(this)
            PulseTvTheme(themeMode = uiState.preferences.themeMode) {
                PulseTvApp(
                    viewModel = viewModel,
                    widthSizeClass = windowSizeClass.widthSizeClass
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLauncherShortcutIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        PulseTvApplication.from(this).coordinator.onUiStarted()
    }

    override fun onPause() {
        releaseActiveLongVolumeKey()
        super.onPause()
    }

    override fun onStop() {
        releaseActiveLongVolumeKey()
        PulseTvApplication.from(this).coordinator.onUiStopped()
        super.onStop()
    }

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent
    ): Boolean {
        val tvKeyCode = mapVolumeKeyCode(keyCode)
        if (tvKeyCode != null && shouldInterceptVolumeKey()) {
            val held = activeLongVolumeKeyCode
            if (held != null && held != tvKeyCode) {
                releaseActiveLongVolumeKey()
            }
            if (event.repeatCount == 0) {
                if (PulseTvApplication
                        .from(this)
                        .coordinator.state.value.preferences.hapticFeedbackEnabled
                ) {
                    window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                if (event.isLongPress) {
                    activeLongVolumeKeyCode = tvKeyCode
                    viewModel.sendKey(tvKeyCode, KeyDirection.START_LONG)
                }
            } else if (activeLongVolumeKeyCode == null) {
                activeLongVolumeKeyCode = tvKeyCode
                viewModel.sendKey(tvKeyCode, KeyDirection.START_LONG)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(
        keyCode: Int,
        event: KeyEvent
    ): Boolean {
        val tvKeyCode = mapVolumeKeyCode(keyCode)
        if (tvKeyCode != null && shouldInterceptVolumeKey()) {
            if (activeLongVolumeKeyCode == tvKeyCode) {
                activeLongVolumeKeyCode = null
                viewModel.sendKey(tvKeyCode, KeyDirection.END_LONG)
            } else if (!event.isCanceled) {
                viewModel.sendKey(tvKeyCode, KeyDirection.SHORT)
            }
            return true
        }
        if (tvKeyCode != null && activeLongVolumeKeyCode == tvKeyCode) {
            releaseActiveLongVolumeKey()
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun handleLauncherShortcutIntent(incoming: Intent?) {
        when (incoming?.action) {
            ACTION_SHORTCUT_POWER -> viewModel.triggerSmartPower()
            ACTION_SHORTCUT_TOUCHPAD -> viewModel.onChromeAction(UiChromeAction.SetTouchpadMode(true))
            ACTION_SHORTCUT_KEYBOARD -> viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(true))
        }
    }

    private fun shouldInterceptVolumeKey(): Boolean {
        val state =
            PulseTvApplication
                .from(this)
                .coordinator
                .state
                .value
        val activeSession =
            state.sessionState == RemoteSessionState.Ready ||
                state.sessionState is RemoteSessionState.Connecting ||
                state.sessionState is RemoteSessionState.Handshaking ||
                state.sessionState is RemoteSessionState.StandbyOffline
        val onCellularBlocked =
            state.networkRoute is NetworkRouteState.CellularOnly &&
                !state.preferences.allowVpnCustomRoute
        return state.preferences.hardwareVolumeIntercept &&
            state.profile != null &&
            activeSession &&
            !onCellularBlocked
    }

    private fun releaseActiveLongVolumeKey() {
        val held = activeLongVolumeKeyCode ?: return
        activeLongVolumeKeyCode = null
        viewModel.sendKey(held, KeyDirection.END_LONG)
    }

    private fun mapVolumeKeyCode(androidKeyCode: Int): Int? =
        when (androidKeyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> TvKeyCodes.VOLUME_UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> TvKeyCodes.VOLUME_DOWN
            else -> null
        }

    companion object {
        const val ACTION_SHORTCUT_POWER: String = "com.pulsetv.app.action.SHORTCUT_POWER"
        const val ACTION_SHORTCUT_TOUCHPAD: String = "com.pulsetv.app.action.SHORTCUT_TOUCHPAD"
        const val ACTION_SHORTCUT_KEYBOARD: String = "com.pulsetv.app.action.SHORTCUT_KEYBOARD"
    }
}
