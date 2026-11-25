package run.jianyun.coplay.network

import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

class ManualHotspotEthernetCarrierTest {
    private val ipv4 = InetAddress.getByName("192.168.15.1")
    private val globals = InetAddress.getByName("198.18.34.15")
    private val ipv6 = InetAddress.getByName("fe80::ff:fe00:1215")

    private fun iface(
        name: String,
        index: Int = 5,
        up: Boolean = true,
        addresses: List<InetAddress> = listOf(ipv4, ipv6),
    ) = HotspotInterfaceSnapshot(name, index, up, addresses, wirelessInterfaceName(name))

    private fun snapshot(
        vararg interfaces: HotspotInterfaceSnapshot,
        ap: Set<String>? = null,
        wifi: Set<String>? = emptySet(),
        default: String? = null,
    ) = HotspotNetworkSnapshot(interfaces.toList(), ap, wifi, default, consistent = true, apEnabled = true)

    private fun select(value: HotspotNetworkSnapshot) = selectHotspotInterface(value) {}

    @Test fun hotspotAddressAcceptsGlobalIpv4AndScopedLinkLocalIpv6() {
        assertTrue(publishesHotspotAddress(ipv4))
        assertTrue(publishesHotspotAddress(ipv6))
        assertFalse(publishesHotspotAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(publishesHotspotAddress(InetAddress.getByName("0.0.0.0")))
        assertFalse(publishesHotspotAddress(InetAddress.getByName("169.254.1.1")))
        assertFalse(publishesHotspotAddress(InetAddress.getByName("224.0.0.251")))
    }

    @Test fun configuredInterfaceIsAcceptedAsPlatformAp() {
        val selected = select(snapshot(iface("eth0.3"), ap = setOf("eth0.3")))
        assertEquals("eth0.3", selected?.name)
        assertTrue(selected!!.address is Inet4Address)
    }

    @Test fun interfaceWithoutAddressIsStillRejected() {
        assertNull(select(snapshot(iface("eth0.3", addresses = emptyList()), ap = setOf("eth0.3"))))
    }

    @Test fun downstreamInterfaceStaysRejected() {
        assertNull(select(snapshot(iface("eth0.3", up = false), ap = setOf("eth0.3"))))
    }

    @Test fun twoOwnedInterfacesResolveDeterministically() {
        val wifi = iface("wlan0", index = 9)
        val selected = select(snapshot(iface("eth0.3"), wifi, ap = setOf("eth0.3", "wlan0")))
        assertEquals("eth0.3", selected?.name)
        assertEquals(selected?.name, select(snapshot(iface("eth0.3"), wifi, ap = setOf("wlan0", "eth0.3")))?.name)
    }

    @Test fun ethVlanNamesAreNotTreatedAsWireless() {
        for (name in listOf("eth0", "eth0.3", "eth0.11", "br0")) {
            assertFalse(name, wirelessInterfaceName(name))
        }
        assertTrue(wirelessInterfaceName("wlan0"))
        assertTrue(wirelessInterfaceName("p2p0"))
    }

    @Test fun linkLocalOnlyInterfaceStillSelectsAnIpv6Endpoint() {
        val selected = select(snapshot(iface("eth0.3", addresses = listOf(ipv6)), ap = setOf("eth0.3")))
        assertEquals("eth0.3", selected?.name)
        assertTrue(selected!!.address is Inet6Address)
    }

    @Test fun globalAddressThatIsNotPrivateIsStillAValidHotspotAddress() {
        assertTrue(publishesHotspotAddress(globals))
        assertTrue(publishesHotspotIpv4(globals))
    }

    @Test fun inferenceRequiresAPublishableIpv4Address() {
        assertFalse(publishesHotspotIpv4(ipv6))
        assertTrue(publishesHotspotIpv4(ipv4))
        assertFalse(publishesHotspotIpv4(InetAddress.getByName("169.254.1.1")))
        assertFalse(publishesHotspotIpv4(InetAddress.getByName("127.0.0.1")))
        assertFalse(publishesHotspotIpv4(InetAddress.getByName("0.0.0.0")))
    }

    private fun infer(vararg interfaces: HotspotInterfaceSnapshot) = inferHotspotCarrierCandidates(
        interfaces.toList(),
        upstreams = emptySet(),
        defaultInterface = null,
        excludedInterfaces = ManualHotspotInterfaces.EXCLUDED_INTERFACES,
        preferredInterface = ManualHotspotInterfaces.DEFAULT_CAR_HOTSPOT_INTERFACE,
    )

    @Test fun internalEthernetInterfaceWithOnlyLinkLocalAddressIsNotInferred() {
        assertTrue(infer(iface("eth0", addresses = listOf(ipv6))).isEmpty())
        assertTrue(infer(iface("tam0", addresses = listOf(ipv6))).isEmpty())
    }

    @Test fun inferredCarrierWithIpv4IsStillAccepted() {
        assertEquals(setOf("eth0.3"), infer(iface("eth0.3", addresses = listOf(ipv4, ipv6))))
        assertEquals(setOf("br0"), infer(iface("br0", addresses = listOf(ipv4))))
    }

    @Test fun inferenceIgnoresLinkLocalAlongsideIpv4OnUnnamedInterfaces() {
        val inferred = infer(
            iface("eth0", addresses = listOf(ipv6)),
            iface("eth0.3", addresses = listOf(ipv4, ipv6)),
        )
        assertEquals(setOf("eth0.3"), inferred)
    }

    @Test fun inferencePrefersTheReferenceInterfaceWhenSeveralSayIpv4() {
        val inferred = infer(
            iface("eth0.3", addresses = listOf(ipv4)),
            iface("br0", addresses = listOf(ipv4)),
        )
        assertEquals(setOf("eth0.3"), inferred)
    }
}
