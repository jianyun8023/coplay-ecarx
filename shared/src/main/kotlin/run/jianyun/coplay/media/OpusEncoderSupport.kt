package run.jianyun.coplay.media

import run.jianyun.coplay.airplay.NativeMedia

object OpusEncoderSupport {
    fun isAvailable(): Boolean {
        NativeMedia.requireAvailable()
        return isAvailable(software = { NativeOpusEncoder(48_000) })
    }

    internal fun isAvailable(
        software: () -> MicrophoneOpusEncoder,
    ): Boolean {
        return runCatching {
            software().use { encoder ->
                encoder.available && encoder.encode(ByteArray(NativeOpusEncoder.FRAME_BYTES))
                    .any { it.isNotEmpty() }
            }
        }.getOrDefault(false)
    }
}
