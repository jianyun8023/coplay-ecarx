package run.jianyun.coplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherBubbleLayoutTest {

    @Test fun aBubbleIsAShareOfTheScreenHeightAndTheIconGivesTheWidth() {
        assertEquals(
            LauncherBubbleLayout.Box(189, 108, 1707, 486),
            LauncherBubbleLayout.initialBox(1920, 1080, 10, 1.75f, 1f),
        )
    }

    @Test fun aRememberedPlaceStaysOnTheScreen() {
        assertEquals(
            LauncherBubbleLayout.Box(200, 100, 0, 980),
            LauncherBubbleLayout.clamp(LauncherBubbleLayout.Box(200, 100, -50, 1200), 1920, 1080),
        )
        assertEquals(
            LauncherBubbleLayout.Box(2000, 1200, 0, 0),
            LauncherBubbleLayout.clamp(LauncherBubbleLayout.Box(2000, 1200, 100, 100), 1920, 1080),
        )
    }

    @Test fun aDragStopsAtTheEdgeOfTheScreen() {
        val origin = LauncherBubbleLayout.Box(108, 108, 1952, 486)
        assertEquals(
            LauncherBubbleLayout.Box(108, 108, 2015, 909),
            LauncherBubbleLayout.drag(origin, 400, 900, 2123, 1017),
        )
        assertEquals(
            LauncherBubbleLayout.Box(108, 108, 0, 0),
            LauncherBubbleLayout.drag(origin, -3000, -900, 2123, 1017),
        )
        assertEquals(
            LauncherBubbleLayout.Box(108, 108, 1852, 536),
            LauncherBubbleLayout.drag(origin, -100, 50, 2123, 1017),
        )
    }

    @Test fun theBarsAndTheCutoutAreNotPartOfTheScreen() {
        assertEquals(2123 to 1017, LauncherBubbleLayout.area(2316, 1080, 67, 63, 126, 0))
        assertEquals(1 to 1, LauncherBubbleLayout.area(100, 100, 60, 60, 60, 60))
    }

    @Test fun theHoldPromptPrefersAboveAndFallsBackBelowWithinTheScreen() {
        assertEquals(
            LauncherBubbleLayout.Box(200, 40, 1720, 276),
            LauncherBubbleLayout.labelBox(LauncherBubbleLayout.Box(126, 72, 1770, 324), 200, 40, 8, 1920),
        )
        assertEquals(
            LauncherBubbleLayout.Box(200, 40, 63, 100),
            LauncherBubbleLayout.labelBox(LauncherBubbleLayout.Box(126, 72, 100, 20), 200, 40, 8, 1920),
        )
    }

    @Test fun aMoveIsOnlyADragPastTheSlop() {
        assertFalse(LauncherBubbleLayout.isDrag(6, 0, 6))
        assertFalse(LauncherBubbleLayout.isDrag(-6, 6, 6))
        assertTrue(LauncherBubbleLayout.isDrag(7, 0, 6))
        assertTrue(LauncherBubbleLayout.isDrag(0, -7, 6))
    }

    @Test fun theSizeSettingOnlyOffersItsOwnSteps() {
        assertEquals(listOf(8, 10, 12, 16), LauncherBubbleLayout.sizePercents)
        for ((input, expected) in listOf(-4 to 8, 0 to 8, 9 to 8, 10 to 10, 11 to 10, 12 to 12, 15 to 16, 1000 to 16)) {
            assertEquals("size $input", expected, LauncherBubbleLayout.snapSizePercent(input))
        }
    }
}
