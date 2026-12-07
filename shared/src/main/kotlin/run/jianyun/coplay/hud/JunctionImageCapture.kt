package run.jianyun.coplay.hud

import android.graphics.Bitmap
import run.jianyun.coplay.airplay.NativeMedia
import java.nio.ByteBuffer

class JunctionImageCapture : AutoCloseable {
    sealed interface Update {
        object Keep : Update
        object Hide : Update
        object Refresh : Update
        class Show(val bitmap: Bitmap) : Update
    }

    private var handle = run { NativeMedia.requireAvailable(); NativeJunctionImage.create() }

    fun sample(rgba: ByteBuffer?, width: Int, height: Int, rowStride: Int, sampleNanos: Long, nowNanos: Long): Update {
        val owner = handle
        if (owner == 0L) return Update.Hide
        val decision = NativeJunctionImage.sample(owner, rgba, width, height, rowStride, sampleNanos, nowNanos)
        return when ((decision and 0xff).toInt()) {
            IGNORE -> Update.Keep
            REUSE -> Update.Refresh
            RENDER -> render(owner, (decision ushr 8 and 0xffff).toInt(), (decision ushr 24 and 0xffff).toInt())
            else -> Update.Hide
        }
    }

    private fun render(owner: Long, width: Int, height: Int): Update {
        val bitmap = runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }.getOrNull()
        if (!NativeJunctionImage.render(owner, bitmap)) return Update.Hide
        return Update.Show(requireNotNull(bitmap))
    }

    override fun close() {
        val owner = handle
        handle = 0L
        if (owner != 0L) NativeJunctionImage.destroy(owner)
    }

    private companion object {
        const val IGNORE = 0
        const val REUSE = 2
        const val RENDER = 3
    }
}

internal object NativeJunctionImage {
    @JvmStatic external fun create(): Long
    @JvmStatic external fun sample(handle: Long, rgba: ByteBuffer?, width: Int, height: Int, rowStride: Int,
        sampleNanos: Long, nowNanos: Long): Long
    @JvmStatic external fun render(handle: Long, bitmap: Bitmap?): Boolean
    @JvmStatic external fun destroy(handle: Long)
}
