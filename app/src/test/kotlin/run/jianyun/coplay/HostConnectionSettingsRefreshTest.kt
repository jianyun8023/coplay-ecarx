package run.jianyun.coplay

import android.content.Context
import run.jianyun.coplay.airplay.AirPlayIdentity
import run.jianyun.coplay.orchestration.CarPlayRuntimeConfig
import run.jianyun.coplay.orchestration.WirelessHotspotMode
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
@Config(sdk = [29], manifest = Config.NONE, shadows = [HostConnectionSettingsRefreshTest.Bootstrap::class])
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

        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.WIFI_P2P)
        AirPlayPersistence.saveManualHotspotSsid(app, "New car")
        AirPlayPersistence.saveWifiP2pPreferredChannel(app, 149)

        host.pause().resume()

        val config = runtimeConfig(host.get())
        assertEquals(WirelessHotspotMode.WIFI_P2P, config.wirelessHotspotMode)
        assertEquals("New car", config.manualHotspotSsid)
        assertEquals(149, config.wifiP2pPreferredChannel)
    }

    private fun runtimeConfig(host: CarPlayHostActivity): CarPlayRuntimeConfig = HostStartupTestAccess.runtime(host)

    @Implements(CoPlayBootstrap::class, isInAndroidSdk = false)
    internal class Bootstrap {
        @Implementation fun ensure(context: Context) = Unit

        @Implementation fun deviceId(identity: AirPlayIdentity): String = "02:00:00:00:00:01"
    }
}
