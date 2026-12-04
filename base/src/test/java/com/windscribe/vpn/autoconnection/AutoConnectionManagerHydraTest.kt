/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.autoconnection

import com.windscribe.vpn.Windscribe
import com.windscribe.vpn.apppreference.PreferencesHelper
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.CONNECTION_MODE_AUTO
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.CONNECTION_MODE_MANUAL
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_IKev2
import com.windscribe.vpn.backend.VPNState
import com.windscribe.vpn.backend.utils.ConnectSource
import com.windscribe.vpn.backend.utils.WindVpnController
import com.windscribe.vpn.commonutils.WindUtilities
import com.windscribe.vpn.hydra.HydraFront
import com.windscribe.vpn.hydra.HydraRoute
import com.windscribe.vpn.state.ConnectionPolicy.SessionEnd
import com.windscribe.vpn.state.NetworkInfoManager
import com.windscribe.vpn.state.VPNConnectionStateManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.UUID

/**
 * The failover walk at a hydra-fronted location: retries stay on the front, and when they run out
 * the walk ends with the hydra error instead of trying another protocol.
 */
class AutoConnectionManagerHydraTest {
    private val route =
        HydraRoute.Through(
            HydraFront("Toronto", "yyz-12-wg.example.com", 12, 443, "203.0.113.5", 51820, "wireguard"),
        )
    private val state = MutableStateFlow(VPNState(VPNState.Status.Disconnected))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val controller = mockk<WindVpnController>(relaxed = true)
    private val preferences = mockk<PreferencesHelper>(relaxed = true)
    private val ui = mockk<Windscribe.ApplicationInterface>(relaxed = true)

    /** Each connect the walk asked for, as "protocol@attempt"; "auto" when the controller picks. */
    private val requested = Collections.synchronizedList(mutableListOf<String>())
    private var fronted = true
    private var failure = VPNState.ErrorType.TimeoutError

    private lateinit var manager: AutoConnectionManager

    @Before
    fun setUp() {
        Windscribe.appContext = mockk(relaxed = true) { every { applicationInterface } returns ui }
        mockkObject(WindUtilities)
        every { WindUtilities.isOnline() } returns true
        every { preferences.connectionMode } returns CONNECTION_MODE_AUTO
        coEvery { controller.connect(any(), any(), any(), any(), any(), any()) } answers {
            requested += "${thirdArg<ProtocolInformation?>()?.protocol ?: "auto"}@${arg<Int>(3)}"
            state.value =
                VPNState(
                    VPNState.Status.Disconnected,
                    error = VPNState.Error(failure),
                    connectionId = secondArg<UUID>(),
                )
        }
        every { controller.hydraRouteOf(any()) } answers { if (fronted) route else null }
        val stateManager = mockk<VPNConnectionStateManager>(relaxed = true)
        every { stateManager.state } returns state
        val networkInfoManager = mockk<NetworkInfoManager>(relaxed = true)
        every { networkInfoManager.networkInfo } returns MutableStateFlow(null)
        manager =
            AutoConnectionManager(
                scope,
                { stateManager },
                { controller },
                networkInfoManager,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                preferences,
                { mockk(relaxed = true) },
            )
        manager.reset()
    }

    @After
    fun tearDown() {
        scope.cancel()
        unmockkObject(WindUtilities)
    }

    private fun connect() =
        runBlocking {
            // Every ending of the walk cancels its own continuation.
            runCatching { manager.connectInForeground(ConnectSource.User) }
        }

    /** Opens the protocol change dialog and picks [protocol] in it. */
    private fun changeProtocolTo(protocol: String) {
        every { ui.launchFragment(any(), FragmentType.ConnectionChange, any(), any()) } answers {
            thirdArg<AutoConnectionModeCallback>().onProtocolSelect(protocol(protocol))
            true
        }
        runBlocking { runCatching { manager.changeProtocolInForeground(ConnectSource.User) } }
    }

    private fun protocol(name: String) = ProtocolInformation(name, "443", name, ProtocolConnectionStatus.Disconnected)

    /** The session the change would replace is already up, and must survive the refusal. */
    @Test
    fun `a protocol the front cannot carry never reaches a connect`() {
        coEvery { controller.refusedByHydra(any(), any()) } returns true
        state.value = VPNState(VPNState.Status.Connected)

        changeProtocolTo(PROTO_IKev2)

        assertTrue("attempted: $requested", requested.isEmpty())
        assertEquals(VPNState.Status.Connected, state.value.status)
    }

    /**
     * The watcher's own connect lands mid-walk and stamps its attempt. The walk was waiting on an
     * id nothing will publish again, so it has to stand down rather than wait forever.
     */
    @Test(timeout = 10_000)
    fun `a walk superseded by another connect stands down`() {
        coEvery { controller.connect(any(), any(), any(), any(), any(), any()) } answers {
            requested += "${thirdArg<ProtocolInformation?>()?.protocol ?: "auto"}@${arg<Int>(3)}"
            state.value = VPNState(VPNState.Status.Connecting, connectionId = UUID.randomUUID())
        }

        connect()

        assertEquals(listOf("auto@0"), requested)
        assertTrue(!manager.isFailoverActive)
    }

    @Test
    fun `a connect the settings rule out is refused before one starts`() {
        coEvery { controller.refusedByHydra(null, false) } returns true

        connect()

        assertTrue("attempted: $requested", requested.isEmpty())
    }

    @Test
    fun `exhausted retries through the front end with the hydra error and no other protocol`() {
        connect()

        assertEquals(listOf("auto@0", "auto@1"), requested)
        verify { controller.giveUpOnHydra(route) }
        verify { controller.endSession(SessionEnd.ConnectFailed) }
        assertTrue(!manager.isFailoverActive)
    }

    @Test
    fun `manual mode through the front ends the same way without offering auto mode`() {
        every { preferences.connectionMode } returns CONNECTION_MODE_MANUAL

        connect()

        assertEquals(listOf("auto@0"), requested)
        verify { controller.giveUpOnHydra(route) }
        verify(exactly = 0) { ui.launchFragment(any(), FragmentType.ManualModeFailed, any(), any()) }
    }

    @Test
    fun `a refused connect ends the walk without the unreachable error`() {
        every { controller.hydraRouteOf(any()) } returns HydraRoute.NeedsWireGuard(route.entry)
        failure = VPNState.ErrorType.ConnectRefused

        connect()

        assertEquals(listOf("auto@0"), requested)
        verify(exactly = 0) { controller.giveUpOnHydra(any()) }
        verify { controller.endSession(SessionEnd.ConnectRefused) }
        verify(exactly = 0) { controller.endSession(SessionEnd.ConnectFailed) }
    }

    @Test
    fun `a location no front names still fails over to other protocols`() {
        fronted = false

        connect()

        assertEquals(listOf("auto@0", "auto@1"), requested.take(2))
        assertTrue("walked on to other protocols: $requested", requested.drop(2).any { !it.startsWith("auto") })
        verify(exactly = 0) { controller.giveUpOnHydra(any()) }
    }
}
