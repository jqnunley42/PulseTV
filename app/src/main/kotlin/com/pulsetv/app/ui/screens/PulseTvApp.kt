package com.pulsetv.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pulsetv.app.coordinator.ExtraControlAction
import com.pulsetv.app.coordinator.FoldSecondaryTab
import com.pulsetv.app.coordinator.PreferenceAction
import com.pulsetv.app.coordinator.RemoteTab
import com.pulsetv.app.coordinator.TvUiEvent
import com.pulsetv.app.ui.RemoteUiState
import com.pulsetv.app.ui.RemoteViewModel
import com.pulsetv.app.ui.UiChromeAction
import com.pulsetv.app.ui.components.ProvidePulseTvHaptics
import com.pulsetv.app.ui.components.PulseTvStatusHeader
import com.pulsetv.app.ui.components.QuickKeyboardSheet
import com.pulsetv.app.ui.components.StatusBannersColumn
import kotlinx.coroutines.delay

private const val KEYBOARD_PROMPT_TIMEOUT_MS: Long = 12_000L

/**
 * Adaptive root UI shell for phones and Pixel 11 Pro Fold cover/inner displays.
 *
 * - `Compact`: full-height one-handed thumb-anchored layout (`widthIn(max = 480.dp)`) with favorite
 *   apps strip, bottom-anchored remote controls, and seamless scroll fallback on short viewports.
 * - `Medium` / `Expanded`: two-pane layout with swappable Left/Right remote handedness (`0.46f` / `0.54f`)
 *   and a dense `Quick Deck` (Live Status + Sleep Timer, Quick Apps, Direct Inputs/TCL, Routines,
 *   collapsible Diagnostics) alongside full `Advanced Controls`.
 */
@Composable
fun PulseTvApp(
    viewModel: RemoteViewModel,
    widthSizeClass: WindowWidthSizeClass,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var lastHandledImeNonce by remember { mutableLongStateOf(uiState.telemetry.imeShowNonce) }
    var showKeyboardPrompt by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            if (event is TvUiEvent.Message) {
                snackbarHostState.showSnackbar(event.text)
            }
        }
    }

    LaunchedEffect(uiState.telemetry.imeShowNonce, uiState.preferences.autoOpenKeyboardOnTvInput) {
        val nonce = uiState.telemetry.imeShowNonce
        if (nonce > lastHandledImeNonce) {
            lastHandledImeNonce = nonce
            if (uiState.preferences.autoOpenKeyboardOnTvInput) {
                viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(true))
                showKeyboardPrompt = false
            } else {
                showKeyboardPrompt = true
                delay(KEYBOARD_PROMPT_TIMEOUT_MS)
                showKeyboardPrompt = false
            }
        }
    }

    ProvidePulseTvHaptics(enabled = uiState.preferences.hapticFeedbackEnabled) {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
        ) { innerPadding ->
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                if (widthSizeClass == WindowWidthSizeClass.Compact) {
                    CompactRemoteLayout(
                        uiState = uiState,
                        viewModel = viewModel,
                        showKeyboardPrompt = showKeyboardPrompt && !uiState.showKeyboardSheet,
                        onOpenKeyboardFromPrompt = {
                            showKeyboardPrompt = false
                            viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(true))
                        }
                    )
                } else {
                    FoldTwoPaneLayout(
                        uiState = uiState,
                        viewModel = viewModel,
                        showKeyboardPrompt = showKeyboardPrompt && !uiState.showKeyboardSheet,
                        onOpenKeyboardFromPrompt = {
                            showKeyboardPrompt = false
                            viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(true))
                        }
                    )
                }
            }
        }
        PulseTvModals(uiState = uiState, viewModel = viewModel)
    }
}

@Composable
private fun CompactRemoteLayout(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel,
    showKeyboardPrompt: Boolean,
    onOpenKeyboardFromPrompt: () -> Unit
) {
    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                .widthIn(max = 480.dp)
    ) {
        val hasBanner =
            uiState.showVaultCorruptedBanner ||
                uiState.profile == null ||
                uiState.showPinMismatchBanner ||
                uiState.showLocalNetworkBanner ||
                uiState.showCellularBanner ||
                showKeyboardPrompt
        val anchorBottomThumbZone = uiState.activeTab == RemoteTab.BASIC && maxHeight >= 730.dp && !hasBanner
        val wheelSize =
            when {
                maxHeight >= 830.dp -> 264.dp
                maxHeight >= 740.dp -> 244.dp
                else -> 224.dp
            }
        val columnModifier =
            if (anchorBottomThumbZone) {
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            } else {
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            }

        Column(
            modifier = columnModifier,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PulseTvStatusHeader(
                uiState = uiState,
                onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
                onOpenSettings = { viewModel.onChromeAction(UiChromeAction.SetSettingsSheetVisible(true)) },
                onCancelSleepTimer = { viewModel.performExtraAction(ExtraControlAction.SetSleepTimer(null)) }
            )
            StatusBannersColumn(
                uiState = uiState,
                onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
                onResetVault = { viewModel.resetVaultOrPairing(resetCorruptedVault = true) },
                onRepairAfterPinMismatch = { viewModel.resetVaultOrPairing(resetCorruptedVault = false) },
                showKeyboardPrompt = showKeyboardPrompt,
                onOpenKeyboard = onOpenKeyboardFromPrompt
            )
            CompactTabRow(
                activeTab = uiState.activeTab,
                onSelectTab = { tab -> viewModel.onChromeAction(UiChromeAction.SelectTab(tab)) }
            )
            if (uiState.activeTab == RemoteTab.BASIC) {
                BasicRemoteScreen(
                    touchpadMode = uiState.touchpadMode,
                    isSmartWaking = uiState.isSmartWaking,
                    volume = uiState.telemetry.volume,
                    onSendKey = viewModel::sendKey,
                    onSmartPower = viewModel::triggerSmartPower,
                    onOpenKeyboard = { viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(true)) },
                    onToggleTouchpad = { viewModel.onChromeAction(UiChromeAction.ToggleTouchpad) },
                    wheelSize = wheelSize,
                    fillSpaceAboveControls = anchorBottomThumbZone,
                    quickApps = uiState.appShortcuts,
                    onLaunchAppLink = viewModel::launchAppLink,
                    modifier = if (anchorBottomThumbZone) Modifier.weight(1f) else Modifier
                )
            } else {
                AdvancedDeckHost(uiState = uiState, viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun CompactTabRow(
    activeTab: RemoteTab,
    onSelectTab: (RemoteTab) -> Unit
) {
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        SegmentedButton(
            selected = activeTab == RemoteTab.BASIC,
            onClick = { onSelectTab(RemoteTab.BASIC) },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
        ) {
            Text("Remote")
        }
        SegmentedButton(
            selected = activeTab == RemoteTab.ADVANCED,
            onClick = { onSelectTab(RemoteTab.ADVANCED) },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
        ) {
            Text("Advanced")
        }
    }
}

@Composable
private fun FoldTwoPaneLayout(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel,
    showKeyboardPrompt: Boolean,
    onOpenKeyboardFromPrompt: () -> Unit
) {
    val remoteOnRight = uiState.preferences.foldRemoteOnRight
    Row(
        modifier =
            Modifier
                .fillMaxSize()
                .widthIn(max = 1140.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        if (remoteOnRight) {
            FoldSecondaryPane(
                uiState = uiState,
                viewModel = viewModel,
                modifier = Modifier.weight(0.54f)
            )
            FoldPrimaryPane(
                uiState = uiState,
                viewModel = viewModel,
                showKeyboardPrompt = showKeyboardPrompt,
                onOpenKeyboardFromPrompt = onOpenKeyboardFromPrompt,
                modifier = Modifier.weight(0.46f)
            )
        } else {
            FoldPrimaryPane(
                uiState = uiState,
                viewModel = viewModel,
                showKeyboardPrompt = showKeyboardPrompt,
                onOpenKeyboardFromPrompt = onOpenKeyboardFromPrompt,
                modifier = Modifier.weight(0.46f)
            )
            FoldSecondaryPane(
                uiState = uiState,
                viewModel = viewModel,
                modifier = Modifier.weight(0.54f)
            )
        }
    }
}

@Composable
private fun FoldPrimaryPane(
    uiState: RemoteUiState,
    viewModel: RemoteViewModel,
    showKeyboardPrompt: Boolean,
    onOpenKeyboardFromPrompt: () -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.fillMaxHeight()) {
        val hasBanner =
            uiState.showVaultCorruptedBanner ||
                uiState.profile == null ||
                uiState.showPinMismatchBanner ||
                uiState.showLocalNetworkBanner ||
                uiState.showCellularBanner ||
                showKeyboardPrompt
        val fitWithoutScroll = maxHeight >= 660.dp && !hasBanner
        val wheelSize = if (maxHeight >= 760.dp) 252.dp else 224.dp
        val colModifier =
            if (fitWithoutScroll) {
                Modifier.fillMaxSize()
            } else {
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            }

        Column(
            modifier = colModifier,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PulseTvStatusHeader(
                uiState = uiState,
                onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
                onOpenSettings = { viewModel.onChromeAction(UiChromeAction.SetSettingsSheetVisible(true)) },
                showSwapPaneButton = true,
                onSwapFoldPane = {
                    viewModel.updatePreference(
                        PreferenceAction.SetFoldRemoteOnRight(!uiState.preferences.foldRemoteOnRight)
                    )
                },
                onCancelSleepTimer = { viewModel.performExtraAction(ExtraControlAction.SetSleepTimer(null)) }
            )
            StatusBannersColumn(
                uiState = uiState,
                onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
                onResetVault = { viewModel.resetVaultOrPairing(resetCorruptedVault = true) },
                onRepairAfterPinMismatch = { viewModel.resetVaultOrPairing(resetCorruptedVault = false) },
                showKeyboardPrompt = showKeyboardPrompt,
                onOpenKeyboard = onOpenKeyboardFromPrompt
            )
            BasicRemoteScreen(
                touchpadMode = uiState.touchpadMode,
                isSmartWaking = uiState.isSmartWaking,
                volume = uiState.telemetry.volume,
                onSendKey = viewModel::sendKey,
                onSmartPower = viewModel::triggerSmartPower,
                onOpenKeyboard = { viewModel.onChromeAction(UiChromeAction.SetKeyboardSheetVisible(true)) },
                onToggleTouchpad = { viewModel.onChromeAction(UiChromeAction.ToggleTouchpad) },
                wheelSize = wheelSize,
                fillSpaceAboveControls = fitWithoutScroll,
                modifier =
                    if (fitWithoutScroll) {
                        Modifier.widthIn(max = 420.dp).weight(1f)
                    } else {
                        Modifier.widthIn(max = 420.dp)
                    }
            )
        }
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
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = uiState.foldSecondaryTab == FoldSecondaryTab.QUICK_APPS,
                onClick = { viewModel.onChromeAction(UiChromeAction.SelectFoldTab(FoldSecondaryTab.QUICK_APPS)) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
            ) {
                Text("Quick Deck")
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
            LiveTvStatusAndSleepCard(
                uiState = uiState,
                onSetSleepTimer = { mins -> viewModel.performExtraAction(ExtraControlAction.SetSleepTimer(mins)) }
            )
            QuickAppsSection(
                shortcuts = uiState.appShortcuts,
                editorError = uiState.shortcutEditorError,
                onLaunchAppLink = viewModel::launchAppLink,
                onManageShortcut = viewModel::manageShortcut,
                onClearShortcutError = { viewModel.onChromeAction(UiChromeAction.ClearShortcutError) }
            )
            FoldQuickControlsCard(onSendKey = viewModel::sendKey)
            SmartRoutinesSection(
                onRunRoutine = { routine -> viewModel.performExtraAction(ExtraControlAction.RunRoutine(routine)) }
            )
            DiagnosticsSection(
                uiState = uiState,
                onSubnetRecoveryScan = { viewModel.startDiscovery(explicitSubnetScan = true) },
                onOpenPairing = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(true)) },
                onClearCache = { viewModel.resetVaultOrPairing(resetCorruptedVault = false) },
                collapsible = true,
                initiallyExpanded = false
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
        onSetSleepTimer = { mins -> viewModel.performExtraAction(ExtraControlAction.SetSleepTimer(mins)) },
        onRunRoutine = { routine -> viewModel.performExtraAction(ExtraControlAction.RunRoutine(routine)) },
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
            onSendTextAndEnter = viewModel::sendTextAndEnter,
            onSendKey = viewModel::sendKey
        )
    }
    if (uiState.showPairingSheet) {
        PairingSheet(
            savedProfiles = uiState.profiles,
            activeProfileId = uiState.profile?.id,
            discoveryState = uiState.discoveryState,
            pairingState = uiState.pairingState,
            initialHost = uiState.profile?.preferredHost.orEmpty(),
            initialDisplayName = uiState.profile?.displayName.orEmpty(),
            initialMac = uiState.profile?.macAddress.orEmpty(),
            onDismiss = { viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(false)) },
            onSelectSavedTv = { id ->
                viewModel.performExtraAction(ExtraControlAction.SelectTvProfile(id))
                viewModel.onChromeAction(UiChromeAction.SetPairingSheetVisible(false))
            },
            onRemoveSavedTv = { id -> viewModel.performExtraAction(ExtraControlAction.RemoveTvProfile(id)) },
            onStartDiscovery = viewModel::startDiscovery,
            onPairingAction = viewModel::dispatchPairing
        )
    }
    if (uiState.showSettingsSheet) {
        SettingsSheet(
            uiState = uiState,
            onDismiss = { viewModel.onChromeAction(UiChromeAction.SetSettingsSheetVisible(false)) },
            onPreferenceAction = viewModel::updatePreference,
            onSaveProfileNetwork = viewModel::updateProfileNetwork,
            onRenameActiveTv = { name -> viewModel.performExtraAction(ExtraControlAction.RenameActiveTv(name)) },
            onCheckForUpdates = { viewModel.checkForUpdates() },
            onExtraAction = viewModel::performExtraAction
        )
    }
    if (uiState.showAdbWarningDialog) {
        AdbSecurityWarningDialog(
            onAccept = viewModel::confirmAdbSecurityWarning,
            onDismiss = { viewModel.onChromeAction(UiChromeAction.DismissAdbWarning) }
        )
    }
}
