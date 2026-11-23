// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.SettingsCategory
import run.jianyun.coplay.host.R

/**
 * The Home cockpit, composed in Kotlin: OEM-safe header, then the hero connection card next to the
 * guidance/media row, the quick-action strip and the vehicle card.
 *
 * Page geometry is resolved against the measured app viewport, including the OEM dock.
 */
internal class HomeCockpitScreen(
    context: Context,
    palette: CoPlayPalette,
    compact: Boolean,
    onTheme: () -> Unit,
    onSettings: () -> Unit,
    onCarHome: () -> Unit,
    onSettingsCategory: (SettingsCategory) -> Unit,
    onQuickSettings: () -> Unit,
    onReturnToCarPlay: () -> Unit,
    onMediaCommand: (Int) -> Unit,
    onCustomizeVehicle: () -> Unit,
    onVehicleMetric: (HomeVehicleMetric) -> Unit,
) : LinearLayout(context) {
    val header: HomeHeader
    val heroCard: ConnectionCard
    val homeNavigationCard: NavigationCard
    val homeMusicCard: MediaCard
    val homeVehicleCard: VehicleCard

    init {
        val dashboardPalette = CoPlayTokens.Color.dashboard(palette)
        id = R.id.homeCockpitRoot
        orientation = VERTICAL
        background = CoPlayArtwork.pageBackground(context, dashboardPalette)

        header = HomeHeader(context, dashboardPalette, compact, onTheme, onSettings, onCarHome)
        addView(header, LinearLayout.LayoutParams(-1, HomeKit.dp(context, CoPlayTokens.Size.headerHeight)))
        val divider = View(context).apply {
            id = R.id.homeHeaderDivider
            setBackgroundColor(palette.divider)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(divider, LinearLayout.LayoutParams(-1, HomeKit.dp(context, CoPlayTokens.Size.divider)))

        // ---- Stage ----
        val homeStageScroll = ScrollView(context).apply {
            id = R.id.homeStageScroll
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val homeStageContainer = LinearLayout(context).apply {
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
            homeStageContainer,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        addView(homeStageScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        heroCard = ConnectionCard(context, dashboardPalette, compact).apply { id = R.id.heroCard }
        homeNavigationCard = NavigationCard(context, dashboardPalette, compact, onReturnToCarPlay).apply {
            id = R.id.homeNavigationCard
        }
        homeMusicCard = MediaCard(context, dashboardPalette, compact, onReturnToCarPlay, onMediaCommand).apply {
            id = R.id.homeMusicCard
        }
        homeVehicleCard = VehicleCard(context, dashboardPalette, compact, onCustomizeVehicle, onVehicleMetric).apply {
            id = R.id.homeVehicleCard
        }
        val quickActions = QuickActionBar(context, dashboardPalette, onSettingsCategory, onQuickSettings)

        listOf(homeNavigationCard, homeMusicCard, quickActions, homeVehicleCard).forEach {
            it.elevation = CoPlayTokens.dpf(context, CoPlayTokens.Elevation.tile)
        }
        homeVehicleCard.useSingleRow(!compact)
        if (compact) {
            homeStageContainer.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            homeStageContainer.addView(
                homeNavigationCard,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = HomeKit.dp(context, 12)
                },
            )
            homeStageContainer.addView(
                homeMusicCard,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = HomeKit.dp(context, 12)
                },
            )
            homeStageContainer.addView(
                quickActions,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    HomeKit.dp(context, CoPlayTokens.Size.quickActionBand),
                ).apply { topMargin = HomeKit.dp(context, 12) },
            )
            homeStageContainer.addView(
                homeVehicleCard,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = HomeKit.dp(context, 12)
                },
            )
        } else {
            val guidanceRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                isBaselineAligned = false
                addView(
                    homeNavigationCard,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        marginEnd = HomeKit.dp(context, CoPlayTokens.Space.gap)
                    },
                )
                addView(homeMusicCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
            val rightColumn = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    guidanceRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        HomeKit.dp(context, CoPlayTokens.Size.navRow),
                        CoPlayTokens.Size.navRow.toFloat(),
                    ),
                )
                addView(
                    quickActions,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        HomeKit.dp(context, CoPlayTokens.Size.quickActionBand),
                    ).apply { topMargin = HomeKit.dp(context, CoPlayTokens.Space.sectionGap) },
                )
                // The viewport allocates the two content rows around the shortcut strip.
                addView(
                    homeVehicleCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        HomeKit.dp(context, CoPlayTokens.Size.vehicleBand),
                        CoPlayTokens.Size.vehicleBand.toFloat(),
                    ).apply { topMargin = HomeKit.dp(context, CoPlayTokens.Space.sectionGap) },
                )
            }
            homeStageContainer.addView(
                heroCard,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 79f).apply {
                    marginEnd = HomeKit.dp(context, CoPlayTokens.Space.gap)
                },
            )
            homeStageContainer.addView(
                rightColumn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 121f),
            )
        }
    }

}
