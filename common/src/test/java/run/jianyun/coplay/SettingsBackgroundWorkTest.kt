package run.jianyun.coplay

import android.os.Handler
import android.os.Looper
import android.view.View
import run.jianyun.coplay.host.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowChoreographer
import org.junit.Before
import org.junit.After

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-w1920dp-h1080dp-land-mdpi")
class SettingsBackgroundWorkTest {
    private var previousPaused = false

    @Before fun pauseFrames() {
        previousPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
    }

    @After fun restoreFrames() { ShadowChoreographer.setPaused(previousPaused) }

    @Test fun indexYieldsToMainAndKeepsTheLiveSettingsPage() {
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java).setup()
        val activity = controller.get()
        try {
            activity.coordinator.navigate(run.jianyun.coplay.navigation.Screen.Settings(activity.settingsCategory))
            activity.coordinator.updateSettingsCategory(SettingsCategory.CONNECTION)
            activity.render()
            val root = activity.findViewById<View>(android.R.id.content)
            val liveState = ReflectionHelpers.getField<SettingsViewState>(activity, "settingsState")
            var mainResponded = false
            Handler(Looper.getMainLooper()).post { mainResponded = true }
            val index = activity.settingsIndexForTest()
            assertTrue(mainResponded)
            assertSame(root, activity.findViewById(android.R.id.content))
            // The live page must not be rebuilt: the same content root and the same SettingsViewState survive
            // the background index build. (Card instances may be refreshed asynchronously, so identity of a
            // single card is timing-dependent; the page/state identity is the stable invariant.)
            assertSame(liveState, ReflectionHelpers.getField<SettingsViewState>(activity, "settingsState"))
            assertEquals(SettingsCategory.CONNECTION, activity.settingsCategory)
            assertTrue(index.any { it.title == activity.getString(R.string.carplay_night_mode) })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun diagnosticReportRejectsMainThreadGeneration() {
        val activity = Robolectric.buildActivity(CoPlayActivity::class.java).get()
        assertThrows(IllegalStateException::class.java) {
            diagnosticReportText(activity.applicationContext, setupReady = true)
        }
    }

}
