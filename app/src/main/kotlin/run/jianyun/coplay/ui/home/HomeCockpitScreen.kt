// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import android.annotation.SuppressLint
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.tokens.CoPlayTokens.HomeDesign
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
internal class HomeCockpitScreen(
    context: Context,
    palette: CoPlayPalette,
    compact: Boolean,
    onTheme: () -> Unit,
    onSettings: () -> Unit,
    onCarHome: () -> Unit,
    onReturnToCarPlay: () -> Unit,
    onMediaCommand: (Int) -> Unit,
    onCustomizeVehicle: () -> Unit,
    onVehicleMetric: (HomeVehicleMetric) -> Unit,
    private val onVisibilityChanged: () -> Unit,
) : LinearLayout(context) {
    val header: HomeHeader
    val heroCard: ConnectionCard
    val homeNavigationCard: NavigationCard
    val homeMusicCard: MediaCard
    val homeVehicleCard: VehicleCard
    private val referenceLayout = !palette.systemBarIconsAreDark && !compact &&
        resources.configuration.screenWidthDp >= 1440 && resources.configuration.fontScale < 1.25f
    private val stage: LinearLayout
    private var guidanceRow: LinearLayout? = null
    private val divider: View

    var visibleToUser = false
        private set

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (referenceLayout && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val height = MeasureSpec.getSize(heightMeasureSpec)
            val horizontal = width.toFloat() / HomeDesign.width
            val vertical = minOf(horizontal, height.toFloat() / HomeDesign.height)
            val headerHeight = (HomeDesign.header * vertical).roundToInt().coerceAtLeast(HomeKit.dp(context, CoPlayTokens.Touch.minimum))
            val dividerHeight = divider.layoutParams.height
            val top = (HomeDesign.stageTop * vertical).roundToInt() - dividerHeight
            val cardHeight = (HomeDesign.stageHeight * vertical).roundToInt()
            val topRowHeight = (HomeDesign.topRowHeight * vertical).roundToInt()
            val rowGap = (HomeDesign.rowGap * vertical).roundToInt()
            val start = (HomeDesign.start * horizontal).roundToInt()
            val end = (HomeDesign.end * horizontal).roundToInt()
            val bottom = (height - headerHeight - dividerHeight - top - cardHeight).coerceAtLeast(0)
            if (stage.paddingStart != start || stage.paddingEnd != end || stage.paddingTop != top || stage.paddingBottom != bottom) {
                stage.setPaddingRelative(start, top, end, bottom)
            }
            val gap = (HomeDesign.columnGap * horizontal).roundToInt()
            val gapLeft = if (layoutDirection == LAYOUT_DIRECTION_RTL) gap else 0
            val gapRight = gap - gapLeft
            header.layoutParams.height = headerHeight
            (heroCard.layoutParams as LayoutParams).apply {
                this.width = (HomeDesign.connectionWidth * horizontal).roundToInt()
                this.height = cardHeight
                weight = 0f
                setMargins(gapLeft, 0, gapRight, 0)
            }
            (homeNavigationCard.layoutParams as LayoutParams).apply {
                this.width = (HomeDesign.navigationWidth * horizontal).roundToInt()
                weight = 0f
                setMargins(gapLeft, 0, gapRight, 0)
            }
            guidanceRow?.layoutParams?.height = topRowHeight
            (homeVehicleCard.layoutParams as LayoutParams).apply {
                this.height = cardHeight - topRowHeight - rowGap
                topMargin = rowGap
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateVisibility(isShown && windowVisibility == VISIBLE)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateVisibility(isVisible)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        updateVisibility(false)
    }

    private fun updateVisibility(isVisible: Boolean) {
        if (visibleToUser == isVisible) return
        visibleToUser = isVisible
        onVisibilityChanged()
    }

    init {
        val dashboardPalette = CoPlayTokens.Color.dashboard(palette)
        id = R.id.homeCockpitRoot
        orientation = VERTICAL
        background = CoPlayArtwork.pageBackground(context, dashboardPalette)

        header = HomeHeader(context, dashboardPalette, compact, onTheme, onSettings, onCarHome)
        addView(header, LinearLayout.LayoutParams(-1, HomeKit.dp(context, CoPlayTokens.Size.headerHeight)))
        divider = View(context).apply {
            id = R.id.homeHeaderDivider
            setBackgroundColor(dashboardPalette.divider)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(divider, LinearLayout.LayoutParams(-1, HomeKit.dp(context, CoPlayTokens.Size.divider)))

        val homeStageScroll = ScrollView(context).apply {
            id = R.id.homeStageScroll
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        stage = LinearLayout(context).apply {
            id = R.id.homeStageContainer
            orientation = if (compact) VERTICAL else HORIZONTAL
            isBaselineAligned = false
            setPadding(
                HomeKit.dp(context, if (compact) 16 else CoPlayTokens.Space.pageH),
                HomeKit.dp(context, CoPlayTokens.Space.pageV),
                HomeKit.dp(context, if (compact) 16 else CoPlayTokens.Space.pageH),
                HomeKit.dp(context, CoPlayTokens.Space.pageBottom),
            )
        }
        homeStageScroll.addView(
            stage,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        addView(homeStageScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        heroCard = ConnectionCard(context, dashboardPalette, compact, referenceLayout).apply { id = R.id.heroCard }
        homeNavigationCard = NavigationCard(context, dashboardPalette, compact, onReturnToCarPlay).apply {
            id = R.id.homeNavigationCard
        }
        homeMusicCard = MediaCard(context, dashboardPalette, compact, onReturnToCarPlay, onMediaCommand).apply {
            id = R.id.homeMusicCard
        }
        homeVehicleCard = VehicleCard(context, dashboardPalette, compact, onCustomizeVehicle, onVehicleMetric).apply {
            id = R.id.homeVehicleCard
        }

        homeVehicleCard.useSingleRow(!compact)
        if (compact) {
            stage.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            stage.addView(
                homeNavigationCard,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = HomeKit.dp(context, 12)
                },
            )
            stage.addView(
                homeMusicCard,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = HomeKit.dp(context, 12)
                },
            )
            stage.addView(
                homeVehicleCard,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = HomeKit.dp(context, 12)
                },
            )
        } else {
            val topRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                isBaselineAligned = false
                addView(
                    homeNavigationCard,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (!referenceLayout) marginEnd = HomeKit.dp(context, CoPlayTokens.Space.gap)
                    },
                )
                addView(homeMusicCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
            guidanceRow = topRow
            val rightColumn = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    topRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        HomeKit.dp(context, CoPlayTokens.Size.navRow),
                        if (referenceLayout) 0f else CoPlayTokens.Size.navRow.toFloat(),
                    ),
                )
                addView(
                    homeVehicleCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        HomeKit.dp(context, CoPlayTokens.Size.vehicleBand),
                        if (referenceLayout) 0f else CoPlayTokens.Size.vehicleBand.toFloat(),
                    ).apply { topMargin = HomeKit.dp(context, CoPlayTokens.Space.sectionGap) },
                )
            }
            stage.addView(
                heroCard,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 79f).apply {
                    if (!referenceLayout) marginEnd = HomeKit.dp(context, CoPlayTokens.Space.gap)
                },
            )
            stage.addView(
                rightColumn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 121f),
            )
        }
    }

}
