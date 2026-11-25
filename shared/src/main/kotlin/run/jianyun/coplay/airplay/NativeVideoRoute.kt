package run.jianyun.coplay.airplay

class NativeVideoRoute internal constructor(private var handle: Long) {
    @Synchronized internal fun setTargets(retainTargets: () -> LongArray) {
        if (handle != 0L) NativeMedia.videoRouteSetTargets(handle, retainTargets())
    }

    @Synchronized internal fun disconnect() {
        if (handle != 0L) NativeMedia.videoRouteSetTargets(handle, longArrayOf())
    }

    @Synchronized internal fun start(fd: Int, key: ByteArray, callbacks: NativeStreamCallbacks): Long =
        if (handle == 0L) 0L else NativeMedia.startVideo(fd, key, callbacks, handle)

    @Synchronized internal fun close() {
        if (handle == 0L) return
        NativeMedia.videoRouteDestroy(handle)
        handle = 0L
    }

    internal companion object {
        fun create(): NativeVideoRoute? {
            NativeMedia.requireAvailable()
            return if (android.os.Build.VERSION.SDK_INT >= 28) {
                NativeMedia.videoRouteCreate().takeIf { it != 0L }?.let(::NativeVideoRoute)
            } else null
        }
    }
}
