package com.pulsetv.app

import com.pulsetv.app.coordinator.PairingController
import com.pulsetv.app.coordinator.PairingUiState
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.network.WifiTransportMonitor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Field
import java.security.GeneralSecurityException

@OptIn(ExperimentalCoroutinesApi::class)
class PairingControllerTest {
    @Test
    fun identityProviderFailureTransitionsToFailedWithoutUncaughtException() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = TestScope(dispatcher)
            val state = MutableStateFlow<PairingUiState>(PairingUiState.Idle)
            val monitor = createStubWifiMonitor()
            val controller =
                PairingController(
                    wifiTransportMonitor = monitor,
                    scope = scope,
                    allowVpnProvider = { true },
                    clientIdentityProvider = {
                        throw GeneralSecurityException("simulated provider failure")
                    },
                    currentState = { state.value },
                    onStateChange = { next -> state.value = next },
                    onPaired = { error("Should never pair on identity failure") },
                    ioDispatcher = dispatcher
                )

            controller.startPairing(host = "192.168.50.18", displayName = "TCL QM7", macAddress = null)
            advanceUntilIdle()

            assertTrue(
                "Expected PairingUiState.Failed, got ${state.value}",
                state.value is PairingUiState.Failed
            )
            monitor.close()
        }

    @Test
    fun illegalStateInIdentityProviderTransitionsToFailedWithoutUncaughtException() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = TestScope(dispatcher)
            val state = MutableStateFlow<PairingUiState>(PairingUiState.Idle)
            val monitor = createStubWifiMonitor()
            val controller =
                PairingController(
                    wifiTransportMonitor = monitor,
                    scope = scope,
                    allowVpnProvider = { true },
                    clientIdentityProvider = {
                        throw IllegalStateException("simulated keystore state failure")
                    },
                    currentState = { state.value },
                    onStateChange = { next -> state.value = next },
                    onPaired = { error("Should never pair on identity failure") },
                    ioDispatcher = dispatcher
                )

            controller.startPairing(host = "192.168.50.101", displayName = "Second TV", macAddress = null)
            advanceUntilIdle()

            assertTrue(
                "Expected PairingUiState.Failed, got ${state.value}",
                state.value is PairingUiState.Failed
            )
            monitor.close()
        }

    private fun createStubWifiMonitor(): WifiTransportMonitor {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field: Field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val monitor = allocateInstance.invoke(unsafe, WifiTransportMonitor::class.java) as WifiTransportMonitor
        // Supply minimal initialized fields so selectSocketFactory(true) returns SocketFactory.getDefault()
        // and close() is a no-op without needing Android framework Context/ConnectivityManager.
        val stateField = WifiTransportMonitor::class.java.getDeclaredField("_routeState")
        stateField.isAccessible = true
        stateField.set(monitor, MutableStateFlow<NetworkRouteState>(NetworkRouteState.CellularOnly))
        val closedField = WifiTransportMonitor::class.java.getDeclaredField("closed")
        closedField.isAccessible = true
        closedField.setBoolean(monitor, true)
        val lockField = WifiTransportMonitor::class.java.getDeclaredField("lock")
        lockField.isAccessible = true
        lockField.set(monitor, Any())
        return monitor
    }
}
