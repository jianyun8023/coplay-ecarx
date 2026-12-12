package run.jianyun.coplay

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class StatusBarHiddenByAnotherWindowTest {
    private fun session(hideTopBar: Boolean = false, statusBarShown: Boolean? = true) = CarPlaySessionDisplay(
        width = 1280, height = 660, rotation = 0, hideTopBar = hideTopBar, hideBottomBar = false,
        windowWidth = 1280, windowHeight = 660, statusBarShown = statusBarShown,
    )

    @Test fun onlyAVisibleBarHiddenByAnotherWindowPreservesTheSession() {
        assertTrue(statusBarHiddenByAnotherWindow(session(), 1280, 720, statusBarShown = false))
        for (initial in listOf(false, null)) {
            assertFalse("bar initially $initial",
                statusBarHiddenByAnotherWindow(session(statusBarShown = initial), 1280, 720, statusBarShown = false))
        }
        for (current in listOf(true, null)) {
            assertFalse("bar now $current", statusBarHiddenByAnotherWindow(session(), 1280, 720, statusBarShown = current))
        }
        assertFalse("hidden by driver", statusBarHiddenByAnotherWindow(session(hideTopBar = true), 1280, 720, false))
    }

    @Test fun onlyAHeightGrowthAtTheSameWidthCounts() {
        assertFalse(statusBarHiddenByAnotherWindow(session(), 1400, 720, statusBarShown = false))
        assertFalse(statusBarHiddenByAnotherWindow(session(), 1280, 660, statusBarShown = false))
    }
}
