package run.jianyun.coplay.media

import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import run.jianyun.coplay.hud.HudPublicationState
import run.jianyun.coplay.hud.NativeHudPublication
import run.jianyun.coplay.hud.NavigationOutputWorker
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LaneVisionTimingDeviceTest {
    @Test fun measureFullResolutionCaptureAndRecognition() {
        val path = InstrumentationRegistry.getArguments().getString("laneFrame")
        assumeNotNull(path)
        val bitmap = checkNotNull(BitmapFactory.decodeFile(path))
        val capture = HandlerThread("lane-timing-capture").apply { start() }
        val reader = ImageReader.newInstance(bitmap.width, bitmap.height, PixelFormat.RGBA_8888, 2)
        val output = NavigationOutputWorker("lane-timing-recognition") {}
        val publication = HudPublicationState()
        publication.setLaneVisionOutputs(preview = true, publish = true)
        publication.setLaneVisionActive(true)
        output.start {}
        val samples = LinkedBlockingQueue<LongArray>()
        reader.setOnImageAvailableListener({ input ->
            input.acquireLatestImage()?.use { image ->
                val at = image.timestamp
                val plane = image.planes.single()
                val rgba = plane.buffer.slice()
                val pixelsReady = System.nanoTime()
                val frame = NativeHudPublication.captureLaneFrame(rgba, image.width, image.height, plane.rowStride)
                val converted = System.nanoTime()
                output.submit(release = { NativeHudPublication.releaseLaneFrame(frame) }) {
                    val started = System.nanoTime()
                    publication.recognizeLaneFrame(at, "高德地图", frame)
                    val finished = System.nanoTime()
                    samples.offer(longArrayOf(at, pixelsReady - at, converted - pixelsReady, started - converted,
                        finished - started, finished - at, publication.laneVisionStatus().confirmedLanes.toLong()))
                }
            }
        }, Handler(capture.looper))
        val fanout = GlVideoFanout(bitmap.width, bitmap.height)
        val rows = ArrayList<LongArray>()
        try {
            fanout.setMirror(LANE_VISION_MIRROR, reader.surface)
            repeat(40) {
                val canvas = fanout.input.lockCanvas(null)
                canvas.drawBitmap(bitmap, 0f, 0f, null)
                fanout.input.unlockCanvasAndPost(canvas)
                val sample = samples.poll(5, TimeUnit.SECONDS)
                assertNotNull("capture and recognition must complete", sample)
                rows.add(sample!!)
                Log.i("LaneVisionTiming", "sample=$it captureUs=${sample[1] / 1000} convertUs=${sample[2] / 1000} " +
                    "queueUs=${sample[3] / 1000} recognizeUs=${sample[4] / 1000} totalUs=${sample[5] / 1000} confirmed=${sample[6]}")
                Thread.sleep(220)
            }
            assertTrue("fixture must produce confirmed lanes", rows.any { it[6] > 0 })
            for ((index, name) in listOf("capture", "convert", "queue", "recognize", "total").withIndex()) {
                val values = rows.drop(5).map { it[index + 1] / 1000 }.sorted()
                Log.i("LaneVisionTiming", "$name samples=${values.size} medianUs=${values[values.size / 2]} " +
                    "p95Us=${values[(values.size * 95 / 100).coerceAtMost(values.lastIndex)]} maxUs=${values.last()}")
            }
        } finally {
            fanout.close()
            val stopped = CountDownLatch(1)
            Handler(capture.looper).post { reader.close(); stopped.countDown() }
            assertTrue(stopped.await(3, TimeUnit.SECONDS))
            capture.quitSafely()
            capture.join(3_000)
            val closed = CountDownLatch(1)
            output.clear { publication.close(); closed.countDown() }
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            bitmap.recycle()
        }
    }
}
