package run.jianyun.coplay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w1920dp-h1080dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class WaitingScreenAppearanceTest {
    private lateinit var activity: CarPlayHostActivity

    @Before fun setUp() {
        CarPlayBackgroundSession.clear()
        activity = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
    }

    @After fun tearDown() {
        ReflectionHelpers.getField<AtomicBoolean>(activity, "shuttingDown").set(true)
        ReflectionHelpers.getField<Handler>(activity, "mainHandler").removeCallbacksAndMessages(null)
        ReflectionHelpers.getField<ExecutorService>(activity, "teardownExecutor").shutdownNow()
        CarPlayBackgroundSession.clear()
        CarPlayNightSync.installForTest(null)
    }

    @Test fun darkAppThemeKeepsTheConnectionScreenDarkWhileCarPlayIsInDayMode() {
        assertEquals(WaitingScreenColors.of(true).background, waitingBackground(appNight = true, carPlayNight = false))
    }

    @Test fun lightAppThemeKeepsTheConnectionScreenLightWhileCarPlayIsInNightMode() {
        assertEquals(WaitingScreenColors.of(false).background, waitingBackground(appNight = false, carPlayNight = true))
    }

    @Test
    @Config(qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun startupAndRetryFitBothThemes() {
        val output = File("build/reports/coplay-oem-ui").apply { mkdirs() }
        ReflectionHelpers.setField(activity, "wirelessEnabled", true)
        for (night in listOf(false, true)) {
            ReflectionHelpers.setField(activity, "appNight", night)
            val root = ReflectionHelpers.callInstanceMethod<ViewGroup>(activity, "buildWaitingPanel")
            val retry = ReflectionHelpers.getField<View>(activity, "startupRetryButton")
            val status = ReflectionHelpers.getField<TextView>(activity, "stageStatusView")
            val instructions = ReflectionHelpers.getField<TextView>(activity, "connectionInstructionsView")
            val help = ReflectionHelpers.getField<TextView>(activity, "connectionHelpView")
            val theme = if (night) "dark" else "light"
            for (state in listOf("startup", "retry")) {
                if (state == "retry") {
                    status.setText(R.string.allow_the_connection_permission_to_continue)
                    instructions.visibility = View.GONE
                    help.setText(R.string.vpn_authorization_platform_missing)
                    help.visibility = View.VISIBLE
                    retry.visibility = View.VISIBLE
                }
                for ((width, height) in listOf(1024 to 600, 1280 to 720, 1920 to 944)) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, height)
                    val panel = root.getChildAt(0)
                    assertTrue(panel.top >= 0 && panel.bottom <= root.height)
                    assertEquals(1f, panel.scaleY, 0.01f)
                    for (label in descendants(root).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }) {
                        assertTrue(label.layout.height <= label.height - label.compoundPaddingTop - label.compoundPaddingBottom)
                    }
                }
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                File(output, "$state-$theme.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                bitmap.recycle()
            }
        }
    }

    private fun waitingBackground(appNight: Boolean, carPlayNight: Boolean): Int {
        AirPlayPersistence.saveCarPlayNightMode(activity, if (carPlayNight) CarPlayNightMode.NIGHT else CarPlayNightMode.DAY)
        CarPlayNightSync.of(activity).reloadSettings()
        assertEquals(carPlayNight, CarPlayNightSync.of(activity).night)
        ReflectionHelpers.setField(activity, "appNight", appNight)
        val root = CarPlayHostActivity::class.java.getDeclaredMethod("buildContentView")
            .apply { isAccessible = true }.invoke(activity) as ViewGroup
        val expected = setOf(WaitingScreenColors.of(true).background, WaitingScreenColors.of(false).background)
        return descendants(root).drop(1).mapNotNull { (it.background as? ColorDrawable)?.color }.first { it in expected }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
