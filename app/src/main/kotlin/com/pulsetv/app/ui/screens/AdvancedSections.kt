package com.pulsetv.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SubdirectoryArrowLeft
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pulsetv.app.coordinator.AdbAction
import com.pulsetv.app.coordinator.AdbConnectionState
import com.pulsetv.app.coordinator.ShortcutAction
import com.pulsetv.app.ui.KEYCODE_SPACE
import com.pulsetv.app.ui.RemoteUiState
import com.pulsetv.app.ui.components.readClipboardText
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.data.AppShortcut
import com.pulsetv.core.data.DefaultAppShortcuts
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes

/** Shared rounded section card container used throughout Advanced Mode. */
@Composable
fun AdvancedSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                trailing?.invoke()
            }
            content()
        }
    }
}

/** Quick App Deep-Link Launcher section with brand accents, pin-to-top widget ordering, and custom CRUD. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickAppsSection(
    shortcuts: List<AppShortcut>,
    editorError: String?,
    onLaunchAppLink: (String) -> Unit,
    onManageShortcut: (ShortcutAction) -> Unit,
    onClearShortcutError: () -> Unit,
    modifier: Modifier = Modifier
) {
    var editingShortcut by remember { mutableStateOf<AppShortcut?>(null) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }

    AdvancedSectionCard(
        title = "Quick App Launcher",
        modifier = modifier,
        trailing = {
            FilledTonalButton(
                onClick = {
                    onClearShortcutError()
                    showAddDialog = true
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 40.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Add", modifier = Modifier.padding(start = 4.dp))
            }
        }
    ) {
        Text(
            text = "First 4 apps appear on the Home Screen Widget. Tap pin to promote an app.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            shortcuts.forEachIndexed { index, shortcut ->
                AppShortcutChip(
                    shortcut = shortcut,
                    isFeaturedInWidget = index < 4,
                    onLaunch = { onLaunchAppLink(shortcut.uri) },
                    onPinToTop = { onManageShortcut(ShortcutAction.PinToTop(shortcut.id)) },
                    onEdit = {
                        onClearShortcutError()
                        editingShortcut = shortcut
                    },
                    onDelete = { onManageShortcut(ShortcutAction.Delete(shortcut.id)) }
                )
            }
        }
    }

    QuickAppDialogs(
        showAddDialog = showAddDialog,
        editingShortcut = editingShortcut,
        editorError = editorError,
        onDismissAdd = {
            showAddDialog = false
            onClearShortcutError()
        },
        onDismissEdit = {
            editingShortcut = null
            onClearShortcutError()
        },
        onSaveAdd = { label, uri ->
            onManageShortcut(ShortcutAction.Add(label, uri))
            showAddDialog = false
        },
        onSaveEdit = { existing, label, uri ->
            onManageShortcut(ShortcutAction.Update(existing.id, label, uri))
            editingShortcut = null
        }
    )
}

@Composable
private fun QuickAppDialogs(
    showAddDialog: Boolean,
    editingShortcut: AppShortcut?,
    editorError: String?,
    onDismissAdd: () -> Unit,
    onDismissEdit: () -> Unit,
    onSaveAdd: (String, String) -> Unit,
    onSaveEdit: (AppShortcut, String, String) -> Unit
) {
    if (showAddDialog) {
        ShortcutEditorDialog(
            title = "Add custom app link",
            initialLabel = "",
            initialUri = "",
            errorText = editorError,
            onDismiss = onDismissAdd,
            onSave = onSaveAdd
        )
    }
    editingShortcut?.let { existing ->
        ShortcutEditorDialog(
            title = "Edit app link",
            initialLabel = existing.label,
            initialUri = existing.uri,
            errorText = editorError,
            onDismiss = onDismissEdit,
            onSave = { label, uri -> onSaveEdit(existing, label, uri) }
        )
    }
}

@Composable
private fun AppShortcutChip(
    shortcut: AppShortcut,
    isFeaturedInWidget: Boolean,
    onLaunch: () -> Unit,
    onPinToTop: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 10.dp, end = 2.dp)
        ) {
            Box(
                modifier =
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(appShortcutAccentColor(shortcut.id, MaterialTheme.colorScheme.primary))
            )
            TextButton(
                onClick = onLaunch,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Text(text = shortcut.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onPinToTop, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Rounded.PushPin,
                    contentDescription = "Pin ${shortcut.label} to top",
                    tint =
                        if (isFeaturedInWidget) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        },
                    modifier = Modifier.size(16.dp)
                )
            }
            if (!shortcut.isBuiltIn) {
                IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Rounded.Edit,
                        contentDescription = "Edit ${shortcut.label}",
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = "Delete ${shortcut.label}",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ShortcutEditorDialog(
    title: String,
    initialLabel: String,
    initialUri: String,
    errorText: String?,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var label by rememberSaveable(initialLabel) { mutableStateOf(initialLabel) }
    var uri by rememberSaveable(initialUri) { mutableStateOf(initialUri) }
    var localError by rememberSaveable { mutableStateOf<String?>(null) }
    val displayError = localError ?: errorText
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = {
                        label = it
                        localError = null
                    },
                    label = { Text("App name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = uri,
                    onValueChange = {
                        uri = it
                        localError = null
                    },
                    label = { Text("Deep-link URI or package") },
                    placeholder = { Text("plex:// or com.example.tv") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (displayError != null) {
                    Text(
                        text = displayError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanLabel = label.trim()
                    val cleanUri = uri.trim()
                    when {
                        cleanLabel.isEmpty() -> localError = "Shortcut name cannot be empty."
                        !DefaultAppShortcuts.isValidAppLinkUri(cleanUri) ->
                            localError = "Enter a valid deep-link URI (e.g. plex://) or package name."
                        else -> onSave(cleanLabel, cleanUri)
                    }
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/** Inline keyboard and clipboard paste sender (never logs text or clipboard contents). */
@Composable
fun InlineKeyboardSection(
    onSendText: (String) -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    AdvancedSectionCard(title = "Keyboard & Clipboard") {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Type text for TV") },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 2
        )
        InlineKeyboardSendRow(
            canSend = text.isNotEmpty(),
            onSend = {
                onSendText(text)
                text = ""
            },
            onPasteAndSend = {
                readClipboardText(context)?.let(onSendText)
            }
        )
        InlineSpecialKeysRow(onSendKey = onSendKey)
    }
}

@Composable
private fun InlineKeyboardSendRow(
    canSend: Boolean,
    onSend: () -> Unit,
    onPasteAndSend: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = onSend,
            enabled = canSend,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("Send", modifier = Modifier.padding(start = 6.dp))
        }
        FilledTonalButton(
            onClick = onPasteAndSend,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("Paste & Send", modifier = Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun InlineSpecialKeysRow(onSendKey: (Int, KeyDirection) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            onClick = { onSendKey(KEYCODE_SPACE, KeyDirection.SHORT) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.Rounded.SpaceBar, contentDescription = "Space")
        }
        OutlinedButton(
            onClick = { onSendKey(TvKeyCodes.DEL, KeyDirection.SHORT) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = "Backspace")
        }
        OutlinedButton(
            onClick = { onSendKey(TvKeyCodes.ENTER, KeyDirection.SHORT) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.Rounded.SubdirectoryArrowLeft, contentDescription = "Enter")
        }
    }
}

/** Raw keycode lab supporting numeric `0..999` short and long presses. */
@Composable
fun RawKeycodeLabSection(
    input: String,
    error: String?,
    onInputChange: (String) -> Unit,
    onSendShort: () -> Unit,
    onSendLong: () -> Unit
) {
    AdvancedSectionCard(title = "Raw Keycode Lab (0–999)") {
        OutlinedTextField(
            value = input,
            onValueChange = { candidate -> onInputChange(candidate.filter(Char::isDigit).take(3)) },
            label = { Text("Android keycode") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = error != null,
            supportingText = error?.let { msg -> { Text(msg) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = onSendShort, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text("Short Press")
            }
            FilledTonalButton(onClick = onSendLong, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text("Long Press")
            }
        }
    }
}

/** Strictly opt-in ADB Power Panel visible only after Settings toggle + warning acceptance. */
@Composable
fun AdbPowerPanelSection(
    uiState: RemoteUiState,
    onAdbAction: (AdbAction) -> Unit
) {
    var confirmReboot by rememberSaveable { mutableStateOf(false) }
    val adb = uiState.adbState
    AdvancedSectionCard(
        title = "ADB Power Panel",
        trailing = {
            FilledTonalButton(
                onClick = { onAdbAction(AdbAction.RefreshStatus) },
                enabled = !adb.isBusy,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                if (adb.isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Text("Refresh", modifier = Modifier.padding(start = 6.dp))
            }
        }
    ) {
        AdbPanelBody(uiState = uiState, onAdbAction = onAdbAction, onRequestReboot = { confirmReboot = true })
    }
    if (confirmReboot) {
        ConfirmRebootDialog(
            onConfirm = {
                confirmReboot = false
                onAdbAction(AdbAction.RebootTv)
            },
            onDismiss = { confirmReboot = false }
        )
    }
}

@Composable
private fun AdbPanelBody(
    uiState: RemoteUiState,
    onAdbAction: (AdbAction) -> Unit,
    onRequestReboot: () -> Unit
) {
    val adb = uiState.adbState
    Text(
        text = describeAdbConnection(adb.connectionState),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    adb.statusMessage?.let { msg ->
        Text(text = msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
    adb.foregroundPackage?.let { fg ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Foreground app", style = MaterialTheme.typography.labelSmall)
                Text(
                    text = fg,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = { onAdbAction(AdbAction.ForceStopPackage(fg)) },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Force-Stop")
            }
        }
    }
    if (adb.installedPackages.isNotEmpty()) {
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            adb.installedPackages.forEach { pkg ->
                AdbPackageRow(pkg = pkg, onAdbAction = onAdbAction)
            }
        }
    }
    OutlinedButton(
        onClick = onRequestReboot,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = PulseTvColors.status.danger),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    ) {
        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
        Text("Reboot TV", modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun ConfirmRebootDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reboot TV?") },
        text = { Text("This will send a reboot request over ADB to your Android TV.") },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = PulseTvColors.status.danger)
            ) {
                Text("Reboot")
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
private fun AdbPackageRow(
    pkg: String,
    onAdbAction: (AdbAction) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = pkg,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        IconButton(onClick = { onAdbAction(AdbAction.LaunchPackage(pkg)) }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = "Launch $pkg")
        }
        IconButton(onClick = { onAdbAction(AdbAction.ForceStopPackage(pkg)) }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Stop, contentDescription = "Force stop $pkg")
        }
    }
}

/** Connection diagnostics view with fingerprints, sanitized logs, subnet recovery scan, re-pair, and clear cache. */
@Composable
fun DiagnosticsSection(
    uiState: RemoteUiState,
    onSubnetRecoveryScan: () -> Unit,
    onOpenPairing: () -> Unit,
    onClearCache: () -> Unit,
    collapsible: Boolean = false,
    initiallyExpanded: Boolean = true
) {
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable(collapsible, initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    val pinnedHex =
        uiState.profile
            ?.pinnedCertSha256Hex
            ?.chunked(16)
            ?.joinToString(" ") ?: "None"
    val clientHex =
        uiState.clientCertFingerprintHex
            ?.chunked(16)
            ?.joinToString(" ") ?: "Not generated"
    val summaryHost = uiState.profile?.preferredHost ?: "Unpaired"
    val summaryRtt =
        uiState.telemetry.estimatedRttMs
            ?.let { " · ${it}ms" }
            .orEmpty()

    AdvancedSectionCard(
        title = "Connection Diagnostics",
        trailing =
            if (collapsible) {
                {
                    IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) "Collapse diagnostics" else "Expand diagnostics"
                        )
                    }
                }
            } else {
                null
            }
    ) {
        if (collapsible && !expanded) {
            Text(
                text = "$summaryHost · ${describeTransport(uiState.networkRoute)}$summaryRtt · TOFU Pinned",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            DiagnosticLine("Active TV Host", summaryHost)
            DiagnosticLine("Transport", describeTransport(uiState.networkRoute))
            DiagnosticLine("Handshake RTT", uiState.telemetry.estimatedRttMs?.let { "$it ms" } ?: "—")
            DiagnosticLine("Client Cert SHA-256", clientHex, monospace = true)
            DiagnosticLine("Pinned TV Cert SHA-256", pinnedHex, monospace = true)
            DiagnosticsActionsRow(
                onSubnetRecoveryScan = onSubnetRecoveryScan,
                onOpenPairing = onOpenPairing,
                onRequestClear = { confirmClear = true }
            )
            SanitizedLogsBlock(uiState = uiState)
        }
    }
    if (confirmClear) {
        ConfirmClearCacheDialog(
            onConfirm = {
                confirmClear = false
                onClearCache()
            },
            onDismiss = { confirmClear = false }
        )
    }
}

@Composable
private fun DiagnosticsActionsRow(
    onSubnetRecoveryScan: () -> Unit,
    onOpenPairing: () -> Unit,
    onRequestClear: () -> Unit
) {
    val compactPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = onSubnetRecoveryScan,
            contentPadding = compactPadding,
            modifier = Modifier.weight(1f).heightIn(min = 46.dp)
        ) {
            Text("/24 Scan", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = onOpenPairing,
            contentPadding = compactPadding,
            modifier = Modifier.weight(1f).heightIn(min = 46.dp)
        ) {
            Text("Re-Pair", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = onRequestClear,
            contentPadding = compactPadding,
            modifier = Modifier.weight(1f).heightIn(min = 46.dp)
        ) {
            Text("Clear", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SanitizedLogsBlock(uiState: RemoteUiState) {
    val recentLogs =
        uiState.telemetry.logs
            .takeLast(12)
            .asReversed()
    if (recentLogs.isEmpty()) return
    HorizontalDivider()
    Text("Sanitized Protocol Log", style = MaterialTheme.typography.labelMedium)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        recentLogs.forEach { entry ->
            Text(
                text = "[${entry.tag}] ${entry.message}",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ConfirmClearCacheDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clear pairing cache?") },
        text = {
            Text(
                "Removes the saved TV profile, pinned certificate, and client identities. " +
                    "You can re-pair anytime."
            )
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text("Clear")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun describeAdbConnection(conn: AdbConnectionState): String =
    when (conn) {
        AdbConnectionState.Idle -> "Idle (connects on demand)"
        AdbConnectionState.Connecting -> "Connecting to port 5555…"
        is AdbConnectionState.Connected -> "Connected: ${conn.banner}"
        AdbConnectionState.AuthorizationRequired -> "Approve prompt on TV screen"
        is AdbConnectionState.Failed -> "Failed: ${conn.message}"
    }

@Composable
private fun DiagnosticLine(
    label: String,
    value: String,
    monospace: Boolean = false
) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.size(1.dp))
        Text(
            text = value,
            style =
                if (monospace) {
                    MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                } else {
                    MaterialTheme.typography.bodyMedium
                }
        )
    }
}

private fun describeTransport(route: NetworkRouteState): String =
    when (route) {
        is NetworkRouteState.WifiAvailable -> "Wi-Fi (${route.localIpv4?.hostAddress ?: "no IPv4"})"
        is NetworkRouteState.VpnOrCustomAvailable -> "VPN / Custom tunnel"
        NetworkRouteState.CellularOnly -> "Cellular only"
        NetworkRouteState.Offline -> "Offline"
        is NetworkRouteState.LocalNetworkRestricted -> "Restricted (${route.detail})"
    }
