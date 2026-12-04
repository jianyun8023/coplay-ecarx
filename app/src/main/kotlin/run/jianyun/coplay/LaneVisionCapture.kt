package run.jianyun.coplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.media.AndroidMediaSink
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
    private class Capture(val request: Request, val reader: ImageReader) {
        var previousBounds: AmapJunctionImage.Bounds? = null
        @Volatile var junction: JunctionFrame? = null
    }

    private val host = Any()
    private val main = Handler(Looper.getMainLooper())
    private var worker: HandlerThread? = null
    @Volatile private var capture: Capture? = null
    private var failedRequest: Request? = null
    private val poll = object : Runnable {
        override fun run() {
            update()
            main.postDelayed(this, 250)
        }
    }

    init {
        main.post(poll)
    }

    fun junctionImage(): Bitmap? = capture?.junction?.takeIf {
        SystemClock.uptimeMillis() - it.receivedAt < 800
    }?.bitmap

    private fun update() {
        if (width <= 0 || height <= 0 || !sessionActive() || !sink.mainScreenReceiving) {
            stop()
            return
        }
        val lanesEnabled = EcarxOutputSettings.laneVisionCaptureEnabled(context)
        val ticket = if (lanesEnabled) NavigationOutputs.laneVisionTicket(host) else null
        val request = Request(ticket, junctionWanted())
        if (ticket == null && !request.junction) {
            stop()
            return
        }
        val previous = capture
        if (previous?.request == request || failedRequest == request) return
        if (!lanesEnabled && previous?.request?.laneTicket != null) NavigationOutputs.detachLaneVision(host)

        val sampleWidth = width.coerceAtMost(1920)
        val sampleHeight = (height * (sampleWidth.toDouble() / width)).roundToInt().coerceAtLeast(1)
        val thread = worker ?: HandlerThread("coplay-lane-vision").also { it.start(); worker = it }
        val handler = Handler(thread.looper)
        val reader = runCatching { ImageReader.newInstance(sampleWidth, sampleHeight, PixelFormat.RGBA_8888, 2) }
            .getOrElse {
                stop()
                if (ticket != null) {
                    NavigationOutputs.laneVisionTicket(host)
                    NavigationOutputs.laneVisionCaptureUnavailable(host)
                }
                failedRequest = request
                NavigationOutputs.diagnostic("lane vision capture unavailable stream=110 stage=image-reader")
                Log.w("CoPlay-LaneVision", "Could not create the image reader", it)
                return
            }
        val next = Capture(request, reader)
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
                if (request.junction) {
                    val bounds = rgba?.let { pixels -> AmapJunctionImage.find(pixels, sampleWidth, sampleHeight, stride) }
                    val confirmed = bounds != null && bounds == next.previousBounds
                    next.previousBounds = bounds
                    next.junction = if (confirmed) {
                        JunctionFrame(AmapJunctionImage.bitmap(rgba, stride, bounds), SystemClock.uptimeMillis())
                    } else null
                }
            }
        }, handler)
        sink.setLaneVisionSurface(reader.surface)
        NavigationOutputs.diagnostic("lane vision capture requested stream=110 ticket=$ticket junction=${request.junction}")
        if (previous != null) handler.post { previous.reader.close() }
    }

    private fun stop() {
        failedRequest = null
        NavigationOutputs.detachLaneVision(host)
        val previous = capture ?: return
        capture = null
        sink.setLaneVisionSurface(null)
        NavigationOutputs.diagnostic("lane vision capture stopped stream=110 ticket=${previous.request.laneTicket}")
        worker?.let { Handler(it.looper).post { previous.reader.close() } }
    }

    override fun close() {
        main.removeCallbacks(poll)
        stop()
        worker?.quitSafely()
        worker = null
    }
}
