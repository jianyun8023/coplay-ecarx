package run.jianyun.coplay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Looper
import android.view.Display
import android.view.ViewGroup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.hud.LaneVisionPreview
import run.jianyun.coplay.hud.LaneVisionStatus

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClusterJunctionLayoutTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun defaultBoundsMatchTheBenchLayoutAndPreserveAspectRatio() {
        val frame = SafeAreaRect(1249, 246, 1727, 652)
        assertEquals(frame, DEFAULT_CLUSTER_JUNCTION_RECT)
        for ((width, height) in listOf(330 to 228, 330 to 209, 200 to 330, 330 to 80)) {
            val bounds = clusterJunctionBounds(width, height, RectF())
            assertTrue("$width×$height $bounds", bounds.left >= frame.left && bounds.top == frame.top.toFloat())
            assertTrue("$width×$height $bounds", bounds.right <= frame.right && bounds.bottom <= frame.bottom)
            assertEquals(width.toFloat() / height, bounds.width() / bounds.height(), 0.01f)
        }
        val photo = clusterJunctionBounds(330, 228, RectF())
        assertEquals(1249f, photo.left, 0.01f)
        assertEquals(1727f, photo.right, 0.01f)
        assertEquals(330.25f, photo.height(), 0.05f)
    }

    @Test fun defaultPhotoCoversTheDebugPreviewUntilItIsHidden() {
        val photo = Bitmap.createBitmap(330, 228, Bitmap.Config.ARGB_8888).apply { eraseColor(PHOTO) }
        val junction = ClusterJunctionView(app).apply { layout(0, 0, 1920, 720); image = photo }
        val preview = ClusterLanePreviewView(app).apply { layout(0, 0, 1920, 720) }
        preview.setPreview(confirmed())
        val overlays = render(junction, preview)
        for (x in listOf(1252, 1724)) {
            assertEquals(0, overlays.getPixel(x, 248))
            assertEquals(0, overlays.getPixel(x, 574))
            assertEquals(PHOTO, overlays.getPixel(x, 404))
        }
        assertEquals(PHOTO, overlays.getPixel(1521, 404))
        assertBlank(overlays, 0, 0, 1920, 246)
        assertBlank(overlays, 0, 0, 1249, 720)
        assertBlank(overlays, 1727, 0, 1920, 720)
        assertBlank(overlays, 0, 577, 1920, 720)
        overlays.recycle()

        junction.image = null
        val revealed = render(junction, preview)
        assertEquals(LANE_CROP, revealed.getPixel(1521, 404))
        assertNotEquals(0, revealed.getPixel(1521, 450))
        assertNotEquals(PHOTO, revealed.getPixel(1526, 300))
        assertEquals(0, revealed.getPixel(1526, 200))
        revealed.recycle()
        photo.recycle()
    }

    @Test fun tallDiagramKeepsTheDebugStatusAtItsOwnPosition() {
        val diagram = Bitmap.createBitmap(200, 330, Bitmap.Config.ARGB_8888).apply { eraseColor(PHOTO) }
        val junction = ClusterJunctionView(app).apply { layout(0, 0, 1920, 720); image = diagram }
        val preview = ClusterLanePreviewView(app).apply { layout(0, 0, 1920, 720) }
        preview.setPreview(LaneVisionStatus(LaneVisionStatus.State.SEARCHING, LaneVisionStatus.Reason.NO_STRIP, 43))
        val overlays = render(junction, preview)
        assertEquals(PHOTO, overlays.getPixel(1488, 648))
        assertNotEquals(0, overlays.getPixel(1488, 651))
        assertNotEquals(0, overlays.getPixel(1680, 320))
        assertEquals(0, overlays.getPixel(1680, 450))
        assertBlank(overlays, 0, 652, 1920, 720)
        overlays.recycle()
        diagram.recycle()
    }

    @Test fun savingACustomLayoutMovesTheLiveImageAndKeepsItAboveAnOverlappingDebugWindow() {
        AirPlayPersistence.saveClusterJunctionRect(app, null)
        val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val panel = EcarxClusterPresentation(app, display, onSurface = {})
        val photo = Bitmap.createBitmap(330, 228, Bitmap.Config.ARGB_8888).apply { eraseColor(PHOTO) }
        panel.show()
        try {
            val junction = ReflectionHelpers.getField<ClusterJunctionView>(panel, "junction")
            val preview = ReflectionHelpers.getField<ClusterLanePreviewView>(panel, "lanePreview")
            junction.layout(0, 0, 1920, 720)
            preview.layout(0, 0, 1920, 720)
            val layers = junction.parent as ViewGroup
            assertTrue(layers.indexOfChild(junction) > layers.indexOfChild(preview))
            panel.setJunctionImage(photo)
            render(junction, preview).also {
                assertEquals(PHOTO, it.getPixel(1252, 404))
                it.recycle()
            }

            val custom = SafeAreaRect(1300, 300, 1800, 560)
            AirPlayPersistence.saveClusterJunctionRect(app, custom)
            shadowOf(Looper.getMainLooper()).idle()
            panel.setLanePreview(confirmed())
            render(junction, preview).also { withDebug ->
                panel.setLanePreview(null)
                render(junction, preview).also { withoutDebug ->
                    assertEquals(0, withDebug.getPixel(1252, 404))
                    assertEquals(PHOTO, withDebug.getPixel(1521, 404))
                    assertArrayEquals("debug overlay obscured the photo",
                        pixels(withoutDebug, 1362, 330, 1737, 530), pixels(withDebug, 1362, 330, 1737, 530))
                    withoutDebug.recycle()
                }
                withDebug.recycle()
            }
        } finally {
            panel.dismiss()
            AirPlayPersistence.saveClusterJunctionRect(app, null)
            photo.recycle()
        }
    }

    @Test fun arrivalStripReservesSpaceOnlyForTheDefaultJunctionLayout() {
        val view = ClusterJunctionView(app).apply { layout(0, 0, 1920, 720) }
        val preview = ClusterLanePreviewView(app)
        val image = Bitmap.createBitmap(330, 228, Bitmap.Config.ARGB_8888).apply { eraseColor(PHOTO) }
        view.image = image
        view.setGuidance(night = false, stripVisible = true)
        render(view, preview).also {
            assertEquals(PHOTO, it.getPixel(1488, 529))
            assertBlank(it, 0, 532, 1920, 720)
            it.recycle()
        }
        view.layoutOverride = SafeAreaRect(1200, 300, 1700, 620)
        render(view, preview).also {
            assertEquals(PHOTO, it.getPixel(1488, 610))
            it.recycle()
        }
        view.layoutOverride = null
        view.setGuidance(night = false, stripVisible = false)
        render(view, preview).also {
            assertEquals(PHOTO, it.getPixel(1488, 570))
            it.recycle()
        }
        image.recycle()
    }

    @Test fun nightModeOnlyChangesTheRimEvenWhenTheGuidanceStripIsOff() {
        val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val panel = EcarxClusterPresentation(app, display, onSurface = {})
        val photo = Bitmap.createBitmap(330, 209, Bitmap.Config.ARGB_8888).apply { eraseColor(PHOTO) }
        panel.setGuidance(null, night = true)
        panel.show()
        try {
            val view = ReflectionHelpers.getField<ClusterJunctionView>(panel, "junction")
            view.layout(0, 0, 1920, 720)
            val preview = ClusterLanePreviewView(app)
            panel.setJunctionImage(photo)
            val night = render(view, preview)
            panel.setGuidance(null, night = false)
            val day = render(view, preview)
            assertNotEquals(day.getPixel(1400, 246), night.getPixel(1400, 246))
            assertArrayEquals(pixels(day, 1300, 249, 1676, 545), pixels(night, 1300, 249, 1676, 545))
            assertEquals(PHOTO, night.getPixel(1488, 404))
            panel.setJunctionImage(null)
            render(view, preview).also {
                assertBlank(it, 0, 0, 1920, 720)
                it.recycle()
            }
            day.recycle()
            night.recycle()
        } finally {
            panel.dismiss()
            photo.recycle()
        }
    }

    private fun confirmed() = LaneVisionStatus(LaneVisionStatus.State.CONFIRMED, frameAgeMs = 30, confirmedLanes = 3,
        preview = LaneVisionPreview(320, 64, IntArray(320 * 64) { LANE_CROP }, listOf(
            LaneVisionPreview.Lane(15, 1, 0, false),
            LaneVisionPreview.Lane(15, 2, 2, true),
            LaneVisionPreview.Lane(15, 4, 4, true),
        )))

    private fun render(junction: ClusterJunctionView, preview: ClusterLanePreviewView): Bitmap =
        Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            preview.draw(canvas)
            junction.draw(canvas)
        }

    private fun pixels(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int): IntArray {
        val width = right - left
        val height = bottom - top
        return IntArray(width * height).also { bitmap.getPixels(it, 0, width, left, top, width, height) }
    }

    private fun assertBlank(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int) {
        val index = pixels(bitmap, left, top, right, bottom).indexOfFirst { it != 0 }
        val width = right - left
        assertTrue("unexpected pixel (${left + index % width}, ${top + index / width})", index < 0)
    }

    private companion object {
        const val PHOTO = 0xFF2266AA.toInt()
        const val LANE_CROP = 0xFF333333.toInt()
    }
}
