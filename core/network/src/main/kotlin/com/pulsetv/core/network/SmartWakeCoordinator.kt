package com.pulsetv.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.Inet4Address

/** Result of a two-step Wake-on-LAN and TCP readiness poll sequence. */
sealed interface SmartWakeResult {
    /** Target TCP port accepted a connection; caller may proceed with mTLS reconnect and wake key. */
    data object PortReady : SmartWakeResult

    /** Port did not come online before the maximum wait window elapsed. */
    data object TimedOut : SmartWakeResult

    /** OS denied local network permission during WoL broadcast or TCP probing. */
    data class LocalNetworkDenied(
        val detail: String
    ) : SmartWakeResult

    /** Supplied MAC address failed strict format validation. */
    data class InvalidMac(
        val message: String
    ) : SmartWakeResult
}

/**
 * Coordinates two-step Smart Wake-on-LAN:
 * 1. Sends UDP WoL magic packets (when a MAC address is configured).
 * 2. Polls the Android TV Remote TCP port until ready or timed out.
 */
class SmartWakeCoordinator(
    private val wolSender: WakeOnLanSender,
    private val tcpProbe: suspend (host: String, port: Int, timeoutMs: Int) -> Boolean
) {
    /** Sends WoL if [macAddress] is provided and polls [host]:[port] until ready or [maxWaitMs] elapses. */
    suspend fun wakeAndWaitForPort(
        host: String,
        macAddress: String?,
        subnetBroadcast: Inet4Address?,
        port: Int = REMOTE_CONTROL_PORT,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        maxWaitMs: Long = DEFAULT_MAX_WAIT_MS,
        delayFn: suspend (Long) -> Unit = ::delay
    ): SmartWakeResult {
        require(pollIntervalMs > 0L) { "pollIntervalMs must be positive" }
        require(maxWaitMs >= 0L) { "maxWaitMs must be non-negative" }

        currentCoroutineContext().ensureActive()
        val wolFailure = dispatchWolIfConfigured(macAddress, subnetBroadcast)
        if (wolFailure != null) return wolFailure

        var elapsedMs = 0L
        var result: SmartWakeResult? = null
        while (result == null) {
            currentCoroutineContext().ensureActive()
            val outcome = runProbe(host, port)
            result =
                when {
                    outcome is SmartWakeResult.LocalNetworkDenied -> outcome
                    outcome is SmartWakeResult.PortReady -> outcome
                    elapsedMs >= maxWaitMs -> SmartWakeResult.TimedOut
                    else -> {
                        val stepDelay = minOf(pollIntervalMs, maxWaitMs - elapsedMs)
                        delayFn(stepDelay)
                        elapsedMs += stepDelay
                        null
                    }
                }
        }
        return result
    }

    private suspend fun dispatchWolIfConfigured(
        macAddress: String?,
        subnetBroadcast: Inet4Address?
    ): SmartWakeResult? {
        if (macAddress.isNullOrBlank()) return null
        val failure = wolSender.sendMagicPacket(macAddress, subnetBroadcast).exceptionOrNull() ?: return null
        return when {
            failure is IllegalArgumentException ->
                SmartWakeResult.InvalidMac(failure.message ?: "Invalid MAC address")
            isLocalNetworkPermissionError(failure) ->
                SmartWakeResult.LocalNetworkDenied(failure.message ?: "Local network permission denied")
            else -> null
        }
    }

    private suspend fun runProbe(
        host: String,
        port: Int
    ): SmartWakeResult? =
        try {
            if (tcpProbe(host, port, PROBE_TIMEOUT_MS)) SmartWakeResult.PortReady else null
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: SecurityException) {
            SmartWakeResult.LocalNetworkDenied(ex.message ?: "Local network permission denied")
        } catch (ex: IOException) {
            if (isLocalNetworkPermissionError(ex)) {
                SmartWakeResult.LocalNetworkDenied(ex.message ?: "Local network permission denied")
            } else {
                null
            }
        }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS: Long = 500L
        const val DEFAULT_MAX_WAIT_MS: Long = 10_000L
        private const val PROBE_TIMEOUT_MS: Int = 350
    }
}
