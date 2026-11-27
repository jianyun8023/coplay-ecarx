package run.jianyun.coplay

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class CoPlayPaletteTest {
    @Test fun darkPaletteUsesTheCockpitColors() {
        val palette = CoPlayPalette.DARK
        assertEquals(0xFF0D0E11.toInt(), palette.background)
        assertEquals(0xFF101115.toInt(), palette.backgroundTop)
        assertEquals(0xFF17181C.toInt(), palette.surface)
        assertEquals(0xFF212226.toInt(), palette.surfaceTop)
        assertEquals(0xFF1C1D21.toInt(), palette.panel)
        assertEquals(0xFF292A2E.toInt(), palette.button)
        assertEquals(0xFF303136.toInt(), palette.outline)
        assertEquals(0xFF303136.toInt(), palette.border)
        assertEquals(0xFF3A3228.toInt(), palette.railSelected)
        assertEquals(0xFFE0BF8E.toInt(), palette.railSelectedOutline)
        assertEquals(0xFFF8F9FA.toInt(), palette.primaryText)
        assertEquals(0xFFA1A2A6.toInt(), palette.secondaryText)
        assertEquals(0xFFA1A2A6.toInt(), palette.subtle)
        assertEquals(0xFFE0BF8E.toInt(), palette.accent)
        assertEquals(0xFFC09F70.toInt(), palette.accentEnd)
        assertEquals(0xFFE0BF8E.toInt(), palette.blue)
        assertEquals(0xFFE8BE7A.toInt(), palette.warning)
        assertEquals(0xFF8AF35A.toInt(), palette.success)
        assertEquals(0xFFCE9290.toInt(), palette.danger)
        assertEquals(0x22F8F9FA, palette.ripple)
        assertFalse(palette.systemBarIconsAreDark)
    }

    @Test fun waitingScreenDelegationKeepsItsExactLightAndDarkColors() {
        assertEquals(
            WaitingScreenColors(0xFF0D0E11.toInt(), 0xFFF8F9FA.toInt(), 0xFFA1A2A6.toInt()),
            WaitingScreenColors.of(night = true),
        )
        assertEquals(
            WaitingScreenColors(0xFFEAF1F9.toInt(), 0xFF17283B.toInt(), 0xFF52677F.toInt()),
            WaitingScreenColors.of(night = false),
        )
    }

    @Test fun semanticRolesMeetTheirWcagContrastTargets() {
        for (palette in listOf(CoPlayPalette.DARK, CoPlayPalette.LIGHT)) {
            assertContrastAtLeast(palette.primaryText, palette.background, 4.5)
            assertContrastAtLeast(palette.secondaryText, palette.background, 4.5)
            assertContrastAtLeast(palette.accent, palette.background, 4.5)
            assertContrastAtLeast(palette.onAccent, palette.accent, 4.5)
            assertContrastAtLeast(palette.warning, palette.background, 4.5)
            assertContrastAtLeast(palette.success, palette.background, 4.5)
            assertContrastAtLeast(palette.danger, palette.background, 3.0)
            assertContrastAtLeast(palette.overlayPrimaryText, palette.overlayBackground, 4.5)
            assertContrastAtLeast(palette.overlaySecondaryText, palette.overlayBackground, 4.5)
            assertContrastAtLeast(palette.overlayAccent, palette.overlayBackground, 4.5)
            assertContrastAtLeast(palette.overlayOnAccent, palette.overlayAccent, 4.5)
            assertContrastAtLeast(palette.overlayDanger, palette.overlayBackground, 3.0)
        }
        assertContrastAtLeast(CoPlayPalette.LIGHT.accentTrack, CoPlayPalette.LIGHT.trackOff, 3.0)
        assertContrastAtLeast(
            CoPlayPalette.LIGHT.overlayAccentTrack,
            CoPlayPalette.LIGHT.overlayTrackOff,
            3.0,
        )
        assertTrue(CoPlayPalette.LIGHT.systemBarIconsAreDark)
    }

    private fun assertContrastAtLeast(foreground: Int, background: Int, minimum: Double) {
        val foregroundLuminance = luminance(foreground)
        val backgroundLuminance = luminance(background)
        val ratio = (max(foregroundLuminance, backgroundLuminance) + 0.05) /
            (min(foregroundLuminance, backgroundLuminance) + 0.05)
        assertTrue("Expected contrast >= $minimum, was $ratio", ratio >= minimum)
    }

    private fun luminance(color: Int): Double {
        fun channel(value: Int): Double {
            val normalized = value / 255.0
            return if (normalized <= 0.04045) normalized / 12.92
            else ((normalized + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(Color.red(color)) +
            0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }
}
