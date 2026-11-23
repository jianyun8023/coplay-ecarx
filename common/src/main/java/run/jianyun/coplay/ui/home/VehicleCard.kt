// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import run.jianyun.coplay.ui.tokens.CoPlayTokens
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.host.R
import run.jianyun.coplay.transport.VehicleGear
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import kotlin.math.roundToInt

private const val ROW_GAP_DP = 12
private const val GRID_TOP_GAP_DP = 6
private val TILE_ICON_DP = CoPlayTokens.Icon.control
private val CARD_ICON_DP = CoPlayTokens.Icon.cardHeader
private val CARD_TITLE_SIZE_SP = CoPlayTokens.Type.cardTitle

// Design kit sections 5 and 7.5: the reading is the loudest element of the tile, the label/unit are
// secondary chrome. One baseline size keeps the four tiles reading as a single grid; long strings
// (odometer, tire range, status words) drop a step so they are never clipped.
private val VALUE_SIZE_SP = CoPlayTokens.Type.keyValue
private val LONG_VALUE_SIZE_SP = CoPlayTokens.Type.keyValueLong
private val UNIT_SIZE_SP = CoPlayTokens.Type.unit
private val STATUS_VALUE_SIZE_SP = CoPlayTokens.Type.body
private val LABEL_SIZE_SP = CoPlayTokens.Type.vehicleLabel
private val DETAIL_SIZE_SP = CoPlayTokens.Type.vehicleNote
private const val GEAR_BADGE_SIZE_SP = CoPlayTokens.Type.gearBadge
private const val GEAR_BADGE_RADIUS_DP = 8
private const val TILE_STRIP_HEIGHT_DP = CoPlayTokens.Size.vehicleProgress

// The strip is a glanceable proportion, not a measured quantity: ECARX exposes no tank capacity,
// range budget or speed limit, so these reference scales only normalize the bar. They are never
// shown as data, and an unavailable reading hides the strip instead of drawing a fake empty one.
private const val FUEL_REFERENCE_LITERS = 60f
private const val RANGE_REFERENCE_KM = 600f
private const val SPEED_REFERENCE_KMH = 160f

/**
 * Home "vehicle basics" card: the driver's four configured metrics as a 2×2 tile grid, or a single
 * row of four when the stage is short and wide.
 *
 * Rewritten from `home_vehicle_card.xml` + `home_vehicle_tile.xml` + ViewBinding into plain Kotlin
 * composition (LinearLayout only) so the API 28 ConstraintLayout solver is never involved and the
 * unit tests can stay on the target SDK. Visuals follow the CoPlay design kit v1.0.0 (sections 3, 4,
 * 6, 7.5): `HomeKit.card` surface, `HomeKit.tile` metric panels, tabular key readings, semantic tone
 * colors, and the kit's "no data means -- / waiting for vehicle signal, never 0" rule.
 *
 * Every node the old layout exposed keeps its id from `res/values/ids.xml` (`vehicleCardSurface`,
 * `vehicleCardTitle`, `vehicleCustomizeChip`, `vehicleGrid`, `vehicleFirstRow`, `vehicleSecondRow`
 * and the per-tile `tile*` ids), so viewers, tests and accessibility keep resolving the same nodes.
 */
internal class VehicleCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolvePaletteFromContext(context)
    private var compactMode = false
    private var singleRowMode = false
    private var onCustomize: () -> Unit = {}
    private var onMetricClick: (HomeVehicleMetric) -> Unit = { onCustomize() }

    /** The kit card surface. One level down so `vehicleCardSurface` survives the host's own id. */
    private val surface: LinearLayout
    private val titleView: TextView
    private val customizeChipLabel: TextView
    private val customizeChipChevron: ImageView
    private val customizeChip: LinearLayout
    private val grid: LinearLayout
    private val firstRow: LinearLayout
    private val secondRow: LinearLayout
    private val tiles: List<VehicleMetricCard>
    private val boundMetrics = MutableList(HomeVehicleMetric.SLOT_COUNT) { HomeVehicleMetric.DEFAULTS[it] }

    constructor(
        context: Context,
        palette: CoPlayPalette,
        compact: Boolean = false,
        onCustomize: () -> Unit,
        onMetricClick: (HomeVehicleMetric) -> Unit = { onCustomize() },
    ) : this(wrapHomeMaterialContext(context, palette)) {
        configure(palette, compact, onCustomize, onMetricClick)
    }

    init {
        orientation = VERTICAL

        // ---- Card surface (kit 7.1: 24dp card, opaque gradient, hairline rim) ----
        surface = HomeKit.card(context, palette).apply { id = R.id.vehicleCardSurface }
        addView(
            surface,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        // ---- Header: car glyph, section title, "Customize ›" pill ----
        titleView = HomeKit.label(
            context,
            context.getString(R.string.home_vehicle_title),
            CARD_TITLE_SIZE_SP,
            palette.primaryText,
            medium = true,
        ).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            id = R.id.vehicleCardTitle
            isAccessibilityHeading = true
        }
        customizeChipLabel = HomeKit.label(
            context,
            context.getString(R.string.home_vehicle_customize),
            LABEL_SIZE_SP,
            palette.primaryText,
            medium = true,
        )
        customizeChipChevron = HomeKit.icon(context, R.drawable.ic_cp_chevron_right, 18, palette.subtle)
        customizeChip = LinearLayout(context).apply {
            id = R.id.vehicleCustomizeChip
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPaddingRelative(dp(16), 0, dp(12), 0)
            minimumWidth = dp(CoPlayUiTokens.HIT_TARGET_DP)
            minimumHeight = dp(CoPlayUiTokens.HIT_TARGET_DP)
            isClickable = true
            isFocusable = true
            addView(customizeChipLabel)
            addView(
                customizeChipChevron,
                LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(4) },
            )
            setOnClickListener { onCustomize() }
        }
        // Taps land on the label, not the chip: forward them so both the driver and tests work.
        customizeChipLabel.setOnClickListener { customizeChip.performClick() }
        val headerRow = HomeKit.row(context).apply {
            addView(HomeKit.icon(context, R.drawable.ic_cp_car_home, CARD_ICON_DP, palette.accent))
            addView(
                titleView,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) },
            )
            addView(customizeChip)
        }
        surface.addView(
            headerRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // ---- 2×2 tile grid: two weighted rows of two weighted tiles ----
        grid = HomeKit.column(context).apply {
            id = R.id.vehicleGrid
            isBaselineAligned = false
        }
        firstRow = HomeKit.row(context).apply {
            id = R.id.vehicleFirstRow
            isBaselineAligned = false
        }
        secondRow = HomeKit.row(context).apply {
            id = R.id.vehicleSecondRow
            isBaselineAligned = false
        }
        surface.addView(
            grid,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                topMargin = dp(GRID_TOP_GAP_DP)
            },
        )
        grid.addView(
            firstRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        grid.addView(
            secondRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(ROW_GAP_DP)
            },
        )

        tiles = List(HomeVehicleMetric.SLOT_COUNT) { VehicleMetricCard(context, palette) }
        val tileIds = intArrayOf(R.id.vehicleTile0, R.id.vehicleTile1, R.id.vehicleTile2, R.id.vehicleTile3)
        tiles.forEachIndexed { index, tile ->
            tile.root.id = tileIds[index]
            val row = if (index < 2) firstRow else secondRow
            row.addView(
                tile.root,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (index % 2 == 0) marginEnd = dp(ROW_GAP_DP)
                },
            )
            tile.root.setOnClickListener { onMetricClick(boundMetrics[index]) }
        }

        styleCard()
        applyLayoutMode()
    }

    /**
     * Re-themes the card and restores the geometry for [compact]. Replaces whatever callbacks the
     * previous render wired, so a themed re-render never keeps a stale click target.
     */
    fun configure(
        palette: CoPlayPalette,
        compact: Boolean = false,
        onCustomize: () -> Unit,
        onMetricClick: (HomeVehicleMetric) -> Unit = { onCustomize() },
    ) {
        this.palette = palette
        this.compactMode = compact
        this.onCustomize = onCustomize
        this.onMetricClick = onMetricClick
        styleCard()
        applyLayoutMode()
    }

    /** Swaps between the 2×2 grid and a single row of four tiles (short, wide stages). */
    fun useSingleRow(singleRow: Boolean) {
        if (singleRowMode == singleRow) return
        singleRowMode = singleRow
        applyLayoutMode()
    }

    fun bind(
        selectedMetrics: List<HomeVehicleMetric>,
        snapshot: HomeVehicleTelemetry.Snapshot,
        nightNow: Boolean,
    ) {
        val normalized = HomeVehicleMetric.normalize(selectedMetrics)
        normalized.forEachIndexed { index, metric ->
            val tile = tiles.getOrNull(index) ?: return@forEachIndexed
            boundMetrics[index] = metric
            val display = HomeVehicleTelemetry.formatTile(context, metric, snapshot, nightNow)
            val tone = display.tone

            tile.icon.setImageResource(metricIconRes(metric, nightNow))
            tile.icon.imageTintList = ColorStateList.valueOf(
                if (tone == HomeVehicleTelemetry.Tone.NEUTRAL) palette.accent else toneColor(tone),
            )
            tile.label.text = context.getString(metric.labelRes)
            tile.confirmationIcon.visibility = if (metric == HomeVehicleMetric.DOORS && tone == HomeVehicleTelemetry.Tone.SUCCESS) View.VISIBLE else View.GONE

            // Design 9: the detail line explains missing or abnormal data, so it stays visible for
            // unknown readings, warnings, and the two status-only metrics.
            val showDetail = !display.available || tone == HomeVehicleTelemetry.Tone.WARNING ||
                tone == HomeVehicleTelemetry.Tone.DANGER || metric == HomeVehicleMetric.DOORS ||
                metric == HomeVehicleMetric.LOCATION_SOURCE
            tile.detail.text = display.detail
            tile.detail.visibility = if (showDetail && display.detail.isNotBlank()) View.VISIBLE else View.GONE
            tile.detail.setTextColor(
                if (tone == HomeVehicleTelemetry.Tone.WARNING || tone == HomeVehicleTelemetry.Tone.DANGER) {
                    toneColor(tone)
                } else {
                    palette.subtle
                },
            )

            val (number, unit) = if (metric == HomeVehicleMetric.SPEED_GEAR) {
                (snapshot.speedKmh?.roundToInt()?.toString() ?: "--") to "km/h"
            } else {
                splitMetricNumberAndUnit(display.value)
            }
            // Numbers take the kit's 43sp key-value size; status words ("夜間模式", "全關") and long
            // readings step down so a narrow tile never squeezes the line box.
            val hasDigits = number.any { it.isDigit() }
            tile.value.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                when {
                    metric == HomeVehicleMetric.DOORS && tone == HomeVehicleTelemetry.Tone.SUCCESS && number.length <= 5 -> LONG_VALUE_SIZE_SP
                    !hasDigits -> STATUS_VALUE_SIZE_SP
                    number.length > 4 -> LONG_VALUE_SIZE_SP
                    else -> VALUE_SIZE_SP
                },
            )
            tile.value.setTextColor(if (metric == HomeVehicleMetric.DOORS) toneColor(tone) else palette.primaryText)
            tile.value.text = number
            tile.unit.text = unit
            tile.unit.visibility = if (unit == null) View.GONE else View.VISIBLE

            val gear = if (metric == HomeVehicleMetric.SPEED_GEAR) gearLetter(snapshot.gear) else null
            if (gear != null) {
                tile.gearBadge.text = gear
                tile.gearBadge.visibility = View.VISIBLE
            } else {
                tile.gearBadge.visibility = View.GONE
            }

            val fraction = progressFraction(metric, snapshot)
            if (fraction != null) {
                tile.strip.fillColor = if (metric == HomeVehicleMetric.FUEL_LEVEL && tone != HomeVehicleTelemetry.Tone.WARNING && tone != HomeVehicleTelemetry.Tone.DANGER) palette.success else stripColor(tone)
                tile.strip.trackColor = palette.trackOff
                tile.strip.setFraction(fraction)
                tile.strip.visibility = View.VISIBLE
            } else {
                tile.strip.visibility = View.GONE
            }

            tile.root.contentDescription = buildString {
                append(context.getString(metric.labelRes))
                append(' ')
                append(display.value)
                if (display.detail.isNotEmpty()) {
                    append('，')
                    append(display.detail)
                }
            }
        }
        if (singleRowMode) updateColumnWeights()
    }

    /** Card fill, chip chrome and tile chrome; safe to call on every palette/compact change. */
    private fun styleCard() {
        surface.background = CoPlayArtwork.cardSurface(context, palette)
        val padH = dp(if (compactMode) 16 else 20)
        val padV = dp(if (compactMode || resources.configuration.fontScale >= 1.25f) CoPlayTokens.Space.gapTiny else CoPlayTokens.Space.gapSmall)
        surface.setPaddingRelative(padH, padV, padH, padV)

        titleView.setTextColor(palette.primaryText)
        customizeChipLabel.setTextColor(palette.primaryText)
        customizeChipChevron.imageTintList = ColorStateList.valueOf(palette.subtle)
        customizeChip.background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            CoPlaySurfaceViews.surfaceDrawable(context, palette.button, palette.border, CoPlayUiTokens.PILL_RADIUS_DP),
            // Ripple masks read the alpha channel only; the palette's opaque text colour keeps the
            // full-strength ripple without a hardcoded white.
            CoPlaySurfaceViews.surfaceDrawable(context, palette.primaryText, null, CoPlayUiTokens.PILL_RADIUS_DP),
        )
        customizeChip.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayUiTokens.PILL_RADIUS_DP)

        tiles.forEach(::styleTile)
    }

    private fun styleTile(tile: VehicleMetricCard) {
        val radiusDp = CoPlayTokens.Radius.tile
        tile.root.background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            CoPlaySurfaceViews.panelTileDrawable(context, palette, radiusDp),
            CoPlaySurfaceViews.surfaceDrawable(context, palette.primaryText, null, radiusDp),
        )
        tile.root.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, radiusDp)
        tile.label.setTextColor(palette.secondaryText)
        tile.value.setTextColor(palette.primaryText)
        tile.unit.setTextColor(palette.secondaryText)
        tile.detail.setTextColor(palette.subtle)
        tile.gearBadge.setTextColor(palette.accent)
        tile.gearBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            palette.accentSoft,
            ColorUtils.setAlphaComponent(palette.accent, if (HomeKit.isDark(palette)) 0x60 else 0x45),
            GEAR_BADGE_RADIUS_DP,
        )
        tile.strip.trackColor = palette.trackOff
        tile.strip.fillColor = palette.accent
    }

    /** Applies the 2×2 / single-row geometry plus the compact (scrolling) variant. */
    private fun applyLayoutMode() {
        val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
        val wrapContent = ViewGroup.LayoutParams.WRAP_CONTENT
        val gap = dp(ROW_GAP_DP)

        // The host gives this card a fixed band height, so the grid and rows fill it and the tiles
        // expand with it; keeping the weighted chain avoids MATCH_PARENT resolving against AT_MOST.
        grid.orientation = if (singleRowMode) HORIZONTAL else VERTICAL
        grid.layoutParams = LinearLayout.LayoutParams(matchParent, 0, 1f)
            .apply { topMargin = dp(GRID_TOP_GAP_DP) }
        firstRow.layoutParams = if (singleRowMode) {
            LinearLayout.LayoutParams(0, matchParent, 1f).apply { marginEnd = gap }
        } else {
            LinearLayout.LayoutParams(matchParent, 0, 1f)
        }
        secondRow.layoutParams = if (singleRowMode) {
            LinearLayout.LayoutParams(0, matchParent, 1f).apply { marginStart = gap }
        } else {
            LinearLayout.LayoutParams(matchParent, 0, 1f).apply { topMargin = gap }
        }
        tiles.forEach { tile ->
            tile.spacer.visibility = if (compactMode) View.GONE else View.VISIBLE
        }
        updateColumnWeights()
    }

    private fun updateColumnWeights() {
        // Reserve room for long readings without moving the other tiles as the values change.
        val weights = boundMetrics.map { metric ->
            if (!singleRowMode) {
                1f
            } else {
                when (metric) {
                    HomeVehicleMetric.SPEED_GEAR -> if (resources.configuration.fontScale >= 1.25f) 1.12f else 1f
                    HomeVehicleMetric.ODOMETER -> 1.35f
                    HomeVehicleMetric.TIRE_PRESSURE -> 1.7f
                    else -> 1f
                }
            }
        }
        tiles.forEachIndexed { index, tile -> setColumnWeight(tile.root, weights[index]) }
        if (singleRowMode) {
            setColumnWeight(firstRow, weights[0] + weights[1])
            setColumnWeight(secondRow, weights[2] + weights[3])
        }
    }

    private fun setColumnWeight(view: View, weight: Float) {
        val params = view.layoutParams as? LinearLayout.LayoutParams ?: return
        if (params.weight == weight) return
        params.weight = weight
        view.layoutParams = params
    }

    private fun toneColor(tone: HomeVehicleTelemetry.Tone): Int = when (tone) {
        HomeVehicleTelemetry.Tone.NEUTRAL -> palette.primaryText
        HomeVehicleTelemetry.Tone.ACCENT -> palette.accent
        HomeVehicleTelemetry.Tone.SUCCESS -> palette.success
        HomeVehicleTelemetry.Tone.WARNING -> palette.warning
        HomeVehicleTelemetry.Tone.DANGER -> palette.danger
    }

    /** Neutral metrics use the kit's tech-blue secondary information colour for the strip. */
    private fun stripColor(tone: HomeVehicleTelemetry.Tone): Int = when (tone) {
        HomeVehicleTelemetry.Tone.NEUTRAL -> palette.blue
        else -> toneColor(tone)
    }

    private fun gearLetter(gear: VehicleGear?): String? = gear?.letter?.toString()

    private fun progressFraction(
        metric: HomeVehicleMetric,
        snapshot: HomeVehicleTelemetry.Snapshot,
    ): Float? = when (metric) {
        HomeVehicleMetric.FUEL_LEVEL -> snapshot.fuelLiters?.let { it / FUEL_REFERENCE_LITERS }
        HomeVehicleMetric.RANGE -> snapshot.rangeKm?.let { it / RANGE_REFERENCE_KM }
        HomeVehicleMetric.SPEED_GEAR -> snapshot.speedKmh?.let { it / SPEED_REFERENCE_KMH }
        else -> null
    }?.coerceIn(0f, 1f)

    private fun metricIconRes(metric: HomeVehicleMetric, nightNow: Boolean): Int = when (metric) {
        HomeVehicleMetric.FUEL_LEVEL -> R.drawable.ic_cp_fuel
        HomeVehicleMetric.RANGE -> R.drawable.ic_cp_range
        HomeVehicleMetric.SPEED_GEAR -> R.drawable.ic_cp_speed
        HomeVehicleMetric.DOORS -> R.drawable.ic_cp_doors
        HomeVehicleMetric.ODOMETER -> R.drawable.ic_home_odometer
        HomeVehicleMetric.TIRE_PRESSURE -> R.drawable.ic_home_tire
        HomeVehicleMetric.DAY_NIGHT -> if (nightNow) R.drawable.ic_cp_moon else R.drawable.ic_cp_sun
        HomeVehicleMetric.LOCATION_SOURCE -> R.drawable.ic_home_location
    }

    private fun dp(value: Int): Int = HomeKit.dp(context, value)

    /**
     * One metric tile: the `HomeKit.tile` panel with a tone-tinted glyph and label, the large
     * tabular reading plus its unit, an optional gear pill, the detail line and a proportion strip.
     * The tile root is the single accessible node; glyph, spacer and strip are decoration.
     */
    /** One metric tile: label, value/unit and note, sized by [CoPlayTokens.Size]. */
    internal class VehicleMetricCard(private val context: Context, palette: CoPlayPalette) {

        val root: LinearLayout = HomeKit.tile(context, palette)
        val icon: ImageView
        val label: TextView
        val confirmationIcon = HomeKit.icon(context, R.drawable.ic_cp_check, CoPlayTokens.Icon.sheet, palette.success).apply {
            background = CoPlaySurfaceViews.surfaceDrawable(context, palette.successSoft, null, CoPlayTokens.Radius.tile)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val inset = HomeKit.dp(context, CoPlayTokens.Space.gapHairline)
            setPadding(inset, inset, inset, inset)
            visibility = View.GONE
        }
        val gearBadge: TextView
        val spacer: View
        val value: TextView
        val unit: TextView
        val reading: InlineMetricReadingLayout
        val detail: TextView
        val strip: CoPlaySurfaceViews.ProgressStripView

        init {
            root.apply {
                id = R.id.tileCardRoot
                setPaddingRelative(dp(CoPlayTokens.Space.tilePaddingH), dp(CoPlayTokens.Space.tilePaddingV), dp(CoPlayTokens.Space.tilePaddingH), dp(CoPlayTokens.Space.tilePaddingV))
                minimumHeight = dp(CoPlayUiTokens.HIT_TARGET_DP)
                isClickable = true
                isFocusable = true
            }

            icon = HomeKit.icon(context, R.drawable.ic_cp_fuel, TILE_ICON_DP, palette.accent).apply {
                id = R.id.tileMetricIcon
            }
            val labelSize = if (context.resources.configuration.fontScale >= 1.25f) CoPlayTokens.Type.meta else LABEL_SIZE_SP
            label = HomeKit.label(context, "", labelSize, palette.secondaryText, maxLines = 2).apply {
                id = R.id.tileLabel
            }
            gearBadge = HomeKit.value(context, "", GEAR_BADGE_SIZE_SP, palette.accent).apply {
                id = R.id.tileGearBadge
                gravity = Gravity.CENTER
                setPadding(dp(9), dp(1), dp(9), dp(1))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.GONE
            }
            val headerRow = HomeKit.row(context).apply {
                addView(
                    icon,
                    LinearLayout.LayoutParams(dp(TILE_ICON_DP), dp(TILE_ICON_DP)).apply { marginEnd = dp(8) },
                )
                addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }

            // Flexible spacer pins the reading to the tile floor; dropped in the compact variant.
            spacer = View(context).apply {
                id = R.id.tileReadingSpacer
                minimumHeight = dp(2)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            value = HomeKit.value(context, "--", VALUE_SIZE_SP, palette.primaryText).apply { id = R.id.tileValue }
            unit = HomeKit.label(context, "", UNIT_SIZE_SP, palette.secondaryText).apply {
                id = R.id.tileUnit
                setTextSize(TypedValue.COMPLEX_UNIT_SP, CoPlayTokens.Type.unit)
            }
            reading = InlineMetricReadingLayout(context).apply {
                id = R.id.tileReading
                orientation = HORIZONTAL
                isBaselineAligned = true
                addView(
                    value,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
                addView(
                    unit,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { marginStart = dp(6) },
                )
            }

            detail = HomeKit.label(context, "", DETAIL_SIZE_SP, palette.subtle, maxLines = 2).apply {
                id = R.id.tileDetail
                visibility = View.GONE
            }

            strip = CoPlaySurfaceViews.ProgressStripView(context).apply {
                fillColor = palette.accent
                trackColor = palette.track
                visibility = View.GONE
            }

            root.addView(
                headerRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            root.addView(spacer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            val readingRow = HomeKit.row(context).apply {
                isBaselineAligned = false
                addView(reading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(
                    gearBadge,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { marginStart = dp(6) },
                )
                addView(confirmationIcon)
            }
            root.addView(readingRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(
                detail,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(2) },
            )
            root.addView(
                strip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(TILE_STRIP_HEIGHT_DP))
                    .apply { topMargin = dp(8) },
            )
        }

        private fun dp(value: Int): Int = HomeKit.dp(context, value)
    }
}
