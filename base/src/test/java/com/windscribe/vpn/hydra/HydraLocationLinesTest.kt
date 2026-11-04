/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.serverlist.entity.Datacenter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class HydraLocationLinesTest {
    private val datacenters =
        listOf(
            datacenter(1, "Toronto", "The 6"),
            datacenter(2, "Montreal", "Bagel Poutine"),
            datacenter(3, "Vancouver", "Granville"),
            datacenter(4, "New York", "Empire"),
            datacenter(5, "Chicago", "Cub"),
        )

    private fun datacenter(
        id: Int,
        nodeName: String,
        nickName: String,
    ) = Datacenter().apply {
        this.id = id
        this.nodeName = nodeName
        this.nickName = nickName
    }

    private fun front(
        datacenterId: Int,
        location: String = "",
    ) = HydraFront(location, "dc-$datacenterId-wg.example", datacenterId, 443, "203.0.113.5", 1000 + datacenterId, "wireguard")

    private fun profile(
        vararg datacenterIds: Int,
        all: Boolean = false,
    ) = HydraProfile("my-server", "", datacenterIds.map { front(it) }, all)

    /** The English text of [lines], as the Connection screen resolves each one. */
    private fun english(lines: List<HydraLocationLine>): List<String> =
        lines.map { line ->
            when (line) {
                HydraLocationLine.All -> string("hydra_profile_all_locations")
                is HydraLocationLine.Front ->
                    if (line.listing.inServerList) {
                        line.listing.name
                    } else {
                        string("hydra_profile_front_not_in_server_list").format(Locale.US, line.listing.name)
                    }
                is HydraLocationLine.More -> plural("hydra_profile_more_locations", line.count).format(Locale.US, line.count)
                is HydraLocationLine.Hint ->
                    string(if (line.single) "hydra_profile_select_location" else "hydra_profile_select_one_of_locations")
            }
        }

    private val strings by lazy {
        DocumentBuilderFactory
            .newInstance()
            .newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml"))
            .documentElement
    }

    private fun Element.named(
        tag: String,
        name: String,
    ): Element =
        getElementsByTagName(tag).let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }.single { it.getAttribute("name") == name }
        }

    private fun string(name: String): String = strings.named("string", name).textContent

    /** English has two quantities: one, and other. */
    private fun plural(
        name: String,
        count: Int,
    ): String {
        val items = strings.named("plurals", name).getElementsByTagName("item")
        val quantity = if (count == 1) "one" else "other"
        return (0 until items.length)
            .map { items.item(it) as Element }
            .single { it.getAttribute("quantity") == quantity }
            .textContent
    }

    @Test
    fun `one front is named and asked for in the singular`() {
        assertEquals(
            listOf("Toronto The 6", "Select this location to connect through your hydra server."),
            english(profile(1).locationLines(datacenters)),
        )
    }

    @Test
    fun `three fronts are all named, with no count`() {
        assertEquals(
            listOf(
                "Toronto The 6",
                "Montreal Bagel Poutine",
                "Vancouver Granville",
                "Select one of these locations to connect through your hydra server.",
            ),
            english(profile(1, 2, 3).locationLines(datacenters)),
        )
    }

    @Test
    fun `a fourth front is counted as one more location`() {
        assertEquals(
            listOf(
                "Toronto The 6",
                "Montreal Bagel Poutine",
                "Vancouver Granville",
                "+1 more location",
                "Select one of these locations to connect through your hydra server.",
            ),
            english(profile(1, 2, 3, 4).locationLines(datacenters)),
        )
    }

    @Test
    fun `five fronts name the first three and count two more`() {
        assertEquals(
            listOf(
                "Chicago Cub",
                "Toronto The 6",
                "New York Empire",
                "+2 more locations",
                "Select one of these locations to connect through your hydra server.",
            ),
            english(profile(5, 1, 4, 2, 3).locationLines(datacenters)),
        )
    }

    @Test
    fun `a profile for all locations says so and nothing else`() {
        val lines = profile(1, 2, 3, 4, 5, all = true).locationLines(datacenters)

        assertEquals(listOf(HydraLocationLine.All), lines)
        assertEquals(listOf("All locations"), english(lines))
    }

    @Test
    fun `a front not in the server list goes by its label or hostname, marked`() {
        val profile = HydraProfile("my-server", "", listOf(front(1), front(9, location = "Atlantis"), front(8)))

        assertEquals(
            listOf(
                "Toronto The 6",
                "Atlantis (not in the server list)",
                "dc-8-wg.example (not in the server list)",
                "Select one of these locations to connect through your hydra server.",
            ),
            english(profile.locationLines(datacenters)),
        )
    }

    @Test
    fun `the hint comes last, singular for one front only`() {
        assertEquals(HydraLocationLine.Hint(single = true), profile(1).locationLines(datacenters).last())
        for (fronts in listOf(intArrayOf(1, 2), intArrayOf(1, 2, 3, 4, 5))) {
            assertEquals(HydraLocationLine.Hint(single = false), profile(*fronts).locationLines(datacenters).last())
        }
    }
}
