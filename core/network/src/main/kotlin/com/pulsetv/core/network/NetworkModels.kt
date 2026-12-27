package com.pulsetv.core.network

import android.system.ErrnoException
import android.system.OsConstants
import java.net.Inet4Address
import javax.net.SocketFactory

/** Current network routing posture relevant to reaching a local or VPN-routed Android TV. */
sealed interface NetworkRouteState {
    /** Active Wi-Fi network with explicit [SocketFactory] binding and optional IPv4 metadata. */
    data class WifiAvailable(
        val networkId: Long,
        val socketFactory: SocketFactory,
        val localIpv4: Inet4Address?,
        val subnetBroadcast: Inet4Address?
    ) : NetworkRouteState

    /** VPN or custom tunnel route available (for example Tailscale or WireGuard). */
    data class VpnOrCustomAvailable(
        val networkId: Long,
        val socketFactory: SocketFactory
    ) : NetworkRouteState

    /** Only cellular transport is currently active. */
    data object CellularOnly : NetworkRouteState

    /** No usable network transport is active. */
    data object Offline : NetworkRouteState

    /** OS denied local network access (for example `SecurityException` or `EACCES`/`EPERM`). */
    data class LocalNetworkRestricted(
        val detail: String
    ) : NetworkRouteState
}

/** Coalesced network roaming or topology transition emitted by [WifiTransportMonitor]. */
data class RoamingEvent(
    val reason: String,
    val route: NetworkRouteState,
    val timestampMs: Long
)

private const val MAX_CAUSE_CHAIN_DEPTH: Int = 16

/**
 * Returns `true` if [throwable] or any bounded cause indicates the OS denied local network access.
 */
fun isLocalNetworkPermissionError(throwable: Throwable): Boolean {
    var current: Throwable? = throwable
    var depth = 0
    while (current != null && depth < MAX_CAUSE_CHAIN_DEPTH) {
        if (current is SecurityException) return true
        if (current is ErrnoException && isPermissionErrno(current.errno)) return true
        current = current.cause
        depth++
    }
    return false
}

private fun isPermissionErrno(errno: Int): Boolean = errno == OsConstants.EACCES || errno == OsConstants.EPERM
