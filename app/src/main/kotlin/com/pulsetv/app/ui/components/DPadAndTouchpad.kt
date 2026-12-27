package com.pulsetv.app.ui.components

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes
import kotlin.math.abs

private const val LONG_PRESS_THRESHOLD_MS: Long = 380L
private val TOUCHPAD_SWIPE_STEP_DP = 44.dp

/**
 * Cancellation-safe remote key press-and-hold gesture modifier.
 *
 * Sends [KeyDirection.START_LONG] after [LONG_PRESS_THRESHOLD_MS] and ALWAYS sends
 * [KeyDirection.END_LONG] inside `finally` so keys never stick on gesture cancellation,
 * fold/unfold transitions, or rotation.
 */
@Composable
fun Modifier.remoteKeyPress(
    keyCode: Int,
    onSendKey: (Int, KeyDirection) -> Unit,
    onPressedChange: (Boolean) -> Unit
): Modifier {
    val view = LocalView.current
    val currentOnSendKey by rememberUpdatedState(onSendKey)
    val currentOnPressed by rememberUpdatedState(onPressedChange)
    return pointerInput(keyCode) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            currentOnPressed(true)
            var longStarted = false
            var releasedNormally = false
            try {
                val earlyRelease =
                    withTimeoutOrNull(LONG_PRESS_THRESHOLD_MS) {
                        releasedNormally = waitForUpOrCancellation() != null
                        true
                    }
                if (earlyRelease == null) {
                    longStarted = true
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    currentOnSendKey(keyCode, KeyDirection.START_LONG)
                    waitForUpOrCancellation()
                }
            } finally {
                currentOnPressed(false)
                if (longStarted) {
                    currentOnSendKey(keyCode, KeyDirection.END_LONG)
                } else if (releasedNormally) {
                    currentOnSendKey(keyCode, KeyDirection.SHORT)
                }
            }
        }
    }
}

/** Tactile circular 5-way D-Pad with cancellation-safe press-and-hold on every directional key. */
@Composable
fun RemoteDPad(
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.size(236.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        tonalElevation = 2.dp
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(10.dp)
        ) {
            DPadDirectionButton(
                icon = Icons.Rounded.KeyboardArrowUp,
                label = "Up",
                keyCode = TvKeyCodes.DPAD_UP,
                onSendKey = onSendKey,
                modifier = Modifier.align(Alignment.TopCenter)
            )
            DPadDirectionButton(
                icon = Icons.Rounded.KeyboardArrowDown,
                label = "Down",
                keyCode = TvKeyCodes.DPAD_DOWN,
                onSendKey = onSendKey,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
            DPadDirectionButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                label = "Left",
                keyCode = TvKeyCodes.DPAD_LEFT,
                onSendKey = onSendKey,
                modifier = Modifier.align(Alignment.CenterStart)
            )
            DPadDirectionButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                label = "Right",
                keyCode = TvKeyCodes.DPAD_RIGHT,
                onSendKey = onSendKey,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
            DPadCenterOkButton(
                onSendKey = onSendKey,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
private fun DPadDirectionButton(
    icon: ImageVector,
    label: String,
    keyCode: Int,
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = if (pressed) PulseTvColors.status.keyCapPressed else MaterialTheme.colorScheme.surfaceContainer,
        label = "dpad_bg"
    )
    Box(
        modifier =
            modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(bg)
                .semantics {
                    role = Role.Button
                    contentDescription = label
                }.remoteKeyPress(keyCode, onSendKey) { pressed = it },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(32.dp),
            tint = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun DPadCenterOkButton(
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = if (pressed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
        label = "ok_bg"
    )
    val contentColor =
        if (pressed) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer
    Box(
        modifier =
            modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(bg)
                .semantics {
                    role = Role.Button
                    contentDescription = "OK"
                }.remoteKeyPress(TvKeyCodes.DPAD_CENTER, onSendKey) { pressed = it },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "OK",
            style = MaterialTheme.typography.titleMedium,
            color = contentColor
        )
    }
}

/** Swipe-to-navigate touchpad surface converting drags to D-Pad ticks and taps to OK. */
@Composable
fun RemoteTouchpad(
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val thresholdPx = with(density) { TOUCHPAD_SWIPE_STEP_DP.toPx() }
    val currentOnSendKey by rememberUpdatedState(onSendKey)

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .height(236.dp)
                .semantics { contentDescription = "Swipe touchpad. Swipe to move, tap to select." }
                .pointerInput(thresholdPx) {
                    detectTapGestures(
                        onTap = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            currentOnSendKey(TvKeyCodes.DPAD_CENTER, KeyDirection.SHORT)
                        }
                    )
                }.pointerInput(thresholdPx) {
                    var accumX = 0f
                    var accumY = 0f
                    detectDragGestures(
                        onDragStart = {
                            accumX = 0f
                            accumY = 0f
                        },
                        onDragEnd = {
                            accumX = 0f
                            accumY = 0f
                        },
                        onDragCancel = {
                            accumX = 0f
                            accumY = 0f
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            accumX += dragAmount.x
                            accumY += dragAmount.y
                            val dispatched = dispatchSwipeStep(accumX, accumY, thresholdPx, view, currentOnSendKey)
                            if (dispatched) {
                                accumX = 0f
                                accumY = 0f
                            }
                        }
                    )
                },
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.TouchApp,
                contentDescription = null,
                modifier = Modifier.size(36.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "Swipe to navigate · Tap for OK",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
}

private fun dispatchSwipeStep(
    dx: Float,
    dy: Float,
    thresholdPx: Float,
    view: View,
    onSendKey: (Int, KeyDirection) -> Unit
): Boolean {
    val keyCode =
        when {
            abs(dx) >= abs(dy) && dx >= thresholdPx -> TvKeyCodes.DPAD_RIGHT
            abs(dx) >= abs(dy) && dx <= -thresholdPx -> TvKeyCodes.DPAD_LEFT
            abs(dy) > abs(dx) && dy >= thresholdPx -> TvKeyCodes.DPAD_DOWN
            abs(dy) > abs(dx) && dy <= -thresholdPx -> TvKeyCodes.DPAD_UP
            else -> return false
        }
    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    onSendKey(keyCode, KeyDirection.SHORT)
    return true
}

/** Vertical Volume Up / Volume Down rocker with cancellation-safe press-and-hold. */
@Composable
fun VolumeRocker(
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RockerKeyButton(
                icon = Icons.Rounded.Remove,
                label = "Volume down",
                keyCode = TvKeyCodes.VOLUME_DOWN,
                onSendKey = onSendKey,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "VOL",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
            RockerKeyButton(
                icon = Icons.Rounded.Add,
                label = "Volume up",
                keyCode = TvKeyCodes.VOLUME_UP,
                onSendKey = onSendKey,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun RockerKeyButton(
    icon: ImageVector,
    label: String,
    keyCode: Int,
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = if (pressed) PulseTvColors.status.keyCapPressed else MaterialTheme.colorScheme.surfaceContainer,
        label = "rocker_bg"
    )
    Box(
        modifier =
            modifier
                .height(52.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(bg)
                .semantics {
                    role = Role.Button
                    contentDescription = label
                }.remoteKeyPress(keyCode, onSendKey) { pressed = it },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface
        )
    }
}
