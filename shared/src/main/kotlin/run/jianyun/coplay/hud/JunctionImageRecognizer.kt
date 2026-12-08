package run.jianyun.coplay.hud

import android.graphics.Bitmap
import run.jianyun.coplay.airplay.NativeMedia
import java.nio.ByteBuffer

class JunctionImageRecognizer : AutoCloseable {
    sealed interface Update {
        object Keep : Update
        object Hide : Update
        class Extend(val visibleUntilNanos: Long) : Update
        class Show(val bitmap: Bitmap, val visibleUntilNanos: Long) : Update
    }

    private var handle = run { NativeMedia.requireAvailable(); NativeJunctionImage.create() }
    private val result = LongArray(RESULT_WORDS)

    fun sample(rgba: ByteBuffer?, width: Int, height: Int, rowStride: Int, sampleNanos: Long, nowNanos: Long): Update {
        val owner = handle
        if (owner == 0L) return Update.Hide
        return when (NativeJunctionImage.sample(owner, rgba, width, height, rowStride, sampleNanos, nowNanos, result)) {
            IGNORE -> Update.Keep
            REUSE -> Update.Extend(result[VISIBLE_UNTIL])
            RENDER -> render(owner, result[WIDTH].toInt(), result[HEIGHT].toInt(), result[VISIBLE_UNTIL])
            else -> Update.Hide
        }
    }

    private fun render(owner: Long, width: Int, height: Int, visibleUntilNanos: Long): Update {
        val bitmap = runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }.getOrNull()
        if (!NativeJunctionImage.render(owner, bitmap)) return Update.Hide
        return Update.Show(requireNotNull(bitmap), visibleUntilNanos)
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
        const val RESULT_WORDS = 3
        const val VISIBLE_UNTIL = 0
        const val WIDTH = 1
        const val HEIGHT = 2
    }
}

internal object NativeJunctionImage {
    @JvmStatic external fun create(): Long
    @JvmStatic external fun sample(handle: Long, rgba: ByteBuffer?, width: Int, height: Int, rowStride: Int,
        sampleNanos: Long, nowNanos: Long, result: LongArray): Int
    @JvmStatic external fun render(handle: Long, bitmap: Bitmap?): Boolean
    @JvmStatic external fun destroy(handle: Long)
}
