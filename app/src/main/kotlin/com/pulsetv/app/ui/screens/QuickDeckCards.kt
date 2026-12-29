package com.pulsetv.app.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pulsetv.app.coordinator.QuickRoutine
import com.pulsetv.app.ui.AdvancedControlCatalog
import com.pulsetv.app.ui.RemoteUiState
import com.pulsetv.app.ui.components.LocalHapticsEnabled
import com.pulsetv.app.ui.components.performPulseHaptic
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes

private val SLEEP_PRESETS_MIN = listOf(15, 30, 45, 60, 90)

/** Compact live TV telemetry card + interactive sleep timer presets for Unfolded Quick Deck and Advanced Mode. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveTvStatusAndSleepCard(
    uiState: RemoteUiState,
    onSetSleepTimer: (Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    val deviceLabel =
        uiState.telemetry.deviceInfo
            ?.let { info -> listOf(info.vendor, info.model).filter { it.isNotBlank() }.joinToString(" ") }
            ?.takeIf { it.isNotBlank() }
    val awakeLabel =
        when (uiState.telemetry.isAwake) {
            true -> "Awake"
            false -> "Standby"
            null -> uiState.statusLabel
        }
    val rttLabel = uiState.telemetry.estimatedRttMs?.let { "${it}ms" }

    AdvancedSectionCard(
        title = "Live Status & Sleep Timer",
        modifier = modifier,
        trailing = {
            uiState.sleepTimerBadge?.let { badge ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bedtime,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusInfoPill(label = awakeLabel)
            uiState.activeAppLabel?.let { app -> StatusInfoPill(label = "App: $app") }
            deviceLabel?.let { model -> StatusInfoPill(label = model) }
            rttLabel?.let { rtt -> StatusInfoPill(label = "RTT $rtt") }
        }
        SleepTimerPresetRow(
            activeRemainingSec = uiState.sleepTimerRemainingSec,
            onSetSleepTimer = onSetSleepTimer
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleepTimerPresetRow(
    activeRemainingSec: Int?,
    onSetSleepTimer: (Int?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val statusText =
            if (activeRemainingSec != null && activeRemainingSec > 0) {
                val mins = (activeRemainingSec + 59) / 60
                val formatted = if (activeRemainingSec >= 60) "$mins min" else "${activeRemainingSec}s"
                "TV will sleep automatically in $formatted"
            } else {
                "Auto-sleep timer"
            }
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SLEEP_PRESETS_MIN.forEach { mins ->
                FilterChip(
                    selected = false,
                    onClick = { onSetSleepTimer(mins) },
                    label = { Text("${mins}m") }
                )
            }
            if (activeRemainingSec != null) {
                FilterChip(
                    selected = true,
                    onClick = { onSetSleepTimer(null) },
                    label = { Text("Cancel") }
                )
            }
        }
    }
}

@Composable
private fun StatusInfoPill(label: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

/** One-tap state-aware smart routines (Pause & Mute, Unmute & Play, Skip Intro +30s). */
@Composable
fun SmartRoutinesSection(
    onRunRoutine: (QuickRoutine) -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val trigger: (QuickRoutine) -> Unit = { routine ->
        view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
        onRunRoutine(routine)
    }
    AdvancedSectionCard(title = "Smart Routines", modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = { trigger(QuickRoutine.PAUSE_AND_MUTE) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = "Pause+Mute",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
            FilledTonalButton(
                onClick = { trigger(QuickRoutine.UNMUTE_AND_PLAY) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = "Resume",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
            OutlinedButton(
                onClick = { trigger(QuickRoutine.SKIP_INTRO_30S) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.FastForward, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = "+30s",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
}

/** Direct HDMI inputs and high-frequency TCL controls card for the Unfolded Quick Deck. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FoldQuickControlsCard(
    onSendKey: (Int, KeyDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val hapticSend: (Int) -> Unit = { code ->
        view.performPulseHaptic(hapticsEnabled, HapticFeedbackConstants.KEYBOARD_TAP)
        onSendKey(code, KeyDirection.SHORT)
    }
    val quickTclKeys =
        listOf(
            "TCL Gear" to TvKeyCodes.NOTIFICATION_TCL_GEAR,
            "Captions" to TvKeyCodes.CAPTIONS,
            "Audio Track" to TvKeyCodes.MEDIA_AUDIO_TRACK,
            "Info" to TvKeyCodes.INFO,
            "Recents" to TvKeyCodes.APP_SWITCH,
            "Assistant" to TvKeyCodes.VOICE_ASSIST
        )

    AdvancedSectionCard(title = "Inputs & TCL Quick Controls", modifier = modifier) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AdvancedControlCatalog.directInputs.forEach { spec ->
                FilledTonalButton(
                    onClick = { hapticSend(spec.keyCode) },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text(spec.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            quickTclKeys.forEach { (label, code) ->
                OutlinedButton(
                    onClick = { hapticSend(code) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
