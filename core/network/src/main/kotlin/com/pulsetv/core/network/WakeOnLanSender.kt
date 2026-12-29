package com.pulsetv.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress

/** Builder and parser for standard 102-byte Wake-on-LAN magic packets. */
object WakeOnLanPacket {
    /** Exact size of a Wake-on-LAN magic packet: 6 header bytes plus 16 MAC repetitions. */
    const val MAGIC_PACKET_SIZE: Int = 102

    private const val HEADER_FF_COUNT: Int = 6
    private const val MAC_BYTE_COUNT: Int = 6
    private const val MAC_REPETITIONS: Int = 16
    private const val HEX_RADIX: Int = 16
    private const val BROADCAST_BYTE: Byte = 0xFF.toByte()

    private val MAC_COLON_REGEX = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
    private val MAC_DASH_REGEX = Regex("^([0-9A-Fa-f]{2}-){5}[0-9A-Fa-f]{2}$")

    /**
     * Parses a colon-separated (`AA:BB:CC:DD:EE:FF`) or dash-separated (`AA-BB-CC-DD-EE-FF`)
     * MAC address into 6 raw bytes. Mixed separators and malformed input throw [IllegalArgumentException].
     */
    fun parseMacAddress(mac: String): ByteArray {
        val trimmed = mac.trim()
        val separator =
            when {
                MAC_COLON_REGEX.matches(trimmed) -> ":"
                MAC_DASH_REGEX.matches(trimmed) -> "-"
                else -> throw IllegalArgumentException("Invalid MAC address format")
            }
        return trimmed
            .split(separator)
            .map { octet -> octet.toInt(HEX_RADIX).toByte() }
            .toByteArray()
    }

    /** Constructs a 102-byte magic packet from a 6-byte [macBytes] array. */
    fun buildMagicPacket(macBytes: ByteArray): ByteArray {
        require(macBytes.size == MAC_BYTE_COUNT) {
            "MAC address must be $MAC_BYTE_COUNT bytes, got ${macBytes.size}"
        }
        val packet = ByteArray(MAGIC_PACKET_SIZE)
        for (i in 0 until HEADER_FF_COUNT) {
            packet[i] = BROADCAST_BYTE
        }
        for (repeat in 0 until MAC_REPETITIONS) {
            val offset = HEADER_FF_COUNT + repeat * MAC_BYTE_COUNT
            macBytes.copyInto(packet, destinationOffset = offset)
        }
        return packet
    }
}

/** Transmits Wake-on-LAN UDP magic packets to limited and directed subnet broadcast addresses. */
open class WakeOnLanSender(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val socketBinder: (DatagramSocket) -> Unit = {}
) {
    /**
     * Sends magic packets for [macAddress] to `255.255.255.255` and optional [subnetBroadcast]
     * across each port in [ports] (defaults to `7` and `9`).
     */
    open suspend fun sendMagicPacket(
        macAddress: String,
        subnetBroadcast: Inet4Address? = null,
        ports: List<Int> = DEFAULT_PORTS
    ): Result<Unit> =
        withContext(ioDispatcher) {
            try {
                val macBytes = WakeOnLanPacket.parseMacAddress(macAddress)
                val payload = WakeOnLanPacket.buildMagicPacket(macBytes)
                require(ports.isNotEmpty() && ports.all { it in MIN_PORT..MAX_PORT }) {
                    "Ports must be non-empty and within $MIN_PORT..$MAX_PORT"
                }
                val targets = buildTargetAddresses(subnetBroadcast)
                DatagramSocket().use { socket ->
                    socketBinder(socket)
                    socket.broadcast = true
                    targets.forEach { target ->
                        ports.forEach { port ->
                            val datagram = DatagramPacket(payload, payload.size, target, port)
                            socket.send(datagram)
                        }
                    }
                }
                Result.success(Unit)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: IllegalArgumentException) {
                Result.failure(ex)
            } catch (ex: SecurityException) {
                Result.failure(ex)
            } catch (ex: IOException) {
                Result.failure(ex)
            }
        }

    private fun buildTargetAddresses(subnetBroadcast: Inet4Address?): List<InetAddress> {
        val limited = InetAddress.getByName(LIMITED_BROADCAST_IP)
        return if (subnetBroadcast != null && subnetBroadcast.hostAddress != LIMITED_BROADCAST_IP) {
            listOf(limited, subnetBroadcast)
        } else {
            listOf(limited)
        }
    }

    companion object {
        val DEFAULT_PORTS: List<Int> = listOf(7, 9)
        private const val LIMITED_BROADCAST_IP: String = "255.255.255.255"
        private const val MIN_PORT: Int = 1
        private const val MAX_PORT: Int = 65535
    }
}
