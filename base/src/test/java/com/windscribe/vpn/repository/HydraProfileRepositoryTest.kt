/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.repository

import com.windscribe.vpn.apppreference.PreferencesHelper
import com.windscribe.vpn.hydra.HydraProfileException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
    fun `the saved profile is validated again on load`() {
        every { preferences.hydraProfileJson } returns valid

        assertEquals("203.0.113.5:443", repository.load()?.frontFor(12)?.entryEndpoint)
    }

    @Test
    fun `a saved profile that no longer validates is dropped`() {
        every { preferences.hydraProfileJson } returns valid.replace("\"fronts\"", "\"PrivateKey\":\"x\",\"fronts\"")

        assertNull(repository.load())
        verify { preferences.hydraProfileJson = null }
    }

    @Test
    fun `a saved version 1 profile is dropped`() {
        every { preferences.hydraProfileJson } returns
            """
            {"version":1,"kind":"windscribe.hydra.profile","fronts":[{
              "exit_hostname":"ca-056.example","exit_ip":"198.51.100.10","exit_port":443,
              "entry_ip":"203.0.113.5","entry_port":443}]}
            """.trimIndent()

        assertNull(repository.load())
        verify { preferences.hydraProfileJson = null }
    }

    @Test
    fun `remove clears the saved profile`() {
        repository.remove()

        verify { preferences.hydraProfileJson = null }
    }
}
