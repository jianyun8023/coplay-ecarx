// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.tokens

import android.content.Context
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

        private val dayDashboard = CoPlayPalette.LIGHT.copy(accent = 0xFF0069ED.toInt(), accentEnd = 0xFF0073F0.toInt())

        fun dashboard(palette: CoPlayPalette): CoPlayPalette =
            if (palette.systemBarIconsAreDark) dayDashboard else nightDashboard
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
        const val unit = 24f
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
        const val vehicleLabel = 22f
        const val vehicleNote = 24f
        const val quickAction = 24f
        const val gearBadge = 22f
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

    /** Elevation tokens (dp). The kit only lifts the primary connection card. */
    object Elevation {
        const val card = 0f
        const val heroCard = 6f
        const val tile = 2f
        const val control = 0f
    }

    /** Border tokens (dp). */
    object Border {
        const val width = 1
        const val focusWidth = 3
    }

    /** Icon tokens (dp). */
    object Icon {
        const val inline = 22
        const val control = 26
        const val cardHeader = 28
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
        const val quickActionBand = 76
        const val navRow = 408
        const val quickActionItem = 64
        const val vehicleBand = 288
        const val vehicleHeader = 88
        const val navHeroBox = 72
        const val artwork = 124
        const val artworkShort = 104
        const val artworkCompact = 80
        const val mediaButton = 68
        const val mediaPrimaryButton = 84
        const val laneStrip = 56
        const val progress = 14
        const val vehicleProgress = 16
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
