package run.jianyun.coplay

import android.content.Context
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.media.AndroidMediaSink
import kotlin.math.roundToInt

internal class LaneVisionCapture(
    private val context: Context,
    private val sink: AndroidMediaSink,
    private val width: Int,
    private val height: Int,
    private val currentSession: () -> AirPlaySession?,
) : AutoCloseable {
    private class Capture(var ticket: Long, val reader: ImageReader, val session: AirPlaySession)

    private val host = Any()
    private val main = Handler(Looper.getMainLooper())
    private val prefs = AirPlayPersistence.preferences(context)
    private var worker: HandlerThread? = null
    @Volatile private var capture: Capture? = null
    private var failedTicket: Long? = null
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

    private fun update() {
        val session = currentSession()
        if (session == null || width <= 0 || height <= 0 || !sink.mainScreenReceiving) {
            stop()
            return
        }
        if (capture?.session?.let { it !== session } == true) stop()
        val ticket = NavigationOutputs.laneVisionTicket(host)
        if (ticket == null) {
            stop()
            return
        }
        val previous = capture
        if (previous != null) {
            if (previous.ticket != ticket) {
                previous.ticket = ticket
                NavigationOutputs.diagnostic("lane vision capture reused stream=110 ticket=$ticket")
            }
            sink.setLaneVisionSurface(previous.reader.surface)
            return
        }
        if (failedTicket == ticket) return
        val sampleWidth = width.coerceAtMost(1920)
        val sampleHeight = (height * (sampleWidth.toDouble() / width)).roundToInt().coerceAtLeast(1)
        val thread = worker ?: HandlerThread("coplay-lane-vision").also { it.start(); worker = it }
        val handler = Handler(thread.looper)
        val reader = runCatching { ImageReader.newInstance(sampleWidth, sampleHeight, PixelFormat.RGBA_8888, 2) }
            .getOrElse {
                failedTicket = ticket
                NavigationOutputs.laneVisionCaptureUnavailable(host)
                NavigationOutputs.diagnostic("lane vision capture unavailable stream=110 stage=image-reader")
                Log.w("CoPlay-LaneVision", "Could not create the lane image reader", it)
                return
            }
        val next = Capture(ticket, reader, session)
        capture = next
        reader.setOnImageAvailableListener({ input ->
            if (capture !== next) return@setOnImageAvailableListener
            val frame = runCatching { input.acquireLatestImage() }.getOrElse {
                if (capture === next) NavigationOutputs.submitLaneVisionFrame(host, System.nanoTime(), sampleWidth, sampleHeight)
                return@setOnImageAvailableListener
            } ?: return@setOnImageAvailableListener
            frame.use {
                if (capture !== next) return@use
                val plane = it.planes.singleOrNull()?.takeIf { plane -> plane.pixelStride == 4 }
                NavigationOutputs.submitLaneVisionFrame(host, it.timestamp, sampleWidth, sampleHeight,
                    plane?.rowStride ?: 0, plane?.buffer?.slice())
            }
        }, handler)
        sink.setLaneVisionSurface(reader.surface)
        NavigationOutputs.diagnostic("lane vision capture requested stream=110 ticket=$ticket")
    }

    private fun stop() {
        val previous = capture
        capture = null
        failedTicket = null
        NavigationOutputs.detachLaneVision(host)
        if (previous == null) return
        sink.setLaneVisionSurface(null)
        NavigationOutputs.diagnostic("lane vision capture stopped stream=110 ticket=${previous.ticket}")
        worker?.let { Handler(it.looper).post { previous.reader.close() } }
    }

    override fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        main.removeCallbacks(poll)
        stop()
        worker?.quitSafely()
        worker = null
    }
}
