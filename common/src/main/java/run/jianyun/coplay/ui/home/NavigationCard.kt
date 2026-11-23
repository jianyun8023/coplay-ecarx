// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.DateFormat
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.GlanceText
import run.jianyun.coplay.NavigationWidgetUpdater
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.host.R
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.components.LaneGuidanceStripView
import java.util.Date

/**
 * Right-hand Home card for live CarPlay turn-by-turn guidance.
 *
 * Previously inflated from `layout/home_navigation_card.xml` into a `MaterialCardView`; the nested
 * MaterialCardView/ConstraintLayout combination made the API 28 solver recurse, so the whole card
 * is now composed from plain `LinearLayout`/`FrameLayout` views through [HomeKit]. The one-off
 * `HomeNavigationCardBinding` is gone but every view keeps the id the XML declared
 * (`navCardSurface`, `navHeaderTitle`, `navLaneStrip`, ...) so existing UI tests still resolve
 * the same nodes.
 *
 * Regions, top to bottom:
 * 1. header - 22dp navigation glyph, 23sp title, capsule status pill with status dot;
 * 2. hero stage - 62dp accent-soft maneuver square, 43sp tabular distance + 20sp unit, road name,
 *    lane guidance strip (only when 0x5204 delivered lanes);
 * 3. trip details - destination line plus a three-column ETA / distance / remaining trip computer;
 * 4. footer hint - "tap to return to CarPlay Maps" bar when connected without trip metrics.
 *
 * State semantics (idle / connected-without-route / guiding) are unchanged from the XML version.
 */
internal class NavigationCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolvePaletteFromContext(context)
    private var onReturnToCarPlay: () -> Unit = {}
    private var currentlyConnected = false
    private var compactMode = false
    private val largeText = resources.configuration.fontScale >= 1.25f

    private val card: LinearLayout
    private val headerIcon: ImageView
    private val headerTitle: TextView
    private val statusPill: LinearLayout
    private val statusDot: View
    private val statusText: TextView
    private val heroStage: LinearLayout
    private val mapArt: ImageView
    private val arrowBox: FrameLayout
    private val arrowIcon: ImageView
    private val primaryReading: InlineMetricReadingLayout
    private val primaryText: TextView
    private val primaryUnit: TextView
    private val secondaryText: TextView
    private val laneStage: LinearLayout
    private val laneStrip: LaneGuidanceStripView
    private val tripDetails: LinearLayout
    private val destinationText: TextView
    private val metricsBar: LinearLayout
    private val etaValue: TextView
    private val distanceValue: TextView
    private val timeValue: TextView
    private val footerHintBar: LinearLayout
    private val footerHintIcon: ImageView
    private val footerHintText: TextView

    private val metricCaptions = mutableListOf<TextView>()
    private val metricDividers = mutableListOf<View>()

    constructor(
        context: Context,
        palette: CoPlayPalette,
        compact: Boolean = false,
        onReturnToCarPlay: () -> Unit,
    ) : this(context) {
        configure(palette, compact, onReturnToCarPlay)
    }

    init {
        id = R.id.navCardSurface
        clipToPadding = false
        setOnClickListener { if (currentlyConnected) onReturnToCarPlay() }

        card = HomeKit.card(context, palette)
        addView(
            card,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        // 1. Header: glyph + title + status pill.
        val header = HomeKit.row(context)
        headerIcon = HomeKit.icon(context, R.drawable.ic_cp_nav_turn, HEADER_ICON_DP, palette.accent)
        header.addView(headerIcon)
        headerTitle = HomeKit.label(
            context,
            context.getString(R.string.home_nav_title),
            HEADER_TITLE_SP,
            palette.primaryText,
            medium = true,
        ).apply {
            typeface = Typeface.DEFAULT_BOLD
            id = R.id.navHeaderTitle
            ViewCompat.setAccessibilityHeading(this, true)
        }
        header.addView(
            headerTitle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            },
        )
        statusPill = HomeKit.chip(
            context,
            context.getString(R.string.home_glance_idle_badge),
            palette.secondaryText,
            palette.button,
            dotColor = palette.secondaryText,
        ).apply { id = R.id.navStatusBadge }
        statusDot = statusPill.getChildAt(0).apply { id = R.id.navStatusDot }
        statusText = (statusPill.getChildAt(statusPill.childCount - 1) as TextView).apply {
            id = R.id.navStatusBadgeText
        }
        header.addView(statusPill)
        card.addView(
            header,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // 2. Hero stage: vertically centred maneuver + distance + road + lanes.
        heroStage = HomeKit.row(context).apply {
            id = R.id.navHeroStage
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        card.addView(
            heroStage,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { topMargin = dp(12) },
        )

        // Kit: the manoeuvre is a bare glyph with a soft glow, not a filled tile.
        arrowBox = FrameLayout(context).apply {
            id = R.id.navArrowBox
            background = null
        }
        arrowIcon = HomeKit.icon(context, R.drawable.ic_dp_navigation, HERO_ICON_DP, palette.accent).apply {
            id = R.id.navArrowIcon
            scaleType = ImageView.ScaleType.FIT_CENTER
            // HomeKit.icon() returns a LinearLayout child spec; the box is a FrameLayout.
            layoutParams = FrameLayout.LayoutParams(dp(HERO_ICON_DP), dp(HERO_ICON_DP), Gravity.CENTER)
        }
        arrowBox.addView(arrowIcon)

        primaryText = HomeKit.value(context, "", HERO_VALUE_SP, palette.primaryText).apply {
            id = R.id.navPrimaryText
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, CoPlayTokens.Type.navDistance)
        }
        primaryUnit = HomeKit.label(context, "", HERO_UNIT_SP, palette.secondaryText).apply {
            id = R.id.navPrimaryUnit
            visibility = View.GONE
        }
        primaryReading = InlineMetricReadingLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = true
            addView(
                primaryText,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            addView(
                primaryUnit,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8)
                },
            )
        }
        val heroRow = HomeKit.row(context).apply { isBaselineAligned = false }
        heroRow.addView(
            arrowBox,
            LinearLayout.LayoutParams(dp(HERO_BOX_DP), dp(HERO_BOX_DP)).apply { marginEnd = dp(16) },
        )
        heroRow.addView(primaryReading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val guidance = HomeKit.column(context)
        heroStage.addView(guidance, LinearLayout.LayoutParams(0, -2, 64f))
        mapArt = ImageView(context).apply {
            id = R.id.navMapArt
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            maxHeight = dp(CoPlayTokens.Size.navigationArtHeight)
        }
        heroStage.addView(mapArt, LinearLayout.LayoutParams(0, -1, 36f))
        guidance.addView(
            heroRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        secondaryText = HomeKit.label(
            context,
            "",
            if (largeText) CoPlayTokens.Type.body else HERO_DETAIL_SP,
            palette.primaryText,
            medium = true,
            maxLines = 2,
        ).apply {
            id = R.id.navSecondaryText
            typeface = Typeface.DEFAULT_BOLD
        }
        guidance.addView(
            secondaryText,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(CoPlayTokens.Space.gapHairline)
            },
        )

        laneStrip = LaneGuidanceStripView(context).apply {
            id = R.id.navLaneStrip
            visibility = View.GONE
        }
        laneStage = HomeKit.tile(
            context,
            palette,
            radiusDp = TRIP_TILE_RADIUS_DP,
            paddingH = 0,
            paddingV = 0,
        ).apply {
            visibility = View.GONE
            addView(
                laneStrip,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(if (largeText) CoPlayTokens.Icon.sheet else LANE_STRIP_HEIGHT_DP),
                ),
            )
        }
        guidance.addView(
            laneStage,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(if (largeText) CoPlayTokens.Icon.sheet else LANE_STRIP_HEIGHT_DP),
            ).apply { topMargin = dp(CoPlayTokens.Space.gapHairline) },
        )

        // 3. Trip details: destination line + three equal trip-computer columns.
        tripDetails = HomeKit.column(context).apply { id = R.id.navTripDetails }
        card.addView(
            tripDetails,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(CoPlayTokens.Space.gapHairline)
            },
        )

        destinationText = HomeKit.label(context, "", if (largeText) CoPlayTokens.Type.meta else DESTINATION_SP, palette.secondaryText).apply {
            id = R.id.navDestinationText
            visibility = View.GONE
        }
        tripDetails.addView(
            destinationText,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (largeText) CoPlayTokens.Space.gapHairline else CoPlayTokens.Space.gapTiny)
            },
        )

        fun tripValue(valueId: Int): TextView = HomeKit.label(
            context,
            TRIP_EMPTY,
            if (largeText) CoPlayTokens.Type.meta else TRIP_VALUE_SP,
            palette.primaryText,
            medium = true,
        ).apply {
            id = valueId
            fontFeatureSettings = "tnum"
        }

        fun tripCaption(resId: Int): TextView = HomeKit.label(
            context,
            context.getString(resId),
            if (largeText) CoPlayTokens.Type.chip else TRIP_CAPTION_SP,
            palette.secondaryText,
        ).apply { metricCaptions += this }

        fun tripColumn(value: TextView, caption: TextView): LinearLayout = HomeKit.column(context).apply {
            addView(
                value,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            addView(
                caption,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2)
                },
            )
        }

        fun tripDivider(): View = View(context).apply {
            setBackgroundColor(palette.divider)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            metricDividers += this
        }

        etaValue = tripValue(R.id.navEtaValue)
        distanceValue = tripValue(R.id.navDistanceValue)
        timeValue = tripValue(R.id.navTimeValue)
        val tripRow = HomeKit.row(context).apply { isBaselineAligned = false }
        tripRow.addView(
            tripColumn(etaValue, tripCaption(R.string.home_nav_metric_eta)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) },
        )
        tripRow.addView(
            tripDivider(),
            LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(TRIP_DIVIDER_HEIGHT_DP)).apply { marginEnd = dp(12) },
        )
        tripRow.addView(
            tripColumn(distanceValue, tripCaption(R.string.home_nav_metric_distance)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) },
        )
        tripRow.addView(
            tripDivider(),
            LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(TRIP_DIVIDER_HEIGHT_DP)).apply { marginEnd = dp(12) },
        )
        tripRow.addView(
            tripColumn(timeValue, tripCaption(R.string.home_nav_metric_time)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        metricsBar = HomeKit.column(context).apply {
            id = R.id.navMetricsBar
            visibility = View.GONE
            addView(
                tripRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        tripDetails.addView(
            metricsBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // 4. Footer hint: accent bar, only when connected without trip metrics.
        footerHintText = HomeKit.label(context, "", FOOTER_SP, palette.accent).apply {
            id = R.id.navFooterHintText
        }
        footerHintIcon = HomeKit.icon(context, R.drawable.ic_cp_chevron_right, FOOTER_ICON_DP, palette.accent).apply {
            id = R.id.navFooterHintIcon
            layoutParams = LinearLayout.LayoutParams(dp(FOOTER_ICON_DP), dp(FOOTER_ICON_DP)).apply {
                marginStart = dp(8)
            }
        }
        footerHintBar = HomeKit.row(context).apply {
            id = R.id.navFooterHintBar
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
            addView(footerHintText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(footerHintIcon)
        }
        card.addView(
            footerHintBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            },
        )

        applyPaletteStyles()
        applyLayoutMetrics()
        bind(CarPlayGlance.snapshot(), CarPlayGlance.currentLanes())
    }

    /** Re-themes the card for [palette] and re-applies the compact rhythm of the current screen. */
    fun configure(
        palette: CoPlayPalette,
        compact: Boolean = false,
        onReturnToCarPlay: () -> Unit,
    ) {
        this.palette = palette
        this.compactMode = compact
        this.onReturnToCarPlay = onReturnToCarPlay
        applyPaletteStyles()
        applyLayoutMetrics()
        bind(CarPlayGlance.snapshot(), CarPlayGlance.currentLanes())
    }

    fun bindLanes(lanes: List<LaneGuidanceLane>) {
        val snapshot = CarPlayGlance.snapshot()
        val guiding = snapshot.connected && snapshot.maneuverType != null
        applyLanes(if (guiding) lanes else emptyList())
    }

    fun bind(
        snapshot: CarPlayGlance.Snapshot,
        lanes: List<LaneGuidanceLane> = CarPlayGlance.currentLanes(),
    ) {
        currentlyConnected = snapshot.connected
        isClickable = snapshot.connected
        isFocusable = snapshot.connected

        val maneuver = snapshot.maneuverType
        val guiding = snapshot.connected && maneuver != null
        mapArt.visibility = if (guiding && !compactMode && !largeText) VISIBLE else GONE

        // Status pill: guiding -> success, connected -> accent, idle -> muted on button fill.
        val badgeColor = when {
            guiding -> palette.success
            snapshot.connected -> palette.accent
            else -> palette.secondaryText
        }
        val badgeFill = when {
            guiding -> palette.successSoft
            snapshot.connected -> palette.accentSoft
            else -> palette.button
        }
        (statusDot.background as? GradientDrawable)?.setColor(badgeColor)
        statusText.text = context.getString(
            when {
                guiding -> R.string.home_nav_guiding_badge
                snapshot.connected -> R.string.home_glance_live_badge
                else -> R.string.home_glance_idle_badge
            },
        )
        statusText.setTextColor(badgeColor)
        statusPill.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = badgeFill,
            stroke = null,
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )

        when {
            !snapshot.connected -> {
                arrowIcon.imageTintList = ColorStateList.valueOf(palette.secondaryText)
                arrowIcon.setImageResource(R.drawable.ic_dp_navigation)
                setHeadline(context.getString(R.string.home_glance_idle_headline))
                setDetail(context.getString(R.string.home_glance_idle_detail), palette.secondaryText)
                primaryUnit.visibility = View.GONE
                destinationText.visibility = View.GONE
                applyLanes(emptyList())
                metricsBar.visibility = View.GONE
                footerHintBar.visibility = View.GONE
            }
            maneuver == null -> {
                arrowIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                arrowIcon.setImageResource(R.drawable.ic_dp_navigation)
                setHeadline(context.getString(R.string.home_glance_no_route_headline))
                setDetail(context.getString(R.string.widget_no_route), palette.secondaryText)
                primaryUnit.visibility = View.GONE
                destinationText.visibility = View.GONE
                applyLanes(emptyList())
                metricsBar.visibility = View.GONE
                showFooterHint()
            }
            else -> {
                arrowIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                arrowIcon.setImageResource(NavigationWidgetUpdater.arrow(maneuver, snapshot.drivingSide))

                val distanceRaw = GlanceText.distance(context, snapshot.distanceMeters.toLong())
                val (number, unit) = splitMetricNumberAndUnit(distanceRaw)
                primaryText.text = number
                primaryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, CoPlayTokens.Type.navDistance)
                primaryText.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                primaryText.fontFeatureSettings = "tnum"
                primaryText.setTextColor(palette.primaryText)
                if (unit != null) {
                    primaryUnit.text = unit
                    primaryUnit.visibility = View.VISIBLE
                } else {
                    primaryUnit.visibility = View.GONE
                }

                setDetail(snapshot.road.ifBlank { context.getString(R.string.home_glance_no_route_headline) }, palette.primaryText)

                val destination = snapshot.destination.trim()
                if (destination.isNotEmpty() && !destination.equals(snapshot.road.trim(), ignoreCase = true)) {
                    destinationText.text = context.getString(R.string.home_nav_destination_prefix, destination)
                    destinationText.visibility = View.VISIBLE
                } else {
                    destinationText.visibility = View.GONE
                }
                applyLanes(lanes)

                val hasTripMetrics = snapshot.arrivalEpochSeconds != null ||
                    snapshot.remainingMeters != null || snapshot.remainingSeconds != null
                if (hasTripMetrics) {
                    etaValue.text = snapshot.arrivalEpochSeconds?.let {
                        DateFormat.getTimeFormat(context).format(Date(it * 1000))
                    } ?: TRIP_EMPTY
                    distanceValue.text = snapshot.remainingMeters?.let { GlanceText.distance(context, it) } ?: TRIP_EMPTY
                    timeValue.text = snapshot.remainingSeconds?.let { GlanceText.duration(context, it) } ?: TRIP_EMPTY
                    metricsBar.visibility = View.VISIBLE
                    footerHintBar.visibility = View.GONE
                } else {
                    metricsBar.visibility = View.GONE
                    showFooterHint()
                }
            }
        }

        updateContentDescription()
    }

    private fun applyPaletteStyles() {
        card.background = CoPlayArtwork.cardSurface(context, palette)
        mapArt.setImageResource(if (palette.systemBarIconsAreDark) R.drawable.art_home_map_light else R.drawable.art_home_map_dark)
        val horizontal = dp(CoPlayTokens.Space.cardPaddingV)
        val vertical = dp(if (largeText) CoPlayTokens.Space.gapHairline else CoPlayTokens.Space.gapSmall)
        card.setPadding(horizontal, vertical, horizontal, vertical)
        CoPlayArtwork.clipToOutline(card)
        headerIcon.imageTintList = ColorStateList.valueOf(palette.accent)
        headerTitle.setTextColor(palette.primaryText)
        primaryText.setTextColor(palette.primaryText)
        primaryUnit.setTextColor(palette.secondaryText)
        secondaryText.setTextColor(palette.primaryText)
        destinationText.setTextColor(palette.secondaryText)
        laneStage.background = null
        laneStrip.applyPalette(palette)
        metricsBar.background = null
        etaValue.setTextColor(palette.primaryText)
        distanceValue.setTextColor(palette.primaryText)
        timeValue.setTextColor(palette.primaryText)
        for (caption in metricCaptions) caption.setTextColor(palette.secondaryText)
        for (divider in metricDividers) divider.setBackgroundColor(palette.divider)
        footerHintBar.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            palette.accentSoft,
            stroke = null,
            radiusDp = FOOTER_RADIUS_DP,
        )
        footerHintText.setTextColor(palette.accent)
        footerHintIcon.imageTintList = ColorStateList.valueOf(palette.accent)
        HomeKit.applyFocus(this, palette, CoPlayUiTokens.HOME_HERO_RADIUS_DP)
    }

    private fun applyLayoutMetrics() {
        (heroStage.layoutParams as LinearLayout.LayoutParams).topMargin = dp(if (largeText || compactMode) CoPlayTokens.Space.gapHairline else CoPlayTokens.Space.gapTiny)
        heroStage.requestLayout()
    }

    /** Idle / no-route headline reuses the hero reading slot at section-title scale. */
    private fun setHeadline(text: CharSequence) {
        primaryText.text = text
        primaryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HEADLINE_SP)
        primaryText.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        primaryText.fontFeatureSettings = null
        primaryText.setTextColor(palette.primaryText)
    }

    private fun setDetail(text: CharSequence, color: Int) {
        secondaryText.text = text
        secondaryText.setTextColor(color)
        secondaryText.visibility = View.VISIBLE
    }

    private fun applyLanes(lanes: List<LaneGuidanceLane>) {
        laneStrip.bind(lanes)
        laneStage.visibility = laneStrip.visibility
    }

    private fun showFooterHint() {
        footerHintBar.visibility = View.VISIBLE
        footerHintIcon.imageTintList = ColorStateList.valueOf(palette.accent)
        footerHintText.text = context.getString(R.string.home_nav_footer_connected)
        footerHintText.setTextColor(palette.accent)
    }

    /** One spoken summary for the whole tappable card; decorative glyphs stay out of the a11y tree. */
    private fun updateContentDescription() {
        val unit = primaryUnit.text?.toString()?.trim().orEmpty()
        val reading = listOfNotNull(
            primaryText.text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            unit.takeIf { primaryUnit.visibility == View.VISIBLE && unit.isNotEmpty() },
        ).joinToString(" ")
        val detail = secondaryText.text?.toString()?.trim().orEmpty()
        contentDescription = listOf(statusText.text.toString().trim(), reading, detail)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .takeIf { it.isNotEmpty() }
    }

    private fun dp(value: Int): Int = HomeKit.dp(context, value)

    private companion object {
        val HEADER_ICON_DP = CoPlayTokens.Icon.control
        val HEADER_TITLE_SP = CoPlayTokens.Type.cardTitle
        val HERO_BOX_DP = CoPlayTokens.Size.navHeroBox
        val HERO_ICON_DP = CoPlayTokens.Icon.navHero
        val HERO_VALUE_SP = CoPlayTokens.Type.navDistance
        val HERO_UNIT_SP = CoPlayTokens.Type.navUnit
        val HERO_DETAIL_SP = CoPlayTokens.Type.navRoad
        val HEADLINE_SP = CoPlayTokens.Type.status
        val LANE_STRIP_HEIGHT_DP = CoPlayTokens.Size.laneStrip
        val DESTINATION_SP = CoPlayTokens.Type.navDestination
        val TRIP_TILE_RADIUS_DP = CoPlayTokens.Radius.inner
        val TRIP_VALUE_SP = CoPlayTokens.Type.tripValue
        val TRIP_CAPTION_SP = CoPlayTokens.Type.tripCaption
        val TRIP_DIVIDER_HEIGHT_DP = 32
        const val TRIP_EMPTY = "--"
        const val FOOTER_RADIUS_DP = 14
        const val FOOTER_ICON_DP = 20
        const val FOOTER_SP = 16f
    }
}
