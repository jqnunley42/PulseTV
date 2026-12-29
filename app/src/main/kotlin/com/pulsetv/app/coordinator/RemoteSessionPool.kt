package com.pulsetv.app.coordinator

import android.os.Build
import com.pulsetv.app.BuildConfig
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.network.WifiTransportMonitor
import com.pulsetv.core.protocol.ClientIdentity
import com.pulsetv.core.protocol.DEFAULT_REMOTE_PORT
import com.pulsetv.core.protocol.ProtocolFailureReason
import com.pulsetv.core.protocol.RemoteSessionConfig
import com.pulsetv.core.protocol.RemoteSessionState
import com.pulsetv.core.protocol.ServerCertificatePin
import com.pulsetv.core.protocol.TvRemoteSession
import com.pulsetv.core.protocol.TvTelemetryState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/** Owns the warm Remote v2 [TvRemoteSession], fast widget connect, and 90-second idle disconnect timer. */
internal class RemoteSessionPool(
    private val wifiTransportMonitor: WifiTransportMonitor,
    private val scope: CoroutineScope,
    private val allowVpnProvider: () -> Boolean,
    private val enableImeProvider: () -> Boolean,
    private val clientIdentityProvider: suspend () -> ClientIdentity?,
    private val isUiBackgrounded: () -> Boolean,
    private val onSessionState: (RemoteSessionState) -> Unit,
    private val onTelemetry: (TvTelemetryState) -> Unit,
    private val onIdleDisconnected: suspend () -> Unit
) {
    private val mutex = Mutex()

    @Volatile
    private var activeSession: TvRemoteSession? = null
    private var activeKey: SessionKey? = null
    private var observerJob: Job? = null
    private val idleJob = AtomicReference<Job?>(null)

    fun readySession(): TvRemoteSession? = activeSession?.takeIf { it.state.value == RemoteSessionState.Ready }

    fun disconnectIfActive() {
        activeSession?.disconnect()
    }

    fun forceReconnectIfNeeded(reason: String): Boolean {
        val session = activeSession ?: return false
        if (session.state.value !is RemoteSessionState.PinMismatch) {
            session.forceReconnect(reason)
        }
        return true
    }

    fun cancelIdleTimer() {
        idleJob.getAndSet(null)?.cancel()
    }

    fun scheduleIdleDisconnect(timeoutMs: Long) {
        lateinit var nextJob: Job
        nextJob =
            scope.launch(start = CoroutineStart.LAZY) {
                delay(timeoutMs)
                if (currentCoroutineContext().isActive && isUiBackgrounded() && idleJob.get() === nextJob) {
                    activeSession?.disconnect()
                    onIdleDisconnected()
                }
            }
        idleJob.getAndSet(nextJob)?.cancel()
        nextJob.start()
    }

    suspend fun connectFast(
        profile: PairedTvProfile,
        timeoutMs: Long
    ): TvRemoteSession? {
        val session = prepareOrReuse(profile) ?: return null
        val keepAutoLoop = !isUiBackgrounded()
        val ok = withTimeoutOrNull(timeoutMs) { session.connectOnce(autoLoop = keepAutoLoop) } ?: false
        return session.takeIf { ok && it.state.value == RemoteSessionState.Ready }
    }

    suspend fun ensureStarted(
        profile: PairedTvProfile,
        forceRecreate: Boolean = false
    ) {
        val session = prepareOrReuse(profile, forceRecreate) ?: return
        if (session.state.value !is RemoteSessionState.PinMismatch) {
            session.start()
        }
    }

    suspend fun dispose() {
        mutex.withLock {
            disposeLocked()
        }
    }

    private suspend fun prepareOrReuse(
        profile: PairedTvProfile,
        forceRecreate: Boolean = false
    ): TvRemoteSession? =
        mutex.withLock {
            val identity = clientIdentityProvider() ?: return null
            val enableIme = enableImeProvider()
            val key =
                SessionKey(
                    host = profile.preferredHost,
                    certPinHex = profile.pinnedCertSha256Hex,
                    spkiPinHex = profile.pinnedSpkiSha256Hex,
                    enableIme = enableIme
                )
            val existing = activeSession
            if (!forceRecreate && existing != null && activeKey == key) return existing
            disposeLocked()
            val config =
                RemoteSessionConfig(
                    host = profile.preferredHost,
                    port = DEFAULT_REMOTE_PORT,
                    clientIdentity = identity,
                    expectedServerPin =
                        ServerCertificatePin.fromHex(profile.pinnedCertSha256Hex, profile.pinnedSpkiSha256Hex),
                    enableIme = enableIme,
                    appVersion = BuildConfig.VERSION_NAME,
                    deviceModel = Build.MODEL.orEmpty().ifBlank { "Pixel" },
                    deviceVendor = Build.MANUFACTURER.orEmpty().ifBlank { "Google" }
                )
            val created =
                TvRemoteSession(
                    config = config,
                    socketFactoryProvider = {
                        wifiTransportMonitor.selectSocketFactory(allowVpnProvider())
                            ?: throw IOException("No permitted local network transport available")
                    },
                    scope = scope
                )
            activeSession = created
            activeKey = key
            attachObserverLocked(created)
            created
        }

    private fun attachObserverLocked(session: TvRemoteSession) {
        observerJob?.cancel()
        observerJob =
            scope.launch {
                launch {
                    session.state.collectLatest { state ->
                        onSessionState(state)
                        if (state is RemoteSessionState.Failed &&
                            state.reason == ProtocolFailureReason.LOCAL_NETWORK_DENIED
                        ) {
                            wifiTransportMonitor.reportLocalNetworkDenied(state.message)
                        }
                    }
                }
                launch {
                    session.telemetry.collectLatest(onTelemetry)
                }
            }
    }

    private fun disposeLocked() {
        cancelIdleTimer()
        observerJob?.cancel()
        observerJob = null
        activeSession?.close()
        activeSession = null
        activeKey = null
        onSessionState(RemoteSessionState.Disconnected)
        onTelemetry(TvTelemetryState())
    }

    private data class SessionKey(
        val host: String,
        val certPinHex: String,
        val spkiPinHex: String?,
        val enableIme: Boolean
    )
}
