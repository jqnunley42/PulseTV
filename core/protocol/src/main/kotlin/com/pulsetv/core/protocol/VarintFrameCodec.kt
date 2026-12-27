package com.pulsetv.core.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Maximum number of bytes allowed in a base-128 varint length prefix for a 31-bit non-negative frame length. */
const val MAX_VARINT_BYTES: Int = 5

/** Maximum permitted protobuf frame payload size (256 KiB). */
const val MAX_FRAME_BYTES: Int = 262_144

private const val VARINT_PAYLOAD_MASK = 0x7F
private const val VARINT_CONTINUATION_BIT = 0x80
private const val VARINT_BITS_PER_BYTE = 7
private const val VARINT_FIFTH_BYTE_SHIFT = 28
private const val VARINT_FIFTH_BYTE_INVALID_BITS = 0x78
private const val BYTE_MASK = 0xFF

/** Thrown when a varint-prefixed protocol frame is malformed, truncated, or exceeds configured bounds. */
class ProtocolFrameException(
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

/** Encodes and decodes base-128 unsigned varint length-prefixed frames for Android TV Remote v2. */
object VarintFrameCodec {
    /** Encodes [payload] prefixed with its unsigned base-128 varint byte length. */
    fun encodeFrame(payload: ByteArray): ByteArray {
        val length = payload.size
        if (length > MAX_FRAME_BYTES) {
            throw ProtocolFrameException("Frame payload length $length exceeds maximum $MAX_FRAME_BYTES bytes")
        }
        val header = encodeVarint(length)
        val frame = ByteArray(header.size + length)
        header.copyInto(frame, destinationOffset = 0)
        payload.copyInto(frame, destinationOffset = header.size)
        return frame
    }

    /** Writes a varint-prefixed frame containing [payload] to [output] and flushes the stream. */
    fun writeFrame(
        output: OutputStream,
        payload: ByteArray
    ) {
        val frame = encodeFrame(payload)
        output.write(frame)
        output.flush()
    }

    /**
     * Reads one complete varint-prefixed frame payload from [input].
     *
     * Handles arbitrarily fragmented stream reads. Throws [EOFException] only on a clean EOF before the
     * first length-prefix byte; throws [ProtocolFrameException] on truncated varints, overflowed varints,
     * frames exceeding [MAX_FRAME_BYTES] (rejected before payload allocation), or truncated payloads.
     */
    fun readFrame(input: InputStream): ByteArray {
        val frameLength = readVarintLength(input)
        if (frameLength > MAX_FRAME_BYTES) {
            throw ProtocolFrameException("Incoming frame length $frameLength exceeds maximum $MAX_FRAME_BYTES bytes")
        }
        val payload = ByteArray(frameLength)
        var offset = 0
        while (offset < frameLength) {
            val read = input.read(payload, offset, frameLength - offset)
            if (read < 0) {
                throw ProtocolFrameException(
                    "Truncated frame payload: expected $frameLength bytes, received $offset bytes"
                )
            }
            offset += read
        }
        return payload
    }

    private fun encodeVarint(value: Int): ByteArray {
        val buffer = ByteArray(MAX_VARINT_BYTES)
        var remaining = value
        var index = 0
        while ((remaining and VARINT_PAYLOAD_MASK.inv()) != 0) {
            buffer[index++] = ((remaining and VARINT_PAYLOAD_MASK) or VARINT_CONTINUATION_BIT).toByte()
            remaining = remaining ushr VARINT_BITS_PER_BYTE
        }
        buffer[index++] = (remaining and VARINT_PAYLOAD_MASK).toByte()
        return buffer.copyOf(index)
    }

    private fun readVarintLength(input: InputStream): Int {
        var result = 0
        var shift = 0
        for (byteIndex in 0 until MAX_VARINT_BYTES) {
            val raw = input.read()
            if (raw < 0) {
                if (byteIndex == 0) {
                    throw EOFException("Clean EOF before varint frame length")
                }
                failFrame("Truncated varint length prefix after $byteIndex byte(s)")
            }
            val value = raw and BYTE_MASK
            if (shift == VARINT_FIFTH_BYTE_SHIFT) {
                validateFifthByte(value)
            }
            result = result or ((value and VARINT_PAYLOAD_MASK) shl shift)
            if ((value and VARINT_CONTINUATION_BIT) == 0) {
                return result
            }
            shift += VARINT_BITS_PER_BYTE
        }
        failFrame("Varint length prefix exceeds $MAX_VARINT_BYTES bytes")
    }

    private fun validateFifthByte(value: Int) {
        if ((value and VARINT_CONTINUATION_BIT) != 0) {
            failFrame("Varint length prefix exceeds $MAX_VARINT_BYTES bytes")
        }
        if ((value and VARINT_FIFTH_BYTE_INVALID_BITS) != 0) {
            failFrame("Invalid high bits in 5th varint length byte")
        }
    }

    private fun failFrame(message: String): Nothing = throw ProtocolFrameException(message)
}
