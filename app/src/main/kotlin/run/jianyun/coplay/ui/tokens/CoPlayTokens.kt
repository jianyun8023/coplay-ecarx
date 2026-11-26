// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.tokens

import android.content.Context
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette

internal object CoPlayTokens {

    object Color {
        private val dayDashboard = CoPlayPalette.LIGHT.copy(
            backgroundTop = 0xFFE1EAF7.toInt(),
            background = 0xFFE8EFF8.toInt(),
            accent = 0xFF0069ED.toInt(),
            accentEnd = 0xFF0073F0.toInt(),
        )

        private val daySettings = dayDashboard.copy(
            background = 0xFFF0F5FB.toInt(), surface = 0xFFFFFFFF.toInt(),
            surfaceTop = 0xFFF7FAFE.toInt(), panel = 0xFFE8F0F9.toInt(),
            panelTop = 0xFFF7FAFE.toInt(), border = 0xFFD3E0EE.toInt(),
            primaryText = 0xFF14263B.toInt(), secondaryText = 0xFF536A82.toInt(),
        )

        fun settings(palette: CoPlayPalette): CoPlayPalette =
            if (palette.systemBarIconsAreDark) daySettings else CoPlayPalette.DARK

        fun instrumentText(palette: CoPlayPalette) = if (palette.systemBarIconsAreDark) 0xFF0B1425.toInt() else palette.primaryText
        fun instrumentUnit(palette: CoPlayPalette) = if (palette.systemBarIconsAreDark) 0xFF465572.toInt() else palette.secondaryText
        fun instrumentSuccess(palette: CoPlayPalette) = if (palette.systemBarIconsAreDark) 0xFF008A52.toInt() else palette.success

        fun dashboard(palette: CoPlayPalette): CoPlayPalette =
            if (palette.systemBarIconsAreDark) dayDashboard else CoPlayPalette.DARK

        fun quickControls(palette: CoPlayPalette): CoPlayPalette {
            val base = dashboard(palette)
            val light = base.systemBarIconsAreDark
            val sheetAlpha = if (light) 182 else 236
            val tileAlpha = 122
            return base.copy(
                surfaceTop = ColorUtils.setAlphaComponent(base.surfaceTop, sheetAlpha),
                surface = ColorUtils.setAlphaComponent(base.surface, sheetAlpha),
                panelTop = ColorUtils.setAlphaComponent(base.panelTop, tileAlpha),
                panel = ColorUtils.setAlphaComponent(base.panel, tileAlpha),
                secondaryText = if (light) ColorUtils.blendARGB(base.secondaryText, base.primaryText, 0.6f) else base.secondaryText,
                accent = if (light) ColorUtils.blendARGB(base.focusRing, base.primaryText, 0.3f) else base.accent,
            )
        }

        fun quickControlsScrim(palette: CoPlayPalette): Int =
            if (palette.systemBarIconsAreDark) 0x38101824 else 0x5406080B
    }

    object DarkMaterial {
        const val primaryTop = 0xFFD0B187.toInt()
        const val secondaryTop = 0xFF35363A.toInt()
        const val insetBorderAlpha = 0x66
        const val cardRadius = 23
        const val tileRadius = 19
        const val controlRadius = 20
    }

    object HomeDesign {
        const val width = 1920
        const val height = 953
        const val header = 91
        const val stageTop = 31
        const val start = 41
        const val end = 37
        const val columnGap = 25
        const val rowGap = 23
        const val connectionWidth = 714
        const val navigationWidth = 513
        const val topRowHeight = 443
        const val vehicleHeight = 322
        const val stageHeight = topRowHeight + rowGap + vehicleHeight
        const val connectionStart = 41
        const val connectionEnd = 32
        const val connectionTop = 39
        const val connectionBottom = 15
        const val connectionIntroTop = 10
        const val connectionBadge = 116
        const val connectionSummary = 23f
        const val connectionHint = 21f
        const val connectionPrimary = 81
        const val connectionSecondary = 74
        const val connectionDetails = 80
        const val connectionDetailsGap = 34
        const val connectionActionsGap = 24
        const val connectionSecondaryGap = 21
        const val navigationTextureWidth = 303
        const val navigationTextureHeight = 242
        const val navigationFooterHeight = 54
        const val navigationHeadline = 36f
        const val navigationFooterText = 21f
        const val headerStart = 55
        const val headerFacetWidth = 410
        const val headerBrandIcon = 64
        const val headerBrandGap = 24
        const val headerClock = 31f
        const val headerAction = 25f
    }

    object Dialog {
        const val maxWidth = 860
        const val viewportFraction = 0.88f
        const val inset = 24
        const val scrim = 0.6f
    }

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

    object Radius {
        const val card = 28
        const val tile = 20
        const val control = 28
        const val inner = 16
        const val chip = 999
        const val pill = 999
        const val sheet = 32
    }

    object Border {
        const val width = 1
        const val focusWidth = 3
    }

    object Material {
        const val side = 3
        const val top = 1
        const val bottom = 6
        const val edgeWidthInset = 18
        const val edgeHeight = 18
    }

    object Icon {
        const val inline = 22
        const val control = 26
        const val cardHeader = 28
        const val vehicleTitle = 34
        const val navHero = 72
        const val phone = 32
        const val sheet = 40
    }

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

    object Touch {
        const val minimum = 64
        const val preferred = 72
        const val gap = 12
    }

    fun dp(context: Context, value: Int): Int = CoPlayUiTokens.dp(context, value)

    fun dpf(context: Context, value: Float): Float = value * context.resources.displayMetrics.density
}
