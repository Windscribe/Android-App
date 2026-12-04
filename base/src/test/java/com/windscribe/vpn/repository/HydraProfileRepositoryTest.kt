/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.repository

import com.windscribe.vpn.apppreference.PreferencesHelper
import com.windscribe.vpn.hydra.HydraProfile
import com.windscribe.vpn.hydra.HydraProfileException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HydraProfileRepositoryTest {
    private val valid =
        """
        {"version":2,"kind":"windscribe.hydra.profile","hydra_id":"my-server","fronts":[{
          "datacenter":"yyz-12-wg.example.com","datacenter_id":12,"exit_port":443,
          "entry_ip":"203.0.113.5","entry_port":443}]}
        """.trimIndent()

    private val preferences = mockk<PreferencesHelper>(relaxed = true)
    private val repository = HydraProfileRepository(preferences)

    @Test
    fun `an import saves the raw JSON`() {
        val imported = repository.import(valid)

        assertEquals("my-server", imported.hydraId)
        verify { preferences.hydraProfileJson = valid }
    }

    @Test
    fun `a rejected import keeps the saved profile`() {
        assertThrows(HydraProfileException::class.java) { repository.import(valid.replace("443}", "0}")) }

        verify(exactly = 0) { preferences.hydraProfileJson = any() }
    }

    @Test
    fun `the saved profile loads`() {
        every { preferences.hydraProfileJson } returns valid

        assertEquals("203.0.113.5:443", repository.load()?.frontFor(12)?.entryEndpoint)
    }

    @Test
    fun `a saved profile is not validated again, so todays stricter rules keep it`() {
        val stored = valid.replace("\"version\":2", "\"version\":4")
        every { preferences.hydraProfileJson } returns stored
        assertThrows(HydraProfileException::class.java) { HydraProfile.parse(stored) }

        assertEquals("my-server", repository.load()?.hydraId)
        verify(exactly = 0) { preferences.hydraProfileJson = any() }
    }

    @Test
    fun `an imported version 3 profile loads with its static IPs`() {
        val withStaticIp =
            valid
                .replace("\"version\":2", "\"version\":3")
                .replace(
                    "}]}",
                    "}],\"static_ips\":[{\"server\":\"198.51.100.7\",\"exit_port\":443,\"entry_ip\":\"203.0.113.5\",\"entry_port\":8443}]}",
                )
        repository.import(withStaticIp)
        verify { preferences.hydraProfileJson = withStaticIp }
        every { preferences.hydraProfileJson } returns withStaticIp

        assertEquals("203.0.113.5:8443", repository.load()?.staticIpFor("198.51.100.7")?.entryEndpoint)
        assertEquals("203.0.113.5:443", repository.load()?.frontFor(12)?.entryEndpoint)
    }

    @Test
    fun `a saved profile that cannot be read is kept, not deleted`() {
        every { preferences.hydraProfileJson } returns "not json"

        assertNull(repository.load())
        assertTrue(repository.hasUnusableProfile())
        verify(exactly = 0) { preferences.hydraProfileJson = any() }
    }

    @Test
    fun `only a saved profile that cannot be read is unusable`() {
        every { preferences.hydraProfileJson } returns null
        assertFalse(repository.hasUnusableProfile())

        every { preferences.hydraProfileJson } returns valid
        assertFalse(repository.hasUnusableProfile())
    }

    @Test
    fun `remove clears the saved profile`() {
        repository.remove()

        verify { preferences.hydraProfileJson = null }
    }
}
