package com.pulsetv.app.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.RemoteUiState
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.protocol.RemoteSessionState

/** Slim top header displaying live status dot, TV name, volume badge, pairing, and settings triggers. */
@Composable
fun PulseTvStatusHeader(
    uiState: RemoteUiState,
    onOpenPairing: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dotColor = resolveStatusDotColor(uiState)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        tonalElevation = 1.dp
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier =
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                        .semantics { contentDescription = uiState.statusLabel }
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = uiState.profile?.displayName ?: "PulseTV",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = uiState.statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            uiState.volumeBadge?.let { badge ->
                VolumeStatusBadge(
                    label = badge,
                    isMuted = uiState.telemetry.volume?.isMuted == true
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            IconButton(
                onClick = onOpenPairing,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Devices,
                    contentDescription = "Pair or switch TV"
                )
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Settings"
                )
            }
        }
    }
}

@Composable
private fun VolumeStatusBadge(
    label: String,
    isMuted: Boolean
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (isMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Stacked actionable banners for cellular fallback, permission denial, pin mismatch, vault reset, or onboarding. */
@Composable
fun StatusBannersColumn(
    uiState: RemoteUiState,
    onOpenPairing: () -> Unit,
    onResetVault: () -> Unit,
    onRepairAfterPinMismatch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (uiState.showVaultCorruptedBanner) {
            ActionBanner(
                icon = Icons.Rounded.Security,
                title = "Security keystore reset required",
                body = "Security keystore reset — tap to re-pair TV safely.",
                accentColor = PulseTvColors.status.danger,
                actionLabel = "Reset & Re-pair",
                onAction = onResetVault
            )
        } else if (uiState.profile == null) {
            ActionBanner(
                icon = Icons.Rounded.Devices,
                title = "Pair your Android TV",
                body = "Connect over Wi-Fi to discover and pair your TV with a 6-digit code.",
                accentColor = MaterialTheme.colorScheme.primary,
                actionLabel = "Pair TV",
                onAction = onOpenPairing
            )
        }
        if (uiState.showPinMismatchBanner) {
            ActionBanner(
                icon = Icons.Rounded.Warning,
                title = "Certificate changed",
                body = "TV certificate changed — verify device & re-pair before sending commands.",
                accentColor = PulseTvColors.status.danger,
                actionLabel = "Verify & Re-pair",
                onAction = onRepairAfterPinMismatch
            )
        }
        if (uiState.showLocalNetworkBanner) {
            ActionBanner(
                icon = Icons.Rounded.Security,
                title = "Local network access blocked",
                body = "Open App Info → Permissions → Nearby devices, then return here.",
                accentColor = PulseTvColors.status.danger,
                actionLabel = "App Info",
                onAction = {
                    val intent =
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        )
                    runCatching { context.startActivity(intent) }
                }
            )
        }
        if (uiState.showCellularBanner) {
            ActionBanner(
                icon = Icons.Rounded.WifiOff,
                title = "Wi-Fi needed",
                body = "You are on cellular data. Join your home Wi-Fi or enable VPN routing in Settings.",
                accentColor = PulseTvColors.status.cellular,
                actionLabel = "Internet",
                onAction = {
                    val intent = Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                    val launched = runCatching { context.startActivity(intent) }.isSuccess
                    if (!launched) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                    }
                }
            )
        }
    }
}

@Composable
private fun ActionBanner(
    icon: ImageVector,
    title: String,
    body: String,
    accentColor: Color,
    actionLabel: String,
    onAction: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = accentColor.copy(alpha = 0.14f)
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalButton(
                onClick = onAction,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(text = actionLabel, maxLines = 1)
            }
        }
    }
}

@Composable
private fun resolveStatusDotColor(uiState: RemoteUiState): Color =
    when {
        uiState.showVaultCorruptedBanner || uiState.showPinMismatchBanner || uiState.showLocalNetworkBanner ->
            PulseTvColors.status.danger
        uiState.showCellularBanner -> PulseTvColors.status.cellular
        uiState.sessionState == RemoteSessionState.Ready -> PulseTvColors.status.connected
        uiState.sessionState is RemoteSessionState.Connecting ||
            uiState.sessionState is RemoteSessionState.Handshaking ||
            uiState.sessionState is RemoteSessionState.Reconnecting ||
            uiState.isSmartWaking -> PulseTvColors.status.reconnecting
        else -> MaterialTheme.colorScheme.outline
    }
