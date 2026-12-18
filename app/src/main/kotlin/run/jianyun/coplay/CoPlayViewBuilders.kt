// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import android.widget.Switch
import androidx.core.view.doOnLayout
import run.jianyun.coplay.settings.SettingsTheme
import run.jianyun.coplay.settings.SettingsWidgets
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens
import run.jianyun.coplay.ui.components.applyAutomotiveText
import kotlin.math.roundToInt

internal abstract class CoPlayViewBuilders : ComponentActivity() {
    internal abstract val palette: CoPlayPalette
    internal var searchIndexSink: ((String) -> Unit)? = null

    internal val BG get() = palette.background
    internal val SURFACE get() = palette.surface
    internal val BUTTON get() = palette.button
    internal val BORDER get() = palette.outline
    internal val ACCENT get() = palette.accent
    internal val ON_ACCENT get() = palette.onAccent
    internal val RAIL_SELECTED get() = palette.railSelected
    internal val RAIL_SELECTED_BORDER get() = palette.railSelectedOutline
    internal val TEXT get() = palette.primaryText
    internal val MUTED get() = palette.secondaryText
    internal val WARNING get() = palette.warning
    internal val READY get() = palette.success
    internal val RIPPLE get() = palette.ripple
    internal val FOCUS_RING get() = palette.focusRing

    internal fun dp(value: Int): Int = CoPlayUiTokens.dp(this, value)

    internal fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    }

    internal fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    }

    internal fun card(): LinearLayout = column().apply {
        background = CoPlayArtwork.cardSurface(context, palette)
        val horizontal = dp(CoPlayUiTokens.CARD_PADDING_H_DP)
        val vertical = dp(CoPlayUiTokens.CARD_PADDING_V_DP)
        setPadding(horizontal, vertical, horizontal, vertical)
    }

    internal fun label(value: String, size: Int, color: Int, bold: Boolean = false, centreGlyphs: Boolean = false): TextView {
        val label = if (centreGlyphs) HeaderTitleView(this) else TextView(this)
        return label.apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL
            setLineSpacing(dp(3).toFloat(), 1f)
        }
    }

    internal fun settingsLabel(value: String, role: AutomotiveText, color: Int = TEXT): TextView =
        TextView(this).apply {
            text = value
            applyAutomotiveText(role)
            setTextColor(color)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }

    internal fun layoutCornerRadius(): Float = dp(CoPlayUiTokens.CONTROL_RADIUS_DP).toFloat()

    internal fun rounded(color: Int, stroke: Int): GradientDrawable =
        CoPlaySurfaceViews.surfaceDrawable(this, color, stroke, CoPlayUiTokens.CARD_RADIUS_DP)

    internal fun buttonShape(color: Int, stroke: Int, heightPx: Int = 0): GradientDrawable =
        rounded(color, stroke).apply {
            cornerRadius = if (heightPx > 0) minOf(dp(15).toFloat(), heightPx * 0.28f) else layoutCornerRadius()
        }

    internal fun focusRing(radiusDp: Int = 20): StateListDrawable =
        CoPlaySurfaceViews.focusRingDrawable(this, palette, radiusDp)

    internal fun buttonFocusRing(): StateListDrawable = focusRing(CoPlayUiTokens.CONTROL_RADIUS_DP)

    internal fun headerIconSize(compact: Boolean): Int = dp(if (compact) 20 else 24)

    private fun ripple(content: Drawable): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(RIPPLE), content, null)

    private fun pill(): RippleDrawable =
        ripple(CoPlaySurfaceViews.glassTileDrawable(this, palette, radiusDp = CoPlayUiTokens.PILL_RADIUS_DP))

    internal fun button(title: String, primary: Boolean, click: () -> Unit): SettingButton {
        val prefix = title.substringBefore(" · ")
        searchIndexSink?.invoke(prefix)
        return SettingButton(this, MUTED, ACCENT, primary).apply {
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = 17f
            text = title
            setTextColor(if (primary) ON_ACCENT else TEXT)
            minHeight = dp(54)
            compoundDrawablePadding = dp(12)
            stateListAnimator = null

            fun surface(heightPx: Int): GradientDrawable = when {
                primary -> {
                    val radius = if (heightPx > 0) minOf(dp(16).toFloat(), heightPx * 0.28f) else layoutCornerRadius()
                    CoPlaySurfaceViews.primaryGradientDrawable(context, palette, radius)
                }
                prefix != title -> buttonShape(palette.surfaceElevated, palette.divider, heightPx)
                else -> buttonShape(BUTTON, BORDER, heightPx)
            }

            background = ripple(surface(0))
            foreground = buttonFocusRing()
            setPadding(dp(18), 0, dp(18), 0)
            setOnClickListener { click() }
            doOnLayout {
                if (!automotiveStyled) {
                    val measuredSurface = surface(height)
                    background = ripple(measuredSurface)
                    foreground = focusRing((measuredSurface.cornerRadius / resources.displayMetrics.density).roundToInt())
                }
            }
        }
    }

    internal fun actionButton(title: String, primary: Boolean, click: () -> Unit): SettingButton =
        button(title, primary, click).apply {
            action = true
            text = title
        }

    internal fun compactActionButton(title: String, primary: Boolean, click: () -> Unit): SettingButton =
        actionButton(title, primary, click).apply {
            applyAutomotiveStyle(palette)
            applyAutomotiveText(AutomotiveText.STATUS)
            minHeight = dp(CoPlayUiTokens.HIT_TARGET_DP)
            minimumHeight = minHeight
            val inset = dp(CoPlayUiTokens.AUTOMOTIVE_GAP_DP)
            setPaddingRelative(inset, dp(CoPlayUiTokens.COMPACT_GAP_DP), inset, dp(CoPlayUiTokens.COMPACT_GAP_DP))
        }

    internal fun iconButton(icon: Int, description: String, click: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(ACCENT)
            contentDescription = description
            scaleType = ImageView.ScaleType.CENTER
            stateListAnimator = null
            background = pill()
            foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
            val inset = dp(12)
            setPadding(inset, inset, inset, inset)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setOnClickListener { click() }
        }

    internal fun headerButton(title: String, icon: Int, compact: Boolean, click: () -> Unit): SettingButton =
        button(title, false, click).apply {
            alignVisibleGlyphs = false
            if (compact) textSize = 16f
            includeFontPadding = false
            setSingleLine(true)
            gravity = Gravity.CENTER
            setTextColor(TEXT)
            val inset = dp(if (compact) 14 else 18)
            setPaddingRelative(inset, 0, inset, 0)
            val edge = headerIconSize(compact)
            val glyph = context.getDrawable(icon)?.mutate()?.apply {
                setTint(TEXT)
                setBounds(0, 0, edge, edge)
            }
            setCompoundDrawablesRelative(glyph, null, null, null)
            compoundDrawablePadding = dp(8)
            doOnLayout {
                if (!automotiveStyled) {
                    background = pill()
                    foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
                }
            }
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (!automotiveStyled) {
                    val center = paddingTop + (height - paddingTop - paddingBottom) * 0.5f
                    contentOffsetY = center - textAlignmentCentreY()
                    val top = -contentOffsetY.roundToInt()
                    glyph?.setBounds(0, top, edge, top + edge)
                }
            }
        }

    internal fun settingsHeaderAction(icon: Int, title: String, iconOnly: Boolean, click: () -> Unit): View {
        if (iconOnly) {
            return iconButton(icon, title, click).apply {
                imageTintList = ColorStateList.valueOf(TEXT)
                background = CoPlaySurfaceViews.automotiveRipple(
                    context, palette, android.graphics.Color.TRANSPARENT, null, CoPlayUiTokens.PILL_RADIUS_DP,
                )
                minimumWidth = dp(CoPlayUiTokens.HIT_TARGET_DP)
                minimumHeight = minimumWidth
            }
        }
        return actionButton(title, false, click).apply {
            applyAutomotiveStyle(palette, header = true)
            val edge = dp(CoPlayUiTokens.INLINE_ICON_DP)
            val glyph = context.getDrawable(icon)?.mutate()?.apply {
                setTint(TEXT)
                setBounds(0, 0, edge, edge)
            }
            setCompoundDrawablesRelative(glyph, null, null, null)
        }
    }

    internal fun matchButton(top: Int = 0, height: Int = 68): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH_PARENT, dp(height)).apply { topMargin = dp(top) }

    internal fun space(height: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
        tag = "spacer"
    }

    internal fun choiceNote(value: String): TextView = label(value, 13, MUTED).apply {
        setPadding(dp(16), 0, dp(16), dp(12))
    }

    internal fun toggle(
        parent: LinearLayout,
        title: String,
        description: String,
        value: Boolean,
        enabled: Boolean = true,
        save: (Boolean) -> Unit,
    ): Switch {
        val control = SettingsWidgets.createSwitchRow(
            this, title, description, value, SettingsTheme.card(palette),
            contentDescription = title, enabled = enabled, onChanged = save,
        )
        parent.addView(control.rowView)
        searchIndexSink?.invoke(title)
        return control.switch
    }
}
