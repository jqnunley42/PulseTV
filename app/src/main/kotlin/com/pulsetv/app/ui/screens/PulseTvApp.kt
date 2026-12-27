package com.pulsetv.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pulsetv.app.coordinator.FoldSecondaryTab
import com.pulsetv.app.coordinator.RemoteTab
import com.pulsetv.app.coordinator.TvUiEvent
import com.pulsetv.app.ui.RemoteUiState
import com.pulsetv.app.ui.RemoteViewModel
import com.pulsetv.app.ui.UiChromeAction
import com.pulsetv.app.ui.components.PulseTvStatusHeader
import com.pulsetv.app.ui.components.QuickKeyboardSheet
import com.pulsetv.app.ui.components.StatusBannersColumn

/**
 * Adaptive root UI shell for phones and Pixel 11 Pro Fold cover/inner displays.
 *
 * - `Compact`: single-hand thumb-optimized layout (`widthIn(max = 480.dp)`) with `Remote` | `Advanced` tabs.
 * - `Medium` / `Expanded`: two-pane layout with Basic Remote on the left (`0.46f`) and switchable
 *   `Quick Apps & Status` | `Advanced Controls` deck on the right (`0.54f`).
 */
@Composable
fun PulseTvApp(
    viewModel: RemoteViewModel,
    widthSizeClass: WindowWidthSizeClass,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            if (event is TvUiEvent.Message) {
                snackbarHostState.showSnackbar(event.text)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .safeDrawingPadding()
                    .imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            if (widthSizeClass == WindowWidthSizeClass.Compact) {
                CompactRemoteLayout(uiState = uiState, viewModel = viewModel)
            } else {
                FoldTwoPaneLayout(uiState = uiState, viewModel = viewModel)
            }
        }
    }

    PulseTvModals(uiState = uiState, viewModel = viewModel)
}

@Composable
private fun CompactRemoteLayout(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .widthIn(max = 480.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PulseTvStatusHeader(
            uiState = uiState,
            onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
            onOpenSettings = { viewModel.onChromeAction(UiChromeAction.SetSettingsSheetVisible(true)) }
        )
        StatusBannersColumn(
            uiState = uiState,
            onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
            onResetVault = { viewModel.resetVaultOrPairing(resetCorruptedVault = true) },
            onRepairAfterPinMismatch = { viewModel.resetVaultOrPairing(resetCorruptedVault = false) }
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = uiState.activeTab == RemoteTab.BASIC,
                onClick = { viewModel.onChromeAction(UiChromeAction.SelectTab(RemoteTab.BASIC)) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
            ) {
                Text("Remote")
            }
            SegmentedButton(
                selected = uiState.activeTab == RemoteTab.ADVANCED,
                onClick = { viewModel.onChromeAction(UiChromeAction.SelectTab(RemoteTab.ADVANCED)) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
            ) {
                Text("Advanced")
            }
        }
        if (uiState.activeTab == RemoteTab.BASIC) {
            BasicRemoteScreen(
                touchpadMode = uiState.touchpadMode,
                isSmartWaking = uiState.isSmartWaking,
                onSendKey = viewModel::sendKey,
                onSmartPower = viewModel::triggerSmartPower,
                onOpenKeyboard = { viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(true)) },
                onToggleTouchpad = { viewModel.onChromeAction(UiChromeAction.ToggleTouchpad) }
            )
        } else {
            AdvancedDeckHost(uiState = uiState, viewModel = viewModel)
        }
    }
}

@Composable
private fun FoldTwoPaneLayout(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel
) {
    Row(
        modifier =
            Modifier
                .fillMaxSize()
                .widthIn(max = 1120.dp)
                .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        FoldPrimaryPane(
            uiState = uiState,
            viewModel = viewModel,
            modifier = Modifier.weight(0.46f)
        )
        FoldSecondaryPane(
            uiState = uiState,
            viewModel = viewModel,
            modifier = Modifier.weight(0.54f)
        )
    }
}

@Composable
private fun FoldPrimaryPane(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxHeight().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PulseTvStatusHeader(
            uiState = uiState,
            onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
            onOpenSettings = { viewModel.onChromeAction(UiChromeAction.SetSettingsSheetVisible(true)) }
        )
        StatusBannersColumn(
            uiState = uiState,
            onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
            onResetVault = { viewModel.resetVaultOrPairing(resetCorruptedVault = true) },
            onRepairAfterPinMismatch = { viewModel.resetVaultOrPairing(resetCorruptedVault = false) }
        )
        BasicRemoteScreen(
            touchpadMode = uiState.touchpadMode,
            isSmartWaking = uiState.isSmartWaking,
            onSendKey = viewModel::sendKey,
            onSmartPower = viewModel::triggerSmartPower,
            onOpenKeyboard = { viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(true)) },
            onToggleTouchpad = { viewModel.onChromeAction(UiChromeAction.ToggleTouchpad) },
            modifier = Modifier.widthIn(max = 420.dp)
        )
    }
}

@Composable
private fun FoldSecondaryPane(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxHeight().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = uiState.foldSecondaryTab == FoldSecondaryTab.QUICK_APPS,
                onClick = { viewModel.onChromeAction(UiChromeAction.SelectFoldTab(FoldSecondaryTab.QUICK_APPS)) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
            ) {
                Text("Quick Apps & Status")
            }
            SegmentedButton(
                selected = uiState.foldSecondaryTab == FoldSecondaryTab.ADVANCED,
                onClick = { viewModel.onChromeAction(UiChromeAction.SelectFoldTab(FoldSecondaryTab.ADVANCED)) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
            ) {
                Text("Advanced Controls")
            }
        }
        if (uiState.foldSecondaryTab == FoldSecondaryTab.QUICK_APPS) {
            QuickAppsSection(
                shortcuts = uiState.appShortcuts,
                editorError = uiState.shortcutEditorError,
                onLaunchAppLink = viewModel::launchAppLink,
                onManageShortcut = viewModel::manageShortcut,
                onClearShortcutError = { viewModel.onChromeAction(UiChromeAction.ClearShortcutError) }
            )
            DiagnosticsSection(
                uiState = uiState,
                onSubnetRecoveryScan = { viewModel.startDiscovery(explicitSubnetScan = true) },
                onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
                onClearCache = { viewModel.resetVaultOrPairing(resetCorruptedVault = false) }
            )
        } else {
            AdvancedDeckHost(uiState = uiState, viewModel = viewModel)
        }
    }
}

@Composable
private fun AdvancedDeckHost(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel
) {
    AdvancedControlsScreen(
        uiState = uiState,
        onSearchQueryChange = { viewModel.onChromeAction(UiChromeAction.UpdateSearchQuery(it)) },
        onSendKey = viewModel::sendKey,
        onSendWol = viewModel::sendWolPacket,
        onLaunchAppLink = viewModel::launchAppLink,
        onSendText = viewModel::sendText,
        onManageShortcut = viewModel::manageShortcut,
        onClearShortcutError = { viewModel.onChromeAction(UiChromeAction.ClearShortcutError) },
        onRawKeycodeChange = { viewModel.onChromeAction(UiChromeAction.UpdateRawKeycode(it)) },
        onSendRawKeycode = viewModel::sendRawKeycode,
        onAdbAction = viewModel::performAdbAction,
        onSubnetRecoveryScan = { viewModel.startDiscovery(explicitSubnetScan = true) },
        onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
        onClearCache = { viewModel.resetVaultOrPairing(resetCorruptedVault = false) }
    )
}

@Composable
private fun PulseTvModals(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel
) {
    if (uiState.showKeyboardSheet) {
        QuickKeyboardSheet(
            onDismiss = { viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(false)) },
            onSendText = viewModel::sendText,
            onSendKey = viewModel::sendKey
        )
    }
    if (uiState.showPairingSheet) {
        PairingSheet(
            discoveryState = uiState.discoveryState,
            pairingState = uiState.pairingState,
            initialHost = uiState.profile?.preferredHost.orEmpty(),
            initialDisplayName = uiState.profile?.displayName.orEmpty(),
            initialMac = uiState.profile?.macAddress.orEmpty(),
            onDismiss = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(false)) },
            onStartDiscovery = viewModel::startDiscovery,
            onPairingAction = viewModel::dispatchPairing
        )
    }
    if (uiState.showSettingsSheet) {
        SettingsSheet(
            uiState = uiState,
            onDismiss = { viewModel.onChromeAction(UiChromeAction.SetSettingsSheetVisible(false)) },
            onPreferenceAction = viewModel::updatePreference,
            onSaveProfileNetwork = viewModel::updateProfileNetwork
        )
    }
    if (uiState.showAdbWarningDialog) {
        AdbSecurityWarningDialog(
            onAccept = viewModel::confirmAdbSecurityWarning,
            onDismiss = { viewModel.onChromeAction(UiChromeAction.DismissAdbWarning) }
        )
    }
}
