package com.pulsetv.app.coordinator

import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.data.TvProfileRepository
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/** Callbacks bridged from [TvRemoteCoordinator] into [ExtraControlsController]. */
internal interface ExtraControlsHost {
    fun currentState(): CoordinatorState

    suspend fun onActiveProfileChanged(selected: PairedTvProfile)

    suspend fun onDisposeActiveSession()

    fun onSleepTimerSecondsChanged(remainingSec: Int?)

    suspend fun sendKey(
        keyCode: Int,
        direction: KeyDirection
    ): Boolean

    suspend fun pushWidgetSnapshot()

    fun emitMessage(text: String)
}

/**
 * Coordinates multi-TV profile switching/renaming/removal, local auto-sleep countdown timers,
 * and state-aware Smart Routines (Pause+Mute, Unmute+Play, Skip Intro +30s).
 */
internal class ExtraControlsController(
    private val profileRepository: TvProfileRepository,
    private val scope: CoroutineScope,
    private val host: ExtraControlsHost,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val sleepTimerJob = AtomicReference<Job?>(null)

    suspend fun perform(action: ExtraControlAction) {
        when (action) {
            is ExtraControlAction.SelectTvProfile -> selectSavedProfile(action.profileId)
            is ExtraControlAction.RemoveTvProfile -> removeSavedProfile(action.profileId)
            is ExtraControlAction.RenameActiveTv -> renameActiveProfile(action.displayName)
            is ExtraControlAction.SetSleepTimer -> setSleepTimer(action.minutes)
            is ExtraControlAction.RunRoutine -> executeQuickRoutine(action.routine)
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob.getAndSet(null)?.cancel()
        host.onSleepTimerSecondsChanged(null)
    }

    private suspend fun selectSavedProfile(profileId: String) {
        val selected = profileRepository.selectProfile(profileId) ?: return
        host.onActiveProfileChanged(selected)
        host.pushWidgetSnapshot()
        host.emitMessage("Switched to ${selected.displayName}.")
    }

    private suspend fun removeSavedProfile(profileId: String) {
        val wasActive = host.currentState().profile?.id == profileId
        if (!profileRepository.removeProfile(profileId)) return
        if (wasActive) {
            host.onDisposeActiveSession()
        }
        host.emitMessage("Removed saved TV.")
        host.pushWidgetSnapshot()
    }

    private suspend fun renameActiveProfile(displayName: String) {
        val trimmed = displayName.trim()
        if (trimmed.isEmpty()) return
        try {
            profileRepository.updateDisplayName(trimmed)
            host.emitMessage("Renamed TV to $trimmed.")
            host.pushWidgetSnapshot()
        } catch (ex: IllegalStateException) {
            host.emitMessage("Could not rename TV: ${ex.message ?: "vault unavailable"}")
        }
    }

    private fun setSleepTimer(minutes: Int?) {
        cancelSleepTimer()
        if (minutes == null || minutes <= 0) {
            host.emitMessage("Sleep timer canceled.")
            return
        }
        val totalSeconds = minutes.coerceAtMost(MAX_SLEEP_TIMER_MINUTES) * SECONDS_PER_MINUTE
        host.onSleepTimerSecondsChanged(totalSeconds)
        host.emitMessage("TV sleep timer set for $minutes min.")
        val job =
            scope.launch(ioDispatcher) {
                var remaining = totalSeconds
                while (remaining > 0) {
                    delay(MS_PER_SECOND)
                    remaining -= 1
                    host.onSleepTimerSecondsChanged(remaining.takeIf { sec -> sec > 0 })
                }
                val sent = host.sendKey(TvKeyCodes.SLEEP, KeyDirection.SHORT)
                host.emitMessage(if (sent) "Sleep timer finished — TV put to sleep." else "Sleep timer finished.")
            }
        sleepTimerJob.getAndSet(job)?.cancel()
    }

    private suspend fun executeQuickRoutine(routine: QuickRoutine) {
        when (routine) {
            QuickRoutine.PAUSE_AND_MUTE -> {
                host.sendKey(TvKeyCodes.MEDIA_PAUSE, KeyDirection.SHORT)
                if (host
                        .currentState()
                        .telemetry.volume
                        ?.isMuted != true
                ) {
                    delay(ROUTINE_STEP_DELAY_MS)
                    host.sendKey(TvKeyCodes.VOLUME_MUTE, KeyDirection.SHORT)
                }
                host.emitMessage("Paused & muted.")
            }
            QuickRoutine.UNMUTE_AND_PLAY -> {
                if (host
                        .currentState()
                        .telemetry.volume
                        ?.isMuted == true
                ) {
                    host.sendKey(TvKeyCodes.VOLUME_MUTE, KeyDirection.SHORT)
                    delay(ROUTINE_STEP_DELAY_MS)
                }
                host.sendKey(TvKeyCodes.MEDIA_PLAY, KeyDirection.SHORT)
                host.emitMessage("Unmuted & resumed.")
            }
            QuickRoutine.SKIP_INTRO_30S -> {
                repeat(SKIP_INTRO_STEPS) { step ->
                    host.sendKey(TvKeyCodes.MEDIA_SKIP_FORWARD, KeyDirection.SHORT)
                    if (step < SKIP_INTRO_STEPS - 1) delay(ROUTINE_STEP_DELAY_MS)
                }
                host.emitMessage("Skipped ahead +30s.")
            }
        }
    }

    companion object {
        private const val MS_PER_SECOND: Long = 1_000L
        private const val SECONDS_PER_MINUTE: Int = 60
        private const val MAX_SLEEP_TIMER_MINUTES: Int = 240
        private const val ROUTINE_STEP_DELAY_MS: Long = 90L
        private const val SKIP_INTRO_STEPS: Int = 3
    }
}
