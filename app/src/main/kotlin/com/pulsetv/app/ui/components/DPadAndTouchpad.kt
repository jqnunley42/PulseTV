package com.pulsetv.app.ui.components

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.theme.PulseTvColors
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes
import com.pulsetv.core.protocol.TvVolumeState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private const val LONG_PRESS_THRESHOLD_MS: Long = 380L
private const val TOUCHPAD_LONG_PRESS_HOLD_MS: Long = 520L
private const val OK_RADIUS_FRACTION: Float = 0.36f
private const val QUADRANT_SWEEP_DEG: Float = 90f
private const val DIAGONAL_RAD: Double = Math.PI / 4.0
private val TOUCHPAD_SWIPE_STEP_DP = 40.dp

/** CompositionLocal toggling tactile haptic feedback across all remote controls. */
val LocalHapticsEnabled = compositionLocalOf { true }

/** Convenience wrapper providing [LocalHapticsEnabled] for the remote subtree. */
@Composable
fun ProvidePulseTvHaptics(
    enabled: Boolean,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalHapticsEnabled provides enabled, content = content)
}

/** Triggers [constant] haptic feedback only when [enabled] is `true`. */
fun View.performPulseHaptic(
    enabled: Boolean,
    constant: Int = HapticFeedbackConstants.KEYBOARD_TAP
) {
    if (enabled) performHapticFeedback(constant)
}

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
    val hapticsEnabled by rememberUpdatedState(LocalHapticsEnabled.current)
    val currentOnSendKey by rememberUpdatedState(onSendKey)
    val currentOnPressed by rememberUpdatedState(onPressedChange)
    return pointerInput(keyCode) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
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
                    view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.LONG_PRESS)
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

/**
 * Sculpted circular 5-way precision D-Pad wheel with full-quadrant hit detection (zero dead gaps),
 * subtle diagonal grooves, sector press glow, tactile spring scale, and accessible semantic actions.
 */
@Composable
fun RemoteDPad(
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier,
    wheelSize: Dp = 256.dp
) {
    val view = LocalView.current
    val hapticsEnabled by rememberUpdatedState(LocalHapticsEnabled.current)
    val currentOnSendKey by rememberUpdatedState(onSendKey)
    var activeKey by remember { mutableStateOf<Int?>(null) }

    val wheelScale by animateFloatAsState(
        targetValue = if (activeKey != null && activeKey != TvKeyCodes.DPAD_CENTER) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "wheel_scale"
    )
    val okSize = wheelSize * OK_RADIUS_FRACTION

    Surface(
        modifier =
            modifier
                .size(wheelSize)
                .scale(wheelScale),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.32f)),
        tonalElevation = 3.dp
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val keyCode =
                                resolveWheelKeyCode(down.position, size.width.toFloat(), size.height.toFloat())
                            view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
                            activeKey = keyCode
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
                                    view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.LONG_PRESS)
                                    currentOnSendKey(keyCode, KeyDirection.START_LONG)
                                    waitForUpOrCancellation()
                                }
                            } finally {
                                activeKey = null
                                if (longStarted) {
                                    currentOnSendKey(keyCode, KeyDirection.END_LONG)
                                } else if (releasedNormally) {
                                    currentOnSendKey(keyCode, KeyDirection.SHORT)
                                }
                            }
                        }
                    }
        ) {
            DPadWheelBackdrop(activeKey = activeKey)
            DPadDirectionChevrons(activeKey = activeKey, onSendKey = onSendKey)
            DPadCenterOkDome(
                pressed = activeKey == TvKeyCodes.DPAD_CENTER,
                size = okSize,
                onAccessibleClick = { onSendKey(TvKeyCodes.DPAD_CENTER, KeyDirection.SHORT) },
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
private fun DPadWheelBackdrop(activeKey: Int?) {
    val ringTop = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f)
    val ringBottom = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.88f)
    val grooveColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
    val sectorColor = PulseTvColors.status.keyCapPressed
    val sectorAlpha by animateFloatAsState(
        targetValue = if (activeKey != null && activeKey != TvKeyCodes.DPAD_CENTER) 0.92f else 0f,
        animationSpec = tween(durationMillis = 120),
        label = "sector_alpha"
    )
    var lastSectorKey by remember { mutableStateOf<Int?>(null) }
    if (activeKey != null && activeKey != TvKeyCodes.DPAD_CENTER) {
        lastSectorKey = activeKey
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val diameter = size.minDimension
        val radius = diameter / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        val innerRadius = radius * (OK_RADIUS_FRACTION + 0.04f)

        drawCircle(
            brush = Brush.verticalGradient(colors = listOf(ringTop, ringBottom)),
            radius = radius,
            center = center
        )

        val startAngle = sectorStartAngle(lastSectorKey)
        if (startAngle != null && sectorAlpha > 0.01f) {
            drawArc(
                color = sectorColor.copy(alpha = sectorAlpha),
                startAngle = startAngle,
                sweepAngle = QUADRANT_SWEEP_DEG,
                useCenter = true,
                topLeft = Offset(center.x - radius, center.y - radius),
                size = Size(diameter, diameter)
            )
        }

        val diag = cos(DIAGONAL_RAD).toFloat()
        val diagSin = sin(DIAGONAL_RAD).toFloat()
        val outerStroke = radius * 0.92f
        listOf(1f to 1f, -1f to 1f, -1f to -1f, 1f to -1f).forEach { (sx, sy) ->
            drawLine(
                color = grooveColor,
                start = Offset(center.x + sx * innerRadius * diag, center.y + sy * innerRadius * diagSin),
                end = Offset(center.x + sx * outerStroke * diag, center.y + sy * outerStroke * diagSin),
                strokeWidth = 1.25.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun DPadDirectionChevrons(
    activeKey: Int?,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    Box(modifier = Modifier.fillMaxSize().padding(18.dp)) {
        DPadChevronIndicator(
            icon = Icons.Rounded.KeyboardArrowUp,
            label = "Up",
            active = activeKey == TvKeyCodes.DPAD_UP,
            onAccessibleClick = { onSendKey(TvKeyCodes.DPAD_UP, KeyDirection.SHORT) },
            modifier = Modifier.align(Alignment.TopCenter)
        )
        DPadChevronIndicator(
            icon = Icons.Rounded.KeyboardArrowDown,
            label = "Down",
            active = activeKey == TvKeyCodes.DPAD_DOWN,
            onAccessibleClick = { onSendKey(TvKeyCodes.DPAD_DOWN, KeyDirection.SHORT) },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
        DPadChevronIndicator(
            icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            label = "Left",
            active = activeKey == TvKeyCodes.DPAD_LEFT,
            onAccessibleClick = { onSendKey(TvKeyCodes.DPAD_LEFT, KeyDirection.SHORT) },
            modifier = Modifier.align(Alignment.CenterStart)
        )
        DPadChevronIndicator(
            icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            label = "Right",
            active = activeKey == TvKeyCodes.DPAD_RIGHT,
            onAccessibleClick = { onSendKey(TvKeyCodes.DPAD_RIGHT, KeyDirection.SHORT) },
            modifier = Modifier.align(Alignment.CenterEnd)
        )
    }
}

@Composable
private fun DPadChevronIndicator(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onAccessibleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tint by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        label = "chevron_tint"
    )
    val scale by animateFloatAsState(
        targetValue = if (active) 1.15f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "chevron_scale"
    )
    Box(
        modifier =
            modifier
                .size(48.dp)
                .semantics {
                    role = Role.Button
                    contentDescription = label
                    onClick(label = label) {
                        onAccessibleClick()
                        true
                    }
                },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(34.dp).scale(scale),
            tint = tint
        )
    }
}

@Composable
private fun DPadCenterOkDome(
    pressed: Boolean,
    size: Dp,
    onAccessibleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg by animateColorAsState(
        targetValue = if (pressed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
        label = "ok_bg"
    )
    val contentColor =
        if (pressed) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "ok_scale"
    )
    Box(
        modifier =
            modifier
                .size(size)
                .scale(scale)
                .clip(CircleShape)
                .background(bg)
                .border(
                    width = 1.5.dp,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = if (pressed) 0.85f else 0.32f),
                    shape = CircleShape
                ).semantics {
                    role = Role.Button
                    contentDescription = "OK"
                    onClick(label = "OK") {
                        onAccessibleClick()
                        true
                    }
                },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "OK",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = contentColor
        )
    }
}

/**
 * Interactive swipe-to-navigate touchpad surface with tactile micro-dot texture,
 * directional swipe pulse feedback, tap-to-OK, and long-press-for-menu.
 */
@Composable
fun RemoteTouchpad(
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 256.dp
) {
    var lastPulseKey by remember { mutableStateOf<Int?>(null) }
    var pulseToken by remember { mutableIntStateOf(0) }
    val pulseAlpha = remember { Animatable(0f) }

    LaunchedEffect(pulseToken) {
        if (pulseToken > 0) {
            pulseAlpha.snapTo(1f)
            pulseAlpha.animateTo(0f, animationSpec = tween(durationMillis = 280))
        }
    }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .height(height)
                .semantics { contentDescription = "Swipe touchpad. Swipe to move, tap for OK, hold for menu." }
                .touchpadGestures(
                    onSendKey = onSendKey,
                    onPulse = { keyCode ->
                        lastPulseKey = keyCode
                        pulseToken++
                    }
                ),
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.34f)),
        tonalElevation = 3.dp
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            TouchpadDotGrid(
                dotColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.14f),
                pulseColor = MaterialTheme.colorScheme.primary,
                pulseAlpha = pulseAlpha.value,
                pulseKey = lastPulseKey
            )
            TouchpadEdgeHints(
                pulseKey = lastPulseKey,
                pulseAlpha = pulseAlpha.value
            )
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Rounded.TouchApp,
                    contentDescription = null,
                    modifier = Modifier.size(34.dp),
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                )
                Text(
                    text = "Swipe to move · Tap OK · Hold for menu",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun Modifier.touchpadGestures(
    onSendKey: (Int, KeyDirection) -> Unit,
    onPulse: (Int) -> Unit
): Modifier {
    val view = LocalView.current
    val hapticsEnabled by rememberUpdatedState(LocalHapticsEnabled.current)
    val thresholdPx = with(LocalDensity.current) { TOUCHPAD_SWIPE_STEP_DP.toPx() }
    val currentOnSendKey by rememberUpdatedState(onSendKey)
    val currentOnPulse by rememberUpdatedState(onPulse)
    val coroutineScope = rememberCoroutineScope()

    return pointerInput(thresholdPx) {
        detectTapGestures(
            onTap = {
                view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
                currentOnPulse(TvKeyCodes.DPAD_CENTER)
                currentOnSendKey(TvKeyCodes.DPAD_CENTER, KeyDirection.SHORT)
            },
            onLongPress = {
                view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.LONG_PRESS)
                currentOnPulse(TvKeyCodes.DPAD_CENTER)
                coroutineScope.launch {
                    currentOnSendKey(TvKeyCodes.DPAD_CENTER, KeyDirection.START_LONG)
                    try {
                        delay(TOUCHPAD_LONG_PRESS_HOLD_MS)
                    } finally {
                        withContext(NonCancellable) {
                            currentOnSendKey(TvKeyCodes.DPAD_CENTER, KeyDirection.END_LONG)
                        }
                    }
                }
            }
        )
    }.pointerInput(thresholdPx) {
        var accumX = 0f
        var accumY = 0f
        var lastEventMs = 0L
        detectDragGestures(
            onDragStart = {
                accumX = 0f
                accumY = 0f
                lastEventMs = 0L
            },
            onDragEnd = {
                accumX = 0f
                accumY = 0f
                lastEventMs = 0L
            },
            onDragCancel = {
                accumX = 0f
                accumY = 0f
                lastEventMs = 0L
            },
            onDrag = { change, dragAmount ->
                change.consume()
                val dtMs =
                    if (lastEventMs > 0L) (change.uptimeMillis - lastEventMs).coerceAtLeast(1L) else 16L
                lastEventMs = change.uptimeMillis
                val speedPxPerMs = hypot(dragAmount.x.toDouble(), dragAmount.y.toDouble()).toFloat() / dtMs
                accumX += dragAmount.x
                accumY += dragAmount.y
                val outcome =
                    dispatchSwipeSteps(
                        dx = accumX,
                        dy = accumY,
                        baseThresholdPx = thresholdPx,
                        speedPxPerMs = speedPxPerMs,
                        view = view,
                        hapticsEnabled = hapticsEnabled,
                        onSendKey = currentOnSendKey
                    )
                if (outcome != null) {
                    currentOnPulse(outcome.keyCode)
                    accumX = outcome.remX
                    accumY = outcome.remY
                }
            }
        )
    }
}

@Composable
private fun TouchpadDotGrid(
    dotColor: Color,
    pulseColor: Color,
    pulseAlpha: Float,
    pulseKey: Int?
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val spacing = 22.dp.toPx()
        val dotRadius = 1.25.dp.toPx()
        var y = spacing
        while (y < size.height - spacing * 0.5f) {
            var x = spacing
            while (x < size.width - spacing * 0.5f) {
                drawCircle(color = dotColor, radius = dotRadius, center = Offset(x, y))
                x += spacing
            }
            y += spacing
        }
        if (pulseKey == TvKeyCodes.DPAD_CENTER && pulseAlpha > 0.01f) {
            drawCircle(
                color = pulseColor.copy(alpha = pulseAlpha * 0.22f),
                radius = size.minDimension * 0.32f * (1.15f - pulseAlpha * 0.25f),
                center = Offset(size.width / 2f, size.height / 2f)
            )
        }
    }
}

@Composable
private fun TouchpadEdgeHints(
    pulseKey: Int?,
    pulseAlpha: Float
) {
    val idleColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f)
    val activeColor = MaterialTheme.colorScheme.primary
    Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowUp,
            contentDescription = null,
            tint =
                if (pulseKey == TvKeyCodes.DPAD_UP &&
                    pulseAlpha > 0.05f
                ) {
                    activeColor.copy(alpha = pulseAlpha)
                } else {
                    idleColor
                },
            modifier = Modifier.size(20.dp).align(Alignment.TopCenter)
        )
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint =
                if (pulseKey == TvKeyCodes.DPAD_DOWN &&
                    pulseAlpha > 0.05f
                ) {
                    activeColor.copy(alpha = pulseAlpha)
                } else {
                    idleColor
                },
            modifier = Modifier.size(20.dp).align(Alignment.BottomCenter)
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            contentDescription = null,
            tint =
                if (pulseKey == TvKeyCodes.DPAD_LEFT &&
                    pulseAlpha > 0.05f
                ) {
                    activeColor.copy(alpha = pulseAlpha)
                } else {
                    idleColor
                },
            modifier = Modifier.size(20.dp).align(Alignment.CenterStart)
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint =
                if (pulseKey == TvKeyCodes.DPAD_RIGHT &&
                    pulseAlpha > 0.05f
                ) {
                    activeColor.copy(alpha = pulseAlpha)
                } else {
                    idleColor
                },
            modifier = Modifier.size(20.dp).align(Alignment.CenterEnd)
        )
    }
}

/**
 * Ergonomic horizontal Volume Rocker with animated live volume progress bar,
 * center tap-to-Mute badge, and cancellation-safe press-and-hold on `-` and `+`.
 */
@Composable
fun VolumeRocker(
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier,
    volume: TvVolumeState? = null
) {
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val isMuted = volume?.isMuted == true
    val hasScale = volume != null && volume.max > 0
    val targetProgress =
        if (hasScale && !isMuted) {
            (volume!!.level.toFloat() / volume.max.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "volume_progress"
    )

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(30.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        tonalElevation = 2.dp
    ) {
        Box(modifier = Modifier.fillMaxWidth().height(60.dp)) {
            if (animatedProgress > 0.01f) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedProgress)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                )
            }
            Row(
                modifier = Modifier.fillMaxSize().padding(4.dp),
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
                VolumeCenterMutePill(
                    volume = volume,
                    isMuted = isMuted,
                    onToggleMute = {
                        view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
                        onSendKey(TvKeyCodes.VOLUME_MUTE, KeyDirection.SHORT)
                    }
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
}

@Composable
private fun VolumeCenterMutePill(
    volume: TvVolumeState?,
    isMuted: Boolean,
    onToggleMute: () -> Unit
) {
    val label =
        when {
            isMuted -> "MUTE"
            volume != null && volume.max > 0 -> "VOL ${volume.level}"
            else -> "VOL"
        }
    val pillBg by animateColorAsState(
        targetValue =
            if (isMuted) {
                PulseTvColors.status.danger.copy(alpha = 0.18f)
            } else {
                Color.Transparent
            },
        label = "vol_center_bg"
    )
    val contentTint =
        if (isMuted) PulseTvColors.status.danger else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier =
            Modifier
                .fillMaxHeight()
                .clip(RoundedCornerShape(22.dp))
                .background(pillBg)
                .clickable(role = Role.Button, onClick = onToggleMute)
                .semantics { contentDescription = if (isMuted) "Unmute TV" else "Mute TV" }
                .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isMuted) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeOff,
                contentDescription = null,
                tint = contentTint,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = contentTint,
            maxLines = 1
        )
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
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "rocker_scale"
    )
    Box(
        modifier =
            modifier
                .fillMaxHeight()
                .scale(scale)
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

private fun resolveWheelKeyCode(
    position: Offset,
    width: Float,
    height: Float
): Int {
    val dx = position.x - width / 2f
    val dy = position.y - height / 2f
    val radius = minOf(width, height) / 2f
    if (hypot(dx.toDouble(), dy.toDouble()) <= radius * OK_RADIUS_FRACTION) {
        return TvKeyCodes.DPAD_CENTER
    }
    return when {
        abs(dx) >= abs(dy) && dx >= 0f -> TvKeyCodes.DPAD_RIGHT
        abs(dx) >= abs(dy) -> TvKeyCodes.DPAD_LEFT
        dy >= 0f -> TvKeyCodes.DPAD_DOWN
        else -> TvKeyCodes.DPAD_UP
    }
}

private fun sectorStartAngle(keyCode: Int?): Float? =
    when (keyCode) {
        TvKeyCodes.DPAD_RIGHT -> -45f
        TvKeyCodes.DPAD_DOWN -> 45f
        TvKeyCodes.DPAD_LEFT -> 135f
        TvKeyCodes.DPAD_UP -> 225f
        else -> null
    }

internal data class TouchpadStepOutcome(
    val keyCode: Int,
    val steps: Int,
    val remX: Float,
    val remY: Float
)

private const val FLICK_SPEED_PX_PER_MS: Float = 1.35f
private const val FAST_FLICK_SPEED_PX_PER_MS: Float = 2.4f
private const val FLICK_THRESHOLD_SCALE: Float = 0.72f
private const val FAST_FLICK_THRESHOLD_SCALE: Float = 0.56f
private const val MAX_STEPS_SLOW: Int = 1
private const val MAX_STEPS_FLICK: Int = 2
private const val MAX_STEPS_FAST_FLICK: Int = 3

internal fun computeTouchpadStepOutcome(
    dx: Float,
    dy: Float,
    baseThresholdPx: Float,
    speedPxPerMs: Float
): TouchpadStepOutcome? {
    if (baseThresholdPx <= 0f) return null
    val scale =
        when {
            speedPxPerMs >= FAST_FLICK_SPEED_PX_PER_MS -> FAST_FLICK_THRESHOLD_SCALE
            speedPxPerMs >= FLICK_SPEED_PX_PER_MS -> FLICK_THRESHOLD_SCALE
            else -> 1f
        }
    val maxBurst =
        when {
            speedPxPerMs >= FAST_FLICK_SPEED_PX_PER_MS -> MAX_STEPS_FAST_FLICK
            speedPxPerMs >= FLICK_SPEED_PX_PER_MS -> MAX_STEPS_FLICK
            else -> MAX_STEPS_SLOW
        }
    val effectiveThreshold = baseThresholdPx * scale
    val horizontalDominant = abs(dx) >= abs(dy)
    val dominantDelta = if (horizontalDominant) dx else dy
    if (abs(dominantDelta) < effectiveThreshold) return null

    val rawSteps = (abs(dominantDelta) / effectiveThreshold).toInt().coerceIn(1, maxBurst)
    val consumed = rawSteps * effectiveThreshold * if (dominantDelta >= 0f) 1f else -1f
    val keyCode =
        when {
            horizontalDominant && dx >= 0f -> TvKeyCodes.DPAD_RIGHT
            horizontalDominant -> TvKeyCodes.DPAD_LEFT
            dy >= 0f -> TvKeyCodes.DPAD_DOWN
            else -> TvKeyCodes.DPAD_UP
        }
    return if (horizontalDominant) {
        TouchpadStepOutcome(keyCode = keyCode, steps = rawSteps, remX = dx - consumed, remY = 0f)
    } else {
        TouchpadStepOutcome(keyCode = keyCode, steps = rawSteps, remX = 0f, remY = dy - consumed)
    }
}

private fun dispatchSwipeSteps(
    dx: Float,
    dy: Float,
    baseThresholdPx: Float,
    speedPxPerMs: Float,
    view: View,
    hapticsEnabled: Boolean,
    onSendKey: (Int, KeyDirection) -> Unit
): TouchpadStepOutcome? {
    val outcome = computeTouchpadStepOutcome(dx, dy, baseThresholdPx, speedPxPerMs) ?: return null
    view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.CLOCK_TICK)
    repeat(outcome.steps) {
        onSendKey(outcome.keyCode, KeyDirection.SHORT)
    }
    return outcome
}
