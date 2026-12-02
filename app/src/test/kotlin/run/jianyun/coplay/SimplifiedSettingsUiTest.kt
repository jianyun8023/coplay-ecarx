package run.jianyun.coplay

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SimplifiedSettingsUiTest {
    private lateinit var activity: CoPlayActivity

    @Before fun setup() {
        activity = Robolectric.buildActivity(CoPlayActivity::class.java).get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        shadowOf(activity.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.ecarx.xui.service"
        })
        activity.coordinator.navigate(run.jianyun.coplay.navigation.Screen.Settings(activity.settingsCategory))
    }

    @After fun cleanup() {
        shadowOf(activity.packageManager).removePackage("com.ecarx.xui.service")
        activity.finish()
    }

    @Test fun aboutHidesUpstreamUpdateControlsAtHeadUnitSize() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(CoPlayPalette.DARK.surface)
        }
        activity.about(root)
        assertTrue(hasTitle(root, R.string.settings_system_about))
        assertTrue(hasTitle(root, R.string.backup_open))
        assertFalse(hasTitle(root, R.string.update_check))
        assertFalse(hasTitle(root, R.string.settings_background_update_checks))
        screenshot(root, "about-upstream-updates-disabled")
    }

    @Test fun engineeringLabShowsHotspotProbeAtHeadUnitSize() {
        val lab = settings(SettingsCategory.ADVANCED)
        assertTrue(hasTitle(lab, R.string.settings_hotspot_probe_title))
        assertFalse(hasTitle(settings(SettingsCategory.ABOUT), R.string.settings_hotspot_probe_title))
    }

    @Test fun wheelKeyCardKeepsTheSiriSwitchAndDropsTheLearningList() {
        WheelZoomSettings.setMediaPlayPause(activity, true)
        val root = settings(SettingsCategory.VEHICLE)
        assertTrue(hasTitle(root, R.string.wheel_siri_key))
        assertFalse(hasTitle(root, "自定义方向盘按键"))
        assertFalse(hasTitle(root, "通用按键学习"))
        assertFalse(hasTitle(root, R.string.ecarx_sw_key_title))
        assertFalse(views(root).filterIsInstance<TextView>().any {
            it.contentDescription == "方向盘播放／暂停按钮"
        })
        assertTrue(WheelZoomSettings.mediaPlayPause(activity))
        screenshot(root, "vehicle-wheel-keys")
    }

    @Test fun pairedPhoneUsesTheFullSettingsRowInTheReadinessCard() {
        CoPlayPreferences.savePhone(activity, "00:11:22:33:44:55", "Test iPhone")
        activity.connectionSettings(LinearLayout(activity))
        val phone = views(activity.settingsState.readinessCard!!).filterIsInstance<SettingButton>()
            .single { it.text.toString() == activity.chooseIphoneTitle() }
        assertTrue(phone.minimumHeight >= activity.dp(run.jianyun.coplay.ui.tokens.CoPlayUiTokens.SETTINGS_ROW_MIN_HEIGHT_DP))
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, phone.layoutParams.height)
    }

    @Test fun settingsLiveWhereDriversLookForThem() {
        val audio = settings(SettingsCategory.AUDIO)
        assertTrue(hasTitle(audio, R.string.settings_bluetooth_media_yield))
        val tuning = views(audio).filterIsInstance<Button>().single {
            it.text.startsWith(activity.getString(R.string.settings_audio_tuning) + " · ")
        }
        val channel = views(audio).filterIsInstance<Button>().first {
            it.text.startsWith(activity.getString(R.string.contrib_audio_home_media_channel_label))
        }
        assertFalse(visible(channel))
        screenshot(audio, "audio-collapsed")
        tuning.performClick()
        assertTrue(visible(channel))
        screenshot(audio, "audio-expanded")
        val advanced = settings(SettingsCategory.ADVANCED)
        assertFalse(hasTitle(advanced, R.string.settings_bluetooth_media_yield))
        assertTrue(hasTitle(advanced, R.string.mfi_certificate_signing_target))
        assertFalse(hasTitle(advanced, R.string.settings_ecarx_cluster_safe_area))
        val navigation = settings(SettingsCategory.NAVIGATION)
        assertTrue(hasTitle(navigation, R.string.center_map_follows_dashboard))
        assertTrue(hasTitle(navigation, R.string.ecarx_navigation_on_instrument_cluster))
        assertFalse(hasTitle(advanced, R.string.ecarx_navigation_on_instrument_cluster))
        assertFalse(hasTitle(navigation, "仪表车道指引（实验性）"))
        assertTrue(hasTitle(navigation, R.string.settings_ecarx_cluster_safe_area))
        assertTrue(hasTitle(advanced, R.string.settings_ecarx_cluster_mirror_main))
        assertFalse(hasTitle(navigation, R.string.settings_ecarx_cluster_mirror_main))
        assertTrue(hasTitle(navigation, R.string.settings_cluster_map_mode))
        assertFalse(hasTitle(advanced, "开始导航时自动显示仪表地图"))
        screenshot(advanced, "advanced-cluster-mirror")
        screenshot(navigation, "navigation-output-controls")
        assertFalse(hasTitle(settings(SettingsCategory.CONNECTION), R.string.mfi_certificate_signing_target))
        assertTrue(hasTitle(settings(SettingsCategory.NAVIGATION), R.string.report_location_to_iphone))
    }

    @Test fun navigationAndTheThreeMapModesSaveIndependentChoices() {
        val root = settings(SettingsCategory.NAVIGATION)
        val hud = views(root).filterIsInstance<androidx.appcompat.widget.SwitchCompat>().single {
            it.contentDescription == activity.getString(R.string.ecarx_navigation_on_instrument_cluster)
        }
        val controls = views(root).filterIsInstance<Button>().toList()
        val map = run.jianyun.coplay.hud.EcarxOutputSettings
        hud.performClick()
        assertFalse(map.enabled(activity))
        for ((title, mode) in listOf(
            R.string.settings_cluster_map_off to run.jianyun.coplay.hud.EcarxOutputSettings.MapMode.OFF,
            R.string.settings_cluster_map_guidance to run.jianyun.coplay.hud.EcarxOutputSettings.MapMode.GUIDANCE,
            R.string.settings_cluster_map_always to run.jianyun.coplay.hud.EcarxOutputSettings.MapMode.ALWAYS,
        )) {
            controls.single { it.text == activity.getString(title) }.performClick()
            assertEquals(mode, map.mapMode(activity))
            assertFalse(map.enabled(activity))
        }
    }

    @Test fun audioAndVideoChangesShareOnePendingReconnect() {
        val controller = org.mockito.Mockito.mock(run.jianyun.coplay.orchestration.CarPlayController::class.java)
        val sink = org.mockito.Mockito.mock(run.jianyun.coplay.media.AndroidMediaSink::class.java)
        val bar = activity.reconnectBar()
        assertEquals(View.GONE, bar.visibility)
        CarPlayBackgroundSession.store(controller, sink, 800, 480, this,
            CarPlaySessionDisplay(800, 480, android.view.Surface.ROTATION_0, false, false, 800, 480)) {}
        try {
            val root = LinearLayout(activity)
            activity.renderSections(root, setOf(SettingsSection.ADVANCED_MEDIA))
            val switches = views(root).filterIsInstance<androidx.appcompat.widget.SwitchCompat>().toList()
            for (id in listOf(R.string.settings_direct_video_output, R.string.main_buffered_audio)) {
                switches.single { it.contentDescription == activity.getString(id) }.performClick()
                assertTrue(PendingReconnect.isPending(controller))
                assertEquals(View.VISIBLE, bar.visibility)
                assertNull(shadowOf(activity).nextStartedActivity)
            }
            assertSame(controller, CarPlayBackgroundSession.snapshot()?.controller)
        } finally {
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test fun usbOptionsExpandWithoutChangingBootOrBluetoothSettings() {
        val root = settings(SettingsCategory.CONNECTION)
        val details = views(root).filterIsInstance<Button>().single {
            it.text.startsWith(activity.getString(R.string.connection_usb_options))
        }
        val takeover = views(root).filterIsInstance<androidx.appcompat.widget.SwitchCompat>().single {
            it.contentDescription == activity.getString(R.string.settings_usb_auto_takeover)
        }
        assertFalse(visible(takeover))
        val boot = AirPlayPersistence.loadAutoStartOnBoot(activity)
        val bluetooth = CoPlayPreferences.connectOnPhoneBluetooth(activity)
        details.performClick()
        assertTrue(visible(takeover))
        details.performClick()
        assertFalse(visible(takeover))
        assertEquals(boot, AirPlayPersistence.loadAutoStartOnBoot(activity))
        assertEquals(bluetooth, CoPlayPreferences.connectOnPhoneBluetooth(activity))
    }

    @Test @Config(sdk = [28]) fun carHotspotBootSwitchSavesWithoutAdb() {
        AirPlayPersistence.saveWirelessHotspotMode(activity, run.jianyun.coplay.network.WirelessHotspotMode.MANUAL)
        run.jianyun.coplay.network.CarHotspotSettings.setEnabled(activity, true)
        AirPlayPersistence.saveAutoStartOnBoot(activity, false)
        val switch = views(settings(SettingsCategory.CONNECTION)).filterIsInstance<androidx.appcompat.widget.SwitchCompat>()
            .single { it.contentDescription == activity.getString(R.string.open_after_the_car_starts) }
        switch.performClick()
        assertTrue(AirPlayPersistence.loadAutoStartOnBoot(activity))
        switch.performClick()
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(activity))
    }

    @Test @Config(sdk = [28]) fun disabledBootReceiverAppearsOffAndCanBeRepairedFromSettings() {
        AirPlayPersistence.saveAutoStartOnBoot(activity, true)
        val receiver = ComponentName(activity, BootReceiver::class.java)
        activity.packageManager.setComponentEnabledSetting(receiver,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        val switch = views(settings(SettingsCategory.CONNECTION)).filterIsInstance<androidx.appcompat.widget.SwitchCompat>()
            .single { it.contentDescription == activity.getString(R.string.open_after_the_car_starts) }
        assertFalse(switch.isChecked)
        switch.performClick()
        assertTrue(switch.isChecked)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            activity.packageManager.getComponentEnabledSetting(receiver))
        assertTrue(AirPlayPersistence.loadAutoStartOnBoot(activity))
        assertTrue(BootStartupPreferences.loadAutoStartOnBoot(activity))
    }

    @Test @Config(sdk = [28]) fun rejectedBootRepairRestoresTheDisplayedSwitchAndExplainsTheFailure() {
        AirPlayPersistence.saveAutoStartOnBoot(activity, false)
        val manager = spy(activity.packageManager)
        doThrow(SecurityException("ROM rejected state change")).`when`(manager).setComponentEnabledSetting(
            ComponentName(activity, BootReceiver::class.java),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
        )
        val restricted = object : ContextWrapper(activity.baseContext) {
            override fun getPackageManager() = manager
        }
        ReflectionHelpers.setField(activity, "mBase", restricted)
        val switch = views(settings(SettingsCategory.CONNECTION)).filterIsInstance<androidx.appcompat.widget.SwitchCompat>()
            .single { it.contentDescription == activity.getString(R.string.open_after_the_car_starts) }
        switch.performClick()
        val displayed = views(activity.window.decorView).filterIsInstance<androidx.appcompat.widget.SwitchCompat>()
            .single { it.contentDescription == activity.getString(R.string.open_after_the_car_starts) }
        assertFalse(displayed.isChecked)
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(activity))
        assertFalse(BootStartupPreferences.loadAutoStartOnBoot(activity))
        assertEquals(activity.getString(R.string.settings_boot_autostart_failed), ShadowToast.getTextOfLatestToast())
    }

    @Test fun androidMediaModeStartsWithHyCoversOffAndKeepsAnExplicitChoice() {
        MediaSessionSettings.setMode(activity, MediaSessionMode.ANDROID)
        fun coverSwitch() = views(settings(SettingsCategory.AUDIO)).filterIsInstance<androidx.appcompat.widget.SwitchCompat>()
            .single { it.contentDescription == activity.getString(R.string.settings_hy_artwork_broadcast) }
        val switch = coverSwitch()
        assertFalse(switch.isChecked)
        switch.performClick()
        assertTrue(coverSwitch().isChecked)
    }

    @Test fun mediaModeLivesInAudioOnly() {
        val root = settings(SettingsCategory.AUDIO)
        assertTrue(hasTitle(root, R.string.settings_media_output_mode))
        assertFalse(hasTitle(settings(SettingsCategory.ADVANCED), R.string.settings_media_output_mode))
        val focused = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
            setBackgroundColor(CoPlayPalette.DARK.surface)
        }
        activity.renderSections(focused, setOf(SettingsSection.MEDIA_OUTPUT))
        assertTrue(hasTitle(focused, R.string.settings_media_output_mode))
        screenshot(focused, "media-session-mode")
    }

    @Test fun searchFindsTheSiriSwitchWithoutTheLearningList() {
        ReflectionHelpers.setField(activity, "settingsSectionFilter", null)
        val result = SettingsSearchResult(
            activity.getString(R.string.wheel_siri_key), SettingsCategory.VEHICLE)
        activity.openSearchResult(result)
        val siri = views(activity.window.decorView).filterIsInstance<TextView>().first {
            it.contentDescription == result.title
        }
        assertTrue(visible(siri))
        assertTrue(views(activity.window.decorView).filterIsInstance<Button>().none {
            it.text.startsWith("自定义方向盘按键")
        })
    }

    @Test @Config(sdk = [28], shadows = [HotspotWritePermissionShadow::class])
    fun carHotspotKeepsReadAndStartTogetherAndModificationUnderMore() {
        HotspotWritePermissionShadow.allowed = false
        AirPlayPersistence.saveWirelessHotspotMode(activity, run.jianyun.coplay.network.WirelessHotspotMode.MANUAL)
        AirPlayPersistence.saveManualHotspotSsid(activity, "Lynk 01")
        AirPlayPersistence.saveManualHotspotPassphrase(activity, "private-password")
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
            setBackgroundColor(CoPlayPalette.DARK.surface)
        }
        activity.wirelessLinkControls(root)
        val read = views(root).filterIsInstance<Button>().single {
            it.text == activity.getString(R.string.settings_car_hotspot_config_title)
        }
        val modify = views(root).filterIsInstance<Button>().single {
            it.text == activity.getString(R.string.settings_hotspot_modify)
        }
        assertTrue(visible(read))
        assertFalse(visible(modify))
        assertTrue(hasTitle(root, R.string.auto_car_hotspot_title))
        assertFalse(views(root).filterIsInstance<TextView>().any { it.text.contains("private-password") })
        screenshot(root, "connection-hotspot")
        views(root).filterIsInstance<Button>().single {
            it.text.startsWith(activity.getString(R.string.settings_hotspot_more) + " · ")
        }.performClick()
        assertTrue(visible(modify))
        screenshot(root, "connection-hotspot-expanded")

        val autoStart = views(root).filterIsInstance<androidx.appcompat.widget.SwitchCompat>()
            .single { it.contentDescription == activity.getString(R.string.auto_car_hotspot_title) }
        autoStart.isChecked = false
        autoStart.performClick()
        assertTrue(run.jianyun.coplay.network.CarHotspotSettings.enabled(activity))
        assertEquals(run.jianyun.coplay.network.CarHotspotTethering.Result.PERMISSION_REQUIRED,
            ReflectionHelpers.getField<run.jianyun.coplay.network.CarHotspotTethering.Result>(activity, "hotspotStartupResult"))
    }

    @Test @Config(sdk = [28, 33]) fun carHotspotOffersStandardControlsWithoutExperimentalRepair() {
        AirPlayPersistence.saveWirelessHotspotMode(activity, run.jianyun.coplay.network.WirelessHotspotMode.MANUAL)
        val root = LinearLayout(activity)
        activity.wirelessLinkControls(root)
        assertEquals(android.os.Build.VERSION.SDK_INT == 28, hasTitle(root, R.string.settings_car_hotspot_config_title))
        assertTrue(hasTitle(root, R.string.auto_car_hotspot_title))
        assertTrue(hasTitle(root, R.string.settings_manual_hotspot_title))
        assertFalse(views(root).filterIsInstance<TextView>().any { it.text == "自动加入热点（实验性）" })
    }

    private fun settings(category: SettingsCategory): LinearLayout {
        activity.coordinator.updateSettingsCategory(category)
        ReflectionHelpers.setField(activity, "settingsSectionFilter",
            SettingsInformationArchitecture.sectionsByCategory.getValue(category))
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
            setBackgroundColor(CoPlayPalette.DARK.surface)
            activity.allSettingsSections(this)
        }
    }

    private fun hasTitle(root: View, title: Int): Boolean = views(root).filterIsInstance<TextView>().any {
        it.contentDescription == activity.getString(title) || it.text.startsWith(activity.getString(title))
    }

    private fun hasTitle(root: View, title: String): Boolean = views(root).filterIsInstance<TextView>().any {
        it.contentDescription == title || it.text.startsWith(title)
    }

    private fun visible(view: View): Boolean = generateSequence(view) { it.parent as? View }
        .all { it.visibility == View.VISIBLE }

    private fun screenshot(content: View, name: String) {
        (content.parent as? ViewGroup)?.removeView(content)
        val screen = ScrollView(activity).apply { addView(content) }
        screen.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        screen.layout(0, 0, 1920, 1080)
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        screen.draw(Canvas(bitmap))
        val file = File("build/reports/simplified-settings-ui/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }
}
