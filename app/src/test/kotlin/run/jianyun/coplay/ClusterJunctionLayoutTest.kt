package run.jianyun.coplay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Looper
import android.view.Display
import android.view.ViewGroup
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

    @Test fun junctionBoundsStayInsideTheRedBoxAndClearOfMenuAndArrivalStrip() {
        for ((width, height) in listOf(330 to 228, 330 to 209, 200 to 330, 330 to 80)) {
            val bounds = clusterJunctionBounds(width, height, RectF())
            assertTrue("$width×$height $bounds", bounds.left >= CLUSTER_JUNCTION_LEFT && bounds.top == CLUSTER_JUNCTION_TOP)
            assertTrue("$width×$height $bounds", bounds.right <= CLUSTER_JUNCTION_RIGHT && bounds.bottom <= CLUSTER_JUNCTION_BOTTOM)
            assertEquals(width.toFloat() / height, bounds.width() / bounds.height(), 0.01f)
            assertTrue(bounds.right < RIGHT_MENU_LEFT)
            assertTrue(bounds.bottom + 8f + 100f <= ARRIVAL_STRIP_TOP - 8f)
        }
        val photo = clusterJunctionBounds(330, 228, RectF())
        assertEquals(1340f, photo.left, 0.01f)
        assertEquals(1712f, photo.right, 0.01f)
        assertEquals(257.02f, photo.height(), 0.05f)
    }

    @Test fun photoDrawsAtFullSizeWithOriginalColorsAndCompactLanesBelow() {
        val photo = Bitmap.createBitmap(330, 228, Bitmap.Config.ARGB_8888).apply { eraseColor(PHOTO) }
        val junction = ClusterJunctionView(app).apply { layout(0, 0, 1920, 720); image = photo }
        val preview = ClusterLanePreviewView(app).apply { layout(0, 0, 1920, 720) }
        preview.setPreview(confirmed())
        preview.setJunctionBottom(clusterJunctionBounds(photo.width, photo.height, RectF()).bottom)

        val overlays = render(junction, preview)
        assertEquals(PHOTO, overlays.getPixel(1342, 102))
        assertEquals(PHOTO, overlays.getPixel(1710, 355))
        assertEquals(PHOTO, overlays.getPixel(1526, 300))
        assertNotEquals(0, overlays.getPixel(1350, 370))
        assertNotEquals(LANE_CROP, overlays.getPixel(1521, 404))
        assertEquals(0, overlays.getPixel(1350, 470))
        assertBlank(overlays, 0, 0, 1338, 720)
        assertBlank(overlays, 1713, 0, 1920, 720)
        assertBlank(overlays, 0, (ARRIVAL_STRIP_TOP - 8f).toInt(), 1920, 720)
        overlays.recycle()
    }

    @Test fun tallDiagramKeepsTheStatusCardAboveTheArrivalStrip() {
        val diagram = Bitmap.createBitmap(200, 330, Bitmap.Config.ARGB_8888).apply { eraseColor(PHOTO) }
        val junction = ClusterJunctionView(app).apply { layout(0, 0, 1920, 720); image = diagram }
        val preview = ClusterLanePreviewView(app).apply { layout(0, 0, 1920, 720) }
        preview.setPreview(LaneVisionStatus(LaneVisionStatus.State.SEARCHING, LaneVisionStatus.Reason.NO_STRIP, 43))
        preview.setJunctionBottom(clusterJunctionBounds(diagram.width, diagram.height, RectF()).bottom)

        val overlays = render(junction, preview)
        assertEquals(PHOTO, overlays.getPixel(1526, 430))
        assertNotEquals(0, overlays.getPixel(1350, 450))
        assertBlank(overlays, 0, 485, 1920, 720)
        assertBlank(overlays, 1713, 0, 1920, 720)
        overlays.recycle()
    }

    @Test fun hidingTheImageRestoresTheDebugLaneLayout() {
        val photo = Bitmap.createBitmap(330, 228, Bitmap.Config.ARGB_8888).apply { eraseColor(PHOTO) }
        val junction = ClusterJunctionView(app).apply { layout(0, 0, 1920, 720); image = photo }
        val preview = ClusterLanePreviewView(app).apply { layout(0, 0, 1920, 720) }
        preview.setPreview(confirmed())
        preview.setJunctionBottom(clusterJunctionBounds(photo.width, photo.height, RectF()).bottom)
        render(junction, preview).recycle()

        junction.image = null
        preview.setJunctionBottom(null)
        val overlays = render(junction, preview)
        assertEquals(LANE_CROP, overlays.getPixel(1521, 404))
        assertNotEquals(0, overlays.getPixel(1521, 450))
        assertNotEquals(PHOTO, overlays.getPixel(1526, 300))
        assertEquals(0, overlays.getPixel(1526, 200))
        overlays.recycle()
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
                assertEquals(0, it.getPixel(1521, 404))
                it.recycle()
            }

            val custom = SafeAreaRect(1300, 300, 1800, 560)
            AirPlayPersistence.saveClusterJunctionRect(app, custom)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(custom, junction.layoutOverride)
            panel.setLanePreview(confirmed())
            render(junction, preview).also { withDebug ->
                panel.setLanePreview(null)
                render(junction, preview).also { withoutDebug ->
                    assertEquals(PHOTO, withDebug.getPixel(1521, 404))
                    for (y in 300 until 560) for (x in 1362 until 1737) {
                        assertEquals(withoutDebug.getPixel(x, y), withDebug.getPixel(x, y))
                    }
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

    private fun assertBlank(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int) {
        for (y in top until bottom) for (x in left until right) {
            assertEquals("pixel ($x, $y)", 0, bitmap.getPixel(x, y))
        }
    }

    private companion object {
        const val PHOTO = 0xFF2266AA.toInt()
        const val LANE_CROP = 0xFF333333.toInt()
        const val RIGHT_MENU_LEFT = 1730f
        const val ARRIVAL_STRIP_TOP = 548f
    }
}
