package com.pulsetv.core.adb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

private const val MIN_PORT = 1
private const val MAX_PORT = 65_535
private const val DEFAULT_CONNECT_TIMEOUT_MS = 4_000
private const val DEFAULT_READ_TIMEOUT_MS = 10_000
private const val MAX_STREAM_RESPONSE_BYTES = 262_144
private const val MAX_STREAM_PACKETS = 4_096
private const val MAX_HANDSHAKE_PACKETS = 8
private const val HEX_RADIX = 16
private const val HOST_BANNER = "host::\u0000"

/** Outcome of an ADB TCP connection and RSA authentication handshake. */
sealed interface AdbConnectResult {
    /** Connection and authentication succeeded with the remote device [banner]. */
    data class Connected(
        val banner: String
    ) : AdbConnectResult

    /** The remote device does not yet trust this key and requires user confirmation on screen. */
    data object AuthorizationRequired : AdbConnectResult

    /** Connection or handshake failed due to a transport, protocol, or key error. */
    data class Failed(
        val message: String,
        val cause: Throwable? = null
    ) : AdbConnectResult
}

/**
 * Opt-in, hardened native Kotlin ADB-over-TCP client.
 *
 * Exposes only a fixed allowlist of validated Android TV operations and intentionally provides no arbitrary shell
 * execution API. All socket I/O is serialized via a [Mutex] and executed on [ioDispatcher].
 */
class AdbTvClient(
    private val host: String,
    private val port: Int = DEFAULT_ADB_PORT,
    private val identity: AdbIdentity,
    private val socketFactory: SocketFactory = SocketFactory.getDefault(),
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : Closeable {
    private val mutex = Mutex()
    private val socketLock = Any()
    private val nextLocalId = AtomicInteger(1)

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var inFlightSocket: Socket? = null

    @Volatile
    private var inputStream: InputStream? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @Volatile
    private var connected: Boolean = false

    @Volatile
    private var maxDataBytes: Int = MAX_ADB_PAYLOAD_BYTES

    init {
        require(host.isNotBlank()) { "ADB host must not be blank" }
        require(port in MIN_PORT..MAX_PORT) { "ADB port must be in $MIN_PORT..$MAX_PORT" }
        require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive" }
        require(readTimeoutMs > 0) { "readTimeoutMs must be positive" }
    }

    /**
     * Opens a TCP connection to the target TV and completes the ADB RSA handshake.
     *
     * If the TV rejects the first signature challenge, this client sends its Android-formatted RSA public key and
     * waits up to [readTimeoutMs] for the user to approve the dialog before returning
     * [AdbConnectResult.AuthorizationRequired].
     */
    suspend fun connect(): AdbConnectResult =
        withContext(ioDispatcher) {
            mutex.withLock {
                closeSocketQuietly()
                var candidateSocket: Socket? = null
                var publicKeySent = false
                try {
                    val created = socketFactory.createSocket()
                    candidateSocket = created
                    synchronized(socketLock) {
                        inFlightSocket = created
                    }
                    created.tcpNoDelay = true
                    created.connect(InetSocketAddress(host, port), connectTimeoutMs)
                    created.soTimeout = readTimeoutMs
                    val input = created.getInputStream()
                    val output = created.getOutputStream()
                    val outcome =
                        performHandshake(
                            input = input,
                            output = output,
                            onPublicKeySent = { publicKeySent = true }
                        )
                    if (outcome is AdbConnectResult.Connected) {
                        attachSocket(created, input, output)
                    } else {
                        closeQuietly(created)
                    }
                    outcome
                } catch (e: CancellationException) {
                    closeQuietly(candidateSocket)
                    throw e
                } catch (e: SocketTimeoutException) {
                    closeQuietly(candidateSocket)
                    if (publicKeySent) {
                        AdbConnectResult.AuthorizationRequired
                    } else {
                        AdbConnectResult.Failed("ADB connection timed out", e)
                    }
                } catch (e: IOException) {
                    closeQuietly(candidateSocket)
                    AdbConnectResult.Failed(e.message ?: "ADB I/O failure", e)
                } catch (e: GeneralSecurityException) {
                    closeQuietly(candidateSocket)
                    AdbConnectResult.Failed(e.message ?: "ADB authentication key error", e)
                } catch (e: IllegalArgumentException) {
                    closeQuietly(candidateSocket)
                    AdbConnectResult.Failed(e.message ?: "ADB handshake configuration error", e)
                } finally {
                    synchronized(socketLock) {
                        if (inFlightSocket === candidateSocket) {
                            inFlightSocket = null
                        }
                    }
                }
            }
        }

    /** Sends an allowlisted Android keycode event (`0..999`) to the device. */
    suspend fun sendKeyEvent(keyCode: Int) {
        val safeKeyCode = requireValidKeyCode(keyCode)
        executeStream("shell:input keyevent $safeKeyCode", expectOutput = true)
    }

    /** Lists validated, deduplicated, sorted third-party package names installed on the device. */
    suspend fun listThirdPartyPackages(): List<String> {
        val output = executeStream("shell:pm list packages -3", expectOutput = true)
        return parsePmListPackages(output)
    }

    /** Launches the main launcher activity for a strictly validated [packageName]. */
    suspend fun launchPackage(packageName: String) {
        val safePackage = requireValidPackageName(packageName)
        executeStream("shell:monkey -p $safePackage -c android.intent.category.LAUNCHER 1", expectOutput = true)
    }

    /** Force-stops a strictly validated [packageName]. */
    suspend fun forceStopPackage(packageName: String) {
        val safePackage = requireValidPackageName(packageName)
        executeStream("shell:am force-stop $safePackage", expectOutput = true)
    }

    /** Reads `dumpsys window` and returns the validated foreground package name, if detected. */
    suspend fun getForegroundPackage(): String? {
        val output = executeStream("shell:dumpsys window", expectOutput = true)
        return parseForegroundPackage(output)
    }

    /** Requests a device reboot and closes the transport socket once acknowledged. */
    suspend fun reboot() {
        executeStream("reboot:", expectOutput = false)
    }

    /** Closes any active TCP socket and resets connection state immediately. */
    override fun close() {
        closeSocketQuietly()
    }

    private fun performHandshake(
        input: InputStream,
        output: OutputStream,
        onPublicKeySent: () -> Unit
    ): AdbConnectResult {
        writePacket(
            output = output,
            command = CMD_CNXN,
            arg0 = PROTOCOL_VERSION,
            arg1 = MAX_ADB_PAYLOAD_BYTES,
            payload = HOST_BANNER.toByteArray(Charsets.UTF_8)
        )
        val authState = HandshakeAuthState()
        var result: AdbConnectResult? = null
        var packetsRead = 0
        while (result == null && packetsRead < MAX_HANDSHAKE_PACKETS) {
            packetsRead++
            val packet = readPacket(input)
            result =
                when (packet.command) {
                    CMD_CNXN -> handleConnectAck(packet)
                    CMD_AUTH -> handleAuthChallenge(packet, output, authState, onPublicKeySent)
                    else -> {
                        val hexCommand = packet.command.toUInt().toString(HEX_RADIX)
                        AdbConnectResult.Failed("Unexpected ADB handshake command: 0x$hexCommand")
                    }
                }
        }
        return result ?: AdbConnectResult.Failed("ADB handshake exceeded $MAX_HANDSHAKE_PACKETS packets")
    }

    private fun handleConnectAck(packet: AdbPacket): AdbConnectResult.Connected {
        maxDataBytes =
            if (packet.arg1 > 0) {
                minOf(packet.arg1, MAX_ADB_PAYLOAD_BYTES)
            } else {
                MAX_ADB_PAYLOAD_BYTES
            }
        val banner = packet.payload.toString(Charsets.UTF_8).trimEnd('\u0000')
        return AdbConnectResult.Connected(banner)
    }

    private fun handleAuthChallenge(
        packet: AdbPacket,
        output: OutputStream,
        authState: HandshakeAuthState,
        onPublicKeySent: () -> Unit
    ): AdbConnectResult? {
        if (packet.arg0 != AUTH_TYPE_TOKEN) {
            return AdbConnectResult.Failed("Unexpected ADB AUTH type: ${packet.arg0}")
        }
        return when {
            !authState.signatureSent -> {
                authState.signatureSent = true
                val signature = signToken(identity.toPrivateKey(), packet.payload)
                writePacket(output, CMD_AUTH, AUTH_TYPE_SIGNATURE, 0, signature)
                null
            }

            !authState.publicKeySent -> {
                authState.publicKeySent = true
                onPublicKeySent()
                val publicKey = encodeAndroidPublicKey(identity.toPublicKey())
                writePacket(output, CMD_AUTH, AUTH_TYPE_RSAPUBLICKEY, 0, publicKey)
                null
            }

            else -> AdbConnectResult.AuthorizationRequired
        }
    }

    private class HandshakeAuthState(
        var signatureSent: Boolean = false,
        var publicKeySent: Boolean = false
    )

    private suspend fun executeStream(
        service: String,
        expectOutput: Boolean
    ): String =
        withContext(ioDispatcher) {
            mutex.withLock {
                val input = inputStream
                val output = outputStream
                check(connected && input != null && output != null) { "ADB client is not connected" }
                val localId = allocateLocalId()
                try {
                    val serviceBytes = "$service\u0000".toByteArray(Charsets.UTF_8)
                    check(serviceBytes.size <= maxDataBytes) { "ADB service request exceeds negotiated max payload" }
                    writePacket(output, CMD_OPEN, localId, 0, serviceBytes)
                    val response = readStreamLoop(input, output, localId, expectOutput)
                    if (!expectOutput) {
                        closeSocketQuietly()
                    }
                    response
                } catch (e: CancellationException) {
                    closeSocketQuietly()
                    throw e
                } catch (e: IOException) {
                    closeSocketQuietly()
                    throw e
                }
            }
        }

    private fun readStreamLoop(
        input: InputStream,
        output: OutputStream,
        localId: Int,
        expectOutput: Boolean
    ): String {
        val responseBuffer = ByteArrayOutputStream()
        var remoteId: Int? = null
        var packetsRead = 0
        while (packetsRead < MAX_STREAM_PACKETS) {
            packetsRead++
            val packet = readPacket(input)
            requireAdbProtocol(packet.arg1 == localId) {
                "Unexpected ADB local stream id ${packet.arg1}, expected $localId"
            }
            when (packet.command) {
                CMD_OKAY -> {
                    if (remoteId == null) {
                        remoteId = packet.arg0
                    }
                    if (!expectOutput) {
                        sendCloseBestEffort(output, localId, remoteId)
                        return ""
                    }
                }

                CMD_WRTE -> {
                    val activeRemoteId = remoteId ?: packet.arg0
                    remoteId = activeRemoteId
                    if (packet.payload.size > MAX_STREAM_RESPONSE_BYTES - responseBuffer.size()) {
                        sendCloseBestEffort(output, localId, activeRemoteId)
                        throw AdbProtocolException(
                            "ADB stream response exceeds $MAX_STREAM_RESPONSE_BYTES bytes"
                        )
                    }
                    responseBuffer.write(packet.payload)
                    writePacket(output, CMD_OKAY, localId, activeRemoteId)
                }

                CMD_CLSE -> {
                    val activeRemoteId =
                        remoteId ?: throw AdbProtocolException("ADB stream refused by device")
                    sendCloseBestEffort(output, localId, activeRemoteId)
                    return responseBuffer.toString(Charsets.UTF_8.name())
                }

                else -> {
                    val hexCommand = packet.command.toUInt().toString(HEX_RADIX)
                    requireAdbProtocol(false) { "Unexpected ADB stream command: 0x$hexCommand" }
                }
            }
        }
        remoteId?.let { activeRemoteId -> sendCloseBestEffort(output, localId, activeRemoteId) }
        requireAdbProtocol(false) { "ADB stream exceeded $MAX_STREAM_PACKETS packets" }
        error("Unreachable")
    }

    private fun allocateLocalId(): Int {
        val raw = nextLocalId.getAndIncrement() and Int.MAX_VALUE
        return if (raw == 0) nextLocalId.getAndIncrement() and Int.MAX_VALUE else raw
    }

    private fun attachSocket(
        newSocket: Socket,
        input: InputStream,
        output: OutputStream
    ) {
        synchronized(socketLock) {
            socket = newSocket
            inputStream = input
            outputStream = output
            connected = true
        }
    }

    private fun closeSocketQuietly() {
        val toClose: Socket?
        val pendingClose: Socket?
        synchronized(socketLock) {
            toClose = socket
            pendingClose = inFlightSocket
            socket = null
            inFlightSocket = null
            inputStream = null
            outputStream = null
            connected = false
        }
        closeQuietly(toClose)
        if (pendingClose !== toClose) {
            closeQuietly(pendingClose)
        }
    }

    @Suppress("SwallowedException")
    private fun sendCloseBestEffort(
        output: OutputStream,
        localId: Int,
        remoteId: Int
    ) {
        try {
            writePacket(output, CMD_CLSE, localId, remoteId)
        } catch (ignored: IOException) {
            // Peer may already have closed the TCP socket while acknowledging CLSE or rebooting.
        }
    }

    @Suppress("SwallowedException")
    private fun closeQuietly(target: Socket?) {
        if (target == null) return
        try {
            target.close()
        } catch (ignored: IOException) {
            // Best-effort cleanup of a failed or closing TCP socket.
        }
    }
}
