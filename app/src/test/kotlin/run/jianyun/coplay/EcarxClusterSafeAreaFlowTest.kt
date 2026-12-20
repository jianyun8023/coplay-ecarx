package run.jianyun.coplay

import android.app.Dialog
import android.content.pm.PackageInfo
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import run.jianyun.coplay.airplay.AirPlayConfig
import run.jianyun.coplay.airplay.AirPlayInfoPlist
import run.jianyun.coplay.airplay.AirPlayInsets
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.orchestration.CarPlayController
import java.util.concurrent.ExecutorService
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
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w1920dp-h1080dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class EcarxClusterSafeAreaFlowTest {
    private lateinit var settings: CoPlayActivity
    private val hosts = mutableListOf<CarPlayHostActivity>()
    private val original = SafeAreaRect(300, 100, 1500, 620)
    private val standardRect = SafeAreaRect(494, 273, 1426, 620)
    private val amapRect = SafeAreaRect(682, 274, 1238, 620)
    private val amapInsets = AirPlayInsets(top = 274, bottom = 100, left = 682, right = 682)

    @Before fun setUp() {
        settings = Robolectric.buildActivity(CoPlayActivity::class.java).get()
        settings.setTheme(android.R.style.Theme_Material_NoActionBar)
        settings.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
        shadowOf(settings.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.ecarx.xui.service"
        })
        CarPlayBackgroundSession.clear()
        PendingReconnect.clear()
    }

    @After fun tearDown() {
        ReflectionHelpers.getField<Dialog?>(settings, "clusterSafeAreaDialog")?.dismiss()
        (ReflectionHelpers.getField<Handler>(settings, "handler")).removeCallbacksAndMessages(null)
        hosts.forEach { host ->
            ReflectionHelpers.getField<Handler>(host, "mainHandler").removeCallbacksAndMessages(null)
            ReflectionHelpers.getField<ExecutorService>(host, "teardownExecutor").shutdownNow()
        }
        shadowOf(settings.packageManager).removePackage("com.ecarx.xui.service")
        CarPlayBackgroundSession.clear()
        PendingReconnect.clear()
        settings.finish()
    }

    @Test fun freshInstallAdvertisesAndPreselectsAmapWithoutWritingPreferences() {
        val owner = backgroundSession()
        assertEquals(mapOf("widthPixels" to 556, "heightPixels" to 346,
            "originXPixels" to 682, "originYPixels" to 274, "drawUIOutsideSafeArea" to true), advertisedArea(config()))
        val entry = entry()
        assertTrue(entry.text.toString().endsWith(settings.getString(R.string.settings_cluster_safe_area_amap)))
        entry.performClick()
        assertTrue(dialog().isShowing)
        assertFalse(action(R.string.settings_cluster_safe_area_standard).isSelected)
        assertTrue(action(R.string.settings_cluster_safe_area_amap).isSelected)
        assertEquals(R.drawable.cluster_safe_area_background, shadowOf(editor().background).createdFromResId)
        assertEquals(amapRect, editor().currentRectForSource())
        action(R.string.settings_cluster_safe_area_standard).performClick()
        action(R.string.settings_cluster_safe_area_amap).performClick()
        assertEquals(amapRect, editor().currentRectForSource())
        action(R.string.save).performClick()
        assertFalse(PendingReconnect.isPending(owner))
        assertFalse(settings.getSharedPreferences("coplay_settings", 0).contains("cluster_safe_area_1920x720"))
        assertEquals(amapInsets, config().cluster!!.safeArea)
    }

    @Test fun legacyMirrorPreferenceCannotDisableTheIndependentDisplay() {
        settings.getSharedPreferences("coplay_settings", 0).edit()
            .putBoolean("cluster_mirror_main", true).commit()
        val controls = views(advancedSettings()).filterIsInstance<Switch>().toList()
        assertFalse(controls.any {
            it.contentDescription.toString() == "Show cluster map when navigation starts"
        })
        assertFalse(controls.any { it.contentDescription ==
            settings.getString(R.string.settings_ecarx_cluster_mirror_main) })
        val displays = AirPlayInfoPlist.build(config())["displays"] as List<*>
        assertEquals(listOf(110, 111), displays.map { (it as Map<*, *>)["type"] })
    }

    @Test fun draggingThenCancellingKeepsTheSavedMappingAndSessionUntouched() {
        AirPlayPersistence.saveClusterSafeAreaRect(settings, original)
        val owner = backgroundSession()
        entry().performClick()
        dragLeft(editor(), from = 150f, to = 100f)
        assertEquals(SafeAreaRect(200, 100, 1500, 620), editor().currentRectForSource())
        assertEquals(original, AirPlayPersistence.loadClusterSafeAreaRect(settings))

        action(R.string.cancel).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(original, AirPlayPersistence.loadClusterSafeAreaRect(settings))
        assertFalse(PendingReconnect.isPending(owner))
        assertNull(ReflectionHelpers.getField<Dialog?>(settings, "clusterSafeAreaDialog"))
        assertSame(owner, CarPlayBackgroundSession.snapshot()!!.controller)
        verifyNoInteractions(owner)
    }

    @Test fun savingMarksReconnectAndANewHostAdvertisesTheEditedRectangleOnType111() {
        AirPlayPersistence.saveClusterSafeAreaRect(settings, original)
        val owner = backgroundSession()
        val currentSessionConfig = config()
        val entry = entry()
        entry.performClick()
        dragLeft(editor(), from = 150f, to = 100f)
        action(R.string.save).performClick()

        assertEquals(SafeAreaRect(200, 100, 1500, 620), AirPlayPersistence.loadClusterSafeAreaRect(settings))
        assertTrue(entry.text.toString().endsWith(settings.getString(R.string.settings_ecarx_cluster_safe_area_custom)))
        assertTrue(PendingReconnect.isPending(owner))
        assertSame(owner, CarPlayBackgroundSession.snapshot()!!.controller)
        assertEquals(AirPlayInsets(top = 100, bottom = 100, left = 300, right = 420),
            currentSessionConfig.cluster!!.safeArea)
        verifyNoInteractions(owner)

        val next = config()
        assertEquals(1920, next.cluster!!.widthPixels)
        assertEquals(720, next.cluster!!.heightPixels)
        assertEquals(AirPlayInsets(top = 100, bottom = 100, left = 200, right = 420), next.cluster!!.safeArea)
        assertEquals(mapOf("widthPixels" to 1300, "heightPixels" to 520,
            "originXPixels" to 200, "originYPixels" to 100, "drawUIOutsideSafeArea" to true), advertisedArea(next))
        assertNull(shadowOf(settings).nextStartedActivity)
    }

    private fun advertisedArea(config: AirPlayConfig): Any? {
        val displays = AirPlayInfoPlist.build(config)["displays"] as List<*>
        val cluster = displays.map { it as Map<*, *> }.single { it["type"] == 111 }
        val area = (cluster["viewAreas"] as List<*>).single() as Map<*, *>
        return area["safeArea"]
    }

    @Test fun switchingFromStandardToAmapRestoresTheDefaultAndAllowsFineTuning() {
        AirPlayPersistence.saveClusterSafeAreaRect(settings, standardRect)
        val owner = backgroundSession()
        val amap = R.string.settings_cluster_safe_area_amap
        entry().performClick()
        assertTrue(action(R.string.settings_cluster_safe_area_standard).isSelected)
        action(amap).performClick()
        assertEquals(amapRect, editor().currentRectForSource())
        assertEquals(standardRect, AirPlayPersistence.loadClusterSafeAreaRect(settings))
        action(R.string.save).performClick()
        assertTrue(PendingReconnect.isPending(owner))
        assertEquals(amapInsets, config().cluster!!.safeArea)

        val reopened = entry()
        assertTrue(reopened.text.toString().endsWith(settings.getString(amap)))
        reopened.performClick()
        assertTrue(action(amap).isSelected)
        dragLeft(editor(), from = 341f, to = 310f)
        assertFalse(action(amap).isSelected)
        assertFalse(action(R.string.settings_cluster_safe_area_standard).isSelected)
        action(R.string.save).performClick()
        assertEquals(SafeAreaRect(620, 274, 1238, 620), AirPlayPersistence.loadClusterSafeAreaRect(settings))
        assertTrue(reopened.text.toString().endsWith(settings.getString(R.string.settings_ecarx_cluster_safe_area_custom)))
    }

    @Test fun standardModeIsOnlyADraftUntilSavedAndPreservesTheOriginalOddHeight() {
        AirPlayPersistence.saveClusterSafeAreaRect(settings, original)
        val owner = backgroundSession()
        val entry = entry()
        entry.performClick()
        assertFalse(action(R.string.settings_cluster_safe_area_standard).isSelected)
        assertFalse(action(R.string.settings_cluster_safe_area_amap).isSelected)
        action(R.string.settings_cluster_safe_area_standard).performClick()
        assertEquals(standardRect, editor().currentRectForSource())
        assertEquals(original, AirPlayPersistence.loadClusterSafeAreaRect(settings))
        action(R.string.settings_cluster_safe_area_amap).performClick()
        dialog().cancel()
        assertEquals(original, AirPlayPersistence.loadClusterSafeAreaRect(settings))
        assertFalse(PendingReconnect.isPending(owner))

        entry.performClick()
        action(R.string.settings_cluster_safe_area_standard).performClick()
        action(R.string.save).performClick()
        assertEquals(standardRect, AirPlayPersistence.loadClusterSafeAreaRect(settings))
        assertEquals(mapOf("widthPixels" to 932, "heightPixels" to 347,
            "originXPixels" to 494, "originYPixels" to 273, "drawUIOutsideSafeArea" to true), advertisedArea(config()))
        assertTrue(PendingReconnect.isPending(owner))
        assertTrue(entry.text.toString().endsWith(settings.getString(R.string.settings_cluster_safe_area_standard)))
        verifyNoInteractions(owner)
    }

    @Test fun editingAfterSelectingStandardSavesTheNewDraftInsteadOfClearingIt() {
        AirPlayPersistence.saveClusterSafeAreaRect(settings, original)
        entry().performClick()
        action(R.string.settings_cluster_safe_area_standard).performClick()
        dragLeft(editor(), from = 247f, to = 230f)
        action(R.string.save).performClick()
        assertEquals(SafeAreaRect(460, 274, 1426, 620), AirPlayPersistence.loadClusterSafeAreaRect(settings))
        assertEquals(460, config().cluster!!.safeArea!!.left)
    }

    @Test fun junctionEditorMovesAndResizesTheExampleWithoutChangingTheSafeAreaOrReconnecting() {
        val owner = backgroundSession()
        AirPlayPersistence.saveClusterSafeAreaRect(settings, original)
        val entry = entry(R.string.settings_cluster_junction_layout)
        assertTrue(entry.text.toString().endsWith(settings.getString(R.string.settings_ecarx_cluster_safe_area_default)))
        entry.performClick()
        assertFalse(views(dialog().window!!.decorView).filterIsInstance<Button>().any {
            it.text == settings.getString(R.string.settings_cluster_safe_area_amap)
        })
        assertEquals(DEFAULT_CLUSTER_JUNCTION_RECT, editor().currentRectForSource())

        drag(editor(), 750f, 195f, 550f, 155f)
        assertEquals(SafeAreaRect(850, 166, 1328, 572), editor().currentRectForSource())
        drag(editor(), 664f, 286f, 707f, 306f)
        val edited = SafeAreaRect(850, 166, 1414, 612)
        assertEquals(edited, editor().currentRectForSource())
        assertNull(AirPlayPersistence.loadClusterJunctionRect(settings))
        action(R.string.save).performClick()

        assertEquals(edited, AirPlayPersistence.loadClusterJunctionRect(settings))
        assertEquals(original, AirPlayPersistence.loadClusterSafeAreaRect(settings))
        assertTrue(entry.text.toString().endsWith(settings.getString(R.string.settings_ecarx_cluster_safe_area_custom)))
        assertFalse(PendingReconnect.isPending(owner))
        verifyNoInteractions(owner)

        entry.performClick()
        assertEquals(edited, editor().currentRectForSource())
        action(R.string.reset).performClick()
        action(R.string.cancel).performClick()
        assertEquals(edited, AirPlayPersistence.loadClusterJunctionRect(settings))
        entry.performClick()
        action(R.string.reset).performClick()
        assertEquals(DEFAULT_CLUSTER_JUNCTION_RECT, editor().currentRectForSource())
        action(R.string.save).performClick()
        assertNull(AirPlayPersistence.loadClusterJunctionRect(settings))
        assertFalse(PendingReconnect.isPending(owner))
    }

    @Test fun mainMappingAndWindowDimensionsCannotChangeThePhysicalClusterMapping() {
        AirPlayPersistence.saveSafeAreaRect(settings, 1920, 720, SafeAreaRect(20, 30, 1900, 700))
        AirPlayPersistence.saveClusterSafeAreaRect(settings, original)
        val sameSize = config(width = 1920, height = 720)
        assertEquals(AirPlayInsets(top = 30, bottom = 20, left = 20, right = 20), sameSize.main.safeArea)
        assertEquals(AirPlayInsets(top = 100, bottom = 100, left = 300, right = 420), sameSize.cluster!!.safeArea)

        val resized = config(width = 1280, height = 480)
        assertEquals(1280, resized.main.widthPixels)
        assertEquals(480, resized.main.heightPixels)
        assertEquals(sameSize.cluster, resized.cluster)
        assertEquals(SafeAreaRect(20, 30, 1900, 700), AirPlayPersistence.loadSafeAreaRect(settings, 1920, 720))
    }

    @Test fun editorResizingPreservesSourceCoordinatesAndPhysicalAspect() {
        AirPlayPersistence.saveClusterSafeAreaRect(settings, original)
        entry().performClick()
        val view = editor()
        val preview = view.parent as ViewGroup
        for ((width, height) in listOf(960 to 500, 320 to 400, 1200 to 250)) {
            preview.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            preview.layout(0, 0, width, height)
            assertEquals(original, view.currentRectForSource())
            assertEquals(view.width * 720 / 1920, view.height)
            assertTrue(view.width <= width && view.height <= height)
        }
        action(R.string.save).performClick()
        assertEquals(original, AirPlayPersistence.loadClusterSafeAreaRect(settings))
        assertEquals(AirPlayInsets(top = 100, bottom = 100, left = 300, right = 420), config().cluster!!.safeArea)
    }

    @Test fun storedBoundsAreClampedAndOddSizedAreasUseTheExistingEvenAlignment() {
        AirPlayPersistence.saveClusterSafeAreaRect(settings, SafeAreaRect(1900, 700, 3000, 2000))
        assertEquals(AirPlayInsets(top = 700, bottom = 0, left = 1900, right = 0), config().cluster!!.safeArea)
        AirPlayPersistence.saveClusterSafeAreaRect(settings, SafeAreaRect(301, 101, 1502, 620))
        assertEquals(AirPlayInsets(top = 101, bottom = 99, left = 301, right = 417), config().cluster!!.safeArea)
        settings.getSharedPreferences("coplay_settings", 0).edit()
            .putString("cluster_safe_area_1920x720", "not a rectangle").commit()
        assertEquals(amapInsets, config().cluster!!.safeArea)
    }

    @Test fun nonEcarxHeadUnitHasNoEditorAndKeepsItsVirtualStreamDefaults() {
        shadowOf(settings.packageManager).removePackage("com.ecarx.xui.service")
        AirPlayPersistence.saveClusterSafeAreaRect(settings, original)
        AirPlayPersistence.saveLauncherMapSharing(settings, true)
        assertFalse(views(advancedSettings()).filterIsInstance<Button>().any {
            it.text.toString().startsWith(settings.getString(R.string.settings_ecarx_cluster_safe_area))
        })
        val virtual = config().cluster!!
        assertEquals(1280, virtual.widthPixels)
        assertEquals(720, virtual.heightPixels)
        assertEquals(AirPlayInsets(top = 57, bottom = 57, left = 102, right = 102), virtual.safeArea)
    }

    private fun advancedSettings(): LinearLayout {
        settings.coordinator.navigate(run.jianyun.coplay.navigation.Screen.Settings(settings.settingsCategory))
        ReflectionHelpers.setField(settings, "settingsSectionFilter",
            setOf(SettingsSection.ECARX_CLUSTER_DISPLAY))
        return LinearLayout(settings).apply {
            orientation = LinearLayout.VERTICAL
            settings.allSettingsSections(this)
        }
    }

    private fun entry(title: Int = R.string.settings_ecarx_cluster_safe_area) =
        views(advancedSettings()).filterIsInstance<Button>().single { it.tag == title }

    private fun dialog() = checkNotNull(ReflectionHelpers.getField<Dialog?>(settings, "clusterSafeAreaDialog"))
    private fun editor() = views(dialog().window!!.decorView).filterIsInstance<SafeAreaEditorView>().single()
    private fun action(id: Int) = views(dialog().window!!.decorView).filterIsInstance<Button>()
        .single { it.text.toString() == settings.getString(id) }

    private fun dragLeft(editor: SafeAreaEditorView, from: Float, to: Float) = drag(editor, from, 180f, to, 180f)

    private fun drag(editor: SafeAreaEditorView, fromX: Float, fromY: Float, toX: Float, toY: Float) {
        editor.layout(0, 0, 960, 360)
        for ((action, x, y) in listOf(Triple(MotionEvent.ACTION_DOWN, fromX, fromY),
            Triple(MotionEvent.ACTION_MOVE, toX, toY), Triple(MotionEvent.ACTION_UP, toX, toY))) {
            val event = MotionEvent.obtain(0, 0, action, x, y, 0)
            editor.onTouchEvent(event)
            event.recycle()
        }
    }

    private fun backgroundSession(): CarPlayController {
        val owner = mock(CarPlayController::class.java)
        CarPlayBackgroundSession.store(owner, mock(AndroidMediaSink::class.java), 1920, 720, Any(),
            CarPlaySessionDisplay(1920, 720, Surface.ROTATION_0, false, false, 1920, 720)) {
            fail("Saving settings must wait for the driver's explicit reconnect")
        }
        return owner
    }

    private fun config(width: Int = 1920, height: Int = 720): AirPlayConfig {
        val host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get().also(hosts::add)
        ReflectionHelpers.setField(host, "hevcEnabled", false)
        ReflectionHelpers.setField(host, "blackCornerRadiusDp", 0)
        ReflectionHelpers.setField(host, "mainDisplayDisableSafeArea", false)
        return HostStartupTestAccess.display(host, width, height)
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }
}
