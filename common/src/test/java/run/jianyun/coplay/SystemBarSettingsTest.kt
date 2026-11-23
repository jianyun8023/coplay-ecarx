package run.jianyun.coplay

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import run.jianyun.coplay.host.R
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SystemBarSettingsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var controller: ActivityController<CoPlayActivity>? = null
    private val activity get() = requireNotNull(controller).get()

    @After fun tearDown() {
        CarPlayBackgroundSession.clear()
        controller?.pause()?.stop()?.destroy()
    }

    @Test fun topAndBottomSystemBarsAreIndependentSwitches() {
        openSettings()
        assertTrue(statusBarSwitch().isChecked)
        assertTrue(navigationBarSwitch().isChecked)

        // Turning off top bar leaves bottom bar untouched.
        statusBarSwitch().performClick()
        assertFalse(AirPlayPersistence.loadHideTopBar(context))
        assertTrue(AirPlayPersistence.loadHideBottomBar(context))

        // Turning off bottom bar persists independently across recreate.
        navigationBarSwitch().performClick()
        assertFalse(AirPlayPersistence.loadHideTopBar(context))
        assertFalse(AirPlayPersistence.loadHideBottomBar(context))

        requireNotNull(controller).recreate()
        assertFalse(statusBarSwitch().isChecked)
        assertFalse(navigationBarSwitch().isChecked)

        // Turning only bottom bar back on leaves top bar off.
        navigationBarSwitch().performClick()
        assertFalse(AirPlayPersistence.loadHideTopBar(context))
        assertTrue(AirPlayPersistence.loadHideBottomBar(context))
    }

    @Test @Config(sdk = [28])
    @Suppress("DEPRECATION")
    fun vehiclePickerUsesTheSameStatusAndNavigationBarSettingsAsHome() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent(context, CoPlayActivity::class.java).putExtra("page", "home")).setup()
        for (hideTop in listOf(true, false)) for (hideBottom in listOf(true, false)) {
            AirPlayPersistence.saveHideTopBar(context, hideTop)
            AirPlayPersistence.saveHideBottomBar(context, hideBottom)
            activity.applyFullscreenMode()
            activity.findViewById<View>(R.id.vehicleCustomizeChip).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val picker = activity.homeVehicle.pickerForTest()!!
            val flags = picker.window!!.decorView.systemUiVisibility
            assertEquals(hideTop, flags and View.SYSTEM_UI_FLAG_FULLSCREEN != 0)
            assertEquals(hideBottom, flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0)
            picker.dismiss()
            val mask = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            assertEquals(flags and mask, activity.window.decorView.systemUiVisibility and mask)
        }
    }

    private fun openSettings() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent(context, CoPlayActivity::class.java).putExtra("page", "settings")).setup()
        descendants(activity.window.decorView)
            .single { it.contentDescription == activity.getString(
                R.string.settings_open_category,
                activity.getString(R.string.settings_display),
            ) }
            .performClick()
    }

    private fun statusBarSwitch(): Switch = descendants(activity.window.decorView)
        .filterIsInstance<Switch>()
        .single { it.contentDescription == activity.getString(R.string.hide_the_status_bar) }

    private fun navigationBarSwitch(): Switch = descendants(activity.window.decorView)
        .filterIsInstance<Switch>()
        .single { it.contentDescription == activity.getString(R.string.hide_the_navigation_bar) }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
