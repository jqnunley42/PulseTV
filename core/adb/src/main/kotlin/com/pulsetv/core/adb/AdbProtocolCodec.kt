package com.pulsetv.core.adb

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** ADB wire command `CNXN` (little-endian ASCII). */
const val CMD_CNXN: Int = 0x4E584E43

/** ADB wire command `AUTH` (little-endian ASCII). */
const val CMD_AUTH: Int = 0x48545541

/** ADB wire command `OPEN` (little-endian ASCII). */
const val CMD_OPEN: Int = 0x4E45504F

/** ADB wire command `OKAY` (little-endian ASCII). */
const val CMD_OKAY: Int = 0x59414B4F

/** ADB wire command `WRTE` (little-endian ASCII). */
const val CMD_WRTE: Int = 0x45545257

/** ADB wire command `CLSE` (little-endian ASCII). */
const val CMD_CLSE: Int = 0x45534C43

/** `AUTH` subtype: server challenge token (20-byte SHA-1 payload). */
const val AUTH_TYPE_TOKEN: Int = 1

/** `AUTH` subtype: client RSA signature over the challenge token. */
const val AUTH_TYPE_SIGNATURE: Int = 2

/** `AUTH` subtype: client Android binary RSA public key (Base64 + comment + NUL). */
const val AUTH_TYPE_RSAPUBLICKEY: Int = 3

/** ADB transport protocol version requiring payload checksums. */
const val PROTOCOL_VERSION: Int = 0x01000000

/** Strict upper bound (256 KiB) for any ADB packet payload. */
const val MAX_ADB_PAYLOAD_BYTES: Int = 262_144

private const val ADB_HEADER_BYTES = 24
private const val UNSIGNED_BYTE_MASK = 0xFF
private const val HEX_RADIX = 16

/**
 * Decoded ADB transport packet.
 *
 * [toString] intentionally omits raw payload contents to avoid leaking auth material or device output.
 */
data class AdbPacket(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdbPacket) return false
        return command == other.command &&
            arg0 == other.arg0 &&
            arg1 == other.arg1 &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = command
        result = 31 * result + arg0
        result = 31 * result + arg1
        result = 31 * result + payload.contentHashCode()
        return result
    }

    override fun toString(): String {
        val hexCommand = command.toUInt().toString(HEX_RADIX)
        return "AdbPacket(command=0x$hexCommand, arg0=$arg0, arg1=$arg1, payloadSize=${payload.size})"
    }
}

/** Exception thrown when an ADB wire packet violates framing, magic, size, or checksum rules. */
class AdbProtocolException(
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * Serializes and writes a single 24-byte little-endian ADB header followed by [payload] to [output], then flushes.
 *
 * @throws AdbProtocolException if [payload] exceeds [MAX_ADB_PAYLOAD_BYTES].
 */
fun writePacket(
    output: OutputStream,
    command: Int,
    arg0: Int,
    arg1: Int,
    payload: ByteArray = ByteArray(0)
) {
    if (payload.size > MAX_ADB_PAYLOAD_BYTES) {
        throw AdbProtocolException("ADB payload size ${payload.size} exceeds max $MAX_ADB_PAYLOAD_BYTES bytes")
    }
    val header =
        ByteBuffer
            .allocate(ADB_HEADER_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command)
            .putInt(arg0)
            .putInt(arg1)
            .putInt(payload.size)
            .putInt(computeAdbChecksum(payload))
            .putInt(command xor -1)
            .array()
    output.write(header)
    if (payload.isNotEmpty()) {
        output.write(payload)
    }
    output.flush()
}

/**
 * Reads and validates a single ADB packet from [input], handling arbitrarily fragmented TCP reads.
 *
 * Header magic and payload size bounds are verified before allocating the payload buffer, and the unsigned byte-sum
 * checksum is verified after reading the full payload.
 *
 * @throws EOFException if [input] reaches EOF cleanly before the first header byte.
 * @throws AdbProtocolException if the packet is truncated, has invalid magic, exceeds [MAX_ADB_PAYLOAD_BYTES],
 *   has negative length, or fails checksum verification.
 */
fun readPacket(input: InputStream): AdbPacket {
    val headerBytes = ByteArray(ADB_HEADER_BYTES)
    readFully(input, headerBytes, eofOnFirstByte = true)
    val header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
    val command = header.int
    val arg0 = header.int
    val arg1 = header.int
    val dataLength = header.int
    val dataCheck = header.int
    val magic = header.int
    requireAdbProtocol(magic == (command xor -1)) {
        "Invalid ADB packet magic for command 0x${command.toUInt().toString(HEX_RADIX)}"
    }
    requireAdbProtocol(dataLength in 0..MAX_ADB_PAYLOAD_BYTES) {
        "ADB payload length $dataLength out of allowed range 0..$MAX_ADB_PAYLOAD_BYTES"
    }
    val payload = if (dataLength == 0) ByteArray(0) else ByteArray(dataLength)
    if (dataLength > 0) {
        readFully(input, payload, eofOnFirstByte = false)
    }
    val actualCheck = computeAdbChecksum(payload)
    requireAdbProtocol(actualCheck == dataCheck) { "ADB packet checksum mismatch" }
    return AdbPacket(command = command, arg0 = arg0, arg1 = arg1, payload = payload)
}

internal inline fun requireAdbProtocol(
    condition: Boolean,
    lazyMessage: () -> String
) {
    if (!condition) {
        throw AdbProtocolException(lazyMessage())
    }
}

internal fun computeAdbChecksum(payload: ByteArray): Int {
    var sum = 0
    for (byte in payload) {
        sum += byte.toInt() and UNSIGNED_BYTE_MASK
    }
    return sum
}

private fun readFully(
    input: InputStream,
    destination: ByteArray,
    eofOnFirstByte: Boolean
) {
    var offset = 0
    while (offset < destination.size) {
        val count = input.read(destination, offset, destination.size - offset)
        if (count < 0) {
            if (eofOnFirstByte && offset == 0) {
                throw EOFException("Unexpected end of stream before ADB packet header")
            }
            throw AdbProtocolException("Truncated ADB packet: read $offset of ${destination.size} bytes")
        }
        offset += count
    }
}
