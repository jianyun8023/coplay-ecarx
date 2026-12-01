package run.jianyun.coplay

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.media.AndroidMediaSink
import kotlin.math.roundToInt

internal class LaneVisionCapture : AutoCloseable {
    private class Capture(val sink: AndroidMediaSink, val ticket: Long, val reader: ImageReader)

    private val host = Any()
    private var worker: HandlerThread? = null
    @Volatile private var capture: Capture? = null
    private var failedTicket: Long? = null

    fun update(sink: AndroidMediaSink?, width: Int, height: Int) {
        val ticket = if (sink != null && width > 0 && height > 0) NavigationOutputs.laneVisionTicket(host) else null
        if (sink == null || ticket == null) {
            stop()
            return
        }
        val sampleWidth = width.coerceAtMost(1920)
        val sampleHeight = (height * (sampleWidth.toDouble() / width)).roundToInt().coerceAtLeast(1)
        val previous = capture
        if (previous != null && previous.sink === sink && previous.ticket == ticket &&
            previous.reader.width == sampleWidth && previous.reader.height == sampleHeight) return
        if (failedTicket == ticket) return
        val thread = worker ?: HandlerThread("coplay-lane-vision").also { it.start(); worker = it }
        val handler = Handler(thread.looper)
        val reader = runCatching { ImageReader.newInstance(sampleWidth, sampleHeight, PixelFormat.RGBA_8888, 2) }
            .getOrElse {
                stop()
                failedTicket = NavigationOutputs.laneVisionTicket(host)
                Log.w("CoPlay-LaneVision", "Could not create the lane image reader", it)
                return
            }
        val next = Capture(sink, ticket, reader)
        capture = next
        reader.setOnImageAvailableListener({ input ->
            if (capture !== next) return@setOnImageAvailableListener
            val frame = runCatching { input.acquireLatestImage() }.getOrElse {
                if (capture === next) NavigationOutputs.submitLaneVisionFrame(ticket, sampleWidth, sampleHeight)
                return@setOnImageAvailableListener
            } ?: return@setOnImageAvailableListener
            frame.use {
                if (capture !== next) return@use
                val plane = it.planes.singleOrNull()?.takeIf { plane -> plane.pixelStride == 4 }
                NavigationOutputs.submitLaneVisionFrame(ticket, sampleWidth, sampleHeight,
                    plane?.rowStride ?: 0, plane?.buffer?.slice())
            }
        }, handler)
        sink.setLaneVisionSurface(reader.surface)
        if (previous != null) {
            if (previous.sink !== sink) previous.sink.setLaneVisionSurface(null)
            handler.post { previous.reader.close() }
        }
    }

    fun stop() {
        NavigationOutputs.detachLaneVision(host)
        val previous = capture ?: return
        capture = null
        previous.sink.setLaneVisionSurface(null)
        worker?.let { Handler(it.looper).post { previous.reader.close() } }
    }

    override fun close() {
        stop()
        worker?.quitSafely()
        worker = null
    }
}
