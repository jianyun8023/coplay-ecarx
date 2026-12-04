package run.jianyun.coplay.media

import android.graphics.Color
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LaneVisionTimestampDeviceTest {
    @Test fun imageReaderPreservesTheAcquisitionClockAndMirrorReuseDoesNotReplayAFrame() {
        val worker = HandlerThread("lane-timestamp-test").apply { start() }
        val reader = ImageReader.newInstance(320, 180, PixelFormat.RGBA_8888, 2)
        val samples = LinkedBlockingQueue<Long>()
        reader.setOnImageAvailableListener({ input ->
            input.acquireLatestImage()?.use { samples.offer(it.timestamp) }
        }, Handler(worker.looper))
        val fanout = GlVideoFanout(320, 180)
        try {
            fanout.setMirror(LANE_VISION_MIRROR, reader.surface)
            val beforeFirst = System.nanoTime()
            val firstCanvas = fanout.input.lockCanvas(null)
            firstCanvas.drawColor(Color.GREEN)
            fanout.input.unlockCanvasAndPost(firstCanvas)
            val first = samples.poll(5, TimeUnit.SECONDS)
            assertNotNull("lane mirror must deliver a sample", first)
            val capturedAt = GlVideoFanout::class.java.getDeclaredField("pictureCapturedAt").apply { isAccessible = true }
            assertEquals("EGL presentation timestamp must reach ImageReader unchanged", capturedAt.getLong(fanout), first!!.toLong())
            assertTrue(first in beforeFirst..System.nanoTime())

            val resetAt = System.nanoTime()
            fanout.setMirror(LANE_VISION_MIRROR, reader.surface)
            assertNull("reusing the mirror must not replay the old texture", samples.poll(300, TimeUnit.MILLISECONDS))
            val secondCanvas = fanout.input.lockCanvas(null)
            secondCanvas.drawColor(Color.BLUE)
            fanout.input.unlockCanvasAndPost(secondCanvas)
            val second = samples.poll(5, TimeUnit.SECONDS)
            assertNotNull(second)
            assertEquals(capturedAt.getLong(fanout), second!!.toLong())
            assertTrue(first < resetAt)
            assertTrue(second > resetAt)
        } finally {
            fanout.close()
            reader.close()
            worker.quitSafely()
            worker.join(2_000)
        }
    }
}
