package run.jianyun.coplay.navigation

import org.junit.Assert.assertEquals
import org.junit.Test
import run.jianyun.coplay.SettingsCategory

class AppCoordinatorTest {
    @Test fun routeIdsRoundTripThroughTheSameStrings() {
        for (page in listOf("home", "connection", "setup", "backup", "carplay-starting", "wireless-recovery", "settings")) {
            assertEquals(page, Screen.fromRoute(page, SettingsCategory.CONNECTION).id)
        }
        assertEquals("home", Screen.fromRoute(null, SettingsCategory.CONNECTION).id)
        assertEquals("home", Screen.fromRoute("bogus", SettingsCategory.CONNECTION).id)
    }

    @Test fun externalIntentOnlyOpensSafePages() {
        assertEquals("home", Screen.fromIntent("home", SettingsCategory.CONNECTION).id)
        assertEquals("settings", Screen.fromIntent("settings", SettingsCategory.CONNECTION).id)
        assertEquals("home", Screen.fromIntent("backup", SettingsCategory.CONNECTION).id)
        assertEquals("home", Screen.fromIntent(null, SettingsCategory.CONNECTION).id)
    }

    @Test fun openSettingsTracksCategoryWhileOtherPagesRetainIt() {
        val c = AppCoordinator()
        c.openSettings(SettingsCategory.VEHICLE)
        assertEquals(Screen.Settings(SettingsCategory.VEHICLE), c.screen)
        assertEquals(SettingsCategory.VEHICLE, c.settingsCategory)
        c.navigate(Screen.Backup)
        assertEquals(SettingsCategory.VEHICLE, c.settingsCategory)
        c.navigate(Screen.Home)
        assertEquals("home", c.pageId)
        assertEquals(SettingsCategory.VEHICLE, c.settingsCategory)
    }

    @Test fun restoreFromSavedStateRebuildsTheScreen() {
        val c = AppCoordinator()
        c.restoreFrom("settings", SettingsCategory.ADVANCED)
        assertEquals("settings", c.pageId)
        assertEquals(Screen.Settings(SettingsCategory.ADVANCED), c.screen)
        c.restoreFrom(null, null)
        assertEquals(Screen.Home, c.screen)
        assertEquals(SettingsCategory.CONNECTION, c.settingsCategory)
    }
}
