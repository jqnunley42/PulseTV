package com.pulsetv.core.adb

import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher

private const val FAKE_RSA_STRUCT_BYTES = 524
private const val FAKE_MODULUS_BYTES = 256
private const val FAKE_TOKEN_BYTES = 20
private const val FAKE_MODULUS_WORDS = 64
private const val FAKE_KEY_BITS = 2048
private const val FAKE_UINT32_BITS = 32
private const val FAKE_MAX_WRTE_CHUNK = 1024
private const val FAKE_STREAM_REMOTE_BASE = 100

private val FAKE_SHA1_DIGEST_INFO_PREFIX =
    byteArrayOf(
        0x30,
        0x21,
        0x30,
        0x09,
        0x06,
        0x05,
        0x2B,
        0x0E,
        0x03,
        0x02,
        0x1A,
        0x05,
        0x00,
        0x04,
        0x14
    )

/** Fault injection modes for [FakeAdbServer]. */
enum class FakeAdbFaultMode {
    NONE,
    CORRUPTED_MAGIC,
    BAD_CHECKSUM,
    OVERSIZED_PAYLOAD,
    OVERSIZED_STREAM_RESPONSE
}

/**
 * In-process TCP fake simulating Android `adbd` for unit and security tests.
 *
 * Uses an ephemeral loopback port (`ServerSocket(0)`) and verifies real RSA-2048 `AUTH` signatures using
 * `RSA/ECB/PKCS1Padding` with the SHA-1 `DigestInfo` prefix.
 */
class FakeAdbServer(
    initialTrustedKeys: Collection<RSAPublicKey> = emptyList(),
    var autoAcceptOfferedPublicKey: Boolean = true,
    var fragmentBytesOneByOne: Boolean = false,
    var faultMode: FakeAdbFaultMode = FakeAdbFaultMode.NONE,
    var banner: String = "device::ro.product.name=pulsetv;ro.product.model=FakeTV",
    var packagesOutput: String = DEFAULT_PACKAGES_OUTPUT,
    var dumpsysWindowOutput: String = DEFAULT_DUMPSYS_OUTPUT
) : Closeable {
    private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private val running = AtomicBoolean(true)
    private val shutdownLatch = CountDownLatch(1)
    private val activeSockets = CopyOnWriteArrayList<Socket>()
    private val handlerThreads = CopyOnWriteArrayList<Thread>()
    private val nextRemoteId = AtomicInteger(FAKE_STREAM_REMOTE_BASE)
    private val trustedKeyMap =
        mutableMapOf<BigInteger, RSAPublicKey>().apply {
            initialTrustedKeys.forEach { put(it.modulus, it) }
        }
    private val trustedLock = Any()
    private val random = SecureRandom()

    val port: Int get() = serverSocket.localPort
    val recordedServices: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    val receivedPublicKeys: CopyOnWriteArrayList<ByteArray> = CopyOnWriteArrayList()
    val signatureVerifiedCount: AtomicInteger = AtomicInteger(0)
    val publicKeyOfferedCount: AtomicInteger = AtomicInteger(0)
    val rebootRequested: AtomicBoolean = AtomicBoolean(false)

    private val acceptThread =
        Thread(::acceptLoop, "fake-adb-accept").apply {
            isDaemon = true
            start()
        }

    fun trustKey(publicKey: RSAPublicKey) {
        synchronized(trustedLock) {
            trustedKeyMap[publicKey.modulus] = publicKey
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        shutdownLatch.countDown()
        closeQuietly(serverSocket)
        activeSockets.forEach(::closeQuietly)
        acceptThread.join(JOIN_TIMEOUT_MS)
        handlerThreads.forEach { thread -> thread.join(JOIN_TIMEOUT_MS) }
    }

    private fun acceptLoop() {
        while (running.get()) {
            val client = acceptNextClient()
            if (client != null) {
                activeSockets.add(client)
                val thread =
                    Thread({ handleClient(client) }, "fake-adb-client").apply {
                        isDaemon = true
                        start()
                    }
                handlerThreads.add(thread)
            }
        }
    }

    @Suppress("SwallowedException")
    private fun acceptNextClient(): Socket? =
        try {
            serverSocket.accept()
        } catch (ignored: IOException) {
            null
        }

    @Suppress("SwallowedException")
    private fun handleClient(client: Socket) {
        try {
            client.tcpNoDelay = true
            val input = client.getInputStream()
            val rawOutput = client.getOutputStream()
            val output = if (fragmentBytesOneByOne) FragmentingOutputStream(rawOutput) else rawOutput
            if (!completeHandshake(input, output)) return
            serveStreams(input, output)
        } catch (ignored: EOFException) {
            // Normal client disconnect.
        } catch (ignored: IOException) {
            // Expected during test teardown or fault injection.
        } finally {
            activeSockets.remove(client)
            closeQuietly(client)
        }
    }

    private fun completeHandshake(
        input: InputStream,
        output: OutputStream
    ): Boolean {
        if (!awaitValidCnxnAndCheckFault(input, output)) return false
        val token = ByteArray(FAKE_TOKEN_BYTES).also(random::nextBytes)
        writePacket(output, CMD_AUTH, AUTH_TYPE_TOKEN, 0, token)
        val sigPacket = readPacket(input)
        if (sigPacket.command != CMD_AUTH || sigPacket.arg0 != AUTH_TYPE_SIGNATURE) return false
        return if (verifySignatureAgainstTrustedKeys(token, sigPacket.payload)) {
            signatureVerifiedCount.incrementAndGet()
            sendServerCnxn(output)
            true
        } else {
            handleUntrustedPublicKey(input, output, token)
        }
    }

    private fun awaitValidCnxnAndCheckFault(
        input: InputStream,
        output: OutputStream
    ): Boolean {
        val cnxn = readPacket(input)
        return cnxn.command == CMD_CNXN && !sendHandshakeFaultIfConfigured(output)
    }

    private fun handleUntrustedPublicKey(
        input: InputStream,
        output: OutputStream,
        token: ByteArray
    ): Boolean {
        writePacket(output, CMD_AUTH, AUTH_TYPE_TOKEN, 0, token)
        val pubKeyPacket = readPacket(input)
        if (pubKeyPacket.command != CMD_AUTH || pubKeyPacket.arg0 != AUTH_TYPE_RSAPUBLICKEY) return false
        publicKeyOfferedCount.incrementAndGet()
        receivedPublicKeys.add(pubKeyPacket.payload.copyOf())
        val offeredKey = decodeAndroidPublicKey(pubKeyPacket.payload)
        return if (autoAcceptOfferedPublicKey) {
            trustKey(offeredKey)
            sendServerCnxn(output)
            true
        } else {
            // Hold open without CNXN so the client times out into AuthorizationRequired.
            shutdownLatch.await(UNACCEPTED_HOLD_MS, TimeUnit.MILLISECONDS)
            false
        }
    }

    private fun sendHandshakeFaultIfConfigured(output: OutputStream): Boolean =
        when (faultMode) {
            FakeAdbFaultMode.CORRUPTED_MAGIC -> {
                writeRawHeader(output, CMD_CNXN, PROTOCOL_VERSION, MAX_ADB_PAYLOAD_BYTES, 0, 0, 0x1234)
                true
            }

            FakeAdbFaultMode.BAD_CHECKSUM -> {
                val payload = banner.toByteArray(Charsets.UTF_8)
                writeRawHeader(
                    output,
                    CMD_CNXN,
                    PROTOCOL_VERSION,
                    MAX_ADB_PAYLOAD_BYTES,
                    payload.size,
                    computeAdbChecksum(payload) + 1,
                    CMD_CNXN xor -1
                )
                output.write(payload)
                output.flush()
                true
            }

            FakeAdbFaultMode.OVERSIZED_PAYLOAD -> {
                writeRawHeader(
                    output,
                    CMD_CNXN,
                    PROTOCOL_VERSION,
                    MAX_ADB_PAYLOAD_BYTES,
                    MAX_ADB_PAYLOAD_BYTES + 1,
                    0,
                    CMD_CNXN xor -1
                )
                true
            }

            else -> false
        }

    private fun serveStreams(
        input: InputStream,
        output: OutputStream
    ) {
        while (running.get()) {
            val packet = readPacket(input)
            if (packet.command == CMD_OPEN) {
                handleOpenPacket(packet, input, output)
            }
        }
    }

    private fun handleOpenPacket(
        packet: AdbPacket,
        input: InputStream,
        output: OutputStream
    ) {
        val localId = packet.arg0
        val remoteId = nextRemoteId.getAndIncrement()
        val service = packet.payload.toString(Charsets.UTF_8).trimEnd('\u0000')
        recordedServices.add(service)
        writePacket(output, CMD_OKAY, remoteId, localId)
        when {
            service == "reboot:" -> {
                rebootRequested.set(true)
                awaitCloseAck(input)
            }

            faultMode == FakeAdbFaultMode.OVERSIZED_STREAM_RESPONSE -> {
                val chunk = ByteArray(MAX_ADB_PAYLOAD_BYTES)
                writePacket(output, CMD_WRTE, remoteId, localId, chunk)
                readPacket(input)
                writePacket(output, CMD_WRTE, remoteId, localId, ByteArray(1))
            }

            else -> {
                val responseBytes = buildServiceResponse(service)
                if (responseBytes.isNotEmpty()) {
                    sendChunkedOutput(input, output, remoteId, localId, responseBytes)
                }
                writePacket(output, CMD_CLSE, remoteId, localId)
                awaitCloseAck(input)
            }
        }
    }

    private fun sendChunkedOutput(
        input: InputStream,
        output: OutputStream,
        remoteId: Int,
        localId: Int,
        responseBytes: ByteArray
    ) {
        var offset = 0
        while (offset < responseBytes.size) {
            val end = minOf(offset + FAKE_MAX_WRTE_CHUNK, responseBytes.size)
            writePacket(output, CMD_WRTE, remoteId, localId, responseBytes.copyOfRange(offset, end))
            readPacket(input)
            offset = end
        }
    }

    private fun awaitCloseAck(input: InputStream) {
        val ack = readPacket(input)
        if (ack.command != CMD_CLSE) {
            throw IOException("Expected CLSE ack, got 0x${ack.command.toUInt().toString(16)}")
        }
    }

    private fun buildServiceResponse(service: String): ByteArray =
        when {
            service == "shell:pm list packages -3" -> packagesOutput.toByteArray(Charsets.UTF_8)
            service == "shell:dumpsys window" -> dumpsysWindowOutput.toByteArray(Charsets.UTF_8)
            service.startsWith("shell:monkey ") -> "Events injected: 1\n".toByteArray(Charsets.UTF_8)
            else -> ByteArray(0)
        }

    private fun sendServerCnxn(output: OutputStream) {
        val bannerBytes = "$banner\u0000".toByteArray(Charsets.UTF_8)
        writePacket(output, CMD_CNXN, PROTOCOL_VERSION, MAX_ADB_PAYLOAD_BYTES, bannerBytes)
    }

    private fun verifySignatureAgainstTrustedKeys(
        token: ByteArray,
        signature: ByteArray
    ): Boolean {
        val expected = FAKE_SHA1_DIGEST_INFO_PREFIX + token
        val keys = synchronized(trustedLock) { trustedKeyMap.values.toList() }
        for (key in keys) {
            val recovered = decryptSignature(key, signature) ?: continue
            if (recovered.contentEquals(expected)) {
                return true
            }
        }
        return false
    }

    @Suppress("SwallowedException")
    private fun decryptSignature(
        publicKey: RSAPublicKey,
        signature: ByteArray
    ): ByteArray? =
        try {
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.DECRYPT_MODE, publicKey)
            cipher.doFinal(signature)
        } catch (ignored: GeneralSecurityException) {
            null
        }

    private fun writeRawHeader(
        output: OutputStream,
        command: Int,
        arg0: Int,
        arg1: Int,
        length: Int,
        checksum: Int,
        magic: Int
    ) {
        val header =
            ByteBuffer
                .allocate(24)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(command)
                .putInt(arg0)
                .putInt(arg1)
                .putInt(length)
                .putInt(checksum)
                .putInt(magic)
                .array()
        output.write(header)
        output.flush()
    }

    @Suppress("SwallowedException")
    private fun closeQuietly(closeable: Closeable) {
        try {
            closeable.close()
        } catch (ignored: IOException) {
            // Test server cleanup.
        }
    }

    private class FragmentingOutputStream(
        private val delegate: OutputStream
    ) : OutputStream() {
        override fun write(b: Int) {
            delegate.write(b)
            delegate.flush()
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int
        ) {
            for (index in off until off + len) {
                delegate.write(b[index].toInt())
                delegate.flush()
            }
        }

        override fun flush() {
            delegate.flush()
        }
    }

    companion object {
        private const val JOIN_TIMEOUT_MS = 1_500L
        private const val UNACCEPTED_HOLD_MS = 2_000L
        private const val DEFAULT_PACKAGES_OUTPUT =
            "package:com.google.android.youtube.tv\r\n" +
                "package:com.netflix.ninja\n" +
                "package:com.netflix.ninja\n" +
                "package:bad;rm -rf /\n" +
                "ignored line\n"
        private const val DEFAULT_DUMPSYS_OUTPUT =
            "  mCurrentFocus=Window{a1b2c3d u0 com.netflix.ninja/com.netflix.ninja.MainActivity}\n"

        /** Decodes Android's Base64 + comment + NUL `RSAPublicKey` payload and checks its binary invariants. */
        fun decodeAndroidPublicKey(payload: ByteArray): RSAPublicKey {
            val text = payload.toString(Charsets.UTF_8)
            require(text.endsWith('\u0000')) { "Android public key must end with NUL byte" }
            val trimmed = text.removeSuffix("\u0000")
            val base64Part = trimmed.substringBefore(' ')
            val struct = Base64.getDecoder().decode(base64Part)
            require(struct.size == FAKE_RSA_STRUCT_BYTES) {
                "Expected $FAKE_RSA_STRUCT_BYTES-byte Android RSAPublicKey struct, got ${struct.size}"
            }
            val buffer = ByteBuffer.wrap(struct).order(ByteOrder.LITTLE_ENDIAN)
            val lenWords = buffer.int
            require(lenWords == FAKE_MODULUS_WORDS) { "Unexpected modulus word count: $lenWords" }
            val n0inv = BigInteger.valueOf(buffer.int.toLong() and 0xFFFF_FFFFL)
            val modulusLe = ByteArray(FAKE_MODULUS_BYTES).also(buffer::get)
            val rrLe = ByteArray(FAKE_MODULUS_BYTES).also(buffer::get)
            val exponent = BigInteger.valueOf(buffer.int.toLong() and 0xFFFF_FFFFL)
            val modulus = BigInteger(1, modulusLe.reversedArray())
            val rr = BigInteger(1, rrLe.reversedArray())
            val r32 = BigInteger.ONE.shiftLeft(FAKE_UINT32_BITS)
            require(modulus.multiply(n0inv).mod(r32) == r32.subtract(BigInteger.ONE)) {
                "n0inv does not satisfy modulus * n0inv == -1 mod 2^32"
            }
            require(rr == BigInteger.ONE.shiftLeft(FAKE_KEY_BITS * 2).mod(modulus)) {
                "rr does not equal 2^4096 mod modulus"
            }
            val spec = RSAPublicKeySpec(modulus, exponent)
            return KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
        }
    }
}
