package com.pulsetv.core.protocol

import com.google.protobuf.ByteString
import com.pulsetv.core.protocol.proto.pairing.PairingProto
import com.pulsetv.core.protocol.proto.remote.RemoteProto
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * In-process fake Android TV Remote v2 TLS server on loopback ephemeral ports for integration tests.
 *
 * Supports Pairing v2 (`6467`-style) and Remote v2 (`6466`-style), 1-byte-at-a-time TCP framing,
 * forced client drops, live rogue certificate swapping, and raw/malformed frame injection.
 */
class FakeAndroidTvServer(
    val serverIdentity: ClientIdentity = ClientIdentityGenerator.generate(commonName = "FakeTV"),
    val rogueIdentity: ClientIdentity = ClientIdentityGenerator.generate(commonName = "RogueTV"),
    val serverName: String = "Living Room TV",
    val pinNonce: ByteArray = byteArrayOf(0xAB.toByte(), 0xCD.toByte()),
    private val fragmentOneByteAtATime: Boolean = false,
    private val sendInitialTelemetry: Boolean = true,
    private val forceBadSecretStatus: Boolean = false,
    private val acceptRemoteHandshake: Boolean = true,
    private val secretAckMode: SecretAckMode = SecretAckMode.ECHO_CLIENT,
    private val advertiseUnrelatedIssuer: Boolean = false
) : Closeable {
    enum class SecretAckMode {
        ECHO_CLIENT,
        SERVER_PERSPECTIVE,
        EMPTY
    }

    private val unrelatedCaCert: X509Certificate? =
        if (advertiseUnrelatedIssuer) {
            ClientIdentityGenerator.generate(commonName = "UnrelatedTV-CA").x509Certificate
        } else {
            null
        }
    private val activeIdentity = AtomicReference(serverIdentity)
    private val serverSocketRef = AtomicReference<SSLServerSocket?>(null)
    private val currentClient = AtomicReference<SSLSocket?>(null)
    private val currentOutput = AtomicReference<OutputStream?>(null)
    private val writeLock = Any()
    private val running = AtomicBoolean(false)
    private val threads = CopyOnWriteArrayList<Thread>()
    private val clientConnectedLatch = AtomicReference(CountDownLatch(1))
    private val handshakeCompletedLatch = AtomicReference(CountDownLatch(1))

    val expectedPinHex = AtomicReference<String?>(null)
    val receivedSecrets = CopyOnWriteArrayList<ByteArray>()
    val receivedConfigures = CopyOnWriteArrayList<RemoteProto.RemoteConfigure>()
    val receivedSetActives = CopyOnWriteArrayList<RemoteProto.RemoteSetActive>()
    val receivedPingResponses = CopyOnWriteArrayList<RemoteProto.RemotePingResponse>()
    val receivedKeys = CopyOnWriteArrayList<RemoteProto.RemoteKeyInject>()
    val receivedAppLinks = CopyOnWriteArrayList<String>()
    val receivedImeEdits = CopyOnWriteArrayList<RemoteProto.RemoteImeBatchEdit>()
    val connectionCount = AtomicInteger(0)
    val port: Int
        get() = checkNotNull(serverSocketRef.get()) { "Server has not been started" }.localPort

    fun startPairingServer(): Int = startServer(mode = Mode.PAIRING)

    fun startRemoteServer(): Int = startServer(mode = Mode.REMOTE)

    fun useRogueCertificate(enabled: Boolean) {
        activeIdentity.set(if (enabled) rogueIdentity else serverIdentity)
    }

    fun awaitClientConnected(timeoutMs: Long = 5_000L): Boolean =
        clientConnectedLatch.get().await(timeoutMs, TimeUnit.MILLISECONDS)

    fun awaitHandshakeCompleted(timeoutMs: Long = 5_000L): Boolean =
        handshakeCompletedLatch.get().await(timeoutMs, TimeUnit.MILLISECONDS)

    fun resetHandshakeLatch() {
        handshakeCompletedLatch.set(CountDownLatch(1))
    }

    fun sendRemoteMessage(message: RemoteProto.RemoteMessage) {
        sendRawFrame(VarintFrameCodec.encodeFrame(message.toByteArray()))
    }

    fun sendRawFrame(bytes: ByteArray) {
        val output = checkNotNull(currentOutput.get()) { "No connected client" }
        synchronized(writeLock) {
            writeMaybeFragmented(output, bytes)
        }
    }

    fun dropCurrentClient() {
        currentOutput.set(null)
        currentClient.getAndSet(null).closeQuietly()
    }

    override fun close() {
        running.set(false)
        dropCurrentClient()
        serverSocketRef.getAndSet(null).closeQuietly()
        threads.forEach { thread ->
            thread.interrupt()
            thread.join(1_000L)
        }
        threads.clear()
    }

    private fun startServer(mode: Mode): Int {
        check(running.compareAndSet(false, true)) { "Server already started" }
        val sslContext = createServerSslContext()
        val serverSocket =
            sslContext.serverSocketFactory.createServerSocket(
                0,
                16,
                InetAddress.getLoopbackAddress()
            ) as SSLServerSocket
        serverSocket.needClientAuth = true
        serverSocket.enabledProtocols =
            serverSocket.supportedProtocols.filter { it in TvTlsContextFactory.ALLOWED_TLS_PROTOCOLS }.toTypedArray()
        serverSocketRef.set(serverSocket)

        val acceptThread =
            Thread({ acceptLoop(serverSocket, mode) }, "fake-tv-accept-$mode").apply {
                isDaemon = true
                start()
            }
        threads.add(acceptThread)
        return serverSocket.localPort
    }

    private fun acceptLoop(
        serverSocket: SSLServerSocket,
        mode: Mode
    ) {
        while (running.get() && !serverSocket.isClosed) {
            val socket =
                try {
                    serverSocket.accept() as SSLSocket
                } catch (ignored: IOException) {
                    break
                }
            connectionCount.incrementAndGet()
            val handlerThread =
                Thread({ handleClient(socket, mode) }, "fake-tv-client-$mode").apply {
                    isDaemon = true
                    start()
                }
            threads.add(handlerThread)
        }
    }

    private fun handleClient(
        socket: SSLSocket,
        mode: Mode
    ) {
        try {
            socket.startHandshake()
            currentClient.set(socket)
            currentOutput.set(socket.outputStream)
            clientConnectedLatch.get().countDown()
            val clientCert = socket.session.peerCertificates.first() as X509Certificate
            when (mode) {
                Mode.PAIRING -> handlePairingClient(socket.inputStream, socket.outputStream, clientCert)
                Mode.REMOTE -> handleRemoteClient(socket.inputStream, socket.outputStream)
            }
        } catch (ignored: IOException) {
            // Expected on forced drop, EOF, or pin-mismatch abort by client.
        } finally {
            if (currentClient.get() === socket) {
                currentOutput.set(null)
                currentClient.set(null)
            }
            socket.closeQuietly()
        }
    }

    private fun handlePairingClient(
        inp: InputStream,
        out: OutputStream,
        clientCert: X509Certificate
    ) {
        val request = PairingProto.OuterMessage.parseFrom(VarintFrameCodec.readFrame(inp))
        check(request.hasPairingRequest()) { "Expected PairingRequest" }
        val ackBuilder = PairingProto.PairingRequestAck.newBuilder()
        ackBuilder.serverName = serverName
        writePairingMessage(out, basePairingBuilder().setPairingRequestAck(ackBuilder.build()).build())

        val options = PairingProto.OuterMessage.parseFrom(VarintFrameCodec.readFrame(inp))
        check(options.hasOptions()) { "Expected Options" }
        val hex6Builder = PairingProto.Options.Encoding.newBuilder()
        hex6Builder.type = PairingProto.Options.Encoding.EncodingType.HEXADECIMAL
        hex6Builder.symbolLength = 6
        val serverOptionsBuilder = PairingProto.Options.newBuilder()
        serverOptionsBuilder.addOutputEncodings(hex6Builder.build())
        serverOptionsBuilder.preferredRole = PairingProto.Options.RoleType.ROLE_TYPE_OUTPUT
        writePairingMessage(out, basePairingBuilder().setOptions(serverOptionsBuilder.build()).build())

        val config = PairingProto.OuterMessage.parseFrom(VarintFrameCodec.readFrame(inp))
        check(config.hasConfiguration()) { "Expected Configuration" }
        val serverCert = activeIdentity.get().x509Certificate
        val expectedHash = PairingCrypto.computeChallengeHash(clientCert, serverCert, pinNonce)
        expectedPinHex.set(byteArrayOf(expectedHash[0], pinNonce[0], pinNonce[1]).toLowerHex().uppercase())
        val configAckMsg = basePairingBuilder().setConfigurationAck(PairingProto.ConfigurationAck.getDefaultInstance())
        writePairingMessage(out, configAckMsg.build())

        readPairingSecretAndReply(inp, out, expectedHash, clientCert, serverCert)
    }

    private fun readPairingSecretAndReply(
        inp: InputStream,
        out: OutputStream,
        expectedHash: ByteArray,
        clientCert: X509Certificate,
        serverCert: X509Certificate
    ) {
        val secretMessage =
            try {
                PairingProto.OuterMessage.parseFrom(VarintFrameCodec.readFrame(inp))
            } catch (ignored: EOFException) {
                return
            }
        check(secretMessage.hasSecret()) { "Expected Secret" }
        val secretBytes = secretMessage.secret.secret.toByteArray()
        receivedSecrets.add(secretBytes)
        val matches = !forceBadSecretStatus && MessageDigest.isEqual(secretBytes, expectedHash)
        val reply =
            if (matches) {
                val secretAck =
                    when (secretAckMode) {
                        SecretAckMode.ECHO_CLIENT ->
                            PairingProto.SecretAck
                                .newBuilder()
                                .setSecret(ByteString.copyFrom(secretBytes))
                                .build()
                        SecretAckMode.SERVER_PERSPECTIVE -> {
                            val serverHash = PairingCrypto.computeChallengeHash(serverCert, clientCert, pinNonce)
                            PairingProto.SecretAck
                                .newBuilder()
                                .setSecret(ByteString.copyFrom(serverHash))
                                .build()
                        }
                        SecretAckMode.EMPTY -> PairingProto.SecretAck.getDefaultInstance()
                    }
                basePairingBuilder().setSecretAck(secretAck).build()
            } else {
                val errBuilder = PairingProto.OuterMessage.newBuilder()
                errBuilder.protocolVersion = 2
                errBuilder.status = PairingProto.OuterMessage.Status.STATUS_BAD_SECRET
                errBuilder.build()
            }
        writePairingMessage(out, reply)
    }

    private fun handleRemoteClient(
        inp: InputStream,
        out: OutputStream
    ) {
        if (acceptRemoteHandshake) {
            sendRemoteConfigureAndNegotiate(inp, out)
            if (sendInitialTelemetry) {
                sendInitialTelemetryFrames(out)
            }
            handshakeCompletedLatch.get().countDown()
        }
        while (running.get()) {
            val frame =
                try {
                    VarintFrameCodec.readFrame(inp)
                } catch (ignored: EOFException) {
                    break
                }
            recordRemoteMessage(RemoteProto.RemoteMessage.parseFrom(frame))
        }
    }

    private fun sendRemoteConfigureAndNegotiate(
        inp: InputStream,
        out: OutputStream
    ) {
        val serverFlags =
            RemoteFeatureFlags.PING or
                RemoteFeatureFlags.KEY or
                RemoteFeatureFlags.IME or
                RemoteFeatureFlags.POWER or
                RemoteFeatureFlags.VOLUME or
                RemoteFeatureFlags.APP_LINK
        val deviceInfoBuilder = RemoteProto.RemoteDeviceInfo.newBuilder()
        deviceInfoBuilder.model = "QM751G"
        deviceInfoBuilder.vendor = "TCL"
        deviceInfoBuilder.appVersion = "2.0.0"
        val configureBuilder = RemoteProto.RemoteConfigure.newBuilder()
        configureBuilder.code1 = serverFlags
        configureBuilder.setDeviceInfo(deviceInfoBuilder.build())
        val configureMsg = RemoteProto.RemoteMessage.newBuilder()
        configureMsg.setRemoteConfigure(configureBuilder.build())
        writeRemoteMessage(out, configureMsg.build())
        val clientConfigure = RemoteProto.RemoteMessage.parseFrom(VarintFrameCodec.readFrame(inp))
        if (clientConfigure.hasRemoteConfigure()) {
            receivedConfigures.add(clientConfigure.remoteConfigure)
        }

        val setActiveBuilder = RemoteProto.RemoteSetActive.newBuilder()
        setActiveBuilder.active = serverFlags
        val setActiveMsg = RemoteProto.RemoteMessage.newBuilder()
        setActiveMsg.setRemoteSetActive(setActiveBuilder.build())
        writeRemoteMessage(out, setActiveMsg.build())
        val clientSetActive = RemoteProto.RemoteMessage.parseFrom(VarintFrameCodec.readFrame(inp))
        if (clientSetActive.hasRemoteSetActive()) {
            receivedSetActives.add(clientSetActive.remoteSetActive)
        }
    }

    private fun sendInitialTelemetryFrames(out: OutputStream) {
        val startBuilder = RemoteProto.RemoteStart.newBuilder()
        startBuilder.started = true
        val startMsg = RemoteProto.RemoteMessage.newBuilder()
        startMsg.setRemoteStart(startBuilder.build())
        writeRemoteMessage(out, startMsg.build())

        val volumeBuilder = RemoteProto.RemoteSetVolumeLevel.newBuilder()
        volumeBuilder.volumeMax = 100
        volumeBuilder.volumeLevel = 25
        volumeBuilder.volumeMuted = false
        val msgBuilder = RemoteProto.RemoteMessage.newBuilder()
        msgBuilder.setRemoteSetVolumeLevel(volumeBuilder.build())
        writeRemoteMessage(out, msgBuilder.build())
    }

    private fun recordRemoteMessage(message: RemoteProto.RemoteMessage) {
        if (message.hasRemoteConfigure()) receivedConfigures.add(message.remoteConfigure)
        if (message.hasRemoteSetActive()) receivedSetActives.add(message.remoteSetActive)
        if (message.hasRemotePingResponse()) receivedPingResponses.add(message.remotePingResponse)
        if (message.hasRemoteKeyInject()) receivedKeys.add(message.remoteKeyInject)
        if (message.hasRemoteAppLinkLaunchRequest()) receivedAppLinks.add(message.remoteAppLinkLaunchRequest.appLink)
        if (message.hasRemoteImeBatchEdit()) receivedImeEdits.add(message.remoteImeBatchEdit)
    }

    private fun basePairingBuilder(): PairingProto.OuterMessage.Builder {
        val builder = PairingProto.OuterMessage.newBuilder()
        builder.protocolVersion = 2
        builder.status = PairingProto.OuterMessage.Status.STATUS_OK
        return builder
    }

    private fun writePairingMessage(
        out: OutputStream,
        message: PairingProto.OuterMessage
    ) {
        synchronized(writeLock) {
            writeMaybeFragmented(out, VarintFrameCodec.encodeFrame(message.toByteArray()))
        }
    }

    private fun writeRemoteMessage(
        out: OutputStream,
        message: RemoteProto.RemoteMessage
    ) {
        synchronized(writeLock) {
            writeMaybeFragmented(out, VarintFrameCodec.encodeFrame(message.toByteArray()))
        }
    }

    private fun writeMaybeFragmented(
        out: OutputStream,
        frame: ByteArray
    ) {
        if (!fragmentOneByteAtATime) {
            out.write(frame)
            out.flush()
            return
        }
        for (singleByte in frame) {
            out.write(singleByte.toInt() and 0xFF)
            out.flush()
        }
    }

    private fun createServerSslContext(): SSLContext {
        val dynamicKeyManager =
            object : X509ExtendedKeyManager() {
                private val alias = "fake-tv"

                override fun getClientAliases(
                    keyType: String?,
                    issuers: Array<out Principal>?
                ): Array<String> = arrayOf(alias)

                override fun chooseClientAlias(
                    keyType: Array<out String>?,
                    issuers: Array<out Principal>?,
                    socket: Socket?
                ): String = alias

                override fun getServerAliases(
                    keyType: String?,
                    issuers: Array<out Principal>?
                ): Array<String> = arrayOf(alias)

                override fun chooseServerAlias(
                    keyType: String?,
                    issuers: Array<out Principal>?,
                    socket: Socket?
                ): String = alias

                override fun chooseEngineServerAlias(
                    keyType: String?,
                    issuers: Array<out Principal>?,
                    engine: SSLEngine?
                ): String = alias

                override fun getCertificateChain(alias: String?): Array<X509Certificate> =
                    arrayOf(activeIdentity.get().x509Certificate)

                override fun getPrivateKey(alias: String?): PrivateKey = activeIdentity.get().privateKey
            }

        val testTrustManager =
            object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?
                ) {
                    require(!chain.isNullOrEmpty()) { "Client cert required" }
                }

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?
                ) {
                    // Unused on server side.
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> =
                    unrelatedCaCert?.let { arrayOf(it) } ?: emptyArray()
            }

        // Prime KeyStore/KeyManagerFactory class availability identically to production path.
        KeyStore.getInstance("PKCS12").load(null, charArrayOf())
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())

        return SSLContext.getInstance("TLSv1.3").apply {
            init(arrayOf(dynamicKeyManager), arrayOf<TrustManager>(testTrustManager), SecureRandom())
        }
    }

    private enum class Mode {
        PAIRING,
        REMOTE
    }
}
