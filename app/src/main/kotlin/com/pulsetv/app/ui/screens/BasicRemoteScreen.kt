package com.pulsetv.app.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Input
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.TouchApp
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.components.RemoteDPad
import com.pulsetv.app.ui.components.RemoteTouchpad
import com.pulsetv.app.ui.components.VolumeRocker
import com.pulsetv.app.ui.components.remoteKeyPress
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes

/** Thumb-optimized Basic Mode remote surface with Power, Mute, Input, Keyboard, D-Pad/Touchpad, and Volume. */
@Composable
fun BasicRemoteScreen(
    touchpadMode: Boolean,
    isSmartWaking: Boolean,
    onSendKey: (Int, KeyDirection) -> Unit,
    onSmartPower: () -> Unit,
    onOpenKeyboard: () -> Unit,
    onToggleTouchpad: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        TopUtilityRow(
            isSmartWaking = isSmartWaking,
            onSmartPower = onSmartPower,
            onSendKey = onSendKey,
            onOpenKeyboard = onOpenKeyboard
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth(0.76f)) {
            SegmentedButton(
                selected = !touchpadMode,
                onClick = { if (touchpadMode) onToggleTouchpad() },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                icon = { Icon(Icons.Rounded.Dialpad, contentDescription = null, modifier = Modifier.size(18.dp)) }
            ) {
                Text("D-Pad")
            }
            SegmentedButton(
                selected = touchpadMode,
                onClick = { if (!touchpadMode) onToggleTouchpad() },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                icon = { Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(18.dp)) }
            ) {
                Text("Touchpad")
            }
        }
        if (touchpadMode) {
            RemoteTouchpad(
                onSendKey = onSendKey,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        } else {
            RemoteDPad(onSendKey = onSendKey)
        }
        NavigationAndMediaRow(onSendKey = onSendKey)
        VolumeRocker(
            onSendKey = onSendKey,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TopUtilityRow(
    isSmartWaking: Boolean,
    onSmartPower: () -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit,
    onOpenKeyboard: () -> Unit
) {
    val view = LocalView.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PowerActionButton(
            isSmartWaking = isSmartWaking,
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onSmartPower()
            },
            modifier = Modifier.weight(1f)
        )
        TactileKeyButton(
            icon = Icons.AutoMirrored.Rounded.VolumeOff,
            label = "Mute",
            keyCode = TvKeyCodes.VOLUME_MUTE,
            onSendKey = onSendKey,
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
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onOpenKeyboard()
            },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun NavigationAndMediaRow(onSendKey: (Int, KeyDirection) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                .heightIn(min = 60.dp)
                .clip(RoundedCornerShape(18.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "Power" },
        shape = RoundedCornerShape(18.dp),
        color = PulseTvColors.status.danger.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, PulseTvColors.status.danger.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp),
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
private fun TactileKeyButton(
    icon: ImageVector,
    label: String,
    keyCode: Int,
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh
) {
    var pressed by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = if (pressed) PulseTvColors.status.keyCapPressed else containerColor,
        label = "key_bg"
    )
    Box(
        modifier =
            modifier
                .height(60.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(bg)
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
                .heightIn(min = 60.dp)
                .clip(RoundedCornerShape(18.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { this.contentDescription = contentDescription },
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp),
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
