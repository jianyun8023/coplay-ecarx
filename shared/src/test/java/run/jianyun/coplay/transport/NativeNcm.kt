package run.jianyun.coplay.transport

/** Host JNI access to the wired engine’s codecs and counters for protocol regression tests. */
internal object NativeNcm {
    @JvmStatic external fun trafficCreate(): LongArray
    @JvmStatic external fun ntbBuild(frame: ByteArray, sequence: Int): ByteArray
    @JvmStatic external fun ntbParse(block: ByteArray, offset: Int, length: Int): Array<ByteArray>
    @JvmStatic external fun ethernetParse(frame: ByteArray): Array<ByteArray>?
    @JvmStatic external fun ethernetView(frame: ByteArray): IntArray?
    @JvmStatic external fun ethernetBuild(source: ByteArray, destination: ByteArray, ipv6: ByteArray): ByteArray
    @JvmStatic external fun ethernetMulticast(ipv6: ByteArray): ByteArray?
    @JvmStatic external fun ethernetFixNa(ipv6: ByteArray, hostMac: ByteArray): ByteArray?
    @JvmStatic external fun trafficHeader(state: LongArray, frame: ByteArray): Int
    @JvmStatic external fun trafficTime(state: LongArray, port: Int, now: Long)
    @JvmStatic external fun trafficSent(state: LongArray)
    @JvmStatic external fun trafficSummary(state: LongArray, port: Int): String
    @JvmStatic external fun trafficAttempt(state: LongArray, port: Int, since: Long): Boolean
}
