package run.jianyun.coplay

import android.content.Context
import run.jianyun.coplay.airplay.AirPlayIdentity
import run.jianyun.coplay.orchestration.CarPlayRuntimeConfig
import run.jianyun.coplay.network.WirelessHotspotMode
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, shadows = [HostConnectionSettingsRefreshTest.Bootstrap::class])
class HostConnectionSettingsRefreshTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        app.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE).edit().clear().commit()
        AirPlayPersistence.saveDirectVideoOutput(app, false)
    }

    @Test fun projectionScreenUsesConnectionSettingsSavedWhileItWasInTheBackground() {
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.MANUAL)
        AirPlayPersistence.saveManualHotspotSsid(app, "Old car")
        val host = Robolectric.buildActivity(CarPlayHostActivity::class.java).setup()
        assertEquals(WirelessHotspotMode.MANUAL, runtimeConfig(host.get()).wirelessHotspotMode)

        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.EXISTING_WIFI)
        AirPlayPersistence.saveManualHotspotSsid(app, "New car")
        AirPlayPersistence.saveExistingWifiCredentials(app, "Pocket", "pocket-password")

        host.pause().resume()

        val config = runtimeConfig(host.get())
        assertEquals(WirelessHotspotMode.EXISTING_WIFI, config.wirelessHotspotMode)
        assertEquals("New car", config.manualHotspotSsid)
        assertEquals("Pocket", config.existingWifiSsid)
    }

    private fun runtimeConfig(host: CarPlayHostActivity): CarPlayRuntimeConfig = HostStartupTestAccess.runtime(host)

    @Implements(CoPlayBootstrap::class, isInAndroidSdk = false)
    internal class Bootstrap {
        @Implementation fun ensure(context: Context) = Unit

        @Implementation fun deviceId(identity: AirPlayIdentity): String = "02:00:00:00:00:01"
    }
}
