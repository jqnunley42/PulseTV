package com.pulsetv.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pulsetv.app.coordinator.DiscoveryUiState
import com.pulsetv.app.coordinator.PairingAction
import com.pulsetv.app.coordinator.PairingUiState
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.network.DiscoveredTv

/**
 * Interactive My TVs switcher, discovery, and Pairing v2 modal sheet.
 *
 * Supports 1-tap switching between multiple paired TVs, Wi-Fi / `/24` discovery, manual IP/MAC entry,
 * and 6-char hex PIN verification with instant local checksum retry without restarting pairing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingSheet(
    savedProfiles: List<PairedTvProfile>,
    activeProfileId: String?,
    discoveryState: DiscoveryUiState,
    pairingState: PairingUiState,
    initialHost: String,
    initialDisplayName: String,
    initialMac: String,
    onDismiss: () -> Unit,
    onSelectSavedTv: (String) -> Unit,
    onRemoveSavedTv: (String) -> Unit,
    onStartDiscovery: (explicitSubnetScan: Boolean) -> Unit,
    onPairingAction: (PairingAction) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var host by rememberSaveable(initialHost) { mutableStateOf(initialHost) }
    var displayName by rememberSaveable(initialDisplayName) { mutableStateOf(initialDisplayName) }
    var macAddress by rememberSaveable(initialMac) { mutableStateOf(initialMac) }
    var pinInput by rememberSaveable { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = {
            if (pairingState is PairingUiState.AwaitingPin ||
                pairingState is PairingUiState.Connecting ||
                pairingState is PairingUiState.Paired
            ) {
                onPairingAction(PairingAction.Cancel)
            }
            pinInput = ""
            onDismiss()
        },
        sheetState = sheetState
    ) {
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
            Text(
                text = if (savedProfiles.isNotEmpty()) "My TVs & Pairing" else "Pair Android TV",
                style = MaterialTheme.typography.titleLarge
            )
            PairingSheetBody(
                savedProfiles = savedProfiles,
                activeProfileId = activeProfileId,
                discoveryState = discoveryState,
                pairingState = pairingState,
                host = host,
                displayName = displayName,
                macAddress = macAddress,
                pinInput = pinInput,
                onHostChange = { host = it },
                onDisplayNameChange = { displayName = it },
                onMacChange = { macAddress = it },
                onPinChange = { pinInput = it },
                onClearPin = { pinInput = "" },
                onSelectSavedTv = onSelectSavedTv,
                onRemoveSavedTv = onRemoveSavedTv,
                onStartDiscovery = onStartDiscovery,
                onPairingAction = onPairingAction,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun PairingSheetBody(
    savedProfiles: List<PairedTvProfile>,
    activeProfileId: String?,
    discoveryState: DiscoveryUiState,
    pairingState: PairingUiState,
    host: String,
    displayName: String,
    macAddress: String,
    pinInput: String,
    onHostChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onMacChange: (String) -> Unit,
    onPinChange: (String) -> Unit,
    onClearPin: () -> Unit,
    onSelectSavedTv: (String) -> Unit,
    onRemoveSavedTv: (String) -> Unit,
    onStartDiscovery: (Boolean) -> Unit,
    onPairingAction: (PairingAction) -> Unit,
    onDismiss: () -> Unit
) {
    when (pairingState) {
        is PairingUiState.AwaitingPin ->
            PinEntryContent(
                state = pairingState,
                pinInput = pinInput,
                onPinChange = { next ->
                    onPinChange(next.filter { ch -> ch.isDigit() || ch in 'a'..'f' || ch in 'A'..'F' }.take(6))
                },
                onSubmit = { onPairingAction(PairingAction.SubmitPin(pinInput)) },
                onCancel = {
                    onClearPin()
                    onPairingAction(PairingAction.Cancel)
                }
            )

        is PairingUiState.Paired ->
            PairingCompleteContent(
                displayName = pairingState.displayName,
                host = pairingState.host,
                onDone = {
                    onClearPin()
                    onPairingAction(PairingAction.Cancel)
                    onDismiss()
                }
            )

        else ->
            DiscoveryAndSetupContent(
                savedProfiles = savedProfiles,
                activeProfileId = activeProfileId,
                discoveryState = discoveryState,
                pairingState = pairingState,
                host = host,
                displayName = displayName,
                macAddress = macAddress,
                onHostChange = onHostChange,
                onDisplayNameChange = onDisplayNameChange,
                onMacChange = onMacChange,
                onSelectSavedTv = onSelectSavedTv,
                onRemoveSavedTv = onRemoveSavedTv,
                onStartDiscovery = onStartDiscovery,
                onStartPairing = {
                    onClearPin()
                    onPairingAction(
                        PairingAction.Start(host, displayName, macAddress.ifBlank { null })
                    )
                }
            )
    }
}

@Composable
private fun SavedTvsSection(
    profiles: List<PairedTvProfile>,
    activeProfileId: String?,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Saved TVs (${profiles.size})",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        profiles.forEach { tv ->
            val isActive = tv.id == activeProfileId
            Surface(
                shape = RoundedCornerShape(16.dp),
                color =
                    if (isActive) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                border =
                    if (isActive) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                    } else {
                        null
                    },
                modifier = Modifier.fillMaxWidth().clickable { onSelect(tv.id) }
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.Tv,
                        contentDescription = null,
                        tint =
                            if (isActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tv.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (isActive) "${tv.preferredHost} · Active" else tv.preferredHost,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onRemove(tv.id) }, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Remove ${tv.displayName}",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveryAndSetupContent(
    savedProfiles: List<PairedTvProfile>,
    activeProfileId: String?,
    discoveryState: DiscoveryUiState,
    pairingState: PairingUiState,
    host: String,
    displayName: String,
    macAddress: String,
    onHostChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onMacChange: (String) -> Unit,
    onSelectSavedTv: (String) -> Unit,
    onRemoveSavedTv: (String) -> Unit,
    onStartDiscovery: (Boolean) -> Unit,
    onStartPairing: () -> Unit
) {
    if (savedProfiles.isNotEmpty()) {
        SavedTvsSection(
            profiles = savedProfiles,
            activeProfileId = activeProfileId,
            onSelect = onSelectSavedTv,
            onRemove = onRemoveSavedTv
        )
        HorizontalDivider()
        Text(
            text = "Pair a new or existing TV",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    DiscoveryButtonsRow(
        isScanning = discoveryState is DiscoveryUiState.Scanning,
        onStartDiscovery = onStartDiscovery
    )
    DiscoveryResultsSection(
        discoveryState = discoveryState,
        onSelectDevice = { device ->
            onHostChange(device.host)
            onDisplayNameChange(device.name)
        }
    )
    HorizontalDivider()
    ManualPairingFields(
        host = host,
        displayName = displayName,
        macAddress = macAddress,
        onHostChange = onHostChange,
        onDisplayNameChange = onDisplayNameChange,
        onMacChange = onMacChange
    )
    if (pairingState is PairingUiState.Failed) {
        Text(
            text = pairingState.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
    StartPairingButton(
        enabled = host.isNotBlank(),
        connecting = pairingState is PairingUiState.Connecting,
        onClick = onStartPairing
    )
}

@Composable
private fun DiscoveryButtonsRow(
    isScanning: Boolean,
    onStartDiscovery: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = { onStartDiscovery(false) },
            enabled = !isScanning,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("Scan Wi-Fi", modifier = Modifier.padding(start = 6.dp))
        }
        OutlinedButton(
            onClick = { onStartDiscovery(true) },
            enabled = !isScanning,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Text("/24 Recovery")
        }
    }
}

@Composable
private fun ManualPairingFields(
    host: String,
    displayName: String,
    macAddress: String,
    onHostChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onMacChange: (String) -> Unit
) {
    OutlinedTextField(
        value = host,
        onValueChange = onHostChange,
        label = { Text("TV IP address or hostname") },
        placeholder = { Text("192.168.1.50") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = displayName,
        onValueChange = onDisplayNameChange,
        label = { Text("Friendly name") },
        placeholder = { Text("Living Room TV") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = macAddress,
        onValueChange = onMacChange,
        label = { Text("MAC address (optional, for Smart Wake)") },
        placeholder = { Text("AA:BB:CC:DD:EE:FF") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun StartPairingButton(
    enabled: Boolean,
    connecting: Boolean,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled && !connecting,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)
    ) {
        if (connecting) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary
            )
            Text("Connecting…", modifier = Modifier.padding(start = 8.dp))
        } else {
            Text("Start Pairing")
        }
    }
}

@Composable
private fun DiscoveryResultsSection(
    discoveryState: DiscoveryUiState,
    onSelectDevice: (DiscoveredTv) -> Unit
) {
    when (discoveryState) {
        DiscoveryUiState.Idle -> Unit
        is DiscoveryUiState.Scanning ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    text = if (discoveryState.isSubnetScan) "Scanning /24 subnet…" else "Scanning via mDNS…",
                    style = MaterialTheme.typography.bodySmall
                )
            }

        is DiscoveryUiState.Error ->
            Text(
                text = discoveryState.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

        is DiscoveryUiState.Results ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                discoveryState.devices.forEach { device ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelectDevice(device) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Tv, contentDescription = null)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(device.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = device.host,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text("Select", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
    }
}

@Composable
private fun PinEntryContent(
    state: PairingUiState.AwaitingPin,
    pinInput: String,
    onPinChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit
) {
    Text(
        text = "Enter the 6-character code displayed on ${state.serverName} (${state.host}).",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    OutlinedTextField(
        value = pinInput,
        onValueChange = onPinChange,
        label = { Text("6-character hex PIN") },
        textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
        isError = state.pinError != null,
        supportingText = state.pinError?.let { msg -> { Text(msg) } },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TextButton(
            onClick = onCancel,
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
        ) {
            Text("Cancel")
        }
        Button(
            onClick = onSubmit,
            enabled = pinInput.length == 6 && !state.isSubmitting,
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
        ) {
            if (state.isSubmitting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            } else {
                Text("Verify PIN")
            }
        }
    }
}

@Composable
private fun PairingCompleteContent(
    displayName: String,
    host: String,
    onDone: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = PulseTvColors.status.connected,
            modifier = Modifier.size(32.dp)
        )
        Column {
            Text(text = "Paired with $displayName", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Pinned certificate saved for $host",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    Button(
        onClick = onDone,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
    ) {
        Text("Done")
    }
}
