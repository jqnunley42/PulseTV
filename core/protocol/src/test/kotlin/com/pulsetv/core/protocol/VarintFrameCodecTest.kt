package com.pulsetv.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream

class VarintFrameCodecTest {
    @Test
    fun roundTripVariousSizesIncludingBoundary() {
        val sizes = listOf(0, 1, 127, 128, 16_383, 16_384, MAX_FRAME_BYTES)
        for (size in sizes) {
            val payload = ByteArray(size) { index -> (index * 31).toByte() }
            val output = ByteArrayOutputStream()
            VarintFrameCodec.writeFrame(output, payload)
            val decoded = VarintFrameCodec.readFrame(ByteArrayInputStream(output.toByteArray()))
            assertArrayEquals("Mismatch for size $size", payload, decoded)
        }
    }

    @Test
    fun readsFragmentedOneByteAtATime() {
        val payload = ByteArray(300) { index -> index.toByte() }
        val encoded = VarintFrameCodec.encodeFrame(payload)
        val decoded = VarintFrameCodec.readFrame(OneByteAtATimeInputStream(encoded))
        assertArrayEquals(payload, decoded)
    }

    @Test
    fun readsMultipleFramesSequentially() {
        val first = "hello".toByteArray()
        val second = "android-tv-remote-v2".toByteArray()
        val output = ByteArrayOutputStream()
        VarintFrameCodec.writeFrame(output, first)
        VarintFrameCodec.writeFrame(output, second)

        val input = OneByteAtATimeInputStream(output.toByteArray())
        assertArrayEquals(first, VarintFrameCodec.readFrame(input))
        assertArrayEquals(second, VarintFrameCodec.readFrame(input))
    }

    @Test(expected = ProtocolFrameException::class)
    fun encodeRejectsOversizedPayload() {
        VarintFrameCodec.encodeFrame(ByteArray(MAX_FRAME_BYTES + 1))
    }

    @Test
    fun decodeRejectsOversizedLengthBeforeReadingOrAllocatingPayload() {
        // 262_145 = 0x40001 -> varint [0x81, 0x80, 0x10]
        val headerOnly = byteArrayOf(0x81.toByte(), 0x80.toByte(), 0x10.toByte())
        var readPastHeader = false
        val guardedStream =
            object : InputStream() {
                private var index = 0

                override fun read(): Int {
                    if (index >= headerOnly.size) {
                        readPastHeader = true
                        fail("Codec attempted to read payload bytes for oversized frame")
                    }
                    return headerOnly[index++].toInt() and 0xFF
                }

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int
                ): Int {
                    readPastHeader = true
                    fail("Codec allocated/read payload buffer for oversized frame")
                    return -1
                }
            }

        try {
            VarintFrameCodec.readFrame(guardedStream)
            fail("Expected ProtocolFrameException")
        } catch (expected: ProtocolFrameException) {
            assertFalse(readPastHeader)
        }
    }

    @Test(expected = ProtocolFrameException::class)
    fun decodeRejectsTwoGigabyteVarintWithoutOom() {
        // Int.MAX_VALUE (0x7FFFFFFF) encoded as 5-byte varint.
        val bytes = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x07.toByte())
        VarintFrameCodec.readFrame(ByteArrayInputStream(bytes))
    }

    @Test(expected = ProtocolFrameException::class)
    fun decodeRejectsSixByteVarint() {
        val bytes = byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x01)
        VarintFrameCodec.readFrame(ByteArrayInputStream(bytes))
    }

    @Test(expected = ProtocolFrameException::class)
    fun decodeRejectsNegativeFifthByteHighBit() {
        val bytes = byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x08.toByte())
        VarintFrameCodec.readFrame(ByteArrayInputStream(bytes))
    }

    @Test(expected = ProtocolFrameException::class)
    fun decodeRejectsOverflowFifthByteHighBits() {
        val bytes = byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x10.toByte())
        VarintFrameCodec.readFrame(ByteArrayInputStream(bytes))
    }

    @Test(expected = ProtocolFrameException::class)
    fun decodeRejectsTruncatedVarint() {
        VarintFrameCodec.readFrame(ByteArrayInputStream(byteArrayOf(0x81.toByte())))
    }

    @Test(expected = ProtocolFrameException::class)
    fun decodeRejectsTruncatedPayload() {
        val truncated = byteArrayOf(10, 1, 2, 3, 4)
        VarintFrameCodec.readFrame(ByteArrayInputStream(truncated))
    }

    @Test(expected = EOFException::class)
    fun decodeThrowsEofOnCleanStreamEnd() {
        VarintFrameCodec.readFrame(ByteArrayInputStream(ByteArray(0)))
    }

    private class OneByteAtATimeInputStream(
        private val data: ByteArray
    ) : InputStream() {
        private var offset = 0

        override fun read(): Int {
            if (offset >= data.size) return -1
            return data[offset++].toInt() and 0xFF
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int
        ): Int {
            if (offset >= data.size) return -1
            val next = read()
            if (next < 0) return -1
            b[off] = next.toByte()
            assertEquals(true, len >= 1)
            return 1
        }
    }
}
