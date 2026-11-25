// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.tokens

import android.content.Context
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.ui.components.CoPlayUiTokens

/**
 * The single source of visual truth for the CoPlay automotive UI.
 *
 * The home concept previews define the visual scale. Interactive targets also respect the automotive minimum.
 *
 * Units: `dp*` values are logical dp, `sp*` values are logical sp. Convert with [dp] / [sp] so
 * head-unit density and font scaling stay proportional.
 */
internal object CoPlayTokens {

    /** Colour tokens: one palette per appearance, no component-level theme branch. */
    object Color {
        private val nightDashboard = CoPlayPalette.DARK.copy(
            background = 0xFF09101B.toInt(),
            surface = 0xFF0F1B2B.toInt(),
            surfaceTop = 0xFF16273C.toInt(),
            accentEnd = 0xFF53DFCF.toInt(),
            button = 0xFF18293D.toInt(),
            panel = 0xFF18293D.toInt(),
            border = 0xFF24384C.toInt(),
        )

        private val dayDashboard = CoPlayPalette.LIGHT.copy(
            backgroundTop = 0xFFE1EAF7.toInt(),
            background = 0xFFE8EFF8.toInt(),
            accent = 0xFF0069ED.toInt(),
            accentEnd = 0xFF0073F0.toInt(),
        )

        // Settings kit v2: native surfaces share Home's materials without changing Home's palette.
        private val nightSettings = nightDashboard.copy(
            background = 0xFF071321.toInt(), surface = 0xFF10243A.toInt(),
            surfaceTop = 0xFF162E49.toInt(), panel = 0xFF162E49.toInt(),
            panelTop = 0xFF203D59.toInt(), border = 0xFF294762.toInt(),
            primaryText = 0xFFF2F7FC.toInt(), secondaryText = 0xFFA9BACB.toInt(),
            accent = 0xFF18D9C4.toInt(), accentEnd = 0xFF35E6D3.toInt(),
            onAccent = 0xFF052A31.toInt(), accentSoft = 0xFF103D49.toInt(),
            railSelected = 0xFF103D49.toInt(), railSelectedOutline = 0xFF18D9C4.toInt(),
        )
        private val daySettings = dayDashboard.copy(
            background = 0xFFF0F5FB.toInt(), surface = 0xFFFFFFFF.toInt(),
            surfaceTop = 0xFFF7FAFE.toInt(), panel = 0xFFE8F0F9.toInt(),
            panelTop = 0xFFF7FAFE.toInt(), border = 0xFFD3E0EE.toInt(),
            primaryText = 0xFF14263B.toInt(), secondaryText = 0xFF536A82.toInt(),
        )

        fun settings(palette: CoPlayPalette): CoPlayPalette =
            if (palette.systemBarIconsAreDark) daySettings else nightSettings

        fun instrumentText(palette: CoPlayPalette) = if (palette.systemBarIconsAreDark) 0xFF0B1425.toInt() else 0xFFF4F7FD.toInt()
        fun instrumentUnit(palette: CoPlayPalette) = if (palette.systemBarIconsAreDark) 0xFF465572.toInt() else 0xFFCFD9E6.toInt()
        fun instrumentSuccess(palette: CoPlayPalette) = if (palette.systemBarIconsAreDark) 0xFF008A52.toInt() else 0xFF28E587.toInt()

        fun dashboard(palette: CoPlayPalette): CoPlayPalette =
            if (palette.systemBarIconsAreDark) dayDashboard else nightDashboard

        fun quickControls(palette: CoPlayPalette): CoPlayPalette {
            val base = dashboard(palette)
            val sheetAlpha = if (base.systemBarIconsAreDark) 182 else 176
            val tileAlpha = 122
            // Tint only the material underneath the labels. The tile is composited over the sheet.
            return base.copy(
                surfaceTop = ColorUtils.setAlphaComponent(base.surfaceTop, sheetAlpha),
                surface = ColorUtils.setAlphaComponent(base.surface, sheetAlpha),
                panelTop = ColorUtils.setAlphaComponent(base.panelTop, tileAlpha),
                panel = ColorUtils.setAlphaComponent(base.panel, tileAlpha),
                secondaryText = ColorUtils.blendARGB(base.secondaryText, base.primaryText, 0.6f),
                accent = if (base.systemBarIconsAreDark) ColorUtils.blendARGB(base.focusRing, base.primaryText, 0.3f) else base.accent,
            )
        }

        fun quickControlsScrim(palette: CoPlayPalette): Int =
            if (palette.systemBarIconsAreDark) 0x38101824 else 0x5406080B
    }

    object Dialog {
        const val maxWidth = 860
        const val viewportFraction = 0.88f
        const val inset = 24
        const val scrim = 0.6f
    }

    /** Typography tokens (sp), calibrated against the concept preview at 1920×1080. */
    object Type {
        const val pageTitle = 28f
        const val headerBrand = 40f
        const val headerClock = 24f
        const val cardTitle = 28f
        const val status = 46f
        const val navDistance = 58f
        const val navRoad = 31f
        const val keyValue = 56f
        const val keyValueLong = 40f
        const val unit = 25f
        const val navUnit = 24f
        const val body = 24f
        const val meta = 18f
        const val chip = 17f
        const val action = 28f
        const val actionSecondary = 26f
        const val actionCompact = 20f
        const val infoRowTitle = 22f
        const val infoRowValue = 22f
        const val navDestination = 22f
        const val tripValue = 26f
        const val tripCaption = 22f
        const val mediaTitle = 30f
        const val mediaArtist = 24f
        const val mediaAlbum = 21f
        const val vehicleTitle = 30f
        const val vehicleStatus = 44f
        const val vehicleLabel = 24f
        const val vehicleNote = 26f
        const val tireValue = 34f
        const val tireValueMinimum = 16
        const val gearBadge = 27f
        const val heroTransport = 27f
    }

    /** Spacing tokens (dp). */
    object Space {
        const val pageH = 38
        const val pageV = 16
        const val pageBottom = 26
        const val cardPaddingH = 38
        const val cardPaddingV = 24
        const val cardPaddingCompact = 20
        const val tilePaddingH = 16
        const val tilePaddingV = 12
        const val vehicleTileInset = 22
        const val gap = 28
        const val gapSmall = 16
        const val gapTiny = 10
        const val gapHairline = 6
        const val sectionGap = 20
    }

    /** Corner radius tokens (dp). */
    object Radius {
        const val card = 28
        const val tile = 20
        const val control = 28
        const val inner = 16
        const val chip = 999
        const val pill = 999
        const val sheet = 32
    }

    /** Border tokens (dp). */
    object Border {
        const val width = 1
        const val focusWidth = 3
    }

    /** Face insets leave room for the pre-rendered contact shadow within the hit target. */
    object Material {
        const val side = 3
        const val top = 1
        const val bottom = 6
        const val edgeWidthInset = 18
        const val edgeHeight = 18
        const val darkCardEdgeHeight = 52
    }

    /** Icon tokens (dp). */
    object Icon {
        const val inline = 22
        const val control = 26
        const val cardHeader = 28
        const val vehicleTitle = 34
        const val navHero = 72
        const val phone = 32
        const val sheet = 40
    }

    /** Component geometry tokens (dp). */
    object Size {
        const val headerHeight = 88
        const val headerBrandIcon = 54
        const val headerAction = 64
        const val brandBadge = 104
        const val navigationArtHeight = 192
        const val primaryAction = 88
        const val secondaryAction = 72
        const val infoRow = 76
        const val statusDot = 18
        const val accentDot = 12
        const val navRow = 456
        const val vehicleBand = 304
        const val vehicleHeader = 88
        const val navHeroBox = 72
        const val artwork = 124
        const val artworkShort = 104
        const val artworkCompact = 80
        const val mediaButton = 68
        const val mediaPrimaryButton = 84
        const val laneStrip = 56
        const val progress = 14
        const val tireCarWidth = 52
        const val tireDiagramHeight = 96
        const val vehicleShield = 88
        const val vehicleGear = 46
        const val divider = 1
    }

    /** Touch target tokens (dp). Driver-facing targets never go below 64dp. */
    object Touch {
        const val minimum = 64
        const val preferred = 72
        const val gap = 12
    }

    fun dp(context: Context, value: Int): Int = CoPlayUiTokens.dp(context, value)

    fun dpf(context: Context, value: Float): Float = value * context.resources.displayMetrics.density
}
