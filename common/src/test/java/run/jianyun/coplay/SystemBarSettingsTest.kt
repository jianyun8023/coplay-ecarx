package run.jianyun.coplay

import android.content.Intent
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

    @Test fun fullScreenIsOneSwitchAndUpdatesBothBars() {
        openSettings()
        assertTrue(fullScreenSwitch().isChecked)
        fullScreenSwitch().performClick()
        assertFalse(AirPlayPersistence.loadHideTopBar(context))
        assertFalse(AirPlayPersistence.loadHideBottomBar(context))

        requireNotNull(controller).recreate()
        assertFalse(fullScreenSwitch().isChecked)
        fullScreenSwitch().performClick()
        assertTrue(AirPlayPersistence.loadHideTopBar(context))
        assertTrue(AirPlayPersistence.loadHideBottomBar(context))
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

    private fun fullScreenSwitch(): Switch = descendants(activity.window.decorView)
        .filterIsInstance<Switch>().single { it.contentDescription == activity.getString(R.string.full_screen) }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
