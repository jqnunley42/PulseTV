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

    fun isUiActive(): Boolean = true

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
 * encrypted pairing backups, and state-aware Smart Routines.
 */
internal class ExtraControlsController(
    private val profileRepository: TvProfileRepository,
    private val scope: CoroutineScope,
    private val host: ExtraControlsHost,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val backupCoordinator: PortableBackupCoordinator? = null
) {
    private val sleepTimerJob = AtomicReference<Job?>(null)

    suspend fun perform(action: ExtraControlAction) {
        when (action) {
            is ExtraControlAction.SelectTvProfile -> selectSavedProfile(action.profileId)
            is ExtraControlAction.RemoveTvProfile -> removeSavedProfile(action.profileId)
            is ExtraControlAction.RenameActiveTv -> renameActiveProfile(action.displayName)
            is ExtraControlAction.SetSleepTimer -> setSleepTimer(action.minutes)
            is ExtraControlAction.RunRoutine -> executeQuickRoutine(action.routine)
            is ExtraControlAction.ExportPairingBackup -> exportBackup(action)
            is ExtraControlAction.ImportPairingBackup -> importBackup(action)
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
                var remainingSec = totalSeconds
                while (remainingSec > 0) {
                    val stepSec = computeNextSleepTickSeconds(remainingSec, host.isUiActive())
                    delay(stepSec * MS_PER_SECOND)
                    remainingSec = (remainingSec - stepSec).coerceAtLeast(0)
                    host.onSleepTimerSecondsChanged(remainingSec.takeIf { sec -> sec > 0 })
                }
                val sent = host.sendKey(TvKeyCodes.SLEEP, KeyDirection.SHORT)
                host.emitMessage(if (sent) "Sleep timer finished — TV put to sleep." else "Sleep timer finished.")
            }
        sleepTimerJob.getAndSet(job)?.cancel()
    }

    private fun computeNextSleepTickSeconds(
        remainingSec: Int,
        uiActive: Boolean
    ): Int =
        when {
            !uiActive -> remainingSec.coerceAtMost(SECONDS_PER_MINUTE)
            remainingSec > SECONDS_PER_MINUTE -> {
                val remainder = remainingSec % SECONDS_PER_MINUTE
                if (remainder == 0) SECONDS_PER_MINUTE else remainder
            }
            else -> 1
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

    private suspend fun exportBackup(action: ExtraControlAction.ExportPairingBackup) {
        val manager = backupCoordinator
        if (manager == null) {
            action.passphrase.fill('\u0000')
            val failure = Result.failure<ByteArray>(IllegalStateException("Backup engine unavailable."))
            action.onResult(failure)
            return
        }
        val result = manager.exportArchive(action.passphrase)
        result.exceptionOrNull()?.let { err ->
            host.emitMessage(err.message ?: "Failed to export pairing backup.")
        }
        action.onResult(result)
    }

    private suspend fun importBackup(action: ExtraControlAction.ImportPairingBackup) {
        val manager = backupCoordinator
        if (manager == null) {
            action.passphrase.fill('\u0000')
            val failure = Result.failure<Int>(IllegalStateException("Backup engine unavailable."))
            action.onResult(failure)
            return
        }
        val result =
            manager.importArchive(
                archiveBytes = action.archiveBytes,
                passphrase = action.passphrase,
                onBeforeApply = { host.onDisposeActiveSession() },
                onRestored = { active ->
                    if (active != null) {
                        host.onActiveProfileChanged(active)
                    }
                    host.pushWidgetSnapshot()
                }
            )
        result.fold(
            onSuccess = { count ->
                val suffix = if (count == 1) "" else "s"
                host.emitMessage("Restored encrypted backup ($count paired TV$suffix).")
            },
            onFailure = { err ->
                host.emitMessage(err.message ?: "Failed to restore pairing backup.")
            }
        )
        action.onResult(result)
    }

    companion object {
        private const val MS_PER_SECOND: Long = 1_000L
        private const val SECONDS_PER_MINUTE: Int = 60
        private const val MAX_SLEEP_TIMER_MINUTES: Int = 240
        private const val ROUTINE_STEP_DELAY_MS: Long = 90L
        private const val SKIP_INTRO_STEPS: Int = 3
    }
}
