/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.backend.utils

import com.windscribe.vpn.Windscribe
import com.windscribe.vpn.apppreference.PreferencesHelper
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_IKev2
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_WIRE_GUARD
import com.windscribe.vpn.autoconnection.ProtocolConnectionStatus
import com.windscribe.vpn.autoconnection.ProtocolInformation
import com.windscribe.vpn.backend.VpnBackendHolder
import com.windscribe.vpn.commonutils.WindUtilities
import com.windscribe.vpn.hydra.HydraFront
import com.windscribe.vpn.localdatabase.LocalDbInterface
import com.windscribe.vpn.repository.AdvanceParameterRepository
import com.windscribe.vpn.repository.HydraProfileRepository
import com.windscribe.vpn.repository.LocationRepository
import com.windscribe.vpn.serverlist.entity.Datacenter
import com.windscribe.vpn.serverlist.entity.DatacenterAndLocation
import com.windscribe.vpn.serverlist.entity.Server
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** Which node a connect picks, and which front it hands the profile, once a hydra profile is loaded. */
class WindVpnControllerHydraTest {
    private val profile =
        """
        {"version":1,"kind":"windscribe.hydra.profile","fronts":[{
          "exit_hostname":"CA-057.example","exit_ip":"198.51.100.57","exit_port":443,
          "entry_ip":"203.0.113.5","entry_port":51820}]}
        """.trimIndent()

    private val wireGuard = ProtocolInformation(PROTO_WIRE_GUARD, "443", "WireGuard", ProtocolConnectionStatus.Disconnected)
    private val ikev2 = ProtocolInformation(PROTO_IKev2, "500", "IKEv2", ProtocolConnectionStatus.Disconnected)

    private lateinit var preferences: PreferencesHelper
    private lateinit var profileCreator: VPNProfileCreator
    private lateinit var vpnBackendHolder: VpnBackendHolder
    private lateinit var locationRepository: LocationRepository
    private lateinit var advanceParameterRepository: AdvanceParameterRepository
    private lateinit var localDb: LocalDbInterface

    private val wireGuardHosts = mutableListOf<String>()
    private val wireGuardFronts = mutableListOf<HydraFront?>()
    private val ikev2Hosts = mutableListOf<String>()

    /** Weight puts the random pick on the first node, so only a preference can move it. */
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
        locationRepository = mockk(relaxed = true)
        advanceParameterRepository = mockk(relaxed = true)
        localDb = mockk(relaxed = true)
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
        every { vpnBackendHolder.activeBackend } returns null
        every { advanceParameterRepository.getForceNode() } returns null
        every { localDb.getDatacenterAndLocation(7) } returns
            DatacenterAndLocation().apply {
                this.datacenter = datacenter
                location = null
            }
        coEvery { localDb.getServersByDatacenter(7) } returns nodes
        coEvery { localDb.getFavouritesAsync() } returns emptyList()
        coEvery { locationRepository.updateLocation() } returns 7
        coEvery { profileCreator.createVpnProfileFromWireGuardProfile(any(), any(), any(), any()) } answers {
            wireGuardHosts += secondArg<VPNParameters>().hostName
            wireGuardFronts += arg<HydraFront?>(3)
            "Toronto - The 6"
        }
        every { profileCreator.createIkEV2Profile(any(), any(), any()) } answers {
            ikev2Hosts += secondArg<VPNParameters>().hostName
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
            mockk(relaxed = true),
            vpnBackendHolder,
            locationRepository,
            mockk(relaxed = true),
            mockk { every { get() } returns advanceParameterRepository },
            mockk(relaxed = true),
            mockk(relaxed = true),
            localDb,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk { every { get() } returns mockk(relaxed = true) },
            mockk(relaxed = true),
            mockk(relaxed = true),
            HydraProfileRepository(preferences),
        ) {
            override suspend fun launchVPNService(
                protocolInformation: ProtocolInformation,
                connectionId: UUID,
            ) = Unit
        }

    @Test
    fun `a WireGuard connect picks the node a front names and hands over its front`() =
        runTest {
            controller().connect(ConnectSource.User, protocolInformation = wireGuard)

            assertEquals(listOf("ca-057.example"), wireGuardHosts)
            assertEquals("203.0.113.5:51820", wireGuardFronts.single()?.entryEndpoint)
        }

    @Test
    fun `the failover retry moves off the fronted node and connects as usual`() =
        runTest {
            val controller = controller()

            controller.connect(ConnectSource.User, protocolInformation = wireGuard)
            controller.connect(ConnectSource.App, protocolInformation = wireGuard, attempt = 1)

            assertEquals(listOf("ca-057.example", "ca-056.example"), wireGuardHosts)
            assertNull(wireGuardFronts[1])
        }

    @Test
    fun `without a matching front a WireGuard connect is unchanged`() =
        runTest {
            every { preferences.hydraProfileJson } returns profile.replace("CA-057.example", "us-001.example")

            controller().connect(ConnectSource.User, protocolInformation = wireGuard)

            assertEquals(listOf("ca-056.example"), wireGuardHosts)
            assertNull(wireGuardFronts.single())
        }

    @Test
    fun `a profile that no longer validates connects as usual`() =
        runTest {
            every { preferences.hydraProfileJson } returns profile.replace("51820", "0")

            controller().connect(ConnectSource.User, protocolInformation = wireGuard)

            assertEquals(listOf("ca-056.example"), wireGuardHosts)
            assertNull(wireGuardFronts.single())
        }

    @Test
    fun `other protocols ignore the profile`() =
        runTest {
            controller().connect(ConnectSource.User, protocolInformation = ikev2)

            assertEquals(listOf("ca-056.example"), ikev2Hosts)
        }
}
