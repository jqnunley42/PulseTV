package com.pulsetv.app.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.pulsetv.app.coordinator.AdbAction
import com.pulsetv.app.coordinator.QuickRoutine
import com.pulsetv.app.coordinator.ShortcutAction
import com.pulsetv.app.ui.AdvancedControlCatalog
import com.pulsetv.app.ui.KeyButtonSpec
import com.pulsetv.app.ui.RemoteUiState
import com.pulsetv.app.ui.components.LocalHapticsEnabled
import com.pulsetv.app.ui.components.performPulseHaptic
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes

private val ColorKeyRed = Color(0xFFD93025)
private val ColorKeyGreen = Color(0xFF188038)
private val ColorKeyYellow = Color(0xFFF9AB00)
private val ColorKeyBlue = Color(0xFF1A73E8)

/**
 * Searchable Advanced Mode deck hosting routines, sleep timer, system/TCL controls, inputs,
 * media, numpad, quick apps, keyboard, power, raw keycode lab, opt-in ADB, and diagnostics.
 */
@Composable
fun AdvancedControlsScreen(
    uiState: RemoteUiState,
    onSearchQueryChange: (String) -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit,
    onSendWol: () -> Unit,
    onLaunchAppLink: (String) -> Unit,
    onSendText: (String) -> Unit,
    onManageShortcut: (ShortcutAction) -> Unit,
    onClearShortcutError: () -> Unit,
    onRawKeycodeChange: (String) -> Unit,
    onSendRawKeycode: (Boolean) -> Unit,
    onAdbAction: (AdbAction) -> Unit,
    onSetSleepTimer: (Int?) -> Unit,
    onRunRoutine: (QuickRoutine) -> Unit,
    onSubnetRecoveryScan: () -> Unit,
    onOpenPairing: () -> Unit,
    onClearCache: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val hapticSendKey: (Int, KeyDirection) -> Unit = { code, dir ->
        view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
        onSendKey(code, dir)
    }
    val hapticSendWol: () -> Unit = {
        view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
        onSendWol()
    }
    val hapticLaunchApp: (String) -> Unit = { uri ->
        view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
        onLaunchAppLink(uri)
    }
    val query = uiState.advancedSearchQuery
    val systemItems = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.systemControls, query)
    val inputItems = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.directInputs, query)
    val mediaItems = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.mediaTransport, query)
    val numberItems = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.numberPad, query)
    val channelItems = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.channelKeys, query)
    val colorItems = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.colorKeys, query)
    val powerItems = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.powerControls, query)
    val filteredApps =
        uiState.appShortcuts.filter { app ->
            AdvancedControlCatalog.matchesQuery(query, app.label, "Quick App Launcher", app.uri)
        }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SearchFilterBar(query = query, onSearchQueryChange = onSearchQueryChange)
        if (AdvancedControlCatalog.matchesQuery(query, "Sleep Timer Auto Standby Bedtime Status", "Timer")) {
            LiveTvStatusAndSleepCard(uiState = uiState, onSetSleepTimer = onSetSleepTimer)
        }
        if (AdvancedControlCatalog.matchesQuery(query, "Smart Routines Pause Mute Resume Skip Intro 30s", "Routine")) {
            SmartRoutinesSection(onRunRoutine = onRunRoutine)
        }
        KeyButtonSection(title = "TCL / System Controls", items = systemItems, onSendKey = hapticSendKey)
        KeyButtonSection(title = "Direct Inputs", items = inputItems, onSendKey = hapticSendKey)
        KeyButtonSection(title = "Media Transport", items = mediaItems, onSendKey = hapticSendKey)
        if (numberItems.isNotEmpty() || channelItems.isNotEmpty() || colorItems.isNotEmpty()) {
            NumbersChannelsColorsSection(numberItems, channelItems, colorItems, hapticSendKey)
        }
        if (filteredApps.isNotEmpty() || query.isBlank()) {
            QuickAppsSection(
                shortcuts = filteredApps,
                editorError = uiState.shortcutEditorError,
                onLaunchAppLink = hapticLaunchApp,
                onManageShortcut = onManageShortcut,
                onClearShortcutError = onClearShortcutError
            )
        }
        AdvancedUtilitySections(
            uiState = uiState,
            query = query,
            powerItems = powerItems,
            onSendKey = hapticSendKey,
            onSendWol = hapticSendWol,
            onSendText = onSendText,
            onRawKeycodeChange = onRawKeycodeChange,
            onSendRawKeycode = onSendRawKeycode,
            onAdbAction = onAdbAction,
            onSubnetRecoveryScan = onSubnetRecoveryScan,
            onOpenPairing = onOpenPairing,
            onClearCache = onClearCache
        )
    }
}

@Composable
private fun AdvancedUtilitySections(
    uiState: RemoteUiState,
    query: String,
    powerItems: List<KeyButtonSpec>,
    onSendKey: (Int, KeyDirection) -> Unit,
    onSendWol: () -> Unit,
    onSendText: (String) -> Unit,
    onRawKeycodeChange: (String) -> Unit,
    onSendRawKeycode: (Boolean) -> Unit,
    onAdbAction: (AdbAction) -> Unit,
    onSubnetRecoveryScan: () -> Unit,
    onOpenPairing: () -> Unit,
    onClearCache: () -> Unit
) {
    if (AdvancedControlCatalog.matchesQuery(query, "Keyboard Clipboard Paste Send Enter Space", "Input")) {
        InlineKeyboardSection(onSendText = onSendText, onSendKey = onSendKey)
    }
    if (powerItems.isNotEmpty() || AdvancedControlCatalog.matchesQuery(query, "Wake on LAN WoL magic", "Power")) {
        DiscretePowerSection(powerItems = powerItems, onSendKey = onSendKey, onSendWol = onSendWol)
    }
    if (AdvancedControlCatalog.matchesQuery(query, "Raw Keycode Lab Short Long", "Lab")) {
        RawKeycodeLabSection(
            input = uiState.rawKeycodeInput,
            error = uiState.rawKeycodeError,
            onInputChange = onRawKeycodeChange,
            onSendShort = { onSendRawKeycode(false) },
            onSendLong = { onSendRawKeycode(true) }
        )
    }
    if (uiState.isAdbPanelEnabled &&
        AdvancedControlCatalog.matchesQuery(query, "ADB Power Panel Force-Stop Reboot Package", "ADB")
    ) {
        AdbPowerPanelSection(uiState = uiState, onAdbAction = onAdbAction)
    }
    if (AdvancedControlCatalog.matchesQuery(
            query,
            "Diagnostics IP Transport RTT Fingerprint Logs Scan Re-Pair Clear Cache",
            "Diagnostics"
        )
    ) {
        DiagnosticsSection(
            uiState = uiState,
            onSubnetRecoveryScan = onSubnetRecoveryScan,
            onOpenPairing = onOpenPairing,
            onClearCache = onClearCache
        )
    }
}

@Composable
private fun SearchFilterBar(
    query: String,
    onSearchQueryChange: (String) -> Unit
) {
    OutlinedTextField(
        value = query,
        onValueChange = onSearchQueryChange,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("Search controls, inputs, apps, diagnostics…") },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onSearchQueryChange("") }) {
                    Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                }
            }
        },
        shape = RoundedCornerShape(18.dp),
        singleLine = true
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyButtonSection(
    title: String,
    items: List<KeyButtonSpec>,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    if (items.isEmpty()) return
    AdvancedSectionCard(title = title) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items.forEach { spec ->
                FilledTonalButton(
                    onClick = { onSendKey(spec.keyCode, KeyDirection.SHORT) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(spec.label, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NumbersChannelsColorsSection(
    numberItems: List<KeyButtonSpec>,
    channelItems: List<KeyButtonSpec>,
    colorItems: List<KeyButtonSpec>,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    AdvancedSectionCard(title = "Numbers, Channels & Colors") {
        if (numberItems.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                numberItems.forEach { spec ->
                    FilledTonalButton(
                        onClick = { onSendKey(spec.keyCode, KeyDirection.SHORT) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(spec.label)
                    }
                }
            }
        }
        if (channelItems.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                channelItems.forEach { spec ->
                    OutlinedButton(
                        onClick = { onSendKey(spec.keyCode, KeyDirection.SHORT) },
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                    ) {
                        Text(spec.label)
                    }
                }
            }
        }
        if (colorItems.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                colorItems.forEach { spec ->
                    val swatchColor = colorKeyAccent(spec.keyCode)
                    FilledTonalButton(
                        onClick = { onSendKey(spec.keyCode, KeyDirection.SHORT) },
                        colors =
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = swatchColor.copy(alpha = 0.22f),
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                    ) {
                        Text(spec.label, maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiscretePowerSection(
    powerItems: List<KeyButtonSpec>,
    onSendKey: (Int, KeyDirection) -> Unit,
    onSendWol: () -> Unit
) {
    AdvancedSectionCard(title = "Discrete Power & Wake") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            powerItems.forEach { spec ->
                FilledTonalButton(
                    onClick = { onSendKey(spec.keyCode, KeyDirection.SHORT) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(spec.label, maxLines = 1)
                }
            }
            OutlinedButton(
                onClick = onSendWol,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Send WoL Packet", maxLines = 1)
            }
        }
    }
}

private fun colorKeyAccent(keyCode: Int): Color =
    when (keyCode) {
        TvKeyCodes.PROG_RED -> ColorKeyRed
        TvKeyCodes.PROG_GREEN -> ColorKeyGreen
        TvKeyCodes.PROG_YELLOW -> ColorKeyYellow
        TvKeyCodes.PROG_BLUE -> ColorKeyBlue
        else -> ColorKeyBlue
    }
