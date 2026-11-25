package run.jianyun.coplay

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Looper
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.orchestration.WirelessHotspotMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w1920dp-h1080dp-land-mdpi", shadows = [CarHotspotOffConnectTest.HotspotState::class])
class CarHotspotOffConnectTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val opened = mutableListOf<CoPlayActivity>()

    @Before fun setUp() {
        clearSettings()
        CarHotspotSettings.setEnabled(context, false)
        HotspotState.on = false
        AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.MANUAL)
        AirPlayPersistence.saveManualHotspotSsid(context, "Car 5G")
        AirPlayPersistence.saveManualHotspotPassphrase(context, "12345678")
    }

    @After fun tearDown() {
        opened.forEach { runCatching { it.finish() } }
        AppAppearanceRuntime.resetForTest()
        HotspotState.on = false
        clearSettings()
    }

    private fun clearSettings() {
        for (name in listOf("coplay_settings", "coplay_settings", "coplay_settings")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    private fun openHome(): CoPlayActivity = Robolectric.buildActivity(CoPlayActivity::class.java,
        Intent(context, CoPlayActivity::class.java).putExtra("page", "home")).setup().get().also { opened += it }

    private fun carHotspotOff(home: CoPlayActivity): Boolean = home.carHotspotOff()

    private fun offDialogs(home: CoPlayActivity) = ShadowDialog.getShownDialogs().filterIsInstance<AlertDialog>()
        .filter { shadowOf(it).title == home.getString(R.string.car_hotspot_is_off) }

    @Test fun connectInTheOffDialogConnectsInsteadOfAskingAgain() {
        val home = openHome()
        ReflectionHelpers.setField(home, "setupError", null)
        assertTrue(carHotspotOff(home))
        home.connect(true)
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals(home.getString(R.string.car_hotspot_is_off), shadowOf(dialog).title)

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, offDialogs(home).size)
        assertTrue(CarHotspotSettings.offReportIgnored(context))
        assertFalse(carHotspotOff(home))
    }

    @Test fun aHeadUnitWhoseReportComesRightWarnsAgain() {
        CarHotspotSettings.setOffReportIgnored(context, true)
        val home = openHome()
        assertFalse(carHotspotOff(home))
        HotspotState.on = true
        assertFalse(carHotspotOff(home))
        assertFalse(CarHotspotSettings.offReportIgnored(context))
        HotspotState.on = false
        assertTrue(carHotspotOff(home))
    }

    @Implements(className = "run.jianyun.coplay.network.CarHotspotStatus", isInAndroidSdk = false)
    class HotspotState {
        @Implementation fun isEnabled(context: Context): Boolean? = on

        companion object {
            @Volatile var on: Boolean? = false
        }
    }
}
