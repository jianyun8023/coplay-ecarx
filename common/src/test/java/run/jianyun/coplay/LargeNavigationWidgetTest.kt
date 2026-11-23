package run.jianyun.coplay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.host.R
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-sw1080dp-w1920dp-h944dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargeNavigationWidgetTest {
    @Test fun factoryMediaSlotShowsGuidanceInBothAppearances() {
        val route = CarPlayGlance.Snapshot(
            connected = true, maneuverType = 2, distanceMeters = 350, road = "滨江大道",
            destination = "滨江公园", arrivalEpochSeconds = 1795445280,
            remainingMeters = 7200, remainingSeconds = 780, song = "Night Drive", playing = true,
        )
        for (mode in listOf("notnight", "night")) {
            RuntimeEnvironment.setQualifiers("+$mode")
            val app = RuntimeEnvironment.getApplication()
            val view = NavigationWidgetUpdater.views(app, route, LargeNavigationWidget::class.java)
                .apply(app, FrameLayout(app))
            captureMediaSlot(view, "widget-large-$mode")
            val face = view.findViewById<View>(R.id.widget_root)
            assertEquals(listOf(20, 20, 570, 790), listOf(face.left, face.top, face.width, face.height))
            assertEquals("350 米", view.findViewById<TextView>(R.id.widget_distance).text.toString())
            assertEquals(route.road, view.findViewById<TextView>(R.id.widget_road).text)
            assertEquals("前往 滨江公园", view.findViewById<TextView>(R.id.widget_destination).text)
            assertEquals(View.VISIBLE, view.findViewById<View>(R.id.widget_trip_arrival).visibility)
            assertEquals("7.2 公里", view.findViewById<TextView>(R.id.widget_trip_distance_value).text)
            assertEquals("13 分钟", view.findViewById<TextView>(R.id.widget_trip_time_value).text)
            assertEquals("Night Drive", view.findViewById<TextView>(R.id.widget_footer_title).text)
            assertEquals(app.getString(R.string.home_glance_playing), view.findViewById<TextView>(R.id.widget_playback_state).text)
            assertTrue(face.performClick())
            assertEquals(CarPlayHostActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)

            for (connected in listOf(true, false)) {
                NavigationWidgetUpdater.views(app, CarPlayGlance.Snapshot(connected = connected), LargeNavigationWidget::class.java)
                    .reapply(app, view)
                val state = if (connected) R.string.widget_no_route else R.string.widget_not_connected
                assertEquals(app.getString(state), view.findViewById<TextView>(R.id.widget_idle_title).text)
                assertEquals(View.GONE, view.findViewById<View>(R.id.widget_turn).visibility)
                assertEquals(View.GONE, view.findViewById<View>(R.id.widget_trip).visibility)
                assertEquals(View.GONE, view.findViewById<View>(R.id.widget_destination).visibility)
                assertEquals(View.GONE, view.findViewById<View>(R.id.widget_media).visibility)
                assertEquals(View.VISIBLE, view.findViewById<View>(R.id.widget_entry).visibility)
                val entry = if (connected) R.string.open_carplay else R.string.widget_open_coplay
                assertEquals(app.getString(entry), view.findViewById<TextView>(R.id.widget_entry).text)
                if (!connected) captureMediaSlot(view, "widget-idle-$mode")
            }
            assertTrue(face.performClick())
            assertEquals(CoPlayActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
        }
    }

    @Test fun pickerPreviewsUseThePlacedCardLayout() {
        for (locale in listOf("en-rUS", "zh-rCN", "zh-rTW")) {
            RuntimeEnvironment.setQualifiers("+$locale-night")
            val app = RuntimeEnvironment.getApplication()
            val route = CarPlayGlance.Snapshot(
                connected = true, maneuverType = 2, distanceMeters = 350,
                road = "G15", remainingMeters = 7200, remainingSeconds = 780, song = "Night Drive", playing = true,
            )
            val view = NavigationWidgetUpdater.views(app, route, LargeNavigationWidget::class.java)
                .apply(app, FrameLayout(app))
            captureMediaSlot(view, "widget-picker-$locale")
            assertEquals(GlanceText.distance(app, 350), view.findViewById<TextView>(R.id.widget_distance).text.toString())
            assertEquals(View.GONE, view.findViewById<View>(R.id.widget_trip_arrival).visibility)
        }
    }

    @Test fun minimumSizeFitsManeuverAndRoadName() {
        RuntimeEnvironment.setQualifiers("zh-rCN-sw360dp-w360dp-h720dp-port-mdpi")
        val app = RuntimeEnvironment.getApplication()
        val route = CarPlayGlance.Snapshot(
            connected = true, maneuverType = 2, distanceMeters = 350, road = "滨江大道",
            remainingMeters = 7200, remainingSeconds = 780, song = "Night Drive",
        )
        val view = NavigationWidgetUpdater.views(app, route, LargeNavigationWidget::class.java)
            .apply(app, FrameLayout(app))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 180, 240)
        val turn = view.findViewById<View>(R.id.widget_turn)
        val hero = turn.parent as View
        assertTrue("Turn extends beyond its stage: ${turn.top}..${turn.bottom} / ${hero.height}",
            turn.top >= 0 && turn.bottom <= hero.height)
        assertTrue(view.findViewById<View>(R.id.widget_road).bottom <= turn.height)
        assertEquals(app.getString(R.string.home_glance_paused), view.findViewById<TextView>(R.id.widget_playback_state).text)
    }

    @Test fun wideCardStillShowsTheCombinedTripAndPlaybackLines() {
        val app = RuntimeEnvironment.getApplication()
        val route = CarPlayGlance.Snapshot(
            connected = true, maneuverType = 1, road = "G15", remainingSeconds = 780, song = "Night Drive",
        )
        val view = NavigationWidgetUpdater.views(app, route, NavigationWidget::class.java).apply(app, FrameLayout(app))
        assertEquals("13 分钟", view.findViewById<TextView>(R.id.widget_eta).text)
        assertEquals("❚❚ Night Drive", view.findViewById<TextView>(R.id.widget_song).text)
        NavigationWidgetUpdater.views(app, CarPlayGlance.Snapshot(), NavigationWidget::class.java).reapply(app, view)
        assertEquals(View.GONE, view.findViewById<View>(R.id.widget_eta).visibility)
        assertEquals(View.GONE, view.findViewById<View>(R.id.widget_song).visibility)
    }

    private fun captureMediaSlot(view: View, name: String) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(610, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(830, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 610, 830)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val output = File("build/reports/coplay-oem-ui/$name.png")
        output.parentFile.mkdirs()
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
}
