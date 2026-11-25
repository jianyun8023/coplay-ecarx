package run.jianyun.coplay.airplay

import java.net.InetAddress

data class MicrophoneConfig(
    val audioType: String,
    val sampleRate: Int,
    val channels: Int,
    val payloadType: Int,
    val frameMillis: Int,
    val host: InetAddress,
    val port: Int,
    val key: ByteArray,
    val codec: AudioCodecKind = AudioCodecKind.LPCM,
    val bitrate: Int? = null,
    val opusClockRate: Int = OPUS_CAPTURE_RATE,
) {
    private val plan = NativeMicrophonePacketizer.plan(codec == AudioCodecKind.OPUS, sampleRate, channels, frameMillis, opusClockRate)
    val samplesPerPacket: Int get() = plan[0]
    val rtpClockRate: Int get() = plan[1]
    val rtpSamplesPerPacket: Int get() = plan[2]
    val frameBytes: Int get() = plan[3]

    companion object {
        private const val OPUS_CAPTURE_RATE = 48_000

        fun opusClockRate(formatBits: Long): Int = NativeMicrophonePacketizer.opusClockRate(formatBits)

        fun pcmFrameMillis(sampleRate: Int, channels: Int): Int =
            NativeMicrophonePacketizer.pcmFrameMillis(sampleRate, channels)
    }
}

class MicrophoneCounters(sequence: Int = 0, timestamp: Int = 0, nonce: Long = 0) {
    internal val owner = NativeMicrophonePacketizer.counters(sequence, timestamp, nonce)
    var sequence: Int
        get() = NativeMicrophonePacketizer.counter(owner, 0, false, 0).toInt()
        set(value) { NativeMicrophonePacketizer.counter(owner, 0, true, value.toLong()) }
    var timestamp: Int
        get() = NativeMicrophonePacketizer.counter(owner, 1, false, 0).toInt()
        set(value) { NativeMicrophonePacketizer.counter(owner, 1, true, value.toLong()) }
    var nonce: Long
        get() = NativeMicrophonePacketizer.counter(owner, 2, false, 0)
        set(value) { NativeMicrophonePacketizer.counter(owner, 2, true, value) }
}

object MicrophonePacketizer {
    const val RTP_HEADER_LEN = 12
    const val TAG_LEN = 16
    const val NONCE_LEN = 8
    const val SEAL_OVERHEAD = RTP_HEADER_LEN + TAG_LEN + NONCE_LEN

    fun sealPacket(key: ByteArray, payloadType: Int, counters: MicrophoneCounters, body: ByteArray, samples: Int): ByteArray =
        NativeMicrophonePacketizer.seal(counters.owner, key, payloadType, body, samples)

    fun toWirePcm(pcmLittleEndian: ByteArray): ByteArray = NativeMicrophonePacketizer.wirePcm(pcmLittleEndian)
}

internal object NativeMicrophonePacketizer {
    init { NativeMedia.requireAvailable() }
    @JvmStatic external fun counters(sequence: Int, timestamp: Int, nonce: Long): LongArray
    @JvmStatic external fun counter(owner: LongArray, field: Int, write: Boolean, value: Long): Long
    @JvmStatic external fun seal(owner: LongArray, key: ByteArray, payloadType: Int, body: ByteArray, samples: Int): ByteArray
    @JvmStatic external fun wirePcm(pcm: ByteArray): ByteArray
    @JvmStatic external fun plan(opus: Boolean, sampleRate: Int, channels: Int, frameMillis: Int, opusClockRate: Int): IntArray
    @JvmStatic external fun opusClockRate(formatBits: Long): Int
    @JvmStatic external fun pcmFrameMillis(sampleRate: Int, channels: Int): Int
}
