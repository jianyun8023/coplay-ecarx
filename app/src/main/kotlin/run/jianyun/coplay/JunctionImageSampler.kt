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

    fun sample(timestamp: Long, rgba: ByteBuffer?, width: Int, height: Int, stride: Int): Boolean {
        if (unavailable) return false
        val recognizer = recognizer ?: runCatching { JunctionImageRecognizer() }.getOrElse {
            unavailable = true
            shown = null
            NavigationOutputs.diagnostic("junction image unavailable stream=110 stage=native")
            Log.e("CoPlay-LaneVision", "Native junction image recognition is unavailable", it)
            return false
        }.also { recognizer = it }
        val startedAt = System.nanoTime()
        return when (val update = recognizer.sample(rgba, width, height, stride, timestamp, startedAt)) {
            Update.Keep -> false
            Update.Hide -> {
                val hadImage = shown != null
                shown = null
                hadImage
            }
            is Update.Extend -> {
                val previous = shown ?: return false
                val wasExpired = System.nanoTime() >= previous.visibleUntilNanos
                shown = Shown(previous.bitmap, update.visibleUntilNanos)
                wasExpired
            }
            is Update.Show -> {
                val readyAt = System.nanoTime()
                val alreadyVisible = image(readyAt) != null
                shown = Shown(update.bitmap, update.visibleUntilNanos)
                if (!alreadyVisible) NavigationOutputs.diagnostic(
                    "junction image bitmap ready sampleNs=$timestamp readyNs=$readyAt " +
                        "ageMs=${(readyAt - timestamp) / 1_000_000} processMs=${(readyAt - startedAt) / 1_000_000}"
                )
                true
            }
        }
    }

    override fun close() {
        recognizer?.close()
        recognizer = null
        shown = null
    }
}
