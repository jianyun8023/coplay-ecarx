package run.jianyun.coplay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.appwidget.AppWidgetManager
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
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
import org.robolectric.shadows.ShadowSystemProperties
import run.jianyun.coplay.glance.CarPlayGlance
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-sw1080dp-w1920dp-h944dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargeNavigationWidgetTest {
    @Test fun idleCardsUseTheVehicleArtworkInBothSizesAndStyles() {
        val idle = CarPlayGlance.Snapshot()
        val route = idle.copy(connected = true, maneuverType = 2, road = "滨江大道")
        for (mode in listOf("notnight", "night")) {
            RuntimeEnvironment.setQualifiers("+$mode")
            val app = RuntimeEnvironment.getApplication()
            val day = mode == "notnight"
            val cases = listOf("128" to "01", "133" to "05", "" to "unknown")
            for ((config, model) in cases) {
                ShadowSystemProperties.override("persist.device.car.config.01.cache", config)
                for (factory in listOf(false, true)) {
                    AirPlayPersistence.saveFactoryWidgetStyle(app, factory)
                    val resource = when (model) {
                        "01" -> when {
                            day -> R.drawable.art_home_car_01_light
                            factory -> R.drawable.art_home_car_01_dark
                            else -> R.drawable.art_home_car_01_matte
                        }
                        "05" -> when {
                            day -> R.drawable.art_home_car_05_light
                            factory -> R.drawable.art_home_car_05_dark
                            else -> R.drawable.art_home_car_05_matte
                        }
                        else -> when {
                            day -> R.drawable.art_home_car_light
                            factory -> R.drawable.art_home_car_dark
                            else -> 0
                        }
                    }
                    for ((provider, height) in listOf(LargeNavigationWidget::class.java to 830, LargeNavigationWidget1x1::class.java to 415)) {
                        val card = NavigationWidgetUpdater.views(app, idle, provider).apply(app, FrameLayout(app))
                        val illustration = card.findViewById<ImageView>(R.id.widget_illustration)
                        val idleArt = resource.takeUnless { it == 0 }
                        assertEquals(idleArt, illustration.drawable?.let { shadowOf(it).createdFromResId })
                        if (!factory && model != "unknown") captureMediaSlot(card, "widget-idle-$model-$height-$mode", height)

                        NavigationWidgetUpdater.views(app, route, provider).reapply(app, card)
                        val map = if (factory) R.drawable.widget_factory_map else R.drawable.widget_large_map
                        assertEquals(map, shadowOf(illustration.drawable).createdFromResId)

                        NavigationWidgetUpdater.views(app, idle.copy(connected = true), provider).reapply(app, card)
                        assertEquals(idleArt, illustration.drawable?.let { shadowOf(it).createdFromResId })
                    }
                }
            }
        }
    }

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
            val half = NavigationWidgetUpdater.views(app, route, LargeNavigationWidget1x1::class.java)
                .apply(app, FrameLayout(app))
            captureMediaSlot(half, "widget-picker-half-$locale", 415)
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
        val half = NavigationWidgetUpdater.views(app, route.copy(destination = "滨江公园"), LargeNavigationWidget1x1::class.java)
            .apply(app, FrameLayout(app))
        half.measure(View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
        half.layout(0, 0, 180, 120)
        val reading = half.findViewById<View>(R.id.widget_distance).parent as View
        assertTrue("Half-height reading must fit its stage", reading.top >= 0 && reading.bottom <= (reading.parent as View).height)
    }

    @Test fun wideCardStillShowsTheCombinedTripAndPlaybackLines() {
        val route = CarPlayGlance.Snapshot(
            connected = true, maneuverType = 1, distanceMeters = 350, road = "G15", remainingSeconds = 780, song = "Night Drive",
        )
        for (night in listOf(false, true)) {
            RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")
            val app = RuntimeEnvironment.getApplication()
            val view = NavigationWidgetUpdater.views(app, route, NavigationWidget::class.java).apply(app, FrameLayout(app))
            assertEquals("13 分钟", view.findViewById<TextView>(R.id.widget_eta).text)
            assertEquals("❚❚ Night Drive", view.findViewById<TextView>(R.id.widget_song).text)
            val palette = CoPlayPalette.of(night)
            assertEquals(palette.primaryText, view.findViewById<TextView>(R.id.widget_distance).currentTextColor)
            assertEquals(palette.secondaryText, view.findViewById<TextView>(R.id.widget_eta).currentTextColor)
            captureMediaSlot(view, "widget-wide-${if (night) "night" else "day"}", 245)
            NavigationWidgetUpdater.views(app, CarPlayGlance.Snapshot(), NavigationWidget::class.java).reapply(app, view)
            assertEquals(View.GONE, view.findViewById<View>(R.id.widget_eta).visibility)
            assertEquals(View.GONE, view.findViewById<View>(R.id.widget_song).visibility)
        }
    }

    @Test fun factoryStyleKeepsCoPlayContentWhenEitherProviderIsResized() {
        val app = RuntimeEnvironment.getApplication()
        val route = CarPlayGlance.Snapshot(connected = true, maneuverType = 1, distanceMeters = 75,
            road = "滨江大道", destination = "滨江公园", arrivalEpochSeconds = 1795447080,
            remainingMeters = 22000, remainingSeconds = 1440, song = "耳朵 — JOSHUA", playing = true)
        for (night in listOf(false, true)) {
            RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")
            for (height in listOf(415, 830)) {
                val options = Bundle().apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 610)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
                }
                for (provider in listOf(LargeNavigationWidget1x1::class.java, LargeNavigationWidget::class.java)) {
                    for (factory in listOf(false, true)) {
                        AirPlayPersistence.saveFactoryWidgetStyle(app, factory)
                        val view = NavigationWidgetUpdater.views(app, route, provider, options).apply(app, FrameLayout(app))
                        captureMediaSlot(view, "widget-${if (factory) "factory" else "coplay"}-$height-${if (night) "night" else "day"}", height)
                        val distance = view.findViewById<TextView>(R.id.widget_distance)
                        assertEquals("75 米", distance.text.toString())
                        assertEquals(route.road, view.findViewById<TextView>(R.id.widget_road).text.toString())
                        assertTrue(view.findViewById<android.widget.ImageView>(R.id.widget_illustration).drawable != null)
                        assertTrue(view.findViewById<TextView>(R.id.widget_footer_title).text.contains(route.song!!))
                        assertEquals(factory, view.findViewById<View>(R.id.widget_factory_face) != null)
                        if (factory) assertEquals(if (night) Color.WHITE else Color.BLACK, distance.currentTextColor)
                        if (height == 415) {
                            val eta = view.findViewById<TextView>(R.id.widget_eta)
                            assertTrue(eta.text.contains("22 公里") && eta.text.contains("24 分钟"))
                        } else {
                            assertEquals("22 公里", view.findViewById<TextView>(R.id.widget_trip_distance_value).text)
                            assertEquals("前往 滨江公园", view.findViewById<TextView>(R.id.widget_destination).text)
                        }
                    }
                }
            }
        }
    }

    private fun captureMediaSlot(view: View, name: String, height: Int = 830) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(610, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 610, height)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val output = File("build/reports/coplay-oem-ui/$name.png")
        output.parentFile.mkdirs()
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
}
