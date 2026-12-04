/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.backend.utils

import com.windscribe.vpn.R
import com.windscribe.vpn.Windscribe
import com.windscribe.vpn.apppreference.PreferencesHelper
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.CONNECTION_MODE_AUTO
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.CONNECTION_MODE_MANUAL
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_IKev2
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_STEALTH
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_TCP
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_UDP
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_WIRE_GUARD
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_WS_TUNNEL
import com.windscribe.vpn.autoconnection.AutoConnectionManager
import com.windscribe.vpn.autoconnection.ProtocolConnectionStatus
import com.windscribe.vpn.autoconnection.ProtocolInformation
import com.windscribe.vpn.backend.VPNState
import com.windscribe.vpn.backend.VpnBackendHolder
import com.windscribe.vpn.backend.tunnel.VpnServiceGate
import com.windscribe.vpn.backend.tunnel.WindscribeVpnService
import com.windscribe.vpn.commonutils.ThreadSafeList
import com.windscribe.vpn.commonutils.WindUtilities
import com.windscribe.vpn.hydra.HydraEntry
import com.windscribe.vpn.hydra.HydraProfile
import com.windscribe.vpn.hydra.HydraRoute
import com.windscribe.vpn.hydra.HydraStaticIp
import com.windscribe.vpn.hydra.wireGuardPeerEndpoint
import com.windscribe.vpn.localdatabase.LocalDbInterface
import com.windscribe.vpn.repository.AdvanceParameterRepository
import com.windscribe.vpn.repository.HydraProfileRepository
import com.windscribe.vpn.repository.LocationRepository
import com.windscribe.vpn.serverlist.entity.Datacenter
import com.windscribe.vpn.serverlist.entity.DatacenterAndLocation
import com.windscribe.vpn.serverlist.entity.Favourite
import com.windscribe.vpn.serverlist.entity.NodeStatic
import com.windscribe.vpn.serverlist.entity.Server
import com.windscribe.vpn.serverlist.entity.StaticRegion
import com.windscribe.vpn.state.ConnectionPolicy
import com.windscribe.vpn.state.VPNConnectionStateManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** Which address, node and protocol a connect gets, and what it refuses, once a hydra profile is loaded. */
class WindVpnControllerHydraTest {
    private val profile =
        """
        {"version":2,"kind":"windscribe.hydra.profile","fronts":[{
          "datacenter":"yyz-7-wg.example.com","datacenter_id":7,"exit_port":443,
          "entry_ip":"203.0.113.5","entry_port":51820}]}
        """.trimIndent()

    private fun protocol(name: String) = ProtocolInformation(name, "443", name, ProtocolConnectionStatus.Disconnected)

    private lateinit var preferences: PreferencesHelper
    private lateinit var profileCreator: VPNProfileCreator
    private lateinit var vpnBackendHolder: VpnBackendHolder
    private lateinit var vpnStateManager: VPNConnectionStateManager
    private lateinit var locationRepository: LocationRepository
    private lateinit var advanceParameterRepository: AdvanceParameterRepository
    private lateinit var autoConnectionManager: AutoConnectionManager
    private lateinit var localDb: LocalDbInterface
    private lateinit var service: WindscribeVpnService
    private lateinit var serviceGate: VpnServiceGate

    /** How each session ended, as reported to the service. */
    private val ends = mutableListOf<ConnectionPolicy.SessionEnd>()

    /** Every profile built, as "protocol host", in order. */
    private val built = mutableListOf<String>()
    private val wireGuardFronts = mutableListOf<HydraEntry?>()

    /** The WireGuard peer endpoint and server key of every WireGuard profile built, in order. */
    private val dialed = mutableListOf<String>()
    private val serverKeys = mutableListOf<String>()
    private val launched = mutableListOf<String>()
    private val errors = mutableListOf<Triple<Int, Int, String>>()

    /** Weight puts the random pick on the first node, so only a preference or a retry can move it. */
    private val nodes =
        listOf(
            server(id = 56, hostname = "ca-056.example", weight = 1),
            server(id = 57, hostname = "ca-057.example", weight = 0),
        )

    @Before
    fun setUp() {
        preferences = mockk(relaxed = true)
        profileCreator = mockk(relaxed = true)
        vpnBackendHolder = mockk(relaxed = true)
        vpnStateManager = mockk(relaxed = true)
        locationRepository = mockk(relaxed = true)
        advanceParameterRepository = mockk(relaxed = true)
        autoConnectionManager = mockk(relaxed = true)
        localDb = mockk(relaxed = true)
        service = mockk(relaxed = true)
        serviceGate = mockk(relaxed = true)
        every { serviceGate.current } returns service
        every { service.endSession(any(), any(), any()) } answers { ends += firstArg<ConnectionPolicy.SessionEnd>() }
        Windscribe.appContext = mockk(relaxed = true)
        mockkObject(WindUtilities)
        every { WindUtilities.getSourceTypeBlocking() } returns SelectedLocationType.CityLocation

        val datacenter =
            Datacenter().apply {
                id = 7
                nodeName = "Toronto"
                nickName = "The 6"
                coordinates = "43.65,-79.38"
            }
        every { preferences.selectedCity } returns 7
        every { preferences.hydraProfileJson } returns profile
        every { preferences.connectionMode } returns CONNECTION_MODE_AUTO
        every { vpnBackendHolder.activeBackend } returns null
        val state = MutableStateFlow(VPNState(VPNState.Status.Disconnected))
        every { vpnStateManager.state } returns state
        every { vpnStateManager.setState(any(), any()) } answers { state.value = firstArg() }
        every { advanceParameterRepository.getForceNode() } returns null
        every { autoConnectionManager.listOfProtocols } returns ThreadSafeList()
        every { localDb.getDatacenterAndLocation(7) } returns
            DatacenterAndLocation().apply {
                this.datacenter = datacenter
                location = null
            }
        coEvery { localDb.getServersByDatacenter(7) } returns nodes
        coEvery { localDb.getFavouritesAsync() } returns emptyList()
        coEvery { locationRepository.updateLocation() } returns 7
        coEvery { profileCreator.createVpnProfileFromWireGuardProfile(any(), any(), any(), any()) } answers {
            built += "$PROTO_WIRE_GUARD ${secondArg<VPNParameters>().hostName}"
            wireGuardFronts += arg<HydraEntry?>(3)
            dialed += wireGuardPeerEndpoint(arg(3), secondArg<VPNParameters>().stealthIp, thirdArg<ProtocolInformation>().port)
            serverKeys += secondArg<VPNParameters>().publicKey
            "Toronto - The 6"
        }
        every { profileCreator.createIkEV2Profile(any(), any(), any()) } answers {
            built += "$PROTO_IKev2 ${secondArg<VPNParameters>().hostName}"
            "Toronto - The 6"
        }
        every { profileCreator.createOpenVpnProfile(any(), any(), any()) } answers {
            built += "${thirdArg<ProtocolInformation>().protocol} ${secondArg<VPNParameters>().hostName}"
            "Toronto - The 6"
        }
    }

    @After
    fun tearDown() {
        unmockkObject(WindUtilities)
    }

    private fun server(
        id: Int,
        hostname: String,
        weight: Int,
    ): Server =
        Server(
            id = id,
            hostname = hostname,
            ip = "192.0.2.$id",
            ip2 = "198.51.100.$id",
            ip3 = "203.0.113.$id",
            datacenterId = 7,
            weight = weight,
            health = 10,
            forceDisconnect = 0,
        )

    private fun TestScope.controller(): WindVpnController =
        object : WindVpnController(
            this,
            preferences,
            profileCreator,
            vpnStateManager,
            vpnBackendHolder,
            locationRepository,
            mockk(relaxed = true),
            mockk { every { get() } returns advanceParameterRepository },
            autoConnectionManager,
            mockk(relaxed = true),
            localDb,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk { every { get() } returns mockk(relaxed = true) },
            serviceGate,
            mockk(relaxed = true),
            HydraProfileRepository(preferences),
        ) {
            override suspend fun launchVPNService(
                protocolInformation: ProtocolInformation,
                connectionId: UUID,
            ) {
                launched += protocolInformation.protocol
            }

            override fun showHydraError(
                title: Int,
                message: Int,
                argument: String,
            ) {
                errors += Triple(title, message, argument)
            }
        }

    private fun appPicks(name: String) {
        val protocols = ThreadSafeList<ProtocolInformation>()
        protocols.add(protocol(name))
        every { autoConnectionManager.listOfProtocols } returns protocols
    }

    private fun assertAllThroughTheEntry() {
        assertTrue("fronts: $wireGuardFronts", wireGuardFronts.isNotEmpty())
        assertTrue("fronts: $wireGuardFronts", wireGuardFronts.all { it?.entryEndpoint == "203.0.113.5:51820" })
    }

    @Test
    fun `a WireGuard connect to a fronted datacenter dials its entry on the node the app picks`() =
        runTest {
            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))

            assertEquals(listOf("$PROTO_WIRE_GUARD ca-056.example"), built)
            assertEquals("yyz-7-wg.example.com", wireGuardFronts.single()?.target)
            assertAllThroughTheEntry()
        }

    @Test
    fun `the front matches by the datacenter's WireGuard hostname whichever node the app picks`() =
        runTest {
            // A pinned favourite, then the forced node from advanced parameters, both away from the random pick.
            coEvery { localDb.getFavouritesAsync() } returns listOf(Favourite(7, null, "ca-057.example"))
            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))
            coEvery { localDb.getFavouritesAsync() } returns emptyList()
            every { advanceParameterRepository.getForceNode() } returns "ca-057"
            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))

            assertEquals(List(2) { "$PROTO_WIRE_GUARD ca-057.example" }, built)
            assertAllThroughTheEntry()
        }

    @Test
    fun `two nodes in the fronted datacenter are both dialled through the entry`() =
        runTest {
            coEvery { localDb.getServersByDatacenter(7) } returns nodes.map { it.copy(weight = 1) }
            val controller = controller()

            controller.connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))
            controller.connect(ConnectSource.App, protocolInformation = protocol(PROTO_WIRE_GUARD), attempt = 1)

            assertEquals(
                setOf("$PROTO_WIRE_GUARD ca-056.example", "$PROTO_WIRE_GUARD ca-057.example"),
                built.toSet(),
            )
            assertEquals(2, wireGuardFronts.size)
            assertAllThroughTheEntry()
        }

    /** What failover and every automatic connect ask for: retries, other protocols, other nodes. */
    @Test
    fun `no attempt at a fronted datacenter reaches another protocol or address`() =
        runTest {
            coEvery { localDb.getServersByDatacenter(7) } returns nodes.map { it.copy(weight = 1) }
            val controller = controller()
            val attempts =
                listOf(PROTO_WIRE_GUARD to 0, PROTO_WIRE_GUARD to 1, PROTO_IKev2 to 0, PROTO_UDP to 0) +
                    listOf(PROTO_TCP to 0, PROTO_STEALTH to 0, PROTO_WS_TUNNEL to 1)

            for ((name, attempt) in attempts) {
                controller.connect(ConnectSource.App, protocolInformation = protocol(name), attempt = attempt)
            }

            assertTrue("built: $built", built.size == attempts.size && built.all { it.startsWith("$PROTO_WIRE_GUARD ") })
            assertEquals(attempts.size, wireGuardFronts.size)
            assertAllThroughTheEntry()
            assertEquals(List(attempts.size) { PROTO_WIRE_GUARD }, launched)
            assertTrue(errors.isEmpty())
        }

    @Test
    fun `a node being drained is skipped as usual and the next is reached through the front`() =
        runTest {
            coEvery { localDb.getServersByDatacenter(7) } returns listOf(nodes[0].copy(forceDisconnect = 1), nodes[1])

            controller().connect(ConnectSource.App, protocolInformation = protocol(PROTO_WIRE_GUARD))

            assertEquals(listOf("$PROTO_WIRE_GUARD ca-057.example"), built)
            assertAllThroughTheEntry()
        }

    @Test
    fun `a network rule's protocol in manual mode still goes through the front`() =
        runTest {
            every { preferences.connectionMode } returns CONNECTION_MODE_MANUAL
            every { preferences.savedProtocol } returns PROTO_WIRE_GUARD

            controller().connect(ConnectSource.App, protocolInformation = protocol(PROTO_IKev2))

            assertEquals(listOf("$PROTO_WIRE_GUARD ca-056.example"), built)
            assertAllThroughTheEntry()
        }

    @Test
    fun `manual mode on another protocol is refused with the WireGuard error`() =
        runTest {
            every { preferences.connectionMode } returns CONNECTION_MODE_MANUAL
            every { preferences.savedProtocol } returns PROTO_IKev2
            val connectionId = UUID.randomUUID()
            val controller = controller()

            controller.connect(ConnectSource.User, connectionId, protocol(PROTO_IKev2))

            assertTrue(built.isEmpty())
            assertTrue(launched.isEmpty())
            assertEquals(
                listOf(Triple(R.string.hydra_needs_wireguard_title, R.string.hydra_needs_wireguard_message, "Toronto The 6")),
                errors,
            )
            assertTrue(controller.hydraRouteOf(connectionId) is HydraRoute.NeedsWireGuard)
            assertEquals(listOf(ConnectionPolicy.SessionEnd.ConnectRefused), ends)
        }

    /** Asked before a connect starts, so a handover never takes a live session for a refusal. */
    @Test
    fun `a protocol the front cannot carry is refused before any connect`() =
        runTest {
            val controller = controller()

            assertTrue(controller.refusedByHydra(protocol(PROTO_IKev2), protocolChosenByUser = true))

            assertTrue(built.isEmpty())
            assertTrue(launched.isEmpty())
            assertTrue(ends.isEmpty())
            assertEquals(
                listOf(Triple(R.string.hydra_needs_wireguard_title, R.string.hydra_needs_wireguard_message, "Toronto The 6")),
                errors,
            )
        }

    @Test
    fun `nothing is refused before a connect the front can carry`() =
        runTest {
            val controller = controller()

            assertFalse(controller.refusedByHydra(protocol(PROTO_WIRE_GUARD), protocolChosenByUser = true))
            assertFalse(controller.refusedByHydra(protocol(PROTO_IKev2), protocolChosenByUser = false))
            assertTrue(errors.isEmpty())
        }

    /** With no protocol stated the app picks, and only manual mode makes that pick the user's own. */
    @Test
    fun `the protocol the app would pick decides when none is stated`() =
        runTest {
            val controller = controller()
            every { preferences.savedProtocol } returns PROTO_IKev2
            appPicks(PROTO_IKev2)

            assertFalse(controller.refusedByHydra(null, protocolChosenByUser = false))
            every { preferences.connectionMode } returns CONNECTION_MODE_MANUAL
            assertTrue(controller.refusedByHydra(null, protocolChosenByUser = false))
            // A network rule's protocol outranks the saved one, and is the app's pick again.
            appPicks(PROTO_WIRE_GUARD)
            assertFalse(controller.refusedByHydra(null, protocolChosenByUser = false))

            assertTrue(errors.size == 1)
        }

    @Test
    fun `nothing is refused at a datacenter no front names`() =
        runTest {
            every { preferences.hydraProfileJson } returns null

            assertFalse(controller().refusedByHydra(protocol(PROTO_IKev2), protocolChosenByUser = true))
            assertTrue(errors.isEmpty())
        }

    @Test
    fun `a protocol picked by hand in auto mode is refused the same way`() =
        runTest {
            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_UDP), protocolChosenByUser = true)

            assertTrue(built.isEmpty())
            assertEquals(R.string.hydra_needs_wireguard_title, errors.single().first)
        }

    @Test
    fun `a failed connect through the front with nothing to retry it reports the hydra server`() =
        runTest {
            val connectionId = UUID.randomUUID()
            val controller = controller()
            controller.connect(ConnectSource.App, connectionId, protocol(PROTO_WIRE_GUARD))

            controller.onConnectFailed(UUID.randomUUID())
            assertTrue(errors.isEmpty())
            controller.onConnectFailed(connectionId)

            assertEquals(
                listOf(Triple(R.string.hydra_unreachable_title, R.string.hydra_unreachable_message, "203.0.113.5:51820")),
                errors,
            )
        }

    @Test
    fun `a datacenter no front names still moves to another node and keeps its protocol`() =
        runTest {
            every { preferences.hydraProfileJson } returns profile.replace("\"datacenter_id\":7", "\"datacenter_id\":14")
            coEvery { localDb.getServersByDatacenter(7) } returns nodes.map { it.copy(weight = 1) }
            val controller = controller()

            controller.connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))
            controller.connect(ConnectSource.App, protocolInformation = protocol(PROTO_WIRE_GUARD), attempt = 1)
            controller.connect(ConnectSource.App, protocolInformation = protocol(PROTO_IKev2))

            val (first, retry, ikev2) = built
            assertTrue(first.startsWith(PROTO_WIRE_GUARD) && retry.startsWith(PROTO_WIRE_GUARD))
            assertTrue("the retry moved node", first != retry)
            assertTrue(ikev2.startsWith(PROTO_IKev2))
            assertEquals(listOf(PROTO_WIRE_GUARD, PROTO_WIRE_GUARD, PROTO_IKev2), launched)
            assertTrue(wireGuardFronts.all { it == null })
        }

    @Test
    fun `a profile that no longer validates connects as usual`() =
        runTest {
            every { preferences.hydraProfileJson } returns profile.replace("51820", "0")

            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))

            assertEquals(listOf("$PROTO_WIRE_GUARD ca-056.example"), built)
            assertNull(wireGuardFronts.single())
        }

    @Test
    fun `an import that fronts the connected location reconnects through failover`() =
        runTest {
            vpnStateManager.state.let { (it as MutableStateFlow).value = VPNState(VPNState.Status.Connected) }
            val front = HydraProfile.parse(profile)

            controller().onHydraProfileChanged(null, front)

            coVerify(exactly = 1) { autoConnectionManager.connectInForeground(ConnectSource.SessionRefresh) }
        }

    @Test
    fun `removing the profile while connected through the front reconnects`() =
        runTest {
            vpnStateManager.state.let { (it as MutableStateFlow).value = VPNState(VPNState.Status.Connected) }

            controller().onHydraProfileChanged(HydraProfile.parse(profile), null)

            coVerify(exactly = 1) { autoConnectionManager.connectInForeground(ConnectSource.SessionRefresh) }
        }

    @Test
    fun `a profile change that leaves the connected location alone, or a disconnected app, does not reconnect`() =
        runTest {
            val other = HydraProfile.parse(profile.replace("\"datacenter_id\":7", "\"datacenter_id\":14"))
            val controller = controller()

            controller.onHydraProfileChanged(null, HydraProfile.parse(profile))
            vpnStateManager.state.let { (it as MutableStateFlow).value = VPNState(VPNState.Status.Connected) }
            controller.onHydraProfileChanged(null, other)
            controller.onHydraProfileChanged(HydraProfile.parse(profile), HydraProfile.parse(profile))

            coVerify(exactly = 0) { autoConnectionManager.connectInForeground(any()) }
        }

    @Test
    fun `the hydra entry is logged redacted and shown in full`() {
        val front = HydraProfile.parse(profile).frontFor(7)!!

        assertEquals("203.0.113.***:51820", front.redactedEntryEndpoint)
        assertEquals("203.0.113.5:51820", front.entryEndpoint)
    }

    /** Fronts datacenter 7 and maps the static IP whose WireGuard server is 198.51.100.70. */
    private val staticIpProfile =
        """
        {"version":3,"kind":"windscribe.hydra.profile","fronts":[{
          "datacenter":"yyz-7-wg.example.com","datacenter_id":7,"exit_port":443,
          "entry_ip":"203.0.113.5","entry_port":51820}],"static_ips":[{
          "server":"198.51.100.70","exit_port":443,"entry_ip":"203.0.113.5","entry_port":8443}]}
        """.trimIndent()

    /** Selects the user's static IP 7, whose WireGuard server is [server]; its `wgIp` differs, so a match on it would show. */
    private fun selectStaticIp(server: String = "198.51.100.70") {
        every { WindUtilities.getSourceTypeBlocking() } returns SelectedLocationType.StaticIp
        every { preferences.hydraProfileJson } returns staticIpProfile
        coEvery { localDb.getStaticRegionByIDAsync(7) } returns
            StaticRegion().apply {
                id = 7
                cityName = "Toronto"
                staticIp = "198.51.100.20"
                wgPubKey = "static-ip-key"
                wgIp = "192.0.2.99"
                nodeStatic = NodeStatic(hostname = "ca-static-1.example", ip = "192.0.2.70", ip2 = "198.51.100.71", ip3 = server)
            }
    }

    @Test
    fun `a WireGuard connect to a mapped static IP dials its entry with the static IP's own key`() =
        runTest {
            selectStaticIp()

            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))

            assertEquals(listOf("$PROTO_WIRE_GUARD ca-static-1.example"), built)
            assertEquals(listOf(HydraStaticIp("198.51.100.70", 443, "203.0.113.5", 8443)), wireGuardFronts)
            assertEquals(listOf("203.0.113.5:8443"), dialed)
            assertEquals(listOf("static-ip-key"), serverKeys)
            assertEquals(listOf(PROTO_WIRE_GUARD), launched)
        }

    @Test
    fun `a static IP entry applies on the address the app dials for the static IP and on no other`() =
        runTest {
            selectStaticIp()
            val controller = controller()
            for (other in listOf("192.0.2.99", "192.0.2.70", "198.51.100.71")) {
                every { preferences.hydraProfileJson } returns staticIpProfile.replace("198.51.100.70", other)
                controller.connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))
            }
            every { preferences.hydraProfileJson } returns staticIpProfile
            controller.connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))

            assertEquals(List(3) { "198.51.100.70:443" } + "203.0.113.5:8443", dialed)
            assertEquals(listOf(null, null, null, HydraStaticIp("198.51.100.70", 443, "203.0.113.5", 8443)), wireGuardFronts)
        }

    /** What auto-connect asks: no protocol stated, and manual mode makes the app's pick the user's own. */
    @Test
    fun `manual mode on another protocol at a mapped static IP is refused, as at a fronted location`() =
        runTest {
            selectStaticIp()
            every { preferences.connectionMode } returns CONNECTION_MODE_MANUAL
            every { preferences.savedProtocol } returns PROTO_IKev2
            appPicks(PROTO_IKev2)
            val connectionId = UUID.randomUUID()
            val controller = controller()

            assertTrue(controller.refusedByHydra(null, protocolChosenByUser = false))
            controller.connect(ConnectSource.App, connectionId, protocol(PROTO_IKev2))

            assertTrue(built.isEmpty())
            assertTrue(launched.isEmpty())
            val needsWireGuard =
                Triple(R.string.hydra_needs_wireguard_title, R.string.hydra_needs_wireguard_message, "Toronto 198.51.100.20")
            assertEquals(listOf(needsWireGuard, needsWireGuard), errors)
            assertTrue(controller.hydraRouteOf(connectionId) is HydraRoute.NeedsWireGuard)
            assertEquals(listOf(ConnectionPolicy.SessionEnd.ConnectRefused), ends)
        }

    @Test
    fun `a static IP the profile does not map connects directly, with any protocol`() =
        runTest {
            selectStaticIp(server = "198.51.100.99")
            val controller = controller()

            controller.connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))
            controller.connect(ConnectSource.User, protocolInformation = protocol(PROTO_IKev2), protocolChosenByUser = true)

            assertEquals(listOf("$PROTO_WIRE_GUARD ca-static-1.example", "$PROTO_IKev2 ca-static-1.example"), built)
            assertEquals(listOf("198.51.100.99:443"), dialed)
            assertNull(wireGuardFronts.single())
            assertEquals(listOf(PROTO_WIRE_GUARD, PROTO_IKev2), launched)
            assertFalse(controller.refusedByHydra(protocol(PROTO_IKev2), protocolChosenByUser = true))
            assertTrue(errors.isEmpty())
        }

    @Test
    fun `no attempt at a mapped static IP reaches another protocol or address`() =
        runTest {
            selectStaticIp()
            val controller = controller()
            val attempts = listOf(PROTO_WIRE_GUARD to 0, PROTO_WIRE_GUARD to 1, PROTO_IKev2 to 0, PROTO_UDP to 0, PROTO_STEALTH to 0)

            for ((name, attempt) in attempts) {
                controller.connect(ConnectSource.App, protocolInformation = protocol(name), attempt = attempt)
            }

            assertEquals(List(attempts.size) { "$PROTO_WIRE_GUARD ca-static-1.example" }, built)
            assertEquals(List(attempts.size) { "203.0.113.5:8443" }, dialed)
            assertEquals(List(attempts.size) { PROTO_WIRE_GUARD }, launched)
            assertTrue(errors.isEmpty())
        }

    @Test
    fun `a protocol other than WireGuard picked by the user at a mapped static IP is refused`() =
        runTest {
            selectStaticIp()
            val connectionId = UUID.randomUUID()
            val controller = controller()

            assertTrue(controller.refusedByHydra(protocol(PROTO_IKev2), protocolChosenByUser = true))
            controller.connect(ConnectSource.User, connectionId, protocol(PROTO_IKev2), protocolChosenByUser = true)

            assertTrue(built.isEmpty())
            assertTrue(launched.isEmpty())
            val needsWireGuard =
                Triple(R.string.hydra_needs_wireguard_title, R.string.hydra_needs_wireguard_message, "Toronto 198.51.100.20")
            assertEquals(listOf(needsWireGuard, needsWireGuard), errors)
            assertTrue(controller.hydraRouteOf(connectionId) is HydraRoute.NeedsWireGuard)
            assertEquals(listOf(ConnectionPolicy.SessionEnd.ConnectRefused), ends)
            assertFalse(controller.refusedByHydra(protocol(PROTO_WIRE_GUARD), protocolChosenByUser = true))
        }

    @Test
    fun `a failed connect through a static IP's entry reports the hydra server`() =
        runTest {
            selectStaticIp()
            val connectionId = UUID.randomUUID()
            val controller = controller()
            controller.connect(ConnectSource.App, connectionId, protocol(PROTO_WIRE_GUARD))

            controller.onConnectFailed(connectionId)

            assertTrue(controller.hydraRouteOf(connectionId) is HydraRoute.Through)
            assertEquals(
                listOf(Triple(R.string.hydra_unreachable_title, R.string.hydra_unreachable_message, "203.0.113.5:8443")),
                errors,
            )
        }

    @Test
    fun `static IP entries leave datacenter fronts as they are`() =
        runTest {
            every { preferences.hydraProfileJson } returns staticIpProfile
            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))
            // A static IP entry on the address of a datacenter's node does not apply to that datacenter.
            every { preferences.hydraProfileJson } returns
                staticIpProfile
                    .replace("\"datacenter_id\":7", "\"datacenter_id\":14")
                    .replace("198.51.100.70", nodes[0].ip3)
            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))

            assertEquals(List(2) { "$PROTO_WIRE_GUARD ca-056.example" }, built)
            assertEquals(listOf("203.0.113.5:51820", "${nodes[0].ip3}:443"), dialed)
            assertEquals("yyz-7-wg.example.com", wireGuardFronts.first()?.target)
            assertNull(wireGuardFronts.last())
        }

    @Test
    fun `a profile change that maps or unmaps the connected static IP reconnects, and no other does`() =
        runTest {
            selectStaticIp()
            vpnStateManager.state.let { (it as MutableStateFlow).value = VPNState(VPNState.Status.Connected) }
            val mapped = HydraProfile.parse(staticIpProfile)
            val frontOnly = HydraProfile.parse(profile)
            val otherEntry = HydraProfile.parse(staticIpProfile.replace("8443", "9443"))
            val controller = controller()

            controller.onHydraProfileChanged(null, frontOnly)
            controller.onHydraProfileChanged(mapped, mapped)
            coVerify(exactly = 0) { autoConnectionManager.connectInForeground(any()) }

            controller.onHydraProfileChanged(frontOnly, mapped)
            controller.onHydraProfileChanged(mapped, otherEntry)
            controller.onHydraProfileChanged(mapped, null)
            coVerify(exactly = 3) { autoConnectionManager.connectInForeground(ConnectSource.SessionRefresh) }
        }

    @Test
    fun `a front with only its datacenter id and entry takes its datacenter through the entry`() =
        runTest {
            every { preferences.hydraProfileJson } returns
                """{"version":2,"kind":"windscribe.hydra.profile","fronts":[{"datacenter_id":7,"entry_ip":"203.0.113.5","entry_port":51820}]}"""

            controller().connect(ConnectSource.User, protocolInformation = protocol(PROTO_WIRE_GUARD))

            assertEquals(listOf("$PROTO_WIRE_GUARD ca-056.example"), built)
            assertEquals(listOf("203.0.113.5:51820"), dialed)
            assertEquals("datacenter 7", wireGuardFronts.single()?.target)
        }
}
