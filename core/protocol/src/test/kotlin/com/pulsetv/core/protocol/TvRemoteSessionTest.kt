package com.pulsetv.core.protocol

import com.pulsetv.core.protocol.proto.remote.RemoteProto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FilterOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

class TvRemoteSessionTest {
    private val clientIdentity = ClientIdentityGenerator.generate(commonName = "PulseTV-RemoteTest")
    private val serverIdentity = ClientIdentityGenerator.generate(commonName = "FakeTV-RemoteTest")
    private val rogueIdentity = ClientIdentityGenerator.generate(commonName = "RogueTV-RemoteTest")
    private val expectedPin = ServerCertificatePin.fromCertificate(serverIdentity.x509Certificate)

    @Test
    fun transitionsToReadyBeforeStartOrVolumeTelemetry() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            FakeAndroidTvServer(
                serverIdentity = serverIdentity,
                sendInitialTelemetry = false,
                fragmentOneByteAtATime = true
            ).use { server ->
                val port = server.startRemoteServer()
                val session =
                    TvRemoteSession(
                        config = testConfig(port = port, autoReconnect = false),
                        scope = scope
                    )
                session.use {
                    assertTrue(it.connectOnce())
                    assertEquals(RemoteSessionState.Ready, it.state.value)
                    assertNull(it.telemetry.value.isAwake)
                    assertNull(it.telemetry.value.volume)
                    val info = it.telemetry.value.deviceInfo
                    assertEquals("QM751G", info?.model)
                    assertEquals("TCL", info?.vendor)
                    assertEquals(1, server.receivedConfigures.size)
                    val clientInfo = server.receivedConfigures[0].deviceInfo
                    assertEquals("Pixel 11 Pro Fold", clientInfo.model)
                    assertEquals("Google", clientInfo.vendor)
                }
            }
            scope.cancel()
        }

    @Test
    fun handlesPingKeysAppLinksImeAndSanitizesLogs() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secretUrl = "https://tv.example/open?token=SUPER_SECRET_TOKEN_999"
            val secretText = "MySuperSecretPassword1!"
            FakeAndroidTvServer(serverIdentity = serverIdentity, fragmentOneByteAtATime = true).use { server ->
                val port = server.startRemoteServer()
                TvRemoteSession(config = testConfig(port = port), scope = scope).use { session ->
                    assertTrue(session.connectOnce())
                    awaitCondition { isInitialTelemetryLoaded(session.telemetry.value) }
                    sendPingAndImeFromServer(server)
                    awaitCondition { isPingAndImeHandled(server, session.telemetry.value) }
                    dispatchCommandsAndError(session, server, secretUrl, secretText)
                    awaitCondition { areCommandsAndErrorRecorded(server, session.telemetry.value) }
                    verifyCommandsAndSanitizedLogs(server, session.telemetry.value, secretUrl, secretText)
                }
            }
            scope.cancel()
        }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOutOfRangeKeyCode() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                TvRemoteSession(config = testConfig(port = 6466), scope = scope).use { session ->
                    session.sendKey(1000)
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun reconnectsAutomaticallyAfterServerDrop() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            FakeAndroidTvServer(serverIdentity = serverIdentity).use { server ->
                val port = server.startRemoteServer()
                val session =
                    TvRemoteSession(
                        config = testConfig(port = port, autoReconnect = true),
                        scope = scope,
                        backoff = ReconnectBackoff(baseDelayMs = 50L, maxDelayMs = 200L, randomFraction = { 0.5 })
                    )
                session.use {
                    it.start()
                    awaitCondition { it.state.value == RemoteSessionState.Ready && server.connectionCount.get() == 1 }

                    server.resetHandshakeLatch()
                    server.dropCurrentClient()

                    assertTrue(server.awaitHandshakeCompleted(timeoutMs = 5_000L))
                    awaitCondition { it.state.value == RemoteSessionState.Ready && server.connectionCount.get() >= 2 }
                }
            }
            scope.cancel()
        }

    @Test
    fun failsClosedOnRogueCertificateMismatchWithZeroCommandsSent() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            FakeAndroidTvServer(
                serverIdentity = serverIdentity,
                rogueIdentity = rogueIdentity
            ).use { server ->
                server.useRogueCertificate(true)
                val port = server.startRemoteServer()
                val session =
                    TvRemoteSession(
                        config = testConfig(port = port, autoReconnect = true),
                        scope = scope,
                        backoff = ReconnectBackoff(baseDelayMs = 50L, maxDelayMs = 100L, randomFraction = { 0.1 })
                    )
                session.use {
                    it.start()
                    awaitCondition { it.state.value is RemoteSessionState.PinMismatch }
                    val mismatch = it.state.value as RemoteSessionState.PinMismatch
                    assertEquals(expectedPin.certSha256Hex, mismatch.expectedCertHex)
                    assertEquals(
                        ServerCertificatePin.fromCertificate(rogueIdentity.x509Certificate).certSha256Hex,
                        mismatch.actualCertHex
                    )
                    assertFalse(it.sendKey(TvKeyCodes.HOME))
                    delay(250L)
                    assertEquals(1, server.connectionCount.get())
                    assertTrue(server.receivedConfigures.isEmpty())
                    assertTrue(server.receivedKeys.isEmpty())
                }
            }
            scope.cancel()
        }

    @Test
    fun recoversViaWatchdogWhenServerStopsSendingBytes() =
        runBlocking {
            val clock = AtomicLong(1_000L)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            FakeAndroidTvServer(serverIdentity = serverIdentity).use { server ->
                val port = server.startRemoteServer()
                val config =
                    testConfig(port = port, autoReconnect = true).copy(
                        socketReadTimeoutMs = 200,
                        watchdogTimeoutMs = 500L,
                        watchdogPollIntervalMs = 50L
                    )
                val session =
                    TvRemoteSession(
                        config = config,
                        scope = scope,
                        clockMs = clock::get,
                        backoff = ReconnectBackoff(baseDelayMs = 50L, maxDelayMs = 100L, randomFraction = { 0.5 })
                    )
                session.use {
                    it.start()
                    awaitCondition {
                        it.state.value == RemoteSessionState.Ready &&
                            server.connectionCount.get() == 1 &&
                            isInitialTelemetryLoaded(it.telemetry.value)
                    }

                    server.resetHandshakeLatch()
                    clock.addAndGet(1_000L)

                    assertTrue(server.awaitHandshakeCompleted(timeoutMs = 5_000L))
                    awaitCondition { server.connectionCount.get() >= 2 && it.state.value == RemoteSessionState.Ready }
                }
            }
            scope.cancel()
        }

    @Test
    fun stopsReconnectOnLocalNetworkSecurityException() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val denyingFactory = createDenyingSocketFactory()
            val session =
                TvRemoteSession(
                    config = testConfig(port = 6466),
                    socketFactoryProvider = { denyingFactory },
                    scope = scope
                )
            session.use {
                it.start()
                awaitCondition { it.state.value is RemoteSessionState.Failed }
                val failed = it.state.value as RemoteSessionState.Failed
                assertEquals(ProtocolFailureReason.LOCAL_NETWORK_DENIED, failed.reason)
            }
            scope.cancel()
        }

    @Test
    fun connectOnceReturnsFalseAndResetsStateToDisconnectedOnConnectFailure() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val closedPort = java.net.ServerSocket(0).use { it.localPort }
            val session =
                TvRemoteSession(
                    config = testConfig(port = closedPort, autoReconnect = false),
                    scope = scope
                )
            session.use {
                assertFalse(it.connectOnce())
                assertEquals(RemoteSessionState.Disconnected, it.state.value)
            }
            scope.cancel()
        }

    @Test
    fun normalizesBarePackageNameToMarketLaunchUri() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            FakeAndroidTvServer(serverIdentity = serverIdentity).use { server ->
                val port = server.startRemoteServer()
                TvRemoteSession(config = testConfig(port = port, autoReconnect = false), scope = scope).use { session ->
                    assertTrue(session.connectOnce())
                    assertTrue(session.launchAppLink("com.android.tv.settings"))
                    awaitCondition { server.receivedAppLinks.size == 1 }
                    assertEquals("market://launch?id=com.android.tv.settings", server.receivedAppLinks[0])
                }
            }
            scope.cancel()
        }

    @Test
    fun executesAllOutboundWritesAndDisconnectOffMainCallerThread() =
        runBlocking {
            val simulatedMainThread = Thread.currentThread()
            val mainThreadViolations = AtomicInteger(0)
            val guardedFactory = createMainThreadGuardedSocketFactory(simulatedMainThread, mainThreadViolations)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            FakeAndroidTvServer(serverIdentity = serverIdentity).use { server ->
                val port = server.startRemoteServer()
                val session =
                    TvRemoteSession(
                        config = testConfig(port = port, autoReconnect = false),
                        socketFactoryProvider = { guardedFactory },
                        scope = scope
                    )
                session.use {
                    assertTrue(it.connectOnce())
                    assertEquals(simulatedMainThread, Thread.currentThread())
                    assertTrue(it.sendKey(TvKeyCodes.VOLUME_UP, KeyDirection.SHORT))
                    assertTrue(it.sendKey(TvKeyCodes.DPAD_UP, KeyDirection.START_LONG))
                    assertTrue(it.sendKey(TvKeyCodes.DPAD_UP, KeyDirection.END_LONG))
                    assertTrue(it.launchAppLink("https://www.youtube.com/tv"))
                    assertTrue(it.sendText("hello"))
                    awaitCondition {
                        server.receivedKeys.size == 3 &&
                            server.receivedAppLinks.size == 1 &&
                            server.receivedImeEdits.size == 1
                    }
                    it.disconnect()
                }
                assertEquals(0, mainThreadViolations.get())
            }
            scope.cancel()
        }

    @Test
    fun incrementsImeShowNonceOnRemoteImeShowRequest() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            FakeAndroidTvServer(serverIdentity = serverIdentity).use { server ->
                val port = server.startRemoteServer()
                TvRemoteSession(config = testConfig(port = port, autoReconnect = false), scope = scope).use { session ->
                    assertTrue(session.connectOnce())
                    assertEquals(0L, session.telemetry.value.imeShowNonce)

                    val fieldStatus =
                        RemoteProto.RemoteTextFieldStatus
                            .newBuilder()
                            .setCounterField(9)
                            .build()
                    val showReq =
                        RemoteProto.RemoteImeShowRequest
                            .newBuilder()
                            .setRemoteTextFieldStatus(fieldStatus)
                            .build()
                    val msg =
                        RemoteProto.RemoteMessage
                            .newBuilder()
                            .setRemoteImeShowRequest(showReq)
                            .build()
                    server.sendRemoteMessage(msg)

                    awaitCondition { session.telemetry.value.imeShowNonce == 1L }
                    assertEquals(9, session.telemetry.value.imeFieldCounter)
                }
            }
            scope.cancel()
        }

    private fun createMainThreadGuardedSocketFactory(
        blockedThread: Thread,
        violationCount: AtomicInteger
    ): SocketFactory {
        fun checkNotMainThread(op: String) {
            if (Thread.currentThread() === blockedThread) {
                violationCount.incrementAndGet()
                error("Simulated NetworkOnMainThreadException during $op")
            }
        }

        fun guardedSocket(): Socket =
            object : Socket() {
                override fun connect(
                    endpoint: SocketAddress?,
                    timeout: Int
                ) {
                    checkNotMainThread("connect")
                    super.connect(endpoint, timeout)
                }

                override fun getOutputStream(): OutputStream =
                    object : FilterOutputStream(super.getOutputStream()) {
                        override fun write(b: Int) {
                            checkNotMainThread("write(int)")
                            out.write(b)
                        }

                        override fun write(
                            b: ByteArray,
                            off: Int,
                            len: Int
                        ) {
                            checkNotMainThread("write(byte[])")
                            out.write(b, off, len)
                        }

                        override fun flush() {
                            checkNotMainThread("flush")
                            out.flush()
                        }

                        override fun close() {
                            checkNotMainThread("outputStream.close")
                            out.close()
                        }
                    }

                override fun close() {
                    checkNotMainThread("socket.close")
                    super.close()
                }
            }

        return object : SocketFactory() {
            override fun createSocket(): Socket = guardedSocket()

            override fun createSocket(
                host: String?,
                port: Int
            ): Socket = throw UnsupportedOperationException("Use unbound createSocket()")

            override fun createSocket(
                host: String?,
                port: Int,
                localHost: InetAddress?,
                localPort: Int
            ): Socket = throw UnsupportedOperationException("Use unbound createSocket()")

            override fun createSocket(
                host: InetAddress?,
                port: Int
            ): Socket = throw UnsupportedOperationException("Use unbound createSocket()")

            override fun createSocket(
                address: InetAddress?,
                port: Int,
                localAddress: InetAddress?,
                localPort: Int
            ): Socket = throw UnsupportedOperationException("Use unbound createSocket()")
        }
    }

    private fun isInitialTelemetryLoaded(telemetry: TvTelemetryState): Boolean {
        val volume = telemetry.volume
        return telemetry.isAwake == true && volume != null && volume.level == 25
    }

    private fun sendPingAndImeFromServer(server: FakeAndroidTvServer) {
        val pingBuilder = RemoteProto.RemotePingRequest.newBuilder()
        pingBuilder.val1 = 42
        val pingMsg = RemoteProto.RemoteMessage.newBuilder()
        pingMsg.setRemotePingRequest(pingBuilder.build())
        server.sendRemoteMessage(pingMsg.build())

        val appInfoBuilder = RemoteProto.RemoteAppInfo.newBuilder()
        appInfoBuilder.counter = 7
        appInfoBuilder.appPackage = "com.netflix.ninja"
        val fieldStatusBuilder = RemoteProto.RemoteTextFieldStatus.newBuilder()
        fieldStatusBuilder.counterField = 3
        val imeBuilder = RemoteProto.RemoteImeKeyInject.newBuilder()
        imeBuilder.setAppInfo(appInfoBuilder.build())
        imeBuilder.setTextFieldStatus(fieldStatusBuilder.build())
        val imeMsg = RemoteProto.RemoteMessage.newBuilder()
        imeMsg.setRemoteImeKeyInject(imeBuilder.build())
        server.sendRemoteMessage(imeMsg.build())
    }

    private fun isPingAndImeHandled(
        server: FakeAndroidTvServer,
        telemetry: TvTelemetryState
    ): Boolean =
        server.receivedPingResponses.any { ping -> ping.val1 == 42 } &&
            telemetry.foregroundPackage == "com.netflix.ninja" &&
            telemetry.imeCounter == 7 &&
            telemetry.imeFieldCounter == 3

    private suspend fun dispatchCommandsAndError(
        session: TvRemoteSession,
        server: FakeAndroidTvServer,
        secretUrl: String,
        secretText: String
    ) {
        assertTrue(session.sendKey(TvKeyCodes.HOME, KeyDirection.SHORT))
        assertTrue(session.sendKey(TvKeyCodes.POWER, KeyDirection.START_LONG))
        assertTrue(session.sendKey(TvKeyCodes.POWER, KeyDirection.END_LONG))
        assertTrue(session.sendKey(337, KeyDirection.SHORT))
        assertTrue(session.launchAppLink(secretUrl))
        assertTrue(session.sendText(secretText))

        val launchBuilder = RemoteProto.RemoteAppLinkLaunchRequest.newBuilder()
        launchBuilder.appLink = secretUrl
        val innerMsg = RemoteProto.RemoteMessage.newBuilder().setRemoteAppLinkLaunchRequest(launchBuilder.build())
        val errorBuilder = RemoteProto.RemoteError.newBuilder()
        errorBuilder.value = true
        errorBuilder.setMessage(innerMsg.build())
        val errorMsg = RemoteProto.RemoteMessage.newBuilder()
        errorMsg.setRemoteError(errorBuilder.build())
        server.sendRemoteMessage(errorMsg.build())
    }

    private fun areCommandsAndErrorRecorded(
        server: FakeAndroidTvServer,
        telemetry: TvTelemetryState
    ): Boolean =
        server.receivedKeys.size == 4 &&
            server.receivedAppLinks.size == 1 &&
            server.receivedImeEdits.size == 1 &&
            telemetry.logs.any { log -> log.message.contains("remote_app_link_launch_request") }

    private fun verifyCommandsAndSanitizedLogs(
        server: FakeAndroidTvServer,
        telemetry: TvTelemetryState,
        secretUrl: String,
        secretText: String
    ) {
        assertEquals(337, server.receivedKeys[3].keyCodeValue)
        assertEquals(RemoteProto.RemoteDirection.START_LONG, server.receivedKeys[1].direction)
        assertEquals(RemoteProto.RemoteDirection.END_LONG, server.receivedKeys[2].direction)
        assertEquals(secretUrl, server.receivedAppLinks[0])
        val imeEdit = server.receivedImeEdits[0]
        assertEquals(7, imeEdit.imeCounter)
        assertEquals(3, imeEdit.fieldCounter)
        val editedValue = imeEdit.editInfoList[0].textFieldStatus.value
        assertEquals(secretText, editedValue)

        val combinedLogs = telemetry.logs.joinToString("\n") { log -> log.message }
        assertFalse(combinedLogs.contains("SUPER_SECRET_TOKEN_999"))
        assertFalse(combinedLogs.contains(secretText))
    }

    private fun createDenyingSocketFactory(): SocketFactory =
        object : SocketFactory() {
            override fun createSocket(): Socket = throw SecurityException("Local network denied")

            override fun createSocket(
                host: String?,
                port: Int
            ): Socket = throw SecurityException("Local network denied")

            override fun createSocket(
                host: String?,
                port: Int,
                localHost: InetAddress?,
                localPort: Int
            ): Socket = throw SecurityException("Local network denied")

            override fun createSocket(
                host: InetAddress?,
                port: Int
            ): Socket = throw SecurityException("Local network denied")

            override fun createSocket(
                address: InetAddress?,
                port: Int,
                localAddress: InetAddress?,
                localPort: Int
            ): Socket = throw SecurityException("Local network denied")
        }

    private fun testConfig(
        port: Int,
        autoReconnect: Boolean = true
    ): RemoteSessionConfig =
        RemoteSessionConfig(
            host = "127.0.0.1",
            port = port,
            clientIdentity = clientIdentity,
            expectedServerPin = expectedPin,
            connectTimeoutMs = 3_000,
            socketReadTimeoutMs = 500,
            watchdogTimeoutMs = 5_000L,
            watchdogPollIntervalMs = 100L,
            deviceModel = "Pixel 11 Pro Fold",
            deviceVendor = "Google",
            autoReconnect = autoReconnect
        )

    @Test
    fun entersStandbyOfflineAfterMaxReconnectAttemptsAndWakesOnStart() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val closedPort = java.net.ServerSocket(0).use { it.localPort }
            val config = testConfig(port = closedPort, autoReconnect = true).copy(maxReconnectAttempts = 3)
            val session =
                TvRemoteSession(
                    config = config,
                    scope = scope,
                    backoff = ReconnectBackoff(baseDelayMs = 20L, maxDelayMs = 40L, randomFraction = { 0.0 })
                )
            session.use {
                it.start()
                awaitCondition { it.state.value is RemoteSessionState.StandbyOffline }
                val standby = it.state.value as RemoteSessionState.StandbyOffline
                assertEquals(3, standby.attempts)

                // Now spin up real server and wake via connectOnce(autoLoop = true)
                FakeAndroidTvServer(serverIdentity = serverIdentity).use { server ->
                    val livePort = server.startRemoteServer()
                    val liveSession =
                        TvRemoteSession(
                            config = testConfig(port = livePort, autoReconnect = true).copy(maxReconnectAttempts = 3),
                            scope = scope
                        )
                    liveSession.use { live ->
                        assertTrue(live.connectOnce(autoLoop = true))
                        assertEquals(RemoteSessionState.Ready, live.state.value)
                    }
                }
            }
            scope.cancel()
        }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out waiting for condition after ${timeoutMs}ms")
            }
            delay(20L)
        }
    }
}
