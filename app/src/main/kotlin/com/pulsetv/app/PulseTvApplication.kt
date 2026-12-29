package com.pulsetv.app

import android.app.Application
import android.content.Context
import android.util.Log
import com.pulsetv.app.coordinator.TvRemoteCoordinator
import com.pulsetv.app.coordinator.WidgetStateSynchronizer
import com.pulsetv.app.widget.PulseTvWidgetSynchronizer
import com.pulsetv.core.data.PulseTvDataContainer
import com.pulsetv.core.network.SmartWakeCoordinator
import com.pulsetv.core.network.TvDiscoveryManager
import com.pulsetv.core.network.WakeOnLanSender
import com.pulsetv.core.network.WifiTransportMonitor
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Application entrypoint wiring data vault, Wi-Fi monitor, discovery, Wake-on-LAN,
 * and the singleton [TvRemoteCoordinator] without any foreground service.
 */
class PulseTvApplication : Application() {
    private val exceptionHandler =
        CoroutineExceptionHandler { _, throwable ->
            Log.e("PulseTV", "Unhandled background error: ${throwable.javaClass.simpleName}")
        }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    lateinit var dataContainer: PulseTvDataContainer
        private set

    lateinit var wifiTransportMonitor: WifiTransportMonitor
        private set

    lateinit var discoveryManager: TvDiscoveryManager
        private set

    lateinit var wolSender: WakeOnLanSender
        private set

    lateinit var smartWakeCoordinator: SmartWakeCoordinator
        private set

    lateinit var coordinator: TvRemoteCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        dataContainer = PulseTvDataContainer.create(this)
        wifiTransportMonitor = WifiTransportMonitor(this, appScope)
        discoveryManager = TvDiscoveryManager(this)
        wolSender = WakeOnLanSender(socketBinder = wifiTransportMonitor::bindDatagramSocket)
        smartWakeCoordinator =
            SmartWakeCoordinator(
                wolSender = wolSender,
                tcpProbe = { host, port, timeoutMs ->
                    val allowVpn = coordinator.state.value.preferences.allowVpnCustomRoute
                    val socketFactory =
                        wifiTransportMonitor.selectSocketFactory(allowVpn)
                            ?: return@SmartWakeCoordinator false
                    discoveryManager.probeDirect(
                        host = host,
                        port = port,
                        socketFactory = socketFactory,
                        timeoutMs = timeoutMs,
                        onLocalNetworkDenied = wifiTransportMonitor::reportLocalNetworkDenied
                    )
                }
            )
        coordinator =
            TvRemoteCoordinator(
                dataContainer = dataContainer,
                wifiTransportMonitor = wifiTransportMonitor,
                discoveryManager = discoveryManager,
                wolSender = wolSender,
                smartWakeCoordinator = smartWakeCoordinator,
                scope = appScope
            )
        PulseTvWidgetSynchronizer.register(this)
    }

    /** Registers the Glance widget synchronizer for reactive snapshot updates. */
    fun setWidgetSynchronizer(sync: WidgetStateSynchronizer) {
        coordinator.setWidgetSynchronizer(sync)
    }

    companion object {
        /** Returns the [PulseTvApplication] singleton from any Android [Context]. */
        fun from(context: Context): PulseTvApplication = context.applicationContext as PulseTvApplication
    }
}
