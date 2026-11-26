// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import android.annotation.SuppressLint
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.tokens.CoPlayTokens.HomeDesign
import run.jianyun.coplay.ui.components.CoPlayArtwork
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens

@SuppressLint("ViewConstructor")
internal class HomeHeader(
    context: Context,
    private val palette: CoPlayPalette,
    private val compact: Boolean,
    onTheme: () -> Unit,
    onSettings: () -> Unit,
    onCarHome: () -> Unit,
) : LinearLayout(context) {
    val appearanceButton: ImageButton
    private val matte = !palette.systemBarIconsAreDark

    init {
        id = R.id.homeHeaderBar
        orientation = HORIZONTAL
        if (matte) background = CoPlayArtwork.headerPanorama(context, palette)
        gravity = Gravity.CENTER_VERTICAL
        val inset = HomeKit.dp(context, CoPlayTokens.Space.pageH)
        setPaddingRelative(if (matte && !compact) HomeKit.dp(context, HomeDesign.headerStart) else inset, 0, inset, 0)
        val brandIcon = ImageView(context).apply {
            id = R.id.headerBrandIcon
            setImageResource(R.drawable.ic_cp_brand)
            if (matte) imageTintList = ColorStateList.valueOf(palette.accent)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val headerBrandTitle = TextView(context).apply {
            id = R.id.headerBrandTitle
            setTextColor(palette.primaryText)
            text = context.getString(R.string.app_name)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) CoPlayTokens.Type.body else CoPlayTokens.Type.headerBrand)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(HomeKit.dp(context, if (matte && !compact) HomeDesign.headerBrandGap else CoPlayTokens.Space.tilePaddingV), 0, 0, 0)
        }
        val headerClock = TextClock(context).apply {
            id = R.id.headerClock
            setTextColor(palette.primaryText)
            format12Hour = "HH:mm"
            format24Hour = "HH:mm"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (matte && !compact) HomeDesign.headerClock else CoPlayTokens.Type.headerClock)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER_VERTICAL
        }
        appearanceButton = ImageButton(context).apply {
            id = R.id.headerThemeButton
            background = null
            setOnClickListener { onTheme() }
            val light = palette.systemBarIconsAreDark
            setImageResource(if (light) R.drawable.ic_cp_moon else R.drawable.ic_cp_sun)
            contentDescription = context.getString(if (light) R.string.settings_switch_to_dark_appearance else R.string.settings_switch_to_light_appearance)
            imageTintList = ColorStateList.valueOf(if (matte) palette.secondaryText else palette.accent)
            foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayTokens.Radius.pill)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(HomeKit.dp(context, 12), HomeKit.dp(context, 12), HomeKit.dp(context, 12), HomeKit.dp(context, 12))
            stateListAnimator = null
        }
        val headerSettingsButton = pillButton(
            R.id.headerSettingsButton, R.string.settings, if (matte) R.drawable.ic_dp_advanced else R.drawable.ic_cp_settings,
        ).apply { setOnClickListener { onSettings() } }
        val headerCarHomeButton = pillButton(R.id.headerCarHomeButton, R.string.car_home, R.drawable.ic_cp_car_home).apply { setOnClickListener { onCarHome() } }
        val brandWidth = HomeKit.dp(context, if (matte && !compact) HomeDesign.headerBrandIcon else CoPlayTokens.Size.headerBrandIcon)
        val brandHeight = HomeKit.dp(context, CoPlayTokens.Size.headerBrandIcon)
        addView(brandIcon, LinearLayout.LayoutParams(brandWidth, brandHeight))
        addView(headerBrandTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(
            headerClock,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = HomeKit.dp(context, 18)
            },
        )
        addView(
            appearanceButton,
            LinearLayout.LayoutParams(HomeKit.dp(context, CoPlayTokens.Touch.minimum), HomeKit.dp(context, CoPlayTokens.Touch.minimum)).apply {
                marginEnd = HomeKit.dp(context, 10)
            },
        )
        if (matte && !compact) addDivider()
        addView(
            headerSettingsButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                HomeKit.dp(context, CoPlayTokens.Size.headerAction),
            ).apply {
                marginEnd = HomeKit.dp(context, 10)
            },
        )
        if (matte && !compact) addDivider()
        addView(
            headerCarHomeButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                HomeKit.dp(context, CoPlayTokens.Size.headerAction),
            ),
        )
    }

    private fun addDivider() {
        addView(View(context).apply {
            setBackgroundColor(palette.divider)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(HomeKit.dp(context, CoPlayTokens.Border.width), HomeKit.dp(context, CoPlayTokens.Icon.cardHeader)))
    }

    private fun pillButton(viewId: Int, labelRes: Int, iconRes: Int): Button = Button(context).apply {
        id = viewId
        isAllCaps = false
        text = context.getString(labelRes)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (matte && !compact) HomeDesign.headerAction else CoPlayTokens.Type.actionCompact)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        compoundDrawablePadding = HomeKit.dp(context, 8)
        setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        setPadding(HomeKit.dp(context, 18), 0, HomeKit.dp(context, 18), 0)
        minWidth = 0
        stateListAnimator = null
        stylePill(this)
        if (compact) {
            contentDescription = context.getString(labelRes)
            text = ""
            compoundDrawablePadding = 0
            setPadding(0, 0, 0, 0)
            minWidth = HomeKit.dp(context, CoPlayTokens.Touch.minimum)
        }
    }

    private fun stylePill(button: Button) {
        button.setTextColor(palette.primaryText)
        button.compoundDrawablesRelative.forEach { it?.setTint(palette.primaryText) }
        button.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            if (matte) null else CoPlaySurfaceViews.surfaceDrawable(
                context,
                palette.panel,
                HomeKit.blendBorder(palette),
                CoPlayUiTokens.PILL_RADIUS_DP,
            ),
            CoPlaySurfaceViews.surfaceDrawable(context, Color.WHITE, null, CoPlayUiTokens.PILL_RADIUS_DP),
        )
        button.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayUiTokens.PILL_RADIUS_DP)
    }
}
