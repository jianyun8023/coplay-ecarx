package run.jianyun.coplay.testcore

import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.nio.ByteBuffer

@Implements(className = "run.jianyun.coplay.media.NativeEchoReference", isInAndroidSdk = false, callNativeMethodsByDefault = true)
class ShadowNativeEchoReference {
    companion object {
        @JvmStatic @Implementation fun create(rate: Int, capacityMillis: Int): Long =
            HostNative.call("media.NativeEchoReference", "create", rate, capacityMillis) as Long
        @JvmStatic @Implementation fun retain(handle: Long): Long =
            HostNative.call("media.NativeEchoReference", "retain", handle) as Long
        @JvmStatic @Implementation fun destroy(handle: Long) { HostNative.call("media.NativeEchoReference", "destroy", handle) }
        @JvmStatic @Implementation fun append(handle: Long, pcm: ByteArray, offset: Int, length: Int, channels: Int, playing: Boolean, pendingFrames: Long, nowNs: Long) {
            HostNative.call("media.NativeEchoReference", "append", handle, pcm, offset, length, channels, playing, pendingFrames, nowNs)
        }
        @JvmStatic @Implementation fun appendBuffer(handle: Long, pcm: ByteBuffer, offset: Int, length: Int, channels: Int, playing: Boolean, pendingFrames: Long, nowNs: Long) {
            HostNative.call("media.NativeEchoReference", "appendBuffer", handle, pcm, offset, length, channels, playing, pendingFrames, nowNs)
        }
        @JvmStatic @Implementation fun reset(handle: Long) { HostNative.call("media.NativeEchoReference", "reset", handle) }
        @JvmStatic @Implementation fun read(handle: Long, out: ShortArray, endNs: Long): Boolean =
            HostNative.call("media.NativeEchoReference", "read", handle, out, endNs) as Boolean
        @JvmStatic @Implementation fun captureRead(owner: LongArray, rate: Int, samples: Int, nowNs: Long, stamped: Boolean, timestampNs: Long, framePosition: Long) {
            HostNative.call("media.NativeEchoReference", "captureRead", owner, rate, samples, nowNs, stamped, timestampNs, framePosition)
        }
        @JvmStatic @Implementation fun captureEnd(owner: LongArray, rate: Int, samplesIntoRead: Int): Long =
            HostNative.call("media.NativeEchoReference", "captureEnd", owner, rate, samplesIntoRead) as Long
    }
}

@Implements(className = "run.jianyun.coplay.media.NativeAudioRouting", isInAndroidSdk = false, callNativeMethodsByDefault = true)
class ShadowNativeAudioRouting {
    companion object {
        @JvmStatic @Implementation fun map(audioType: String, payload: Int, mode: Int, navigationStream: Int): IntArray =
            HostNative.call("media.NativeAudioRouting", "map", audioType, payload, mode, navigationStream) as IntArray
        @JvmStatic @Implementation fun speaker(channel: Int, content: Int, stream: Int): IntArray =
            HostNative.call("media.NativeAudioRouting", "speaker", channel, content, stream) as IntArray
    }
}
