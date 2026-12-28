package com.pulsetv.app.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Input
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.components.LocalHapticsEnabled
import com.pulsetv.app.ui.components.RemoteDPad
import com.pulsetv.app.ui.components.RemoteTouchpad
import com.pulsetv.app.ui.components.VolumeRocker
import com.pulsetv.app.ui.components.performPulseHaptic
import com.pulsetv.app.ui.components.remoteKeyPress
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.data.AppShortcut
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes
import com.pulsetv.core.protocol.TvVolumeState

/**
 * Thumb-optimized Basic Mode remote surface designed for effortless one-handed control.
 *
 * Uses [wheelSize] to scale the sculpted precision D-Pad / touchpad cleanly to the display height
 * and includes optional quick app strip (compact phone) + quick skip/captions/TCL controls.
 */
@Composable
fun BasicRemoteScreen(
    touchpadMode: Boolean,
    isSmartWaking: Boolean,
    volume: TvVolumeState?,
    onSendKey: (Int, KeyDirection) -> Unit,
    onSmartPower: () -> Unit,
    onOpenKeyboard: () -> Unit,
    onToggleTouchpad: () -> Unit,
    modifier: Modifier = Modifier,
    wheelSize: Dp = 256.dp,
    fillSpaceAboveControls: Boolean = false,
    quickApps: List<AppShortcut> = emptyList(),
    onLaunchAppLink: ((String) -> Unit)? = null
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (quickApps.isNotEmpty() && onLaunchAppLink != null) {
            CompactQuickAppsStrip(shortcuts = quickApps, onLaunchAppLink = onLaunchAppLink)
        }
        if (fillSpaceAboveControls) {
            Spacer(modifier = Modifier.weight(1f, fill = true))
        }
        TopUtilityRow(
            isSmartWaking = isSmartWaking,
            isMuted = volume?.isMuted == true,
            onSmartPower = onSmartPower,
            onSendKey = onSendKey,
            onOpenKeyboard = onOpenKeyboard
        )
        InputModeToggle(touchpadMode = touchpadMode, onToggleTouchpad = onToggleTouchpad)
        if (touchpadMode) {
            RemoteTouchpad(
                onSendKey = onSendKey,
                height = wheelSize,
                modifier = Modifier.padding(horizontal = 2.dp)
            )
        } else {
            RemoteDPad(
                onSendKey = onSendKey,
                wheelSize = wheelSize
            )
        }
        QuickMediaAndTclStrip(onSendKey = onSendKey)
        NavigationAndMediaRow(onSendKey = onSendKey)
        VolumeRocker(
            onSendKey = onSendKey,
            volume = volume,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun CompactQuickAppsStrip(
    shortcuts: List<AppShortcut>,
    onLaunchAppLink: (String) -> Unit
) {
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        shortcuts.forEach { shortcut ->
            Surface(
                modifier =
                    Modifier
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button) {
                            view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
                            onLaunchAppLink(shortcut.uri)
                        },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(appShortcutAccentColor(shortcut.id, MaterialTheme.colorScheme.primary))
                    )
                    Text(
                        text = shortcut.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun InputModeToggle(
    touchpadMode: Boolean,
    onToggleTouchpad: () -> Unit
) {
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth(0.76f)) {
        SegmentedButton(
            selected = !touchpadMode,
            onClick = { if (touchpadMode) onToggleTouchpad() },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            icon = { Icon(Icons.Rounded.Dialpad, contentDescription = null, modifier = Modifier.size(16.dp)) }
        ) {
            Text("D-Pad")
        }
        SegmentedButton(
            selected = touchpadMode,
            onClick = { if (!touchpadMode) onToggleTouchpad() },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            icon = { Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp)) }
        ) {
            Text("Touchpad")
        }
    }
}

@Composable
private fun TopUtilityRow(
    isSmartWaking: Boolean,
    isMuted: Boolean,
    onSmartPower: () -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit,
    onOpenKeyboard: () -> Unit
) {
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PowerActionButton(
            isSmartWaking = isSmartWaking,
            onClick = {
                view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
                onSmartPower()
            },
            modifier = Modifier.weight(1f)
        )
        TactileKeyButton(
            icon = Icons.AutoMirrored.Rounded.VolumeOff,
            label = if (isMuted) "Unmute" else "Mute",
            keyCode = TvKeyCodes.VOLUME_MUTE,
            onSendKey = onSendKey,
            containerColor =
                if (isMuted) {
                    PulseTvColors.status.danger.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            iconTint = if (isMuted) PulseTvColors.status.danger else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        TactileKeyButton(
            icon = Icons.AutoMirrored.Rounded.Input,
            label = "Input",
            keyCode = TvKeyCodes.TV_INPUT,
            onSendKey = onSendKey,
            modifier = Modifier.weight(1f)
        )
        SimpleUtilityButton(
            icon = Icons.Rounded.Keyboard,
            label = "Keys",
            contentDescription = "Open keyboard",
            onClick = {
                view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
                onOpenKeyboard()
            },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun QuickMediaAndTclStrip(onSendKey: (Int, KeyDirection) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CompactKeyPill(
            icon = Icons.Rounded.Replay10,
            label = "Skip back 10 seconds",
            keyCode = TvKeyCodes.MEDIA_SKIP_BACKWARD,
            onSendKey = onSendKey,
            modifier = Modifier.weight(1f)
        )
        CompactKeyPill(
            icon = Icons.Rounded.Forward10,
            label = "Skip forward 10 seconds",
            keyCode = TvKeyCodes.MEDIA_SKIP_FORWARD,
            onSendKey = onSendKey,
            modifier = Modifier.weight(1f)
        )
        CompactKeyPill(
            icon = Icons.Rounded.ClosedCaption,
            label = "Captions",
            keyCode = TvKeyCodes.CAPTIONS,
            onSendKey = onSendKey,
            modifier = Modifier.weight(1f)
        )
        CompactKeyPill(
            icon = Icons.Rounded.Tune,
            label = "TCL Quick Settings",
            keyCode = TvKeyCodes.NOTIFICATION_TCL_GEAR,
            onSendKey = onSendKey,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun NavigationAndMediaRow(onSendKey: (Int, KeyDirection) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TactileKeyButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            label = "Back",
            keyCode = TvKeyCodes.BACK,
            onSendKey = onSendKey,
            modifier = Modifier.weight(1f)
        )
        TactileKeyButton(
            icon = Icons.Rounded.Home,
            label = "Home",
            keyCode = TvKeyCodes.HOME,
            onSendKey = onSendKey,
            modifier = Modifier.weight(1f)
        )
        TactileKeyButton(
            icon = Icons.Rounded.PlayArrow,
            label = "Play/Pause",
            keyCode = TvKeyCodes.MEDIA_PLAY_PAUSE,
            onSendKey = onSendKey,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun PowerActionButton(
    isSmartWaking: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier =
            modifier
                .height(58.dp)
                .clip(RoundedCornerShape(18.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "Power" },
        shape = RoundedCornerShape(18.dp),
        color = PulseTvColors.status.danger.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, PulseTvColors.status.danger.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (isSmartWaking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = PulseTvColors.status.danger
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.PowerSettingsNew,
                    contentDescription = null,
                    tint = PulseTvColors.status.danger
                )
            }
            Text(
                text = if (isSmartWaking) "Waking" else "Power",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun CompactKeyPill(
    icon: ImageVector,
    label: String,
    keyCode: Int,
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue =
            if (pressed) {
                PulseTvColors.status.keyCapPressed
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        label = "pill_bg"
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "pill_scale"
    )
    Box(
        modifier =
            modifier
                .height(44.dp)
                .scale(scale)
                .clip(RoundedCornerShape(14.dp))
                .background(bg)
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(14.dp))
                .semantics {
                    role = Role.Button
                    contentDescription = label
                }.remoteKeyPress(keyCode, onSendKey) { pressed = it },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TactileKeyButton(
    icon: ImageVector,
    label: String,
    keyCode: Int,
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    iconTint: Color = MaterialTheme.colorScheme.onSurface
) {
    var pressed by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = if (pressed) PulseTvColors.status.keyCapPressed else containerColor,
        label = "key_bg"
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "key_scale"
    )
    Box(
        modifier =
            modifier
                .height(58.dp)
                .scale(scale)
                .clip(RoundedCornerShape(18.dp))
                .background(bg)
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(18.dp))
                .semantics {
                    role = Role.Button
                    contentDescription = label
                }.remoteKeyPress(keyCode, onSendKey) { pressed = it },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SimpleUtilityButton(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier =
            modifier
                .height(58.dp)
                .clip(RoundedCornerShape(18.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { this.contentDescription = contentDescription },
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

/** Distinctive subtle accent dot colors for built-in streaming services (fallback: theme primary). */
internal fun appShortcutAccentColor(
    shortcutId: String,
    fallback: Color
): Color =
    when (shortcutId) {
        "youtube" -> Color(0xFFFF4B4B)
        "netflix" -> Color(0xFFE50914)
        "prime-video" -> Color(0xFF00A8E1)
        "disney-plus" -> Color(0xFF3B82F6)
        "plex" -> Color(0xFFE5A00D)
        "jellyfin" -> Color(0xFFAA5CC3)
        "kodi" -> Color(0xFF17B2E7)
        "stremio" -> Color(0xFF8B5CF6)
        "settings" -> Color(0xFF94A3B8)
        else -> fallback
    }
