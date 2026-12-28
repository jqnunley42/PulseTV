package com.pulsetv.app.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.RemoteUiState
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.protocol.RemoteSessionState

/**
 * Slim top status header displaying live pulsing dot, tappable TV switcher title,
 * active app subtitle, sleep timer chip, volume badge, optional fold-pane swap, pairing, and settings.
 */
@Composable
fun PulseTvStatusHeader(
    uiState: RemoteUiState,
    onOpenPairing: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    showSwapPaneButton: Boolean = false,
    onSwapFoldPane: (() -> Unit)? = null,
    onCancelSleepTimer: (() -> Unit)? = null
) {
    val dotColor = resolveStatusDotColor(uiState)
    val isPulsing = isTransitioningState(uiState)
    val subtitle = buildHeaderSubtitle(uiState)
    val hasMultipleTvs = uiState.profiles.size > 1

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        tonalElevation = 1.dp
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button, onClick = onOpenPairing)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusPulseDot(color = dotColor, pulsing = isPulsing, description = uiState.statusLabel)
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = uiState.profile?.displayName ?: "PulseTV",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (hasMultipleTvs) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Switch TV",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            HeaderBadgesAndActions(
                uiState = uiState,
                showSwapPaneButton = showSwapPaneButton,
                onSwapFoldPane = onSwapFoldPane,
                onCancelSleepTimer = onCancelSleepTimer,
                onOpenPairing = onOpenPairing,
                onOpenSettings = onOpenSettings
            )
        }
    }
}

@Composable
private fun HeaderBadgesAndActions(
    uiState: RemoteUiState,
    showSwapPaneButton: Boolean,
    onSwapFoldPane: (() -> Unit)?,
    onCancelSleepTimer: (() -> Unit)?,
    onOpenPairing: () -> Unit,
    onOpenSettings: () -> Unit
) {
    uiState.sleepTimerBadge?.let { remaining ->
        SleepTimerHeaderBadge(
            label = remaining,
            onClick = { onCancelSleepTimer?.invoke() }
        )
        Spacer(modifier = Modifier.width(4.dp))
    }
    uiState.volumeBadge?.let { badge ->
        VolumeStatusBadge(
            label = badge,
            isMuted = uiState.telemetry.volume?.isMuted == true
        )
        Spacer(modifier = Modifier.width(2.dp))
    }
    if (showSwapPaneButton && onSwapFoldPane != null) {
        IconButton(onClick = onSwapFoldPane, modifier = Modifier.size(44.dp)) {
            Icon(
                imageVector = Icons.Rounded.SwapHoriz,
                contentDescription = "Swap remote side for one-handed use"
            )
        }
    }
    IconButton(onClick = onOpenPairing, modifier = Modifier.size(44.dp)) {
        Icon(imageVector = Icons.Rounded.Devices, contentDescription = "Pair or switch TV")
    }
    IconButton(onClick = onOpenSettings, modifier = Modifier.size(44.dp)) {
        Icon(imageVector = Icons.Rounded.Settings, contentDescription = "Settings")
    }
}

@Composable
private fun StatusPulseDot(
    color: Color,
    pulsing: Boolean,
    description: String
) {
    val alpha =
        if (pulsing) {
            val transition = rememberInfiniteTransition(label = "status_pulse")
            val animated by transition.animateFloat(
                initialValue = 1f,
                targetValue = 0.28f,
                animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
                label = "pulse_alpha"
            )
            animated
        } else {
            1f
        }
    Box(
        modifier =
            Modifier
                .size(10.dp)
                .alpha(alpha)
                .clip(CircleShape)
                .background(color)
                .semantics { contentDescription = description }
    )
}

@Composable
private fun SleepTimerHeaderBadge(
    label: String,
    onClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "Cancel sleep timer ($label remaining)" }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Bedtime,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

@Composable
private fun VolumeStatusBadge(
    label: String,
    isMuted: Boolean
) {
    val containerColor =
        if (isMuted) PulseTvColors.status.danger.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh
    val contentColor = if (isMuted) PulseTvColors.status.danger else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector =
                    if (isMuted) {
                        Icons.AutoMirrored.Rounded.VolumeOff
                    } else {
                        Icons.AutoMirrored.Rounded.VolumeUp
                    },
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = contentColor
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor
            )
        }
    }
}

/** Stacked actionable banners for cellular fallback, permission denial, pin mismatch, vault reset, or TV keyboard prompt. */
@Composable
fun StatusBannersColumn(
    uiState: RemoteUiState,
    onOpenPairing: () -> Unit,
    onResetVault: () -> Unit,
    onRepairAfterPinMismatch: () -> Unit,
    modifier: Modifier = Modifier,
    showKeyboardPrompt: Boolean = false,
    onOpenKeyboard: (() -> Unit)? = null
) {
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
        NetworkAccessBanners(uiState = uiState)
        if (showKeyboardPrompt && onOpenKeyboard != null) {
            ActionBanner(
                icon = Icons.Rounded.Keyboard,
                title = "TV text input active",
                body = "Type directly from your phone keyboard.",
                accentColor = MaterialTheme.colorScheme.primary,
                actionLabel = "Type",
                onAction = onOpenKeyboard
            )
        }
    }
}

@Composable
private fun NetworkAccessBanners(uiState: RemoteUiState) {
    val context = LocalContext.current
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
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Text(text = actionLabel, maxLines = 1)
            }
        }
    }
}

private fun buildHeaderSubtitle(uiState: RemoteUiState): String {
    val activeApp = uiState.activeAppLabel
    return if (uiState.sessionState == RemoteSessionState.Ready && !activeApp.isNullOrBlank()) {
        "${uiState.statusLabel} · $activeApp"
    } else {
        uiState.statusLabel
    }
}

private fun isTransitioningState(uiState: RemoteUiState): Boolean =
    uiState.sessionState is RemoteSessionState.Connecting ||
        uiState.sessionState is RemoteSessionState.Handshaking ||
        uiState.sessionState is RemoteSessionState.Reconnecting ||
        uiState.isSmartWaking

@Composable
private fun resolveStatusDotColor(uiState: RemoteUiState): Color =
    when {
        uiState.showVaultCorruptedBanner || uiState.showPinMismatchBanner || uiState.showLocalNetworkBanner ->
            PulseTvColors.status.danger
        uiState.showCellularBanner -> PulseTvColors.status.cellular
        uiState.sessionState == RemoteSessionState.Ready -> PulseTvColors.status.connected
        isTransitioningState(uiState) -> PulseTvColors.status.reconnecting
        else -> MaterialTheme.colorScheme.outline
    }
