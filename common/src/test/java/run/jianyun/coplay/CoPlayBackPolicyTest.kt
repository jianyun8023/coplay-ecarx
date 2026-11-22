package run.jianyun.coplay

import org.junit.Assert.assertEquals
import org.junit.Test

class CoPlayBackPolicyTest {
    private fun decide(page: String, search: Boolean = false, step: Int = 0,
                       conn: SettingsCategory? = null, backup: SettingsCategory = SettingsCategory.ABOUT) =
        CoPlayBackPolicy.decide(page, search, step, conn, backup)

    @Test fun backClosesOpenSettingsSearchFirst() {
        assertEquals(CoPlayBackPolicy.Decision.CloseSearch, decide("settings", search = true))
    }

    @Test fun backupReturnsToTheSettingsCategoryThatOpenedIt() {
        assertEquals(CoPlayBackPolicy.Decision.CloseBackup(SettingsCategory.VEHICLE),
            decide("backup", backup = SettingsCategory.VEHICLE))
    }

    @Test fun setupStepsBackUntilTheFirstStepThenCloses() {
        assertEquals(CoPlayBackPolicy.Decision.SetupPrevious,
            decide("setup", step = run.jianyun.coplay.setup.SetupGuide.STEP_IPHONE))
        assertEquals(CoPlayBackPolicy.Decision.CloseSetup,
            decide("setup", step = run.jianyun.coplay.setup.SetupGuide.STEP_CONNECTION))
    }

    @Test fun connectionReturnsToCallerCategoryOtherwiseHome() {
        assertEquals(CoPlayBackPolicy.Decision.ReturnFromConnection(SettingsCategory.ADVANCED),
            decide("connection", conn = SettingsCategory.ADVANCED))
        assertEquals(CoPlayBackPolicy.Decision.Home, decide("connection", conn = null))
        assertEquals(CoPlayBackPolicy.Decision.Home, decide("home"))
    }
}
