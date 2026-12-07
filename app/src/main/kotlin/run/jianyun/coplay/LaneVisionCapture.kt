package run.jianyun.coplay

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.JunctionImageCapture
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.media.AndroidMediaSink
import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal class LaneVisionCapture(
    private val context: Context,
    private val sink: AndroidMediaSink,
    private val width: Int,
    private val height: Int,
    private val sessionActive: () -> Boolean,
    private val junctionWanted: () -> Boolean,
) : AutoCloseable {
    private data class Request(val laneTicket: Long?, val junction: Boolean)
    private data class JunctionFrame(val bitmap: Bitmap, val receivedAt: Long)
    private class Capture(val ticket: Long?, val junctionRequested: Boolean, val reader: ImageReader) {
        var junctionImage: JunctionImageCapture? = null
        var junctionUnavailable = false
        @Volatile var junction: JunctionFrame? = null

        fun close() {
            reader.close()
            junctionImage?.close()
            junctionImage = null
            junction = null
        }
    }

    private val host = Any()
    private val main = Handler(Looper.getMainLooper())
    private val prefs = AirPlayPersistence.preferences(context)
    private var worker: HandlerThread? = null
    @Volatile private var capture: Capture? = null
    private var failedRequest: Request? = null
    private val poll = object : Runnable {
        override fun run() {
            update()
            main.postDelayed(this, 250)
        }
    }
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == EcarxOutputSettings.KEY_LANE_VISION_FALLBACK ||
            key == EcarxOutputSettings.KEY_CLUSTER_LANE_PREVIEW) configurePolling()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(settingsListener)
        configurePolling()
    }

    private fun configurePolling() {
        main.removeCallbacks(poll)
        if (EcarxOutputSettings.laneVisionCaptureEnabled(context)) main.post(poll) else stop()
    }

    fun junctionImage(): Bitmap? = capture?.junction?.takeIf {
        SystemClock.uptimeMillis() - it.receivedAt < 800
    }?.bitmap

    private fun update() {
        if (!EcarxOutputSettings.laneVisionCaptureEnabled(context) ||
            width <= 0 || height <= 0 || !sessionActive() || !sink.mainScreenReceiving) {
            stop()
            return
        }
        val ticket = NavigationOutputs.laneVisionTicket(host)
        val junctionRequested = junctionWanted()
        if (ticket == null && !junctionRequested) {
            stop()
            return
        }
        val previous = capture
        if (previous != null && previous.ticket == ticket && previous.junctionRequested == junctionRequested) return
        if (failedRequest == Request(ticket, junctionRequested)) return

        val sampleWidth = width.coerceAtMost(1920)
        val sampleHeight = (height * (sampleWidth.toDouble() / width)).roundToInt().coerceAtLeast(1)
        val thread = worker ?: HandlerThread("coplay-lane-vision").also { it.start(); worker = it }
        val handler = Handler(thread.looper)
        val reader = runCatching { ImageReader.newInstance(sampleWidth, sampleHeight, PixelFormat.RGBA_8888, 2) }
            .getOrElse {
                stop()
                val reboundTicket = if (ticket != null) NavigationOutputs.laneVisionTicket(host) else null
                if (reboundTicket != null) NavigationOutputs.laneVisionCaptureUnavailable(host)
                failedRequest = Request(reboundTicket, junctionRequested)
                NavigationOutputs.diagnostic("lane vision capture unavailable stream=110 stage=image-reader")
                Log.w("CoPlay-LaneVision", "Could not create the image reader", it)
                return
            }
        val next = Capture(ticket, junctionRequested, reader)
        capture = next
        reader.setOnImageAvailableListener({ input ->
            if (capture !== next) return@setOnImageAvailableListener
            val frame = runCatching { input.acquireLatestImage() }.getOrElse {
                if (capture === next && ticket != null) {
                    NavigationOutputs.submitLaneVisionFrame(host, System.nanoTime(), sampleWidth, sampleHeight)
                }
                return@setOnImageAvailableListener
            } ?: return@setOnImageAvailableListener
            frame.use {
                if (capture !== next) return@use
                val plane = it.planes.singleOrNull()?.takeIf { plane -> plane.pixelStride == 4 }
                val stride = plane?.rowStride ?: 0
                val rgba = plane?.buffer?.slice()
                if (ticket != null) {
                    NavigationOutputs.submitLaneVisionFrame(host, it.timestamp, sampleWidth, sampleHeight, stride, rgba)
                }
                if (junctionRequested) updateJunction(next, it.timestamp, rgba, sampleWidth, sampleHeight, stride)
            }
        }, handler)
        sink.setLaneVisionSurface(reader.surface)
        NavigationOutputs.diagnostic("lane vision capture requested stream=110 ticket=$ticket junction=$junctionRequested")
        if (previous != null) handler.post { previous.close() }
    }

    private fun updateJunction(capture: Capture, timestamp: Long, rgba: ByteBuffer?, width: Int, height: Int, stride: Int) {
        if (capture.junctionUnavailable) return
        val junctionImage = capture.junctionImage ?: runCatching { JunctionImageCapture() }.getOrElse {
            capture.junctionUnavailable = true
            capture.junction = null
            NavigationOutputs.diagnostic("junction image unavailable stream=110 stage=native")
            Log.e("CoPlay-LaneVision", "Native junction image recognition is unavailable", it)
            return
        }.also { capture.junctionImage = it }
        when (val update = junctionImage.sample(rgba, width, height, stride, timestamp, System.nanoTime())) {
            JunctionImageCapture.Update.Keep -> Unit
            JunctionImageCapture.Update.Hide -> capture.junction = null
            JunctionImageCapture.Update.Refresh -> capture.junction = capture.junction?.copy(receivedAt = SystemClock.uptimeMillis())
            is JunctionImageCapture.Update.Show -> capture.junction = JunctionFrame(update.bitmap, SystemClock.uptimeMillis())
        }
    }

    private fun stop() {
        failedRequest = null
        NavigationOutputs.detachLaneVision(host)
        val previous = capture ?: return
        capture = null
        sink.setLaneVisionSurface(null)
        NavigationOutputs.diagnostic("lane vision capture stopped stream=110 ticket=${previous.ticket}")
        worker?.let { Handler(it.looper).post { previous.close() } }
    }

    override fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        main.removeCallbacks(poll)
        stop()
        worker?.quitSafely()
        worker = null
    }
}
