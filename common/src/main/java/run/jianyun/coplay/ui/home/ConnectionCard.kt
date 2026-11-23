// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import run.jianyun.coplay.ui.components.CoPlayArtwork
import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import run.jianyun.coplay.ui.components.ActionButton
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.components.CoPlayUiTokens

/**
 * Hero connection card: the one element the driver must read in a glance.
 *
 * Layout follows the design kit's 7.2: transport + MFi identity, unmistakable status line,
 * current device, context hint, actionable banners, then the primary/secondary actions and the
 * device / link rows pinned to the bottom so a status refresh never moves them.
 *
 * Built in Kotlin (no XML, no ViewBinding). Every child the binder touches is a public property,
 * and each one keeps the stable id from `res/values/ids.xml` so tests and viewers still find it.
 */
internal class ConnectionCard(
    baseContext: Context,
    private val palette: CoPlayPalette,
    compact: Boolean = false,
) : LinearLayout(wrapHomeMaterialContext(baseContext, palette)) {
    private val homeBrandBadgeFrame: FrameLayout
    val homeTransportChip: TextView
    val homeIdentityReadyBadge: LinearLayout
    val homeIdentityReadyDot: View
    val homeIdentityReadyText: TextView
    private val homeStatusBadge: LinearLayout
    val homeStatusDot: View
    val homeStatusBadgeText: TextView
    val homeDeviceSummary: TextView
    val homeConnectionHint: TextView
    val homeConnectedHint: TextView
    val heroBannersContainer: LinearLayout
    val homePrimaryButton: ActionButton
    val homeUsbButton: ActionButton
    val homeDisconnectButton: ActionButton
    private val heroBottomSpacer: View
    val homeDeviceCell: LinearLayout
    val homeDeviceValue: TextView
    val homeLinkCell: LinearLayout
    val homeLinkIcon: ImageView
    val homeLinkValue: TextView
    private val introduction: LinearLayout
    private val homePrimaryChevron: ImageView
    private val secondaryRow: LinearLayout

    init {
        id = R.id.heroCardRoot
        orientation = VERTICAL
        clipToPadding = false
        background = CoPlayArtwork.connectionSurface(context, palette)
        CoPlayArtwork.clipToOutline(this)
        setPadding(dp(CoPlayTokens.Space.cardPaddingV), dp(CoPlayTokens.Space.cardPaddingV), dp(CoPlayTokens.Space.cardPaddingV), dp(CoPlayTokens.Space.cardPaddingV))
        introduction = HomeKit.column(context).apply {
            clipChildren = true
            setPadding(dp(CoPlayTokens.Space.gapTiny), dp(CoPlayTokens.Space.gapSmall), 0, 0)
        }
        addView(introduction, LinearLayout.LayoutParams(-1, -2, 0.85f).apply { marginEnd = -paddingRight })

        // ---- Header: brand emblem, transport eyebrow, MFi identity ----
        homeBrandBadgeFrame = FrameLayout(context).apply {
            id = R.id.homeBrandBadgeFrame
            background = CoPlaySurfaceViews.surfaceDrawable(
                context,
                palette.panel,
                palette.border,
                20,
            )
            addView(
                ImageView(context).apply {
                    id = R.id.homeBrandBadge
                    setImageResource(R.drawable.ic_cp_brand)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = null
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                },
                FrameLayout.LayoutParams(-1, -1),
            )
            layoutParams = LinearLayout.LayoutParams(dp(CoPlayTokens.Size.brandBadge), dp(CoPlayTokens.Size.brandBadge))
        }

        homeTransportChip = HomeKit.label(context, "", CoPlayTokens.Type.heroTransport, palette.secondaryText, medium = true, maxLines = 2).apply {
            id = R.id.homeTransportChip
            text = context.getString(R.string.home_wireless_carplay)
        }
        homeIdentityReadyDot = HomeKit.statusDot(context, palette.success, 10).apply {
            id = R.id.homeIdentityReadyDot
        }
        homeIdentityReadyText = HomeKit.label(
            context,
            context.getString(R.string.home_identity_ready),
            CoPlayTokens.Type.chip,
            palette.success,
            medium = true,
        ).apply { id = R.id.homeIdentityReadyText }
        homeIdentityReadyBadge = LinearLayout(context).apply {
            id = R.id.homeIdentityReadyBadge
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = CoPlaySurfaceViews.surfaceDrawable(
                context,
                palette.successSoft,
                null,
                CoPlayUiTokens.PILL_RADIUS_DP,
            )
            addView(
                homeIdentityReadyDot,
                LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(7) },
            )
            addView(homeIdentityReadyText)
            visibility = GONE
        }
        val headerColumn = HomeKit.column(context).apply {
            addView(homeTransportChip)
        }
        val headerRow = HomeKit.row(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(homeBrandBadgeFrame)
            addView(
                headerColumn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) },
            )
        }
        introduction.addView(headerRow, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- Status: kit's "● 已连接" line ----
        homeStatusDot = HomeKit.statusDot(context, palette.success, CoPlayTokens.Size.statusDot).apply { id = R.id.homeStatusDot }
        homeStatusBadgeText = HomeKit.label(context, "", CoPlayTokens.Type.status, palette.success, medium = true).apply {
            id = R.id.homeStatusBadgeText
            text = context.getString(R.string.home_badge_ready)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        homeStatusBadge = LinearLayout(context).apply {
            id = R.id.homeStatusBadge
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(0), dp(0), dp(0), dp(0))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            addView(homeStatusDot, LinearLayout.LayoutParams(
                dp(CoPlayTokens.Size.statusDot), dp(CoPlayTokens.Size.statusDot),
            ).apply { marginEnd = dp(10) })
            addView(homeStatusBadgeText)
        }
        headerColumn.addView(homeStatusBadge, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(CoPlayTokens.Space.gapHairline) })

        // ---- Current device (kit 7.2: phone + name + MFi chip, above the description) ----
        homeDeviceSummary = HomeKit.label(
            context,
            context.getString(R.string.home_device_unselected),
            19f,
            palette.primaryText,
            medium = true,
        ).apply { id = R.id.homeDeviceSummary }
        val deviceRow = HomeKit.row(context).apply {
            addView(HomeKit.icon(context, R.drawable.ic_cp_phone, CoPlayTokens.Icon.phone, palette.accent))
            addView(
                homeDeviceSummary,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, -2).apply { marginStart = dp(10) },
            )
            addView(
                homeIdentityReadyBadge,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, -2).apply { marginStart = dp(CoPlayTokens.Space.gapSmall) },
            )
        }
        introduction.addView(deviceRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // ---- Context hint ----
        homeConnectionHint = HomeKit.label(context, "", 18f, palette.secondaryText, maxLines = 2).apply {
            id = R.id.homeConnectionHint
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        homeConnectedHint = HomeKit.label(
            context,
            context.getString(R.string.home_connected_subtitle),
            18f,
            palette.secondaryText,
            maxLines = 2,
        ).apply {
            id = R.id.homeConnectedHint
            visibility = GONE
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        val hints = HomeKit.column(context).apply {
            addView(homeConnectionHint)
            addView(homeConnectedHint)
        }
        introduction.addView(HomeKit.row(context).apply {
            weightSum = if (compact) 1f else 1.62f
            addView(hints, LinearLayout.LayoutParams(0, -2, 1f))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(CoPlayTokens.Space.cardPaddingV) })

        // ---- Actionable banners ----
        heroBannersContainer = HomeKit.column(context).apply {
            id = R.id.heroBannersContainer
            visibility = GONE
        }
        addView(heroBannersContainer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // ---- Primary action with the kit's trailing chevron (token-built button) ----
        homePrimaryButton = ActionButton(context, palette, ActionButton.Kind.PRIMARY).apply {
            id = R.id.homePrimaryButton
            bind(context.getString(R.string.connect_phone), R.drawable.ic_cp_brand)
        }
        homePrimaryChevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_cp_chevron_right)
            imageTintList = ColorStateList.valueOf(palette.onAccent)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }
        val primaryStage = FrameLayout(context).apply {
            addView(homePrimaryButton, FrameLayout.LayoutParams(-1, -1))
            addView(
                homePrimaryChevron,
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                    marginEnd = dp(CoPlayTokens.Space.gapSmall)
                },
            )
        }
        addView(
            primaryStage,
            LinearLayout.LayoutParams(-1, dp(CoPlayTokens.Size.primaryAction)).apply {
                topMargin = dp(CoPlayTokens.Space.gapSmall)
            },
        )

        // ---- Secondary actions ----
        homeUsbButton = ActionButton(context, palette, ActionButton.Kind.SECONDARY).apply {
            id = R.id.homeUsbButton
            bind(context.getString(R.string.connect_with_usb), R.drawable.ic_cp_usb)
        }
        homeDisconnectButton = ActionButton(context, palette, ActionButton.Kind.DANGER).apply {
            id = R.id.homeDisconnectButton
            bind(context.getString(R.string.disconnect), R.drawable.ic_cp_link)
            visibility = GONE
        }
        secondaryRow = HomeKit.row(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(homeUsbButton, LinearLayout.LayoutParams(0, dp(CoPlayTokens.Size.secondaryAction), 1f))
            addView(
                homeDisconnectButton,
                LinearLayout.LayoutParams(0, dp(CoPlayTokens.Size.secondaryAction), 1f).apply { marginStart = dp(CoPlayTokens.Space.gapSmall) },
            )
        }
        addView(secondaryRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // ---- Bottom anchor: device + link rows ----
        heroBottomSpacer = View(context).apply {
            id = R.id.heroBottomSpacer
            minimumHeight = dp(16)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(heroBottomSpacer, LinearLayout.LayoutParams(1, 0, 1f))

        homeDeviceCell = connectionCell(R.id.homeDeviceCell, R.id.homeDeviceIcon, R.drawable.ic_cp_phone, R.string.home_detail_device)
        homeDeviceValue = homeDeviceCell.findViewWithTag(TAG_CELL_VALUE) as TextView
        homeLinkCell = connectionCell(R.id.homeLinkCell, R.id.homeLinkIcon, R.drawable.ic_cp_wifi, R.string.home_detail_link)
        homeLinkValue = homeLinkCell.findViewWithTag(TAG_CELL_VALUE) as TextView
        homeLinkIcon = homeLinkCell.findViewWithTag(TAG_CELL_ICON) as ImageView
        addView(homeDeviceCell, LinearLayout.LayoutParams(-1, -2))
        addView(homeLinkCell, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        homeTransportChip.setTextColor(palette.secondaryText)
        homeConnectionHint.setTextColor(palette.secondaryText)
        homeConnectedHint.setTextColor(palette.secondaryText)
        homeDeviceValue.setTextColor(palette.primaryText)
        homeLinkValue.setTextColor(palette.primaryText)
        styleConnectionCell(homeDeviceCell, palette)
        styleConnectionCell(homeLinkCell, palette)
        introduction.background = if (compact) null else CoPlayArtwork.connectionIllustration(context, palette)
        homeBrandBadgeFrame.background = CoPlaySurfaceViews.cockpitCardDrawable(context, CoPlayPalette.DARK, CoPlayTokens.Radius.tile)
        elevation = CoPlayTokens.dpf(context, CoPlayTokens.Elevation.heroCard)
        val badgeSize = dp(if (compact) CoPlayTokens.Touch.minimum else CoPlayTokens.Size.brandBadge)
        homeBrandBadgeFrame.layoutParams = homeBrandBadgeFrame.layoutParams.apply {
            width = badgeSize
            height = badgeSize
        }
        if (compact) {
            heroBottomSpacer.visibility = GONE
            homeConnectionHint.visibility = GONE
        }
        homePrimaryButton.applyTheme(palette)
        homeUsbButton.applyTheme(palette)
        homeDisconnectButton.applyTheme(palette)
    }

    private fun connectionCell(
        viewId: Int,
        iconId: Int,
        iconRes: Int,
        labelRes: Int,
    ): LinearLayout = LinearLayout(context).apply {
        id = viewId
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(CoPlayTokens.Touch.minimum)
        setPadding(dp(16), dp(10), dp(14), dp(10))
        isClickable = true
        isFocusable = true
        val icon = HomeKit.icon(context, iconRes, CoPlayTokens.Icon.cardHeader, palette.accent).apply {
            id = iconId
            tag = TAG_CELL_ICON
        }
        val title = HomeKit.label(context, context.getString(labelRes), CoPlayTokens.Type.infoRowTitle, palette.secondaryText)
        val value = HomeKit.label(context, "", CoPlayTokens.Type.infoRowValue, palette.primaryText, medium = true).apply {
            tag = TAG_CELL_VALUE
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        addView(icon, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
        addView(title, LinearLayout.LayoutParams(-2, -2))
        addView(value, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(CoPlayTokens.Space.gapTiny) })
        addView(HomeKit.chevron(context, palette), LinearLayout.LayoutParams(dp(CoPlayTokens.Icon.inline), dp(CoPlayTokens.Icon.inline)).apply { marginStart = dp(4) })
        styleConnectionCell(this, palette)
    }

    private fun styleConnectionCell(cell: LinearLayout, palette: CoPlayPalette) {
        cell.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            palette.panel,
            HomeKit.blendBorder(palette),
            CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP,
        )
        cell.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
        (cell.findViewWithTag<ImageView>(TAG_CELL_ICON))?.imageTintList = ColorStateList.valueOf(palette.accent)
    }

    private fun dp(value: Int): Int = HomeKit.dp(context, value)


    private companion object {
        const val TAG_CELL_ICON = "home_cell_icon"
        const val TAG_CELL_VALUE = "home_cell_value"
    }
}
