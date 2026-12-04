/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.serverlist.entity.Datacenter
import com.windscribe.vpn.serverlist.entity.NodeStatic
import com.windscribe.vpn.serverlist.entity.StaticRegion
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

    /** The user's static IPs: Toronto's and Montreal's, each on its own server. */
    private val staticRegions =
        listOf(
            staticRegion("Toronto", "198.51.100.20", server = "198.51.100.7"),
            staticRegion("Montreal", "198.51.100.21", server = "198.51.100.8"),
        )

    private fun staticRegion(
        cityName: String,
        staticIp: String,
        server: String,
    ) = StaticRegion().apply {
        this.cityName = cityName
        this.staticIp = staticIp
        nodeStatic = NodeStatic(ip3 = server)
    }

    private fun staticIp(
        server: String,
        entryPort: Int = 8443,
    ) = HydraStaticIp(server, 443, "203.0.113.5", entryPort)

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
                is HydraLocationLine.StaticIp ->
                    if (line.inStaticIps) {
                        line.name
                    } else {
                        string("hydra_profile_static_ip_not_in_static_ips").format(Locale.US, line.name)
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
            english(profile(1).locationLines(datacenters, staticRegions)),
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
            english(profile(1, 2, 3).locationLines(datacenters, staticRegions)),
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
            english(profile(1, 2, 3, 4).locationLines(datacenters, staticRegions)),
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
            english(profile(5, 1, 4, 2, 3).locationLines(datacenters, staticRegions)),
        )
    }

    @Test
    fun `a profile for all locations says so and nothing else`() {
        val lines = profile(1, 2, 3, 4, 5, all = true).locationLines(datacenters, staticRegions)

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
            english(profile.locationLines(datacenters, staticRegions)),
        )
    }

    @Test
    fun `the hint comes last, singular for one front only`() {
        assertEquals(HydraLocationLine.Hint(single = true), profile(1).locationLines(datacenters, staticRegions).last())
        for (fronts in listOf(intArrayOf(1, 2), intArrayOf(1, 2, 3, 4, 5))) {
            assertEquals(HydraLocationLine.Hint(single = false), profile(*fronts).locationLines(datacenters, staticRegions).last())
        }
    }

    @Test
    fun `a static IP is named as the static IP list names it, after the fronts`() {
        val profile = HydraProfile("my-server", "", listOf(front(1)), staticIps = listOf(staticIp("198.51.100.8")))

        assertEquals(
            listOf(
                "Toronto The 6",
                "Montreal 198.51.100.21",
                "Select one of these locations to connect through your hydra server.",
            ),
            english(profile.locationLines(datacenters, staticRegions)),
        )
    }

    @Test
    fun `a static IP the user doesn't have goes by its server, marked`() {
        val profile = HydraProfile("my-server", "", emptyList(), staticIps = listOf(staticIp("198.51.100.9")))

        assertEquals(
            listOf(
                "198.51.100.9 (not in your static IPs)",
                "Select this location to connect through your hydra server.",
            ),
            english(profile.locationLines(datacenters, staticRegions)),
        )
        assertEquals(
            listOf("198.51.100.9 (not in your static IPs)", "Select this location to connect through your hydra server."),
            english(profile.locationLines(datacenters, emptyList())),
        )
    }

    @Test
    fun `static IPs count toward the names shown and the locations left`() {
        val profile =
            HydraProfile(
                "my-server",
                "",
                listOf(front(1), front(2)),
                staticIps = listOf(staticIp("198.51.100.7", 8443), staticIp("198.51.100.8", 8444), staticIp("198.51.100.9", 8445)),
            )

        assertEquals(
            listOf(
                "Toronto The 6",
                "Montreal Bagel Poutine",
                "Toronto 198.51.100.20",
                "+2 more locations",
                "Select one of these locations to connect through your hydra server.",
            ),
            english(profile.locationLines(datacenters, staticRegions)),
        )
    }

    @Test
    fun `each of the user's static IPs on a mapped server is listed`() {
        val profile = HydraProfile("my-server", "", emptyList(), staticIps = listOf(staticIp("198.51.100.7")))
        val sameServer = staticRegions + staticRegion("Toronto", "198.51.100.22", server = "198.51.100.7")

        assertEquals(
            listOf(
                "Toronto 198.51.100.20",
                "Toronto 198.51.100.22",
                "Select one of these locations to connect through your hydra server.",
            ),
            english(profile.locationLines(datacenters, sameServer)),
        )
    }

    @Test
    fun `a profile for all locations still names its static IPs, which all does not cover`() {
        val profile = HydraProfile("my-server", "", listOf(front(1), front(2)), all = true, staticIps = listOf(staticIp("198.51.100.7")))

        assertEquals(
            listOf("All locations", "Toronto 198.51.100.20"),
            english(profile.locationLines(datacenters, staticRegions)),
        )
    }

    @Test
    fun `a profile for all locations with no fronts lists its static IPs, not all locations`() {
        val profile = HydraProfile("my-server", "", emptyList(), all = true, staticIps = listOf(staticIp("198.51.100.7")))

        assertEquals(
            listOf("Toronto 198.51.100.20", "Select this location to connect through your hydra server."),
            english(profile.locationLines(datacenters, staticRegions)),
        )
    }

    @Test
    fun `a front without label or hostname goes by its datacenter id when not in the server list`() {
        val bare = { id: Int -> HydraFront("", null, id, null, "203.0.113.5", 2000 + id, "wireguard") }
        val profile = HydraProfile("my-server", "", listOf(bare(9), bare(1)))

        assertEquals(
            listOf(
                "9 (not in the server list)",
                "Toronto The 6",
                "Select one of these locations to connect through your hydra server.",
            ),
            english(profile.locationLines(datacenters, staticRegions)),
        )
    }
}
