package run.jianyun.coplay.media

import run.jianyun.coplay.airplay.VideoCodec

object MediaCodecSupport {
    fun avcParameterSets(codecData: ByteArray): Pair<ByteArray, ByteArray> =
        run.jianyun.coplay.airplay.NativeScreenCodec.avcParameterSets(codecData).let { it[0] to it[1] }

    fun hevcCodecSpecificData(codecData: ByteArray): ByteArray =
        run.jianyun.coplay.airplay.NativeScreenCodec.hevcCsd(codecData)

    fun toAnnexB(lengthPrefixed: ByteArray): ByteArray =
        run.jianyun.coplay.airplay.NativeScreenCodec.annexBCopy(lengthPrefixed)

    fun isRandomAccess(annexB: ByteArray, codec: VideoCodec): Boolean =
        run.jianyun.coplay.airplay.NativeScreenCodec.randomAccess(annexB, codec == VideoCodec.H265)

    const val ADTS_HEADER_BYTES = 7

    fun adtsFrame(accessUnit: ByteArray, sampleRate: Int, channels: Int): ByteArray =
        ByteArray(ADTS_HEADER_BYTES).also { writeAdtsHeader(it, accessUnit.size, sampleRate, channels) } + accessUnit

    fun writeAdtsHeader(header: ByteArray, accessUnitBytes: Int, sampleRate: Int, channels: Int) {
        val failedIndex = NativeAac.writeAdtsHeader(header, accessUnitBytes, sampleRate, channels)
        if (failedIndex >= 0) header[failedIndex] = 0
    }

    fun aacAccessUnit(rtpPayload: ByteArray): ByteArray = NativeAac.accessUnit(rtpPayload)

    fun aacFrequencyIndex(sampleRate: Int): Int = NativeAac.frequencyIndex(sampleRate)

}
