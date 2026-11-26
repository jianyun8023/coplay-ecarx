// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.tokens.CoPlayTokens.DarkMaterial
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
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
import run.jianyun.coplay.R
import run.jianyun.coplay.port.SettingsRepository
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens
import kotlin.math.roundToInt
import run.jianyun.coplay.ui.theme.wrapHomeMaterialContext

private const val ROW_GAP_DP = 12
private const val GRID_TOP_GAP_DP = 6
private val TILE_ICON_DP = CoPlayTokens.Icon.control
private val CARD_ICON_DP = CoPlayTokens.Icon.vehicleTitle
private val CARD_TITLE_SIZE_SP = CoPlayTokens.Type.vehicleTitle

private val VALUE_SIZE_SP = CoPlayTokens.Type.keyValue
private val LONG_VALUE_SIZE_SP = CoPlayTokens.Type.keyValueLong
private val UNIT_SIZE_SP = CoPlayTokens.Type.unit
private val STATUS_VALUE_SIZE_SP = CoPlayTokens.Type.body
private val LABEL_SIZE_SP = CoPlayTokens.Type.vehicleLabel
private val DETAIL_SIZE_SP = CoPlayTokens.Type.vehicleNote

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

    private val surface: LinearLayout
    private val heading: LinearLayout
    private val titleView: TextView
    private val powerState: TextView
    private val titleIcon: ImageView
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

        surface = HomeKit.card(context, palette).apply { id = R.id.vehicleCardSurface }
        addView(
            surface,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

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
        ).apply { typeface = HomeKit.semibold }
        customizeChipChevron = HomeKit.icon(context, R.drawable.ic_cp_chevron_right, 18, palette.subtle)
        customizeChip = LinearLayout(context).apply {
            id = R.id.vehicleCustomizeChip
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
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
        customizeChipLabel.setOnClickListener { customizeChip.performClick() }
        titleIcon = HomeKit.icon(context, R.drawable.ic_dp_car, CARD_ICON_DP, palette.accent).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        powerState = HomeKit.label(context, "", DETAIL_SIZE_SP, CoPlayTokens.Color.instrumentUnit(palette)).apply {
            id = R.id.vehiclePowerState
            visibility = View.GONE
        }
        heading = HomeKit.row(context).apply {
            addView(titleView)
            addView(powerState)
        }
        val headerRow = HomeKit.row(context).apply {
            addView(titleIcon)
            addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
                marginEnd = dp(CoPlayTokens.Space.gapSmall)
            })
            addView(customizeChip)
        }
        surface.addView(
            headerRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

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

    fun useSingleRow(singleRow: Boolean) {
        if (singleRowMode == singleRow) return
        singleRowMode = singleRow
        applyLayoutMode()
    }

    fun bind(
        settings: SettingsRepository,
        selectedMetrics: List<HomeVehicleMetric>,
        snapshot: HomeVehicleTelemetry.Snapshot,
        nightNow: Boolean,
    ) {
        val power = HomeVehicleTelemetry.usageModeLabel(context, snapshot.usageMode)
        powerState.text = power?.let { context.getString(R.string.home_vehicle_power_state, it) }
        powerState.visibility = if (power == null) View.GONE else View.VISIBLE
        val normalized = HomeVehicleMetric.normalize(selectedMetrics)
        normalized.forEachIndexed { index, metric ->
            val tile = tiles.getOrNull(index) ?: return@forEachIndexed
            boundMetrics[index] = metric
            val display = HomeVehicleTelemetry.formatTile(settings, context, metric, snapshot, nightNow)
            val tone = display.tone

            tile.icon.setImageResource(metricIconRes(metric, nightNow))
            tile.icon.imageTintList = ColorStateList.valueOf(when {
                tone == HomeVehicleTelemetry.Tone.WARNING || tone == HomeVehicleTelemetry.Tone.DANGER -> toneColor(tone)
                metric == HomeVehicleMetric.FUEL_LEVEL -> instrumentIconAccent
                else -> CoPlayTokens.Color.instrumentText(palette)
            })
            tile.label.text = context.getString(metric.labelRes)
            tile.confirmationIcon.visibility = if (!compactMode && metric == HomeVehicleMetric.DOORS && tone == HomeVehicleTelemetry.Tone.SUCCESS) View.VISIBLE else View.GONE

            val showTires = metric == HomeVehicleMetric.TIRE_PRESSURE
            val insetH = if (showTires && compactMode) dp(CoPlayTokens.Space.gapTiny) else tile.contentInset
            tile.root.setPaddingRelative(insetH, tile.root.paddingTop, insetH, tile.root.paddingBottom)
            tile.tireUnit.visibility = if (showTires) View.VISIBLE else View.GONE
            tile.readingRow.visibility = if (showTires) View.GONE else View.VISIBLE
            if (showTires && tile.tireDiagram == null) {
                tile.tireDiagram = TirePressureDiagram(context).also { chart ->
                    tile.readings.addView(chart, 0, LayoutParams(LayoutParams.MATCH_PARENT, dp(CoPlayTokens.Size.tireDiagramHeight)))
                }
            }
            tile.tireDiagram?.visibility = if (showTires) View.VISIBLE else View.GONE
            if (showTires) tile.tireDiagram?.bind(snapshot.tires, palette)
            tile.detail.gravity = if (showTires) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
            tile.detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (showTires) CoPlayTokens.Type.meta else DETAIL_SIZE_SP)
            tile.detail.text = display.detail
            tile.detail.visibility = if (display.detail.isNotBlank()) View.VISIBLE else View.INVISIBLE
            tile.detail.setTextColor(
                if (tone == HomeVehicleTelemetry.Tone.WARNING || tone == HomeVehicleTelemetry.Tone.DANGER) {
                    toneColor(tone)
                } else {
                    CoPlayTokens.Color.instrumentUnit(palette)
                },
            )

            tile.root.contentDescription = buildString {
                append(context.getString(metric.labelRes))
                append(' ')
                append(display.value)
                if (display.detail.isNotEmpty()) {
                    append('，')
                    append(display.detail)
                }
            }
            if (showTires) return@forEachIndexed

            val (number, unit) = if (metric == HomeVehicleMetric.SPEED_GEAR) {
                (snapshot.speedKmh?.roundToInt()?.toString() ?: "--") to "km/h"
            } else {
                splitMetricNumberAndUnit(display.value)
            }
            val hasDigits = number.any { it.isDigit() }
            tile.value.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                when {
                    metric == HomeVehicleMetric.DOORS && tone == HomeVehicleTelemetry.Tone.SUCCESS && number.length <= 5 -> CoPlayTokens.Type.vehicleStatus
                    !hasDigits -> STATUS_VALUE_SIZE_SP
                    number.length > 4 -> LONG_VALUE_SIZE_SP
                    else -> VALUE_SIZE_SP
                },
            )
            tile.value.setTextColor(if (metric == HomeVehicleMetric.DOORS) toneColor(tone) else CoPlayTokens.Color.instrumentText(palette))
            tile.value.text = number
            tile.unit.text = unit
            tile.unit.visibility = if (unit == null) View.GONE else View.VISIBLE

            val gear = if (metric == HomeVehicleMetric.SPEED_GEAR) snapshot.gear?.letter?.toString() else null
            if (gear != null) {
                tile.gearBadge.text = gear
                tile.gearBadge.visibility = View.VISIBLE
            } else {
                tile.gearBadge.visibility = View.GONE
            }
        }
        if (singleRowMode) updateColumnWeights()
    }

    private fun styleCard() {
        surface.background = CoPlayArtwork.cardSurface(context, palette)
        val matte = !palette.systemBarIconsAreDark
        val padH = dp(when {
            compactMode -> CoPlayTokens.Space.gapSmall
            matte -> CoPlayTokens.Space.vehicleTileInset
            else -> CoPlayTokens.Space.sectionGap + CoPlayTokens.Space.gapHairline
        })
        val padV = dp(if (compactMode || matte || resources.configuration.fontScale >= 1.25f) CoPlayTokens.Space.gapTiny else CoPlayTokens.Space.gapSmall)
        val bottom = dp(if (matte && !compactMode) CoPlayTokens.Space.cardPaddingV else CoPlayTokens.Space.gapTiny)
        surface.setPaddingRelative(padH, padV, padH, if (matte) bottom else padV)

        val ink = CoPlayTokens.Color.instrumentText(palette)
        powerState.setTextColor(CoPlayTokens.Color.instrumentUnit(palette))
        titleIcon.imageTintList = ColorStateList.valueOf(instrumentIconAccent)
        titleView.setTextColor(ink)
        customizeChipLabel.setTextColor(ink)
        customizeChipChevron.imageTintList = ColorStateList.valueOf(ink)
        val chipFill = if (matte) {
            CoPlaySurfaceViews.secondaryActionDrawable(context, palette, CoPlayTokens.Radius.pill)
        } else {
            CoPlaySurfaceViews.surfaceDrawable(context, ColorUtils.blendARGB(palette.panel, palette.panelTop, 0.28f), null, CoPlayTokens.Radius.pill)
        }
        customizeChip.background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            InsetDrawable(chipFill, 0, dp(CoPlayTokens.Space.gapHairline), 0, dp(CoPlayTokens.Space.gapHairline)),
            CoPlaySurfaceViews.surfaceDrawable(context, ink, null, CoPlayUiTokens.PILL_RADIUS_DP),
        )
        customizeChip.setPaddingRelative(dp(CoPlayTokens.Space.gapSmall), 0, dp(CoPlayTokens.Space.tilePaddingV), 0)
        customizeChip.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayUiTokens.PILL_RADIUS_DP)

        tiles.forEach(::styleTile)
    }

    private fun styleTile(tile: VehicleMetricCard) {
        val radiusDp = if (palette.systemBarIconsAreDark) CoPlayTokens.Radius.tile else DarkMaterial.tileRadius
        tile.root.background = CoPlayArtwork.tileSurface(context, palette)
        tile.root.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, radiusDp)
        val ink = CoPlayTokens.Color.instrumentText(palette)
        tile.label.setTextColor(if (HomeKit.isDark(palette)) ColorUtils.blendARGB(ink, CoPlayTokens.Color.instrumentUnit(palette), 0.52f) else ink)
        tile.value.setTextColor(ink)
        tile.value.typeface = if (palette.systemBarIconsAreDark) Typeface.DEFAULT_BOLD else HomeKit.semibold
        tile.unit.setTextColor(CoPlayTokens.Color.instrumentUnit(palette))
        tile.tireUnit.setTextColor(CoPlayTokens.Color.instrumentUnit(palette))
        tile.detail.setTextColor(CoPlayTokens.Color.instrumentUnit(palette))
        tile.gearBadge.setTextColor(palette.accent)
        tile.gearBadge.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(palette.accentSoft, ColorUtils.blendARGB(palette.panelTop, palette.accent, 0.23f)),
        ).apply {
            cornerRadius = dp(CoPlayTokens.Radius.inner).toFloat()
            setStroke(dp(CoPlayTokens.Border.width), ColorUtils.setAlphaComponent(palette.accent, 0x50))
        }
        val success = CoPlayTokens.Color.instrumentSuccess(palette)
        tile.confirmationIcon.imageTintList = ColorStateList.valueOf(if (HomeKit.isDark(palette)) ColorUtils.setAlphaComponent(success, 0x60) else success)
    }

    private fun applyLayoutMode() {
        val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
        val wrapContent = ViewGroup.LayoutParams.WRAP_CONTENT
        val gap = dp(ROW_GAP_DP)

        heading.orientation = if (compactMode) VERTICAL else HORIZONTAL
        heading.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        titleView.layoutParams = if (compactMode) LinearLayout.LayoutParams(matchParent, wrapContent)
            else LinearLayout.LayoutParams(0, wrapContent, 1f)
        surface.layoutParams = LinearLayout.LayoutParams(matchParent, if (compactMode) wrapContent else matchParent)
        grid.orientation = if (singleRowMode) HORIZONTAL else VERTICAL
        val rowHeight = if (compactMode) wrapContent else 0
        val rowWeight = if (compactMode) 0f else 1f
        grid.layoutParams = LinearLayout.LayoutParams(matchParent, rowHeight, rowWeight)
            .apply { topMargin = dp(GRID_TOP_GAP_DP) }
        firstRow.layoutParams = if (singleRowMode) {
            LinearLayout.LayoutParams(0, matchParent, 1f).apply { marginEnd = gap }
        } else {
            LinearLayout.LayoutParams(matchParent, rowHeight, rowWeight)
        }
        secondRow.layoutParams = if (singleRowMode) {
            LinearLayout.LayoutParams(0, matchParent, 1f)
        } else {
            LinearLayout.LayoutParams(matchParent, rowHeight, rowWeight).apply { topMargin = gap }
        }
        tiles.forEach { tile ->
            tile.spacer.visibility = if (compactMode) View.GONE else View.VISIBLE
            tile.bottomSpacer.visibility = tile.spacer.visibility
        }
        updateColumnWeights()
    }

    private fun updateColumnWeights() {
        val weights = boundMetrics.map { metric ->
            if (!singleRowMode) {
                1f
            } else {
                when (metric) {
                    HomeVehicleMetric.SPEED_GEAR -> if (resources.configuration.fontScale >= 1.25f) 1.12f else 1f
                    HomeVehicleMetric.LOCATION_SOURCE -> if (resources.configuration.fontScale >= 1.25f) 1.3f else 1f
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
        HomeVehicleTelemetry.Tone.NEUTRAL -> CoPlayTokens.Color.instrumentText(palette)
        HomeVehicleTelemetry.Tone.ACCENT -> palette.accent
        HomeVehicleTelemetry.Tone.SUCCESS -> CoPlayTokens.Color.instrumentSuccess(palette)
        HomeVehicleTelemetry.Tone.WARNING -> palette.warning
        HomeVehicleTelemetry.Tone.DANGER -> palette.danger
    }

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

    private val instrumentIconAccent: Int
        get() = if (HomeKit.isDark(palette)) palette.accent else ColorUtils.blendARGB(palette.accent, CoPlayTokens.Color.instrumentText(palette), 0.45f)

    internal class VehicleMetricCard(private val context: Context, palette: CoPlayPalette) {

        val root: LinearLayout = HomeKit.tile(context, palette)
        val icon: ImageView
        val label: TextView
        private val largeText = context.resources.configuration.fontScale >= 1.25f
        val contentInset = dp(if (largeText) CoPlayTokens.Space.tilePaddingV else CoPlayTokens.Space.vehicleTileInset)
        val confirmationIcon = HomeKit.icon(
            context, R.drawable.ic_vehicle_confirmation,
            if (largeText) CoPlayTokens.Icon.sheet else CoPlayTokens.Size.vehicleShield, palette.success,
        ).apply {
            id = R.id.tileDoorConfirmation
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        val tireUnit: TextView
        val readings: LinearLayout
        val readingRow: LinearLayout
        var tireDiagram: TirePressureDiagram? = null
        val gearBadge: TextView
        val spacer: View
        val bottomSpacer: View
        val value: TextView
        val unit: TextView
        val reading: InlineMetricReadingLayout
        val detail: TextView

        init {
            root.apply {
                id = R.id.tileCardRoot
                val insetV = dp(if (largeText) CoPlayTokens.Space.gapHairline else CoPlayTokens.Space.tilePaddingV)
                setPaddingRelative(contentInset, insetV, contentInset, insetV)
                minimumHeight = dp(CoPlayUiTokens.HIT_TARGET_DP)
                isClickable = true
                isFocusable = true
            }

            icon = HomeKit.icon(context, R.drawable.ic_cp_fuel, TILE_ICON_DP, palette.accent).apply {
                id = R.id.tileMetricIcon
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val labelSize = if (largeText) CoPlayTokens.Type.actionCompact else LABEL_SIZE_SP
            label = HomeKit.label(context, "", labelSize, CoPlayTokens.Color.instrumentText(palette), maxLines = 2).apply {
                id = R.id.tileLabel
                typeface = HomeKit.semibold
            }
            gearBadge = HomeKit.value(context, "", CoPlayTokens.Type.gearBadge, palette.accent).apply {
                id = R.id.tileGearBadge
                gravity = Gravity.CENTER
                val edge = dp(if (largeText) CoPlayTokens.Icon.sheet else CoPlayTokens.Size.vehicleGear)
                minWidth = edge
                minHeight = edge
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.GONE
            }
            tireUnit = HomeKit.label(context, "kPa", CoPlayTokens.Type.meta, CoPlayTokens.Color.instrumentUnit(palette)).apply {
                id = R.id.tileTireUnit
                visibility = View.GONE
            }
            val headerRow = HomeKit.row(context).apply {
                addView(
                    icon,
                    LinearLayout.LayoutParams(dp(TILE_ICON_DP), dp(TILE_ICON_DP)).apply { marginEnd = dp(8) },
                )
                addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(tireUnit)
            }

            spacer = View(context).apply {
                id = R.id.tileReadingSpacer
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            bottomSpacer = View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

            value = HomeKit.value(context, "--", VALUE_SIZE_SP, palette.primaryText).apply { id = R.id.tileValue }
            unit = HomeKit.label(context, "", UNIT_SIZE_SP, CoPlayTokens.Color.instrumentUnit(palette), medium = true).apply {
                id = R.id.tileUnit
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

            detail = HomeKit.label(context, "", DETAIL_SIZE_SP, CoPlayTokens.Color.instrumentUnit(palette), medium = true, maxLines = 2).apply {
                id = R.id.tileDetail
                visibility = View.GONE
            }

            root.addView(
                headerRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            root.addView(spacer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            readingRow = HomeKit.row(context).apply {
                isBaselineAligned = false
                addView(reading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(
                    gearBadge,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { marginStart = dp(6) },
                )
            }
            readings = HomeKit.column(context).apply {
                addView(readingRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(detail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            }
            root.addView(HomeKit.row(context).apply {
                isBaselineAligned = false
                addView(readings, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(confirmationIcon)
            })
            root.addView(bottomSpacer, LinearLayout.LayoutParams(1, 0, 1f))
        }

        private fun dp(value: Int): Int = HomeKit.dp(context, value)
    }
}
