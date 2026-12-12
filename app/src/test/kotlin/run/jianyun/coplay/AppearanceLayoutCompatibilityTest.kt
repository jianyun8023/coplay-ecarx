package run.jianyun.coplay

import android.content.Intent
import android.os.Build
import android.os.Looper
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import run.jianyun.coplay.network.CarHotspotSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], qualifiers = "en-w1920dp-h1080dp-land-mdpi")
class AppearanceLayoutCompatibilityTest {
    @Test fun appearanceChangesKeepNavigationAndVisibleSystemBarsOnOlderAndroid() {
        val context = RuntimeEnvironment.getApplication()
        CarHotspotSettings.setEnabled(context, false)
        AirPlayPersistence.saveHideTopBar(context, false)
        AirPlayPersistence.saveHideBottomBar(context, false)
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent(context, CoPlayActivity::class.java).putExtra("page", "settings")).setup()
        val activity = controller.get()
        try {
            for (category in SettingsInformationArchitecture.primaryCategories) {
                activity.openSettingsCategory(category)
                assertEquals("settings", activity.page)
                assertEquals(category, activity.settingsCategory)
            }
            val selected = activity.settingsCategory
            for (appearance in AppAppearance.entries) {
                AirPlayPersistence.saveAppAppearance(activity, appearance)
                activity.checkForAppearanceChange()
                shadowOf(Looper.getMainLooper()).idle()
                if (appearance != AppAppearance.AUTO) {
                    assertEquals(appearance == AppAppearance.DARK, activity.currentAppNight)
                }
                assertEquals(activity.palette.systemBar, activity.window.statusBarColor)
                assertEquals("settings", activity.page)
                assertEquals(selected, activity.settingsCategory)
                assertFalse(AirPlayPersistence.loadHideTopBar(activity))
                assertFalse(AirPlayPersistence.loadHideBottomBar(activity))
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < 30) {
                    val hidden = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    assertEquals(0, activity.window.decorView.systemUiVisibility and hidden)
                }
                assertNull(shadowOf(activity).nextStartedActivity)
            }
        } finally {
            controller.pause().stop().destroy()
            AppAppearanceRuntime.resetForTest()
        }
    }
}
