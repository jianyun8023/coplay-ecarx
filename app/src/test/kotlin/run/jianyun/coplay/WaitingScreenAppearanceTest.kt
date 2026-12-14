package run.jianyun.coplay

import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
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
