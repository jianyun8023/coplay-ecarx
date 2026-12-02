package run.jianyun.coplay

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.view.ViewGroup
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.orchestration.CarPlayController
import org.mockito.Mockito.*
import run.jianyun.coplay.network.WirelessHotspotMode
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.android.controller.ActivityController
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class LauncherIntentTest {
    private var controller: ActivityController<CoPlayActivity>? = null
    private var stops = 0

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
        app.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
        app.getSharedPreferences("diplay_hy_compatibility", 0).edit().clear().commit()
        app.getSharedPreferences("diplay_external_siri", 0).edit().clear().commit()
        CarPlayBackgroundSession.clear()
        ReflectionHelpers.setField(CarPlayScreen, "open", null)
        val stop: ((() -> Unit) -> Unit) = { done -> stops++; done() }
        val pending = mock(CarPlayController::class.java)
        CarPlayBackgroundSession.store(pending, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, 0, false, false, 800, 480), stop)
        CarPlayBackgroundSession.clear(pending, keepOwner = true)
    }

    @After fun cleanup() {
        controller?.destroy()
        CarPlayBackgroundSession.clear()
        ReflectionHelpers.setField(CarPlayScreen, "open", null)
        RuntimeEnvironment.getApplication().getSharedPreferences("diplay_hy_compatibility", 0).edit().clear().apply()
    }
    private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    @Test @Config(sdk = [28]) fun openingTheAppRepairsBootWhenTheSavedChoiceIsOn() {
        val app = RuntimeEnvironment.getApplication()
        val receiver = ComponentName(app, BootReceiver::class.java)
        app.packageManager.setComponentEnabledSetting(receiver,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        BootStartupPreferences.saveAutoStartOnBoot(app, false)
        controller = Robolectric.buildActivity(CoPlayActivity::class.java, launcher()).create()
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            app.packageManager.getComponentEnabledSetting(receiver))
        assertTrue(AirPlayPersistence.loadAutoStartOnBoot(app))
        assertTrue(BootStartupPreferences.loadAutoStartOnBoot(app))
    }

    @Test @Config(sdk = [28]) fun openingTheAppPreservesTheChoiceToStayClosedAfterBoot() {
        val app = RuntimeEnvironment.getApplication()
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        controller = Robolectric.buildActivity(CoPlayActivity::class.java, launcher()).create()
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(app))
        assertFalse(BootStartupPreferences.loadAutoStartOnBoot(app))
    }

    @Test fun openingSettingsRetainsPendingProjectionReleaseWithoutAnIphoneSession() {
        val app = RuntimeEnvironment.getApplication()
        CarPlayBackgroundSession.clear()
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.ecarx.xui.service"
        })
        app.getSharedPreferences("coplay_settings", 0).edit().clear()
            .putBoolean("dim_navigation_enabled", false).commit()
        val prefs = app.getSharedPreferences("coplay_runtime", 0)
        prefs.edit().putBoolean("dim_presentation_release_pending", true).commit()
        ReflectionHelpers.setStaticField(Class.forName("run.jianyun.coplay.hud.EcarxHudBridge"), "context", null)
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent().putExtra("page", "settings")).create()
        assertTrue(prefs.getBoolean("dim_presentation_release_pending", false))
        assertFalse(CarPlayBackgroundSession.hasSession())
    }

    @Test fun directUsbHostLaunchStartsRecoveryBeforeAuthentication() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.ecarx.xui.service"
        })
        app.getSharedPreferences("coplay_settings", 0).edit().clear()
            .putBoolean("dim_navigation_enabled", false).commit()
        val prefs = app.getSharedPreferences("coplay_runtime", 0)
        prefs.edit().putBoolean("dim_presentation_release_pending", true).commit()
        ReflectionHelpers.setStaticField(Class.forName("run.jianyun.coplay.hud.EcarxHudBridge"), "context", null)
        val host = Robolectric.buildActivity(CarPlayHostActivity::class.java,
            Intent(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)).create()
        try {
                assertTrue(prefs.getBoolean("dim_presentation_release_pending", false))
        } finally {
            host.destroy()
        }
    }

    private fun sessionWithRetiredLauncherSiriEnabled(): CarPlayController {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("diplay_external_siri", 0).edit().putBoolean("enabled", true).commit()
        app.getSharedPreferences("diplay_hy_compatibility", 0).edit()
            .putBoolean("enabled", true).putBoolean("siri_on_launch", true).commit()
        val session = mock(CarPlayController::class.java)
        CarPlayBackgroundSession.store(session, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, 0, false, false, 800, 480)) { stops++; it() }
        return session
    }

    @Test fun freshLauncherRestoresProjectionWithoutSiriEvenWithRetiredSettingsEnabled() {
        val session = sessionWithRetiredLauncherSiriEnabled()
        controller = Robolectric.buildActivity(CoPlayActivity::class.java, launcher()).create()
        val activity = controller!!.get()
        verify(session, never()).requestSiri()
        assertTrue(activity.isFinishing)
        assertEquals(0, activity.findViewById<ViewGroup>(android.R.id.content).childCount)
        assertEquals(CarPlayHostActivity::class.java.name,
            shadowOf(activity).nextStartedActivity?.component?.className)
        assertTrue(CarPlayBackgroundSession.hasSession())
        assertEquals(0, stops)
    }

    @Test fun existingLauncherRestoresProjectionWithoutSiriEvenWithRetiredSettingsEnabled() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent().putExtra("page", "settings")).create()
        val session = sessionWithRetiredLauncherSiriEnabled()
        controller!!.newIntent(launcher())
        verify(session, never()).requestSiri()
        assertEquals(CarPlayHostActivity::class.java.name,
            shadowOf(controller!!.get()).nextStartedActivity?.component?.className)
        assertTrue(CarPlayBackgroundSession.hasSession())
        assertEquals(0, stops)
    }

    @Test fun explicitSettingsIntentWithRetiredSiriEnabledStillOpensManagement() {
        val session = sessionWithRetiredLauncherSiriEnabled()
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            launcher().putExtra("page", "settings")).create()
        assertFalse(controller!!.get().isFinishing)
        assertEquals("settings", controller!!.get().page)
        verifyNoInteractions(session)
        assertNull(shadowOf(controller!!.get()).nextStartedActivity)
    }

    private fun bootLaunch(): Intent {
        val app = RuntimeEnvironment.getApplication()
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        var launch: Intent? = null
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launch = intent }
        }
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        return launch!!
    }

    @Test
    fun onlyAPlainLauncherIntentReturnsToCarPlay() {
        assertTrue(CoPlayActivity.isLauncherIntent(launcher()))
        assertFalse(CoPlayActivity.isLauncherIntent(launcher().putExtra("page", "settings")))
        assertFalse(CoPlayActivity.isLauncherIntent(launcher().putExtra("page", null as String?)))
        assertFalse(CoPlayActivity.isLauncherIntent(launcher().putExtra("page", 123)))
        assertFalse(CoPlayActivity.isLauncherIntent(Intent(Intent.ACTION_MAIN)))
        assertFalse(CoPlayActivity.isLauncherIntent(Intent().putExtra("page", "connection")))
    }

    @Test fun freshLauncherReturnsToTheExistingHostWithoutStoppingTheSession() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java, launcher()).create()
        val activity = controller!!.get()
        assertTrue(activity.isFinishing)
        assertEquals(CarPlayHostActivity::class.java.name,
            shadowOf(activity).nextStartedActivity?.component?.className)
        assertTrue(CarPlayBackgroundSession.hasSession())
        assertEquals(0, stops)
    }

    @Test fun launcherDeliveredToExistingSettingsOpensProjectionAndClearsReturnNavigation() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent().putExtra("page", "settings")).create()
        val activity = controller!!.get()
        activity.setupState.connectionSettingsReturnCategory = SettingsCategory.ADVANCED
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onNewIntent",
            ReflectionHelpers.ClassParameter(Intent::class.java, launcher()))
        assertEquals("home", activity.page)
        assertNull(activity.setupState.connectionSettingsReturnCategory)
        assertEquals(CarPlayHostActivity::class.java.name,
            shadowOf(activity).nextStartedActivity?.component?.className)
        assertEquals(0, stops)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onNewIntent",
            ReflectionHelpers.ClassParameter(Intent::class.java, launcher().putExtra("page", "settings")))
        assertEquals("settings", activity.page)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun recreationRetainsSettingsInsteadOfRedirectingToProjection() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java, launcher())
            .create(Bundle().apply { putString("page", "settings") })
        val activity = controller!!.get()
        assertFalse(activity.isFinishing)
        assertEquals("settings", activity.page)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(0, stops)
    }

    @Test fun recreatedConnectionPageReturnsToTheSettingsCategoryThatOpenedIt() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent().putExtra("page", "connection")).create()
        val original = controller!!.get()
        original.settingsCategory = SettingsCategory.ABOUT
        original.setupState.connectionSettingsReturnCategory = SettingsCategory.ABOUT
        val saved = Bundle()
        controller!!.saveInstanceState(saved).destroy()

        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            launcher().putExtra("page", "home")).create(saved)
        val restored = controller!!.get()
        assertEquals("connection", restored.page)
        assertEquals(SettingsCategory.ABOUT, restored.settingsCategory)
        restored.navigateBack()
        assertEquals("settings", restored.page)
        assertEquals(SettingsCategory.ABOUT, restored.settingsCategory)
        assertNull(restored.setupState.connectionSettingsReturnCategory)
    }

    @Test fun recreationDoesNotRestoreAConnectionSpinnerWithoutItsRequest() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent().putExtra("page", "home")).create()
        controller!!.get().page = "carplay-starting"
        val saved = Bundle()
        controller!!.saveInstanceState(saved).destroy()

        controller = Robolectric.buildActivity(CoPlayActivity::class.java, launcher()).create(saved)
        assertEquals("home", controller!!.get().page)
        assertFalse(controller!!.get().isFinishing)
        assertNull(shadowOf(controller!!.get()).nextStartedActivity)
    }

    @Test fun bootStartReturnsToTheBackgroundSessionWithoutStoppingIt() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java, bootLaunch()).create()
        val activity = controller!!.get()
        assertEquals(CarPlayHostActivity::class.java.name,
            shadowOf(activity).nextStartedActivity?.component?.className)
        assertTrue(activity.isFinishing)
        assertTrue(CarPlayBackgroundSession.hasSession())
        assertEquals(0, stops)
    }

    @Test fun bootStartDeliveredToAnOpenHomeReturnsToTheBackgroundSession() {
        controller = Robolectric.buildActivity(CoPlayActivity::class.java, Intent()).create()
        val activity = controller!!.get()
        controller!!.newIntent(bootLaunch())
        assertEquals(CarPlayHostActivity::class.java.name,
            shadowOf(activity).nextStartedActivity?.component?.className)
        assertEquals("home", activity.page)
        assertEquals(0, stops)
    }

    @Test fun bootStartWithoutASessionShowsTheConnectionPageWhenAutoConnectIsOn() {
        CarPlayBackgroundSession.clear()
        val app = RuntimeEnvironment.getApplication()
        CoPlayPreferences.savePhone(app, "00:11:22:33:44:55", "Test iPhone")
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.WIFI_P2P)
        app.getSharedPreferences("coplay_settings", 0).edit().putBoolean("notification_asked", true).commit()
        for (autoConnect in listOf(false, true)) {
            CoPlayPreferences.saveDefaultConnectionMode(app, if (autoConnect) DefaultConnectionMode.LAST_USED else DefaultConnectionMode.HOME)
            val home = Robolectric.buildActivity(CoPlayActivity::class.java, bootLaunch()).create()
            val activity = home.get()
            ReflectionHelpers.setField(activity, "setupError", null)
            home.start().resume()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(activity.isFinishing)
            assertEquals(if (autoConnect) "carplay-starting" else "home",
                activity.page)
            assertNull(shadowOf(activity).nextStartedActivity)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
            assertEquals("autoConnect=$autoConnect", if (autoConnect) CarPlayHostActivity::class.java.name else null,
                shadowOf(activity).nextStartedActivity?.component?.className)
            home.pause().stop().destroy()
        }
    }
}
