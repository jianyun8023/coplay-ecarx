@file:Suppress("UNCHECKED_CAST")
package run.jianyun.coplay.media

import android.media.MediaCodec
import run.jianyun.coplay.airplay.AudioCodecKind
import run.jianyun.coplay.airplay.MediaPacket
import run.jianyun.coplay.airplay.NativeMedia
import run.jianyun.coplay.airplay.NativePacket
import java.io.Closeable
import java.nio.ByteBuffer

internal class NativePcm private constructor(private val handle: Long) : Closeable {
    data class Configuration(val mime: String, val adts: Boolean, val csd: Array<ByteArray>)

    private var calls = 0
    private var closed = false
    private var windowPeak = -1

    fun configuration(): Configuration? = withOwner { owner ->
        NativeMedia.pcmConfiguration(owner)?.let {
            Configuration(it[0] as String, it[1] as Boolean, it[2] as Array<ByteArray>)
        }
    }

    fun feed(packet: MediaPacket, sample: Int, codec: MediaCodec?, host: Any) = withOwner { owner ->
        if (packet is NativePacket) {
            packet.withNativeHandle { NativeMedia.pcmFeed(owner, it, packet.size, sample, codec, host) }
            return@withOwner
        }
        val nativePacket = NativeMedia.packetWrap(packet.toByteArray(), packet.size)
        if (nativePacket == 0L) return@withOwner
        try { NativeMedia.pcmFeed(owner, nativePacket, packet.size, sample, codec, host) }
        finally { NativeMedia.packetRelease(nativePacket) }
    }

    fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo, host: Any) = withOwner { owner ->
        NativeMedia.pcmDrain(owner, codec, info, host)
    }

    fun process(buffer: ByteBuffer, length: Int, flags: Int, attenuationDb: Int, peak: Int): Boolean = withOwner { owner ->
        if (buffer.isReadOnly) return@withOwner false
        val result = NativeMedia.pcmProcess(owner, buffer, length, flags, attenuationDb, peak)
        if (result < 0) return@withOwner false
        windowPeak = maxOf(windowPeak, (result ushr 1) - 1)
        result and 1 != 0
    }

    @Synchronized fun takeInputPeak(): Int = windowPeak.also { windowPeak = -1 }

    private inline fun <T> withOwner(action: (Long) -> T): T = synchronized(this) {
        check(!closed) { "Native PCM processor is closed" }
        calls++
        try {
            action(handle)
        } finally {
            calls--
            if (closed && calls == 0) NativeMedia.pcmDestroy(handle)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        if (calls == 0) NativeMedia.pcmDestroy(handle)
    }

    companion object {
        const val DETECT_AUDIBLE = 1
        const val ATTENUATE = 2
        const val FADE_IN = 4
        const val MEASURE_INPUT = 8

        fun create(sampleRate: Int, channels: Int, voiceFilter: Boolean, codec: AudioCodecKind): NativePcm {
            NativeMedia.requireAvailable()
            val kind = when (codec) { AudioCodecKind.LPCM -> 0; AudioCodecKind.AAC_LC -> 1; AudioCodecKind.OPUS -> 2 }
            val handle = NativeMedia.pcmCreate(sampleRate, channels, voiceFilter, kind)
            check(handle != 0L) { "Native PCM processor could not be created" }
            return NativePcm(handle)
        }
    }
}
