// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.content.Intent
import android.os.Bundle
import android.os.Looper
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], qualifiers = "en-w1920dp-h1080dp-land-mdpi", manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class SetupNavigationIntegrationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var controller: ActivityController<CoPlayActivity>? = null
    private var previousChoreographerPaused = false

    @Before fun setUp() {
        app.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
        app.getSharedPreferences("coplay_runtime", 0).edit().clear().commit()
        CarPlayBackgroundSession.clear()
        previousChoreographerPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
    }

    @After fun tearDown() {
        runCatching { controller?.get()?.stopBackupServer() }
        ShadowAlertDialog.getShownDialogs().forEach { it.dismiss() }
        runCatching { controller?.pause()?.stop()?.destroy() }
        ShadowChoreographer.setPaused(previousChoreographerPaused)
        CarPlayBackgroundSession.clear()
        app.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
    }

    private fun open(page: String = "settings"): CoPlayActivity {
        controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", page),
        )
        val activity = controller!!.get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        controller!!.setup()
        ReflectionHelpers.setField(activity, "setupError", null)
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    @Test
    fun setupFromSettingsSurvivesActivityRecreateAndBackReturnsToOriginalCategory() {
        val activity = open()
        activity.coordinator.openSettings(SettingsCategory.VEHICLE)
        assertEquals("settings", activity.page)
        assertEquals(SettingsCategory.VEHICLE, activity.settingsCategory)

        activity.openSetupGuide(fromSettings = true)
        assertEquals("setup", activity.page)
        assertEquals(SettingsCategory.VEHICLE, activity.settingsCategory)

        val saved = Bundle()
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onSaveInstanceState",
            ReflectionHelpers.ClassParameter.from(Bundle::class.java, saved))
        controller!!.pause()
        controller!!.stop()
        controller!!.destroy()
        controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java))
        controller!!.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller!!.setup(saved)
        val recreated = controller!!.get()
        assertEquals("setup", recreated.page)
        assertEquals(SettingsCategory.VEHICLE, recreated.settingsCategory)

        recreated.navigateBack()
        assertEquals("settings", recreated.page)
        assertEquals(SettingsCategory.VEHICLE, recreated.settingsCategory)
    }

    @Test
    fun settingsSearchOpenThenBackClosesSearchFirst() {
        val activity = open()
        activity.openSettingsCategory(SettingsCategory.DISPLAY)
        assertEquals("settings", activity.page)
        assertEquals(SettingsCategory.DISPLAY, activity.settingsCategory)

        activity.settingsState.settingsSearchExpanded = true
        activity.render()
        assertTrue(activity.settingsState.settingsSearchExpanded)

        activity.navigateBack()
        assertEquals("settings", activity.page)
        assertEquals(SettingsCategory.DISPLAY, activity.settingsCategory)
        assertFalse(activity.settingsState.settingsSearchExpanded)

        activity.navigateBack()
        assertEquals("home", activity.page)
    }

    @Test
    fun backupBackReturnsToOpeningSettingsCategory() {
        val activity = open()
        activity.openBackup(from = SettingsCategory.VEHICLE)
        assertEquals("backup", activity.page)

        activity.navigateBack()
        assertEquals("settings", activity.page)
        assertEquals(SettingsCategory.VEHICLE, activity.settingsCategory)
    }

    @Test
    fun projectionEntryLeavesHomeForCarPlayStartingOrConnection() {
        val activity = open("connection")
        assertEquals("connection", activity.page)

        activity.coordinator.navigate(run.jianyun.coplay.navigation.Screen.Home)
        assertEquals("home", activity.page)
        assertEquals("connection", activity.coordinator.screenForIntent("connection").id)
        assertEquals("connection", activity.page)
    }
}
