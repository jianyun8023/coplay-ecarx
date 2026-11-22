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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-w1920dp-h1080dp-land-mdpi")
class SettingsBackgroundWorkTest {
    @Test fun indexYieldsToMainAndKeepsTheLiveSettingsPage() {
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java).setup()
        val activity = controller.get()
        try {
            ReflectionHelpers.setField(activity, "page", "settings")
            ReflectionHelpers.setField(activity, "settingsCategory", SettingsCategory.CONNECTION)
            activity.render()
            val root = activity.findViewById<View>(android.R.id.content)
            val readiness = ReflectionHelpers.getField<SettingsViewState>(activity, "settingsState").readinessCard
            var mainResponded = false
            Handler(Looper.getMainLooper()).post { mainResponded = true }
            val index = activity.settingsIndexForTest()
            assertTrue(mainResponded)
            assertSame(root, activity.findViewById(android.R.id.content))
            assertSame(readiness, ReflectionHelpers.getField<SettingsViewState>(activity, "settingsState").readinessCard)
            assertEquals(SettingsCategory.CONNECTION, ReflectionHelpers.getField<SettingsCategory>(activity, "settingsCategory"))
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
