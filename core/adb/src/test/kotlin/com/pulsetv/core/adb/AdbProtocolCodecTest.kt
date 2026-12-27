package com.pulsetv.core.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AdbProtocolCodecTest {
    @Test
    fun roundTripsPacketWithUnsignedBytePayloadAndSafeToString() {
        val payload = byteArrayOf(0x00, 0x01, 0x7F, 0x80.toByte(), 0xFE.toByte(), 0xFF.toByte())
        val buffer = ByteArrayOutputStream()
        writePacket(buffer, CMD_WRTE, arg0 = 7, arg1 = 42, payload = payload)
        val bytes = buffer.toByteArray()
        assertEquals(24 + payload.size, bytes.size)

        val decoded = readPacket(ByteArrayInputStream(bytes))
        assertEquals(CMD_WRTE, decoded.command)
        assertEquals(7, decoded.arg0)
        assertEquals(42, decoded.arg1)
        assertArrayEquals(payload, decoded.payload)

        val secretPayload = "super-secret-auth-token".toByteArray(Charsets.UTF_8)
        val secretPacket = AdbPacket(CMD_AUTH, AUTH_TYPE_TOKEN, 0, secretPayload)
        assertFalse(secretPacket.toString().contains("super-secret"))
        assertEquals(secretPacket, secretPacket.copy(payload = secretPayload.copyOf()))
        assertEquals(secretPacket.hashCode(), secretPacket.copy(payload = secretPayload.copyOf()).hashCode())
    }

    @Test
    fun readsPacketOneByteAtATime() {
        val payload = "shell:pm list packages -3\u0000".toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        writePacket(output, CMD_OPEN, arg0 = 3, arg1 = 0, payload = payload)
        val stream = OneByteInputStream(output.toByteArray())

        val packet = readPacket(stream)
        assertEquals(CMD_OPEN, packet.command)
        assertEquals(3, packet.arg0)
        assertEquals(0, packet.arg1)
        assertArrayEquals(payload, packet.payload)
    }

    @Test
    fun rejectsInvalidMagic() {
        val bytes = buildRawHeader(CMD_CNXN, 0, 0, length = 0, checksum = 0, magic = 0x0000_0001)
        assertThrows(AdbProtocolException::class.java) {
            readPacket(ByteArrayInputStream(bytes))
        }
    }

    @Test
    fun rejectsBadChecksum() {
        val payload = "hello".toByteArray(Charsets.UTF_8)
        val badHeader =
            buildRawHeader(
                command = CMD_WRTE,
                arg0 = 1,
                arg1 = 2,
                length = payload.size,
                checksum = computeAdbChecksum(payload) + 1,
                magic = CMD_WRTE xor -1
            )
        assertThrows(AdbProtocolException::class.java) {
            readPacket(ByteArrayInputStream(badHeader + payload))
        }
    }

    @Test
    fun rejectsOversizedPayloadBeforeReadingBody() {
        val header =
            buildRawHeader(
                command = CMD_WRTE,
                arg0 = 1,
                arg1 = 2,
                length = MAX_ADB_PAYLOAD_BYTES + 1,
                checksum = 0,
                magic = CMD_WRTE xor -1
            )
        val guardStream = FailAfterHeaderInputStream(header)
        assertThrows(AdbProtocolException::class.java) {
            readPacket(guardStream)
        }
        assertEquals(24, guardStream.bytesRead)
    }

    @Test
    fun rejectsIntMaxAndNegativePayloadLengthsBeforeReadingBody() {
        for (badLength in listOf(-1, -100, Int.MIN_VALUE, Int.MAX_VALUE)) {
            val header =
                buildRawHeader(
                    command = CMD_CNXN,
                    arg0 = 0,
                    arg1 = 0,
                    length = badLength,
                    checksum = 0,
                    magic = CMD_CNXN xor -1
                )
            val guardStream = FailAfterHeaderInputStream(header)
            assertThrows("Expected rejection for length $badLength", AdbProtocolException::class.java) {
                readPacket(guardStream)
            }
            assertEquals(24, guardStream.bytesRead)
        }
    }

    @Test
    fun handlesCleanEofAndTruncatedReads() {
        assertThrows(EOFException::class.java) {
            readPacket(ByteArrayInputStream(ByteArray(0)))
        }
        assertThrows(AdbProtocolException::class.java) {
            readPacket(ByteArrayInputStream(ByteArray(12)))
        }
        val header = buildRawHeader(CMD_WRTE, 1, 2, length = 10, checksum = 0, magic = CMD_WRTE xor -1)
        assertThrows(AdbProtocolException::class.java) {
            readPacket(ByteArrayInputStream(header + ByteArray(4)))
        }
    }

    @Test
    fun writePacketRejectsOversizedPayload() {
        val oversized = ByteArray(MAX_ADB_PAYLOAD_BYTES + 1)
        assertThrows(AdbProtocolException::class.java) {
            writePacket(ByteArrayOutputStream(), CMD_WRTE, 1, 2, oversized)
        }
    }

    private fun buildRawHeader(
        command: Int,
        arg0: Int,
        arg1: Int,
        length: Int,
        checksum: Int,
        magic: Int
    ): ByteArray =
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

    private class OneByteInputStream(
        private val bytes: ByteArray
    ) : InputStream() {
        private var position = 0

        override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int
        ): Int {
            if (position >= bytes.size) return -1
            b[off] = bytes[position++]
            return 1
        }
    }

    private class FailAfterHeaderInputStream(
        private val header: ByteArray
    ) : InputStream() {
        var bytesRead: Int = 0
            private set

        override fun read(): Int {
            if (bytesRead >= header.size) {
                throw AssertionError("Attempted to read payload bytes before validating header length")
            }
            return header[bytesRead++].toInt() and 0xFF
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int
        ): Int {
            if (bytesRead >= header.size) {
                throw AssertionError("Attempted to read payload bytes before validating header length")
            }
            val available = minOf(len, header.size - bytesRead)
            header.copyInto(b, destinationOffset = off, startIndex = bytesRead, endIndex = bytesRead + available)
            bytesRead += available
            return available
        }
    }
}
