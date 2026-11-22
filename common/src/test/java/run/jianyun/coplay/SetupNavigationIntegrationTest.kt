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

/**
 * Integration coverage for the unified navigation seam ([AppCoordinator] + [CoPlayBackPolicy])
 * exercised through the real [CoPlayActivity] rather than only the pure policy unit tests:
 *
 *  - Settings(category) -> Setup guide -> Activity recreate -> Back returns to that category.
 *  - Settings search Back closes the search first, then leaves Settings.
 *  - Backup Back returns to the category that opened it.
 *  - Projection entry reaches the Connection / CarPlayStarting navigation state.
 */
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
        // setup()/visible() and render() idle the main looper; pause the frame clock so VSYNC-driven
        // frame callbacks cannot advance it indefinitely in a paused-looper test.
        previousChoreographerPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
    }

    @After fun tearDown() {
        // The backup page owns an HTTP server while it is shown; release it before tearing the window down.
        runCatching { controller?.get()?.stopBackupServer() }
        ShadowAlertDialog.getShownDialogs().forEach { it.dismiss() }
        runCatching { controller?.pause()?.stop()?.destroy() }
        ShadowChoreographer.setPaused(previousChoreographerPaused)
        CarPlayBackgroundSession.clear()
        app.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
    }

    /**
     * Build a CoPlayActivity fully visible on [page]. This mirrors NightModeSettingsTest: give the
     * framework Theme.Material so custom views inflate, then run the real lifecycle through setup()
     * (create + start + resume + visible) so [ActivityController.recreate] exercises saved state.
     */
    private fun open(page: String = "settings"): CoPlayActivity {
        controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", page),
        )
        val activity = controller!!.get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        controller!!.setup()
        // Source-only unit-test builds have no CarPlay authentication assets.
        ReflectionHelpers.setField(activity, "setupError", null)
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    @Test
    fun setupFromSettingsSurvivesActivityRecreateAndBackReturnsToOriginalCategory() {
        val activity = open()
        // Open Settings on the Vehicle category (state only; openSetupGuide renders the guide itself).
        activity.coordinator.openSettings(SettingsCategory.VEHICLE)
        assertEquals("settings", activity.page)
        assertEquals(SettingsCategory.VEHICLE, activity.settingsCategory)

        // "Set up" from Settings records that the guide was opened from Settings and shows the guide.
        activity.openSetupGuide(fromSettings = true)
        assertEquals("setup", activity.page)
        // setupFromSettings survives in the retained category: fromRoute("setup", ...) leaves it intact.
        assertEquals(SettingsCategory.VEHICLE, activity.settingsCategory)

        // A configuration change must not lose either the guide or the category to return to.
        // Model recreate via save-state + a fresh Activity (Robolectric ActivityController.recreate()
        // needs a focused window and NPEs here); this exercises the real saved-state restore path.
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

        // Back from the first guide step closes Setup and returns to the original Settings category.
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

        // Mirror the real search button in PageShellRenderer, which sets this state flag and re-renders.
        // The background search-index build is skipped: it is a coroutine over every category and does
        // not affect what Back does here.
        activity.settingsState.settingsSearchExpanded = true
        activity.render()
        assertTrue(activity.settingsState.settingsSearchExpanded)

        // First Back closes the search and stays on the same Settings page/category.
        activity.navigateBack()
        assertEquals("settings", activity.page)
        assertEquals(SettingsCategory.DISPLAY, activity.settingsCategory)
        assertFalse(activity.settingsState.settingsSearchExpanded)

        // Second Back, with the search closed, leaves Settings for Home.
        activity.navigateBack()
        assertEquals("home", activity.page)
    }

    @Test
    fun backupBackReturnsToOpeningSettingsCategory() {
        val activity = open()
        // openBackup(from=...) shows the backup page and retains the category that opened it.
        activity.openBackup(from = SettingsCategory.VEHICLE)
        assertEquals("backup", activity.page)

        activity.navigateBack()
        assertEquals("settings", activity.page)
        assertEquals(SettingsCategory.VEHICLE, activity.settingsCategory)
    }

    @Test
    fun projectionEntryLeavesHomeForCarPlayStartingOrConnection() {
        // Real openProjection() launches CarPlayHostActivity + native projection (too heavy for Robolectric).
        // Assert the navigation seam: an Intent asking for "connection" lands there, and the coordinator
        // maps the connection route from Home.
        val activity = open("connection")
        assertEquals("connection", activity.page)

        activity.coordinator.navigate(run.jianyun.coplay.navigation.Screen.Home)
        assertEquals("home", activity.page)
        assertEquals("connection", activity.coordinator.screenForIntent("connection").id)
        assertEquals("connection", activity.page)
    }
}
