package com.pulsetv.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pulsetv.app.coordinator.ExtraControlAction
import com.pulsetv.app.coordinator.PreferenceAction
import com.pulsetv.app.ui.RemoteUiState
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.data.ThemeMode
import com.pulsetv.core.data.UserPreferences
import kotlin.math.roundToInt

/**
 * Settings bottom sheet managing theme mode, volume intercept, touchpad default, widget opacity,
 * VPN routing, IME sync, static IP/MAC overrides, in-app update checks, encrypted pairing backup/restore,
 * and strictly opt-in ADB security warning gate.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    uiState: RemoteUiState,
    onDismiss: () -> Unit,
    onPreferenceAction: (PreferenceAction) -> Unit,
    onSaveProfileNetwork: (staticIp: String?, macAddress: String?) -> Unit,
    onRenameActiveTv: (String) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onExtraAction: (ExtraControlAction) -> Unit = {}
) {
    val prefs = uiState.preferences
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(text = "Settings", style = MaterialTheme.typography.titleLarge)
            ThemeSelectorSection(prefs.themeMode) { onPreferenceAction(PreferenceAction.SetThemeMode(it)) }
            HorizontalDivider()
            BehaviorTogglesSection(prefs = prefs, onPreferenceAction = onPreferenceAction)
            WidgetOpacitySection(
                opacityPercent = prefs.widgetOpacityPercent,
                onOpacityCommitted = { onPreferenceAction(PreferenceAction.SetWidgetOpacity(it)) }
            )
            if (uiState.profile != null) {
                HorizontalDivider()
                NetworkOverridesSection(
                    initialDisplayName = uiState.profile.displayName,
                    initialStaticIp = uiState.profile.staticIpOverride.orEmpty(),
                    initialMac = uiState.profile.macAddress.orEmpty(),
                    onSave = { name, staticIp, mac ->
                        if (name.isNotBlank() && name != uiState.profile.displayName) {
                            onRenameActiveTv(name)
                        }
                        onSaveProfileNetwork(staticIp, mac)
                    }
                )
            }
            HorizontalDivider()
            PairingBackupSection(onExtraAction = onExtraAction)
            HorizontalDivider()
            AppUpdatesSection(
                updateState = uiState.updateCheckState,
                onCheckForUpdates = onCheckForUpdates
            )
            HorizontalDivider()
            PreferenceToggleRow(
                title = "Enable Advanced ADB Controls",
                subtitle = "Opt-in LAN port 5555 tools (app stop, reboot, list)",
                checked = prefs.enableAdbControls && prefs.adbWarningAccepted,
                onCheckedChange = { onPreferenceAction(PreferenceAction.SetEnableAdbControls(it)) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemeSelectorSection(
    selectedMode: ThemeMode,
    onSelect: (ThemeMode) -> Unit
) {
    Text(text = "Theme", style = MaterialTheme.typography.titleSmall)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ThemeMode.entries.forEach { mode ->
            FilterChip(
                selected = selectedMode == mode,
                onClick = { onSelect(mode) },
                label = { Text(themeModeLabel(mode)) }
            )
        }
    }
}

@Composable
private fun BehaviorTogglesSection(
    prefs: UserPreferences,
    onPreferenceAction: (PreferenceAction) -> Unit
) {
    PreferenceToggleRow(
        title = "Hardware volume keys",
        subtitle = "Route phone volume buttons to TV while connected",
        checked = prefs.hardwareVolumeIntercept,
        onCheckedChange = { onPreferenceAction(PreferenceAction.SetHardwareVolumeIntercept(it)) }
    )
    PreferenceToggleRow(
        title = "Tactile haptics",
        subtitle = "Crisp vibration feedback on keycaps, wheel, and volume clicks",
        checked = prefs.hapticFeedbackEnabled,
        onCheckedChange = { onPreferenceAction(PreferenceAction.SetHapticFeedback(it)) }
    )
    PreferenceToggleRow(
        title = "Keep screen awake",
        subtitle = "Prevent phone display from sleeping while PulseTV is open",
        checked = prefs.keepScreenOn,
        onCheckedChange = { onPreferenceAction(PreferenceAction.SetKeepScreenOn(it)) }
    )
    PreferenceToggleRow(
        title = "Right-side remote (unfolded)",
        subtitle = "Place primary remote on the right pane for right-handed use",
        checked = prefs.foldRemoteOnRight,
        onCheckedChange = { onPreferenceAction(PreferenceAction.SetFoldRemoteOnRight(it)) }
    )
    PreferenceToggleRow(
        title = "Default touchpad mode",
        subtitle = "Start in swipe touchpad instead of 5-way D-Pad",
        checked = prefs.defaultTouchpadMode,
        onCheckedChange = { onPreferenceAction(PreferenceAction.SetDefaultTouchpadMode(it)) }
    )
    PreferenceToggleRow(
        title = "Auto-open keyboard on TV input",
        subtitle = "Automatically pop up phone keyboard when a TV search field opens",
        checked = prefs.autoOpenKeyboardOnTvInput,
        onCheckedChange = { onPreferenceAction(PreferenceAction.SetAutoOpenKeyboard(it)) }
    )
    PreferenceToggleRow(
        title = "Allow VPN / custom route",
        subtitle = "Permit Tailscale, WireGuard, or custom routes",
        checked = prefs.allowVpnCustomRoute,
        onCheckedChange = { onPreferenceAction(PreferenceAction.SetAllowVpnCustomRoute(it)) }
    )
    PreferenceToggleRow(
        title = "Keyboard IME sync",
        subtitle = "Negotiate remote text input capability with TV",
        checked = prefs.enableImeSync,
        onCheckedChange = { onPreferenceAction(PreferenceAction.SetEnableImeSync(it)) }
    )
}

@Composable
private fun WidgetOpacitySection(
    opacityPercent: Int,
    onOpacityCommitted: (Int) -> Unit
) {
    var opacitySlider by rememberSaveable(opacityPercent) { mutableFloatStateOf(opacityPercent.toFloat()) }
    val minOpacity = UserPreferences.MIN_WIDGET_OPACITY_PERCENT.toFloat()
    val maxOpacity = UserPreferences.MAX_WIDGET_OPACITY_PERCENT.toFloat()
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = "Widget opacity", style = MaterialTheme.typography.bodyMedium)
            Text(text = "${opacitySlider.roundToInt()}%", style = MaterialTheme.typography.labelLarge)
        }
        Slider(
            value = opacitySlider,
            onValueChange = { opacitySlider = it },
            valueRange = minOpacity..maxOpacity,
            onValueChangeFinished = { onOpacityCommitted(opacitySlider.roundToInt()) }
        )
    }
}

@Composable
private fun NetworkOverridesSection(
    initialDisplayName: String,
    initialStaticIp: String,
    initialMac: String,
    onSave: (String, String?, String?) -> Unit
) {
    var displayName by rememberSaveable(initialDisplayName) { mutableStateOf(initialDisplayName) }
    var staticIp by rememberSaveable(initialStaticIp) { mutableStateOf(initialStaticIp) }
    var macAddress by rememberSaveable(initialMac) { mutableStateOf(initialMac) }
    Text(text = "Active TV Profile & Network", style = MaterialTheme.typography.titleSmall)
    OutlinedTextField(
        value = displayName,
        onValueChange = { displayName = it },
        label = { Text("TV name") },
        placeholder = { Text("Living Room TV") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = staticIp,
        onValueChange = { staticIp = it },
        label = { Text("Static IP override (optional)") },
        placeholder = { Text("192.168.1.50") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = macAddress,
        onValueChange = { macAddress = it },
        label = { Text("TV MAC address (for Wake-on-LAN)") },
        placeholder = { Text("AA:BB:CC:DD:EE:FF") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Button(
        onClick = {
            onSave(
                displayName.trim(),
                staticIp.trim().ifEmpty { null },
                macAddress.trim().ifEmpty { null }
            )
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    ) {
        Text("Save TV Settings")
    }
}

/** Mandatory explicit security warning dialog shown before enabling opt-in ADB over TCP. */
@Composable
fun AdbSecurityWarningDialog(
    onAccept: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enable ADB over TCP (port 5555)?") },
        text = {
            Text(
                text =
                    "ADB over LAN port 5555 grants elevated device control to authorized keys on your " +
                        "local network. Enable Network Debugging on your TV only on a trusted home LAN, " +
                        "and turn it off when you no longer need force-stop or reboot tools. PulseTV " +
                        "never probes port 5555 automatically and allows only a fixed set of actions."
            )
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                colors = ButtonDefaults.buttonColors(containerColor = PulseTvColors.status.danger)
            ) {
                Text("I Understand, Enable")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun PreferenceToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun themeModeLabel(mode: ThemeMode): String =
    when (mode) {
        ThemeMode.SYSTEM_DYNAMIC -> "System Dynamic"
        ThemeMode.LIGHT -> "Light"
        ThemeMode.DARK -> "Dark"
        ThemeMode.AMOLED_BLACK -> "AMOLED Black"
    }
