package com.pulsetv.core.protocol

import com.google.protobuf.InvalidProtocolBufferException
import com.pulsetv.core.protocol.proto.remote.RemoteProto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket

private const val MAX_LOG_ENTRIES = 100
private const val MAX_CAUSE_CHAIN_DEPTH = 10
private const val DEVICE_INFO_UNKNOWN_1 = 1
private const val DEVICE_INFO_UNKNOWN_2 = "1"
private const val IME_INSERT_OP = 1
private const val LOG_TAG = "RemoteV2"
private const val MAX_REASON_LENGTH = 48

/**
 * Stateful Android TV Remote Protocol v2 session client over mTLS port 6466.
 *
 * Enforces constant-time TOFU certificate pinning via [TofuPinnedTrustManager], replies to
 * `RemotePingRequest` keepalives automatically, monitors inbound stalls with a watchdog,
 * transitions to [RemoteSessionState.Ready] immediately on `RemoteSetActive`, and stops
 * reconnecting permanently on [RemoteSessionState.PinMismatch] or local-network denials.
 */
class TvRemoteSession(
    private val config: RemoteSessionConfig,
    private val socketFactoryProvider: () -> SocketFactory = { SocketFactory.getDefault() },
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val backoff: ReconnectBackoff = ReconnectBackoff()
) : Closeable {
    private val _state = MutableStateFlow<RemoteSessionState>(RemoteSessionState.Disconnected)

    /** Observable session lifecycle state. */
    val state: StateFlow<RemoteSessionState> = _state.asStateFlow()

    private val _telemetry = MutableStateFlow(TvTelemetryState())

    /** Observable telemetry snapshot including volume, power, foreground app, and sanitized logs. */
    val telemetry: StateFlow<TvTelemetryState> = _telemetry.asStateFlow()

    private val lifecycleMutex = Mutex()
    private val lifecycleEpoch = AtomicLong(0L)
    private val supervisorJob = AtomicReference<Job?>(null)
    private val activeConnection = AtomicReference<ActiveConnection?>(null)
    private val closed = AtomicBoolean(false)

    /**
     * Performs a connection attempt and suspends until the session reaches [RemoteSessionState.Ready]
     * or fails. When [autoLoop] is `false` (default for cold widget dispatches), no background reconnect
     * loop is kept; when `true` (foreground cold tap), supervisory auto-reconnect continues after connect.
     */
    suspend fun connectOnce(autoLoop: Boolean = false): Boolean {
        val handshakeReady = CompletableDeferred<Boolean>()
        val requestedEpoch = lifecycleEpoch.incrementAndGet()
        val job =
            lifecycleMutex.withLock {
                if (closed.get() || lifecycleEpoch.get() != requestedEpoch) return false
                val previousJob = detachAndCancelCurrentLocked()
                backoff.reset()
                launchSupervisorLocked(
                    previousJob = previousJob,
                    autoLoop = autoLoop && config.autoReconnect,
                    handshakeReady = handshakeReady
                )
            }
        return try {
            handshakeReady.await()
        } catch (ex: CancellationException) {
            if (!handshakeReady.isCompleted) {
                cancelIfCurrent(job)
            }
            throw ex
        }
    }

    /** Starts the supervisory connection loop (idempotent if already active). */
    fun start() {
        if (closed.get()) return
        val existing = supervisorJob.get()
        if (existing != null && existing.isActive) return
        val requestedEpoch = lifecycleEpoch.incrementAndGet()
        scope.launch(ioDispatcher) {
            lifecycleMutex.withLock {
                if (closed.get() || lifecycleEpoch.get() != requestedEpoch) return@withLock
                val current = supervisorJob.get()
                if (current != null && current.isActive) return@withLock
                backoff.reset()
                launchSupervisorLocked(
                    previousJob = current,
                    autoLoop = config.autoReconnect,
                    handshakeReady = null
                )
            }
        }
    }

    /** Tears down any active socket and stops the supervisory loop cleanly. */
    fun disconnect() {
        lifecycleEpoch.incrementAndGet()
        val previousJob = supervisorJob.getAndSet(null)
        val conn = activeConnection.getAndSet(null)
        closeConnectionAsync(conn)
        previousJob?.cancel()
        _state.value = RemoteSessionState.Disconnected
        appendLog("Session disconnected")
    }

    /**
     * Immediately closes any stalled socket, cancels the prior loop, and starts a fresh
     * supervisory reconnection loop without spawning duplicate loops.
     */
    fun forceReconnect(reason: String = "network_changed") {
        if (closed.get()) return
        val requestedEpoch = lifecycleEpoch.incrementAndGet()
        val safeReason = sanitizeIdentifier(reason)
        appendLog("Reconnect requested ($safeReason)")
        scope.launch(ioDispatcher) {
            lifecycleMutex.withLock {
                if (closed.get() || lifecycleEpoch.get() != requestedEpoch) return@withLock
                val previousJob = detachAndCancelCurrentLocked()
                backoff.reset()
                launchSupervisorLocked(
                    previousJob = previousJob,
                    autoLoop = config.autoReconnect,
                    handshakeReady = null
                )
            }
        }
    }

    /**
     * Injects a key event (including arbitrary vendor key codes in `0..999`).
     *
     * Returns `true` if queued and written on a ready session, or `false` if not currently ready.
     */
    suspend fun sendKey(
        keyCode: Int,
        direction: KeyDirection = KeyDirection.SHORT
    ): Boolean {
        require(keyCode in TvKeyCodes.MIN_KEY_CODE..TvKeyCodes.MAX_KEY_CODE) {
            "keyCode must be in ${TvKeyCodes.MIN_KEY_CODE}..${TvKeyCodes.MAX_KEY_CODE}, got $keyCode"
        }
        val keyInjectBuilder = RemoteProto.RemoteKeyInject.newBuilder()
        keyInjectBuilder.setKeyCodeValue(keyCode)
        keyInjectBuilder.direction = direction.toProto()
        val messageBuilder = RemoteProto.RemoteMessage.newBuilder()
        messageBuilder.setRemoteKeyInject(keyInjectBuilder.build())
        return sendCommandIfReady(messageBuilder.build(), "Sent key event ($keyCode, $direction)")
    }

    /** Launches an app deep link or bare package name without logging the URI contents. */
    suspend fun launchAppLink(appLink: String): Boolean {
        val trimmed = appLink.trim()
        require(trimmed.isNotEmpty()) { "appLink must not be blank" }
        val normalized = if (trimmed.contains("://")) trimmed else "market://launch?id=$trimmed"
        val launchBuilder = RemoteProto.RemoteAppLinkLaunchRequest.newBuilder()
        launchBuilder.appLink = normalized
        val messageBuilder = RemoteProto.RemoteMessage.newBuilder()
        messageBuilder.setRemoteAppLinkLaunchRequest(launchBuilder.build())
        return sendCommandIfReady(messageBuilder.build(), "Sent app link launch request")
    }

    /** Sends an IME batch text edit using the latest TV counters without logging the text itself. */
    suspend fun sendText(text: String): Boolean {
        val snapshot = _telemetry.value
        val imeObjectBuilder = RemoteProto.RemoteImeObject.newBuilder()
        imeObjectBuilder.start = text.length
        imeObjectBuilder.end = text.length
        imeObjectBuilder.value = text
        val editInfoBuilder = RemoteProto.RemoteEditInfo.newBuilder()
        editInfoBuilder.insert = IME_INSERT_OP
        editInfoBuilder.setTextFieldStatus(imeObjectBuilder.build())
        val batchEditBuilder = RemoteProto.RemoteImeBatchEdit.newBuilder()
        batchEditBuilder.imeCounter = snapshot.imeCounter
        batchEditBuilder.fieldCounter = snapshot.imeFieldCounter
        batchEditBuilder.addEditInfo(editInfoBuilder.build())
        val messageBuilder = RemoteProto.RemoteMessage.newBuilder()
        messageBuilder.setRemoteImeBatchEdit(batchEditBuilder.build())
        return sendCommandIfReady(messageBuilder.build(), "Sent IME batch edit (len=${text.length})")
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            disconnect()
        }
    }

    private fun detachAndCancelCurrentLocked(): Job? {
        val previousJob = supervisorJob.getAndSet(null)
        val conn = activeConnection.getAndSet(null)
        closeConnectionAsync(conn)
        previousJob?.cancel()
        return previousJob
    }

    private fun cancelIfCurrent(job: Job) {
        if (supervisorJob.compareAndSet(job, null)) {
            val conn = activeConnection.getAndSet(null)
            closeConnectionAsync(conn)
            job.cancel()
        }
    }

    private fun closeConnectionAsync(conn: ActiveConnection?) {
        if (conn == null) return
        if (scope.isActive) {
            scope.launch(ioDispatcher + NonCancellable) {
                conn.socket.closeQuietly()
            }
        } else {
            conn.socket.closeQuietly()
        }
    }

    private fun launchSupervisorLocked(
        previousJob: Job?,
        autoLoop: Boolean,
        handshakeReady: CompletableDeferred<Boolean>?
    ): Job {
        lateinit var newJob: Job
        newJob =
            scope.launch(context = ioDispatcher, start = CoroutineStart.LAZY) {
                try {
                    previousJob?.join()
                    runSupervisorLoop(newJob, autoLoop, handshakeReady)
                } finally {
                    handshakeReady?.complete(false)
                    supervisorJob.compareAndSet(newJob, null)
                }
            }
        supervisorJob.set(newJob)
        newJob.start()
        return newJob
    }

    private suspend fun runSupervisorLoop(
        ownerJob: Job,
        autoLoop: Boolean,
        handshakeReady: CompletableDeferred<Boolean>?
    ) {
        var firstAttempt = true
        var keepRunning = true
        while (keepRunning && isSupervisorActive(ownerJob)) {
            val attemptReady = if (firstAttempt) handshakeReady else null
            firstAttempt = false
            val outcome = runSingleConnection(ownerJob, attemptReady)
            val nextAttemptNumber = backoff.currentAttempt + 1
            when {
                shouldStopLoop(ownerJob, autoLoop, outcome) -> {
                    if (!autoLoop && supervisorJob.get() === ownerJob && isTransientState(_state.value)) {
                        _state.value = RemoteSessionState.Disconnected
                    }
                    attemptReady?.complete(false)
                    keepRunning = false
                }
                config.maxReconnectAttempts > 0 && nextAttemptNumber >= config.maxReconnectAttempts -> {
                    if (supervisorJob.get() === ownerJob) {
                        _state.value = RemoteSessionState.StandbyOffline(attempts = nextAttemptNumber)
                    }
                    attemptReady?.complete(false)
                    appendLog("Entered offline standby after $nextAttemptNumber attempts")
                    keepRunning = false
                }
                else -> {
                    attemptReady?.complete(false)
                    val delayMs = backoff.nextDelayMs()
                    val attempt = backoff.currentAttempt
                    if (supervisorJob.get() === ownerJob) {
                        _state.value = RemoteSessionState.Reconnecting(attempt = attempt, nextDelayMs = delayMs)
                    }
                    appendLog("Reconnecting in ${delayMs}ms (attempt $attempt)")
                    delay(delayMs)
                }
            }
        }
    }

    private fun isTransientState(state: RemoteSessionState): Boolean =
        state == RemoteSessionState.Connecting ||
            state == RemoteSessionState.Handshaking ||
            state is RemoteSessionState.Reconnecting

    private fun shouldStopLoop(
        ownerJob: Job,
        autoLoop: Boolean,
        outcome: ConnectionOutcome
    ): Boolean =
        !autoLoop ||
            closed.get() ||
            supervisorJob.get() !== ownerJob ||
            outcome == ConnectionOutcome.STOP_PIN_MISMATCH ||
            outcome == ConnectionOutcome.STOP_FATAL

    private suspend fun runSingleConnection(
        ownerJob: Job,
        handshakeReady: CompletableDeferred<Boolean>?
    ): ConnectionOutcome {
        if (supervisorJob.get() === ownerJob) {
            _state.value = RemoteSessionState.Connecting
        }
        val connection =
            try {
                openPinnedConnection()
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: SecurityException) {
                return handleSecurityFailure(ownerJob, ex)
            } catch (ex: GeneralSecurityException) {
                return handleConnectFailure(ownerJob, ex, "TLS failure")
            } catch (ex: IOException) {
                return handleConnectFailure(ownerJob, ex, "Connect I/O error")
            }

        return if (!currentCoroutineContext().isActive || closed.get() || supervisorJob.get() !== ownerJob) {
            connection.socket.closeQuietly()
            ConnectionOutcome.STOP_FATAL
        } else {
            runAttachedConnection(ownerJob, connection, handshakeReady)
        }
    }

    private suspend fun runAttachedConnection(
        ownerJob: Job,
        connection: ActiveConnection,
        handshakeReady: CompletableDeferred<Boolean>?
    ): ConnectionOutcome {
        activeConnection.set(connection)
        if (supervisorJob.get() === ownerJob) {
            _state.value = RemoteSessionState.Handshaking
        }
        return try {
            coroutineScope {
                val watchdogJob = launch { runWatchdogLoop(connection) }
                try {
                    runReaderLoop(ownerJob, connection, handshakeReady)
                } finally {
                    watchdogJob.cancel()
                }
            }
            ConnectionOutcome.RETRY
        } catch (ex: CancellationException) {
            throw ex
        } catch (ignored: EOFException) {
            appendLog("TV closed connection cleanly")
            ConnectionOutcome.RETRY
        } catch (ex: ProtocolFrameException) {
            appendLog("Protocol frame error: ${ex.javaClass.simpleName}")
            ConnectionOutcome.RETRY
        } catch (ex: IOException) {
            appendLog("Connection I/O error: ${ex.javaClass.simpleName}")
            ConnectionOutcome.RETRY
        } finally {
            activeConnection.compareAndSet(connection, null)
            connection.socket.closeQuietly()
            val currentState = _state.value
            if (supervisorJob.get() === ownerJob &&
                (currentState == RemoteSessionState.Ready || currentState == RemoteSessionState.Handshaking)
            ) {
                _state.value = RemoteSessionState.Disconnected
            }
        }
    }

    private fun openPinnedConnection(): ActiveConnection {
        val trustManager = TofuPinnedTrustManager(config.expectedServerPin)
        val sslContext = TvTlsContextFactory.createSslContext(config.clientIdentity, trustManager)
        val startMs = clockMs()
        val socket =
            TvTlsContextFactory.connectSslSocket(
                socketFactory = socketFactoryProvider(),
                host = config.host,
                port = config.port,
                sslContext = sslContext,
                connectTimeoutMs = config.connectTimeoutMs,
                readTimeoutMs = config.socketReadTimeoutMs
            )
        val handshakeMs = (clockMs() - startMs).coerceAtLeast(0L)
        val now = clockMs()
        _telemetry.update { it.copy(lastInboundMs = now, estimatedRttMs = handshakeMs) }
        appendLog("TLS connected (handshake=${handshakeMs}ms)")
        return ActiveConnection(
            socket = socket,
            input = socket.inputStream,
            output = socket.outputStream,
            lastInboundMs = AtomicLong(now),
            activeFeatures = AtomicInteger(desiredFeatureFlags())
        )
    }

    private suspend fun runReaderLoop(
        ownerJob: Job,
        connection: ActiveConnection,
        handshakeReady: CompletableDeferred<Boolean>?
    ) {
        while (currentCoroutineContext().isActive && supervisorJob.get() === ownerJob) {
            val frame =
                try {
                    VarintFrameCodec.readFrame(connection.input)
                } catch (timeout: SocketTimeoutException) {
                    val elapsedMs = clockMs() - connection.lastInboundMs.get()
                    if (elapsedMs > config.watchdogTimeoutMs) {
                        throw timeout
                    }
                    continue
                }
            val now = clockMs()
            connection.lastInboundMs.set(now)
            _telemetry.update { it.copy(lastInboundMs = now) }
            val message = parseRemoteMessage(frame)
            handleInboundMessage(ownerJob, connection, message, handshakeReady)
        }
    }

    private suspend fun runWatchdogLoop(connection: ActiveConnection) {
        while (currentCoroutineContext().isActive && activeConnection.get() === connection) {
            val elapsedBeforeSleep = (clockMs() - connection.lastInboundMs.get()).coerceAtLeast(0L)
            val sleepMs =
                (config.watchdogTimeoutMs - elapsedBeforeSleep + 1L)
                    .coerceAtLeast(config.watchdogPollIntervalMs)
            delay(sleepMs)
            val elapsedMs = clockMs() - connection.lastInboundMs.get()
            if (elapsedMs > config.watchdogTimeoutMs) {
                appendLog("Watchdog timeout (${elapsedMs}ms); closing stalled socket")
                connection.socket.closeQuietly()
                break
            }
        }
    }

    private suspend fun handleInboundMessage(
        ownerJob: Job,
        connection: ActiveConnection,
        message: RemoteProto.RemoteMessage,
        handshakeReady: CompletableDeferred<Boolean>?
    ) {
        if (message.hasRemoteConfigure()) {
            handleRemoteConfigure(connection, message.remoteConfigure)
        }
        if (message.hasRemoteSetActive()) {
            handleRemoteSetActive(ownerJob, connection, message.remoteSetActive, handshakeReady)
        }
        if (message.hasRemotePingRequest()) {
            handlePingRequest(connection, message.remotePingRequest)
        }
        if (message.hasRemoteSetVolumeLevel()) {
            handleVolumeUpdate(message.remoteSetVolumeLevel)
        }
        if (message.hasRemoteStart()) {
            _telemetry.update { it.copy(isAwake = message.remoteStart.started) }
        }
        if (message.hasRemoteImeKeyInject()) {
            handleImeKeyInject(message.remoteImeKeyInject)
        }
        if (message.hasRemoteImeShowRequest()) {
            val counter = message.remoteImeShowRequest.remoteTextFieldStatus.counterField
            _telemetry.update { it.copy(imeFieldCounter = counter, imeShowNonce = it.imeShowNonce + 1L) }
            appendLog("TV keyboard requested")
        }
        if (message.hasRemoteError()) {
            handleRemoteError(message.remoteError)
        }
    }

    private suspend fun handleRemoteConfigure(
        connection: ActiveConnection,
        configure: RemoteProto.RemoteConfigure
    ) {
        if (configure.hasDeviceInfo()) {
            val info = configure.deviceInfo
            _telemetry.update {
                it.copy(
                    deviceInfo = TvDeviceInfo(model = info.model, vendor = info.vendor, appVersion = info.appVersion)
                )
            }
        }
        val desired = desiredFeatureFlags()
        val serverFlags = configure.code1
        val negotiated = if (serverFlags != 0) serverFlags and desired else desired
        connection.activeFeatures.set(negotiated)

        val deviceInfoBuilder = RemoteProto.RemoteDeviceInfo.newBuilder()
        deviceInfoBuilder.model = config.deviceModel
        deviceInfoBuilder.vendor = config.deviceVendor
        deviceInfoBuilder.unknown1 = DEVICE_INFO_UNKNOWN_1
        deviceInfoBuilder.unknown2 = DEVICE_INFO_UNKNOWN_2
        deviceInfoBuilder.packageName = config.packageName
        deviceInfoBuilder.appVersion = config.appVersion
        val configureBuilder = RemoteProto.RemoteConfigure.newBuilder()
        configureBuilder.code1 = negotiated
        configureBuilder.setDeviceInfo(deviceInfoBuilder.build())
        val replyBuilder = RemoteProto.RemoteMessage.newBuilder()
        replyBuilder.setRemoteConfigure(configureBuilder.build())
        writeMessage(connection, replyBuilder.build())
        appendLog("Replied RemoteConfigure (features=$negotiated)")
    }

    private suspend fun handleRemoteSetActive(
        ownerJob: Job,
        connection: ActiveConnection,
        setActive: RemoteProto.RemoteSetActive,
        handshakeReady: CompletableDeferred<Boolean>?
    ) {
        val currentFeatures = connection.activeFeatures.get()
        val negotiated =
            if (setActive.active != 0 && currentFeatures != 0) {
                val intersection = setActive.active and currentFeatures
                if (intersection != 0) intersection else currentFeatures
            } else {
                currentFeatures
            }
        connection.activeFeatures.set(negotiated)

        val setActiveBuilder = RemoteProto.RemoteSetActive.newBuilder()
        setActiveBuilder.active = negotiated
        val replyBuilder = RemoteProto.RemoteMessage.newBuilder()
        replyBuilder.setRemoteSetActive(setActiveBuilder.build())
        writeMessage(connection, replyBuilder.build())

        if (supervisorJob.get() === ownerJob) {
            backoff.reset()
            _state.value = RemoteSessionState.Ready
            handshakeReady?.complete(true)
            appendLog("Session ready (features=$negotiated)")
        }
    }

    private suspend fun handlePingRequest(
        connection: ActiveConnection,
        ping: RemoteProto.RemotePingRequest
    ) {
        val pingResponseBuilder = RemoteProto.RemotePingResponse.newBuilder()
        pingResponseBuilder.val1 = ping.val1
        val responseBuilder = RemoteProto.RemoteMessage.newBuilder()
        responseBuilder.setRemotePingResponse(pingResponseBuilder.build())
        writeMessage(connection, responseBuilder.build())
    }

    private fun handleVolumeUpdate(volume: RemoteProto.RemoteSetVolumeLevel) {
        _telemetry.update {
            it.copy(
                volume =
                    TvVolumeState(
                        level = volume.volumeLevel,
                        max = volume.volumeMax,
                        isMuted = volume.volumeMuted
                    )
            )
        }
    }

    private fun handleImeKeyInject(ime: RemoteProto.RemoteImeKeyInject) {
        val pkg = if (ime.hasAppInfo()) ime.appInfo.appPackage.takeIf { it.isNotBlank() } else null
        val counter = if (ime.hasAppInfo()) ime.appInfo.counter else _telemetry.value.imeCounter
        val fieldCounter =
            if (ime.hasTextFieldStatus()) ime.textFieldStatus.counterField else _telemetry.value.imeFieldCounter
        _telemetry.update {
            it.copy(
                foregroundPackage = pkg ?: it.foregroundPackage,
                imeCounter = counter,
                imeFieldCounter = fieldCounter
            )
        }
    }

    private fun handleRemoteError(error: RemoteProto.RemoteError) {
        val fieldName = if (error.hasMessage()) describeOuterField(error.message) else "none"
        appendLog("RemoteError(value=${error.value}, field=$fieldName)")
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun sendCommandIfReady(
        message: RemoteProto.RemoteMessage,
        logMessage: String
    ): Boolean {
        val connection = activeConnection.get()
        if (connection == null || _state.value != RemoteSessionState.Ready) {
            return false
        }
        return try {
            writeMessage(connection, message)
            appendLog(logMessage)
            true
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: IOException) {
            appendLog("Command write failed: ${ex.javaClass.simpleName}")
            closeConnectionAsync(connection)
            false
        } catch (ex: RuntimeException) {
            appendLog("Command write error: ${ex.javaClass.simpleName}")
            closeConnectionAsync(connection)
            false
        }
    }

    private suspend fun writeMessage(
        connection: ActiveConnection,
        message: RemoteProto.RemoteMessage
    ) = withContext(ioDispatcher) {
        connection.writeMutex.withLock {
            VarintFrameCodec.writeFrame(connection.output, message.toByteArray())
        }
    }

    private fun parseRemoteMessage(frame: ByteArray): RemoteProto.RemoteMessage =
        try {
            RemoteProto.RemoteMessage.parseFrom(frame)
        } catch (ex: InvalidProtocolBufferException) {
            throw ProtocolFrameException("Failed to decode Remote v2 protobuf message", ex)
        }

    private fun handleSecurityFailure(
        ownerJob: Job,
        ex: SecurityException
    ): ConnectionOutcome {
        appendLog("Local network access denied: ${ex.javaClass.simpleName}")
        if (supervisorJob.get() === ownerJob) {
            _state.value =
                RemoteSessionState.Failed(
                    reason = ProtocolFailureReason.LOCAL_NETWORK_DENIED,
                    message = "Local network access denied"
                )
        }
        return ConnectionOutcome.STOP_FATAL
    }

    private fun handleConnectFailure(
        ownerJob: Job,
        ex: Throwable,
        errorLabel: String
    ): ConnectionOutcome {
        val pinMismatch = findPinMismatch(ex)
        return if (pinMismatch != null) {
            appendLog("Certificate pin mismatch; halting reconnect")
            if (supervisorJob.get() === ownerJob) {
                _state.value =
                    RemoteSessionState.PinMismatch(
                        expectedCertHex = pinMismatch.expectedCertHex,
                        actualCertHex = pinMismatch.actualCertHex
                    )
            }
            ConnectionOutcome.STOP_PIN_MISMATCH
        } else {
            appendLog("$errorLabel: ${ex.javaClass.simpleName}")
            ConnectionOutcome.RETRY
        }
    }

    private suspend fun isSupervisorActive(ownerJob: Job): Boolean =
        currentCoroutineContext().isActive && !closed.get() && supervisorJob.get() === ownerJob

    private fun desiredFeatureFlags(): Int {
        val base =
            RemoteFeatureFlags.PING or
                RemoteFeatureFlags.KEY or
                RemoteFeatureFlags.POWER or
                RemoteFeatureFlags.VOLUME or
                RemoteFeatureFlags.APP_LINK
        return if (config.enableIme) base or RemoteFeatureFlags.IME else base
    }

    private fun appendLog(message: String) {
        val entry = ProtocolLogEntry(timestampMs = clockMs(), tag = LOG_TAG, message = message)
        _telemetry.update { current ->
            val updated = (current.logs + entry).takeLast(MAX_LOG_ENTRIES)
            current.copy(logs = updated)
        }
    }

    private class ActiveConnection(
        val socket: SSLSocket,
        val input: InputStream,
        val output: OutputStream,
        val writeMutex: Mutex = Mutex(),
        val lastInboundMs: AtomicLong,
        val activeFeatures: AtomicInteger
    )

    private enum class ConnectionOutcome {
        RETRY,
        STOP_PIN_MISMATCH,
        STOP_FATAL
    }
}

private fun findPinMismatch(throwable: Throwable): CertificatePinMismatchException? {
    var current: Throwable? = throwable
    var depth = 0
    while (current != null && depth < MAX_CAUSE_CHAIN_DEPTH) {
        if (current is CertificatePinMismatchException) {
            return current
        }
        current = current.cause
        depth++
    }
    return null
}

private fun sanitizeIdentifier(raw: String): String =
    raw.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(MAX_REASON_LENGTH).ifEmpty { "manual" }

private fun describeOuterField(message: RemoteProto.RemoteMessage): String =
    OUTER_FIELD_CHECKS.firstOrNull { (_, predicate) -> predicate(message) }?.first ?: "unknown"

private fun KeyDirection.toProto(): RemoteProto.RemoteDirection =
    when (this) {
        KeyDirection.SHORT -> RemoteProto.RemoteDirection.SHORT
        KeyDirection.START_LONG -> RemoteProto.RemoteDirection.START_LONG
        KeyDirection.END_LONG -> RemoteProto.RemoteDirection.END_LONG
    }

private val OUTER_FIELD_CHECKS: List<Pair<String, (RemoteProto.RemoteMessage) -> Boolean>> =
    listOf(
        "remote_configure" to RemoteProto.RemoteMessage::hasRemoteConfigure,
        "remote_set_active" to RemoteProto.RemoteMessage::hasRemoteSetActive,
        "remote_error" to RemoteProto.RemoteMessage::hasRemoteError,
        "remote_ping_request" to RemoteProto.RemoteMessage::hasRemotePingRequest,
        "remote_ping_response" to RemoteProto.RemoteMessage::hasRemotePingResponse,
        "remote_key_inject" to RemoteProto.RemoteMessage::hasRemoteKeyInject,
        "remote_ime_key_inject" to RemoteProto.RemoteMessage::hasRemoteImeKeyInject,
        "remote_ime_batch_edit" to RemoteProto.RemoteMessage::hasRemoteImeBatchEdit,
        "remote_ime_show_request" to RemoteProto.RemoteMessage::hasRemoteImeShowRequest,
        "remote_voice_begin" to RemoteProto.RemoteMessage::hasRemoteVoiceBegin,
        "remote_voice_payload" to RemoteProto.RemoteMessage::hasRemoteVoicePayload,
        "remote_voice_end" to RemoteProto.RemoteMessage::hasRemoteVoiceEnd,
        "remote_start" to RemoteProto.RemoteMessage::hasRemoteStart,
        "remote_set_volume_level" to RemoteProto.RemoteMessage::hasRemoteSetVolumeLevel,
        "remote_adjust_volume_level" to RemoteProto.RemoteMessage::hasRemoteAdjustVolumeLevel,
        "remote_set_preferred_audio_device" to RemoteProto.RemoteMessage::hasRemoteSetPreferredAudioDevice,
        "remote_reset_preferred_audio_device" to RemoteProto.RemoteMessage::hasRemoteResetPreferredAudioDevice,
        "remote_app_link_launch_request" to RemoteProto.RemoteMessage::hasRemoteAppLinkLaunchRequest
    )
