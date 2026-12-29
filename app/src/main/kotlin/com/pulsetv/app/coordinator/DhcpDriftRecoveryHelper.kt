package com.pulsetv.app.coordinator

import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.network.DiscoveredTv
import com.pulsetv.core.network.DiscoveryResult
import com.pulsetv.core.network.TvDiscoveryManager
import com.pulsetv.core.protocol.ClientIdentity
import com.pulsetv.core.protocol.DEFAULT_REMOTE_PORT
import com.pulsetv.core.protocol.ServerCertificatePin
import com.pulsetv.core.protocol.TofuPinnedTrustManager
import com.pulsetv.core.protocol.TvTlsContextFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

/**
 * Automatically recovers when a paired TV (without a `staticIpOverride`) receives a new DHCP lease IP
 * on the home router.
 *
 * Security Invariant: NEVER trusts an unverified mDNS service name or IP. Every candidate endpoint
 * discovered via mDNS MUST complete a TLS handshake verified in constant time against the paired
 * profile's [TofuPinnedTrustManager] (`pinnedCertSha256Hex`) before `cachedIp` is updated.
 */
internal class DhcpDriftRecoveryHelper(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val discoverCandidates: suspend () -> List<DiscoveredTv>,
    private val verifyPinnedHost: suspend (
        host: String,
        profile: PairedTvProfile,
        identity: ClientIdentity
    ) -> Boolean
) {
    private val recoveryMutex = Mutex()
    private val lastAttemptMs = AtomicLong(0L)

    /**
     * Runs a bounded mDNS scan and TOFU-pinned TLS probe if [profile] has no static IP override and
     * cooldown has elapsed. Returns the verified new IP address when found, or `null` otherwise.
     */
    suspend fun findVerifiedDriftedIp(
        profile: PairedTvProfile,
        clientIdentity: ClientIdentity
    ): String? =
        withContext(ioDispatcher) {
            if (!profile.staticIpOverride.isNullOrBlank()) return@withContext null
            val now = clockMs()
            val last = lastAttemptMs.get()
            if (last != 0L && now - last < RECOVERY_COOLDOWN_MS) return@withContext null
            if (!recoveryMutex.tryLock()) return@withContext null
            try {
                lastAttemptMs.set(clockMs())
                val candidates =
                    discoverCandidates()
                        .map { it.host.trim() }
                        .filter { it.isNotEmpty() && it != profile.cachedIp }
                        .distinct()
                candidates.firstOrNull { candidateHost ->
                    verifyPinnedHost(candidateHost, profile, clientIdentity)
                }
            } finally {
                recoveryMutex.unlock()
            }
        }

    companion object {
        const val RECOVERY_COOLDOWN_MS: Long = 45_000L
        private const val MDNS_DRIFT_SCAN_TIMEOUT_MS: Long = 3_500L
        private const val PIN_PROBE_TIMEOUT_MS: Int = 1_500

        fun create(
            discoveryManager: TvDiscoveryManager,
            socketFactoryProvider: () -> SocketFactory?,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            clockMs: () -> Long = System::currentTimeMillis
        ): DhcpDriftRecoveryHelper =
            DhcpDriftRecoveryHelper(
                ioDispatcher = ioDispatcher,
                clockMs = clockMs,
                discoverCandidates = {
                    when (val res = discoveryManager.discoverViaMdns(MDNS_DRIFT_SCAN_TIMEOUT_MS)) {
                        is DiscoveryResult.Found -> res.devices
                        else -> emptyList()
                    }
                },
                verifyPinnedHost = { host, profile, identity ->
                    probeWithPinnedTls(
                        host = host,
                        profile = profile,
                        identity = identity,
                        socketFactory = socketFactoryProvider()
                    )
                }
            )

        private fun probeWithPinnedTls(
            host: String,
            profile: PairedTvProfile,
            identity: ClientIdentity,
            socketFactory: SocketFactory?
        ): Boolean {
            if (socketFactory == null) return false
            return try {
                val expectedPin =
                    ServerCertificatePin.fromHex(
                        certSha256Hex = profile.pinnedCertSha256Hex,
                        spkiSha256Hex = profile.pinnedSpkiSha256Hex
                    )
                val trustManager = TofuPinnedTrustManager(expectedPin)
                val sslContext = TvTlsContextFactory.createSslContext(identity, trustManager)
                TvTlsContextFactory
                    .connectSslSocket(
                        socketFactory = socketFactory,
                        host = host,
                        port = DEFAULT_REMOTE_PORT,
                        sslContext = sslContext,
                        connectTimeoutMs = PIN_PROBE_TIMEOUT_MS,
                        readTimeoutMs = PIN_PROBE_TIMEOUT_MS
                    ).use {
                        true
                    }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ignored: GeneralSecurityException) {
                false
            } catch (ignored: IOException) {
                false
            } catch (ignored: IllegalArgumentException) {
                false
            }
        }
    }
}
