package run.jianyun.coplay.media

import android.view.Surface
import run.jianyun.coplay.airplay.MediaPacket
import run.jianyun.coplay.airplay.NativeMedia
import run.jianyun.coplay.airplay.NativePacket
import run.jianyun.coplay.airplay.NativeVideoCallbacks

internal class NativeVideoPipe private constructor(@Volatile private var handle: Long) {
    fun retainTarget(): Long = NativeMedia.pipeRetain(handle)
    fun submit(frame: MediaPacket, senderNanos: Long, arrivalNanos: Long) {
        val native = frame as? NativePacket ?: run {
            val annexB = frame.annexBOrNull()
            frame.release()
            if (annexB == null) return
            val copy = NativeMedia.packetWrap(annexB.toByteArray(), annexB.size)
            if (copy == 0L) return
            val flags = MediaPacket.FLAG_ANNEX_B or
                (if (annexB.isRandomAccess(run.jianyun.coplay.airplay.VideoCodec.H264)) MediaPacket.FLAG_RANDOM_ACCESS_H264 else 0) or
                (if (annexB.isRandomAccess(run.jianyun.coplay.airplay.VideoCodec.H265)) MediaPacket.FLAG_RANDOM_ACCESS_H265 else 0)
            NativeMedia.pipeSubmit(handle, copy, annexB.size, flags, senderNanos, arrivalNanos)
            return
        }
        NativeMedia.pipeSubmit(handle, native.detach(), native.size, native.flags, senderNanos, arrivalNanos)
    }

    class Result(val status: Int, val detail: String?)

    fun configure(
        name: String?, mime: String, width: Int, height: Int, keys: Map<String, Int>, csd: List<ByteArray>,
        surface: Surface, hevc: Boolean, reportVendorFormat: Boolean,
    ): Result {
        val detail = arrayOfNulls<String>(1)
        val status = NativeMedia.pipeConfigure(
            handle, name, mime, width, height, keys.keys.toTypedArray(), keys.values.toIntArray(),
            csd.getOrNull(0), csd.getOrNull(1), surface, hevc, reportVendorFormat, detail,
        )
        return Result(status, detail[0])
    }

    fun release() = NativeMedia.pipeRelease(handle, -1)
    fun requestKeyframe(nowNanos: Long, force: Boolean) = NativeMedia.pipeRequestKeyframe(handle, nowNanos, force)
    fun rememberConfiguration(config: VideoJob.Config, hasCodec: Boolean): Int =
        NativeMedia.pipeRememberConfiguration(handle, config.codec.ordinal, config.codecData, hasCodec)
    fun lastConfiguration(): VideoJob.Config? = NativeMedia.pipeLastConfiguration(handle)?.let {
        VideoJob.Config(run.jianyun.coplay.airplay.VideoCodec.entries[it[0].toInt()], it.copyOfRange(1, it.size))
    }

    fun configurationFailed(completingConfigHold: Boolean) =
        NativeMedia.pipeRelease(handle, if (completingConfigHold) 1 else 0)

    fun setSurface(surface: Surface): Boolean = NativeMedia.pipeSetSurface(handle, surface) == 0

    fun hold(hold: Boolean) = NativeMedia.pipeHold(handle, hold)

    fun setAccepting(accepting: Boolean, resetChain: Boolean) = NativeMedia.pipeSetAccepting(handle, accepting, resetChain)

    fun live(): LongArray = LongArray(4).also { NativeMedia.pipeLive(handle, it) }
    fun sampleNextFrame() = NativeMedia.pipeSampleNextFrame(handle)

    fun drainStats(stats: VideoStats?, health: MediaHealth? = null, ended: Boolean = false) {
        val values = LongArray(14)
        val decode = IntArray(if (stats == null) 0 else 1024)
        val count = NativeMedia.pipeTakeStats(handle, values, decode)
        stats?.addNative(values, decode, count)
        health?.video(longArrayOf(values[4], values[0], values[1], values[12], values[13], if (ended) 1L else 0L))
    }

    fun destroy() {
        val closing = handle
        handle = 0L
        NativeMedia.pipeDestroy(closing)
    }

    companion object {
        const val EVENT_REQUEST_KEYFRAME = 1
        const val EVENT_REPORT = 2
        const val EVENT_NEED_DECODER = 3
        const val EVENT_RELEASE_DECODER = 4
        const val EVENT_CODEC_ERROR = 5
        const val EVENT_INPUT_STALLED = 6
        const val EVENT_FIRST_FRAME = 7
        const val EVENT_LOG = 8
        const val EVENT_FRAME_SAMPLE = 9

        fun create(
            trackTouches: Boolean,
            watchCluster: Boolean = false,
            onEvent: (Int, String?, Long, Long) -> Unit,
        ): NativeVideoPipe {
            NativeMedia.requireAvailable()
            check(android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) { "Native video decoding requires Android 9 / API 28" }
            val callbacks = object : NativeVideoCallbacks() {
                override fun onEvent(kind: Int, detail: String?, numberA: Long, numberB: Long) =
                    onEvent(kind, detail, numberA, numberB)
            }
            val handle = NativeMedia.pipeCreate(callbacks, trackTouches, watchCluster)
            check(handle != 0L) { "Native video decode loop could not be created" }
            return NativeVideoPipe(handle)
        }
    }
}
