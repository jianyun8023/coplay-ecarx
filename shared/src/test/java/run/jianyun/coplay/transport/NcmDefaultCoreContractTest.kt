package run.jianyun.coplay.transport

import org.junit.Assert.*
import org.junit.Test

/** Compares the Rust NCM codecs with independent Kotlin test vectors. */
class NcmDefaultCoreContractTest {
    @Test fun codecsMatchTheIndependentKotlinReferenceIncludingRangesAndUnchangedPackets() {
        for (size in listOf(1, 20, 484, 996, 65_507)) {
            val frame = ByteArray(size) { (it * 17).toByte() }
            val block = Ntb16Codec.build(frame, 0xffff)
            assertArrayEquals(KotlinNtb16Codec.build(frame, 0xffff), block)
            val surrounding = ByteArray(11) + block + ByteArray(3)
            assertArrayEquals(frame, Ntb16Codec.parse(surrounding, 11, block.size).single())
        }
        // A nonzero source offset historically treats an initial zero NDP differently from offset zero.
        val malformed = Ntb16Codec.build(byteArrayOf(1, 2), 12).also { it[10] = 0; it[11] = 0 }
        val surrounding = ByteArray(11) + malformed
        val expected = KotlinNtb16Codec.parse(surrounding, 11, malformed.size)
        val actual = Ntb16Codec.parse(surrounding, 11, malformed.size)
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (left, right) -> assertArrayEquals(left, right) }
        val host = byteArrayOf(2, 0, 0, 0, 0, 1)
        val ordinary = ByteArray(40).also { it[0] = 0x60 }
        assertSame(ordinary, EthernetIpv6Codec.addNeighborAdvertisementTargetMac(ordinary, host))
        assertArrayEquals(KotlinEthernetIpv6Codec.build(host, host, ordinary), EthernetIpv6Codec.build(host, host, ordinary))
    }
}
