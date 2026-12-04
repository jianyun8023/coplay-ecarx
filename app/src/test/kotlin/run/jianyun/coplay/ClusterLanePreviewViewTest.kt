package run.jianyun.coplay

import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.jianyun.coplay.hud.LaneVisionPreview
import run.jianyun.coplay.hud.LaneVisionStatus
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClusterLanePreviewViewTest {
    @Test @Config(qualifiers = "zh-rCN")
    fun samplingAndFailuresDrawWithoutAConfirmedCrop() {
        val app = RuntimeEnvironment.getApplication()
        val view = ClusterLanePreviewView(app).apply { layout(0, 0, 1920, 720) }
        val statuses = listOf(
            LaneVisionStatus(LaneVisionStatus.State.WAITING_SAMPLE),
            LaneVisionStatus(LaneVisionStatus.State.SEARCHING, LaneVisionStatus.Reason.NO_STRIP, 43),
            LaneVisionStatus(LaneVisionStatus.State.CONFIRMING, frameAgeMs = 28, matchingFrames = 1, candidateLanes = 3),
            LaneVisionStatus(LaneVisionStatus.State.CONFIRMED, frameAgeMs = 29, confirmedLanes = 3),
            LaneVisionStatus(LaneVisionStatus.State.SEARCHING, LaneVisionStatus.Reason.REJECTED, 51),
            LaneVisionStatus(LaneVisionStatus.State.CAPTURE_UNAVAILABLE, LaneVisionStatus.Reason.IMAGE_READER),
            LaneVisionStatus(LaneVisionStatus.State.EXPIRED, LaneVisionStatus.Reason.NO_STRIP, 300),
            LaneVisionStatus(LaneVisionStatus.State.STALLED, LaneVisionStatus.Reason.FRAME_UNAVAILABLE, 1200),
        )
        for (status in statuses) {
            view.setPreview(status)
            val bitmap = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            assertNotEquals("status remains visible without recognition", 0, bitmap.getPixel(1350, 300))
            assertEquals(0, bitmap.getPixel(1300, 300))
            assertEquals(0, bitmap.getPixel(1730, 300))
            val file = File("build/outputs/lane-preview-tests/${status.state}-${status.reason}.png")
            file.parentFile.mkdirs()
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
        assertTrue(view.contentDescription.contains("图像读取失败"))
        assertTrue(view.contentDescription.contains("1200"))
        view.setPreview(null)
        val blank = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(blank))
        assertEquals(0, blank.getPixel(1350, 300))
        assertEquals("", view.contentDescription)
        blank.recycle()
    }

    @Test fun holdingKeepsTheCropAndArrowsWhileShowingTheFailure() {
        val view = ClusterLanePreviewView(RuntimeEnvironment.getApplication()).apply { layout(0, 0, 1920, 720) }
        val crop = LaneVisionPreview(320, 64, IntArray(320 * 64) { 0xff333333.toInt() },
            listOf(LaneVisionPreview.Lane(15, 2, 2, true)))
        view.setPreview(LaneVisionStatus(LaneVisionStatus.State.CONFIRMED, frameAgeMs = 30, confirmedLanes = 1, preview = crop))
        view.setPreview(LaneVisionStatus(LaneVisionStatus.State.HOLDING, LaneVisionStatus.Reason.NO_STRIP, 40, confirmedLanes = 1, preview = crop))
        val bitmap = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        assertEquals(0xff333333.toInt(), bitmap.getPixel(1521, 404))
        assertNotEquals(0, bitmap.getPixel(1521, 450))
        assertTrue(view.contentDescription.contains("Holding"))
        assertTrue(view.contentDescription.contains("No lane strip found"))
        assertEquals(0, bitmap.getPixel(1521, 520))
        val file = File("build/outputs/lane-preview-tests/holding.png")
        file.parentFile.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
}
