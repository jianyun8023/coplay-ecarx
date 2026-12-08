package run.jianyun.coplay

import android.graphics.Bitmap
import android.util.Log
import run.jianyun.coplay.hud.JunctionImageRecognizer
import run.jianyun.coplay.hud.JunctionImageRecognizer.Update
import run.jianyun.coplay.hud.NavigationOutputs
import java.nio.ByteBuffer

internal class JunctionImageSampler : AutoCloseable {
    private class Shown(val bitmap: Bitmap, val visibleUntilNanos: Long)

    private var recognizer: JunctionImageRecognizer? = null
    private var unavailable = false
    @Volatile private var shown: Shown? = null

    fun image(nowNanos: Long = System.nanoTime()): Bitmap? =
        shown?.takeIf { nowNanos < it.visibleUntilNanos }?.bitmap

    fun sample(timestamp: Long, rgba: ByteBuffer?, width: Int, height: Int, stride: Int) {
        if (unavailable) return
        val recognizer = recognizer ?: runCatching { JunctionImageRecognizer() }.getOrElse {
            unavailable = true
            shown = null
            NavigationOutputs.diagnostic("junction image unavailable stream=110 stage=native")
            Log.e("CoPlay-LaneVision", "Native junction image recognition is unavailable", it)
            return
        }.also { recognizer = it }
        when (val update = recognizer.sample(rgba, width, height, stride, timestamp, System.nanoTime())) {
            Update.Keep -> Unit
            Update.Hide -> shown = null
            is Update.Extend -> shown = shown?.let { Shown(it.bitmap, update.visibleUntilNanos) }
            is Update.Show -> shown = Shown(update.bitmap, update.visibleUntilNanos)
        }
    }

    override fun close() {
        recognizer?.close()
        recognizer = null
        shown = null
    }
}
