// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.core.view.doOnLayout
import android.widget.Switch
import run.jianyun.coplay.settings.SettingsTheme
import run.jianyun.coplay.settings.SettingsWidgets
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import kotlin.math.roundToInt

/**
 * Generic CoPlay view-building helpers (palette tokens, dp, cards, rows, labels, buttons' shape/ring).
 * Extracted verbatim from [CoPlayActivity] (C2 refactor) into a base class so the monolith shrinks
 * while every existing unqualified call site keeps resolving — no call-site churn.
 * Concrete screens provide [palette]; page renderers added later can reuse the same kit via a Host.
 */
internal abstract class CoPlayViewBuilders : ComponentActivity() {
    internal abstract val palette: CoPlayPalette
    /** Sink used by [button] to register settings-search titles while a page is being built. */
    protected var searchIndexSink: MutableList<String>? = null

    protected fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    protected fun card() = column().apply {
        background = CoPlaySurfaceViews.cockpitCardDrawable(this@CoPlayViewBuilders, palette)
        setPadding(
            dp(CoPlayUiTokens.CARD_PADDING_H_DP), dp(CoPlayUiTokens.CARD_PADDING_V_DP),
            dp(CoPlayUiTokens.CARD_PADDING_H_DP), dp(CoPlayUiTokens.CARD_PADDING_V_DP),
        )
    }

    protected fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    protected fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    protected fun label(value: String, size: Int, color: Int, bold: Boolean = false, centreGlyphs: Boolean = false) =
        (if (centreGlyphs) HeaderTitleView(this) else TextView(this)).apply {
            text = value; textSize = size.toFloat(); setTextColor(color); gravity = Gravity.CENTER_VERTICAL
            typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    protected fun layoutCornerRadius(): Float = dp(CoPlayUiTokens.CONTROL_RADIUS_DP).toFloat()

    protected fun buttonShape(color: Int, stroke: Int, heightPx: Int = 0) = rounded(color, stroke).apply {
        cornerRadius = if (heightPx > 0) minOf(dp(15).toFloat(), heightPx * 0.28f) else layoutCornerRadius()
    }

    protected fun buttonFocusRing() = focusRing(
        (layoutCornerRadius() / resources.displayMetrics.density).roundToInt(),
    )

    protected fun focusRing(radiusDp: Int = 20) = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            setColor(Color.TRANSPARENT); cornerRadius = dp(radiusDp).toFloat(); setStroke(dp(3), FOCUS_RING)
        })
    }

    protected fun rounded(color: Int, stroke: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(CoPlayUiTokens.CARD_RADIUS_DP).toFloat()
        setStroke(dp(1).coerceAtLeast(1), stroke)
    }

    protected val BG get() = palette.background
    protected val SURFACE get() = palette.surface
    protected val BUTTON get() = palette.button
    protected val BORDER get() = palette.outline
    protected val ACCENT get() = palette.accent
    protected val ON_ACCENT get() = palette.onAccent
    protected val RAIL_SELECTED get() = palette.railSelected
    protected val RAIL_SELECTED_BORDER get() = palette.railSelectedOutline
    protected val TEXT get() = palette.primaryText
    protected val MUTED get() = palette.secondaryText
    protected val WARNING get() = palette.warning
    protected val READY get() = palette.success
    protected val RIPPLE get() = palette.ripple
    protected val FOCUS_RING get() = palette.focusRing

    private companion object {
        private const val SPACER = "spacer"
        private const val SETTINGS_CONTROL_INSET_DP = 16
        private const val SETTINGS_NOTE_GAP_DP = 12
    }

    protected fun headerIconSize(compact: Boolean) = dp(if (compact) 20 else 24)

    protected fun headerButton(title: String, icon: Int, compact: Boolean, click: () -> Unit) = button(title, false, click).apply {
        alignVisibleGlyphs = false
        if (compact) textSize = 16f
        includeFontPadding = false
        setTextColor(TEXT)
        setSingleLine(true)
        gravity = Gravity.CENTER
        val iconSize = headerIconSize(compact)
        val drawable = getDrawable(icon)?.mutate()?.apply {
            setTint(TEXT)
            setBounds(0, 0, iconSize, iconSize)
        }
        setCompoundDrawablesRelative(drawable, null, null, null)
        compoundDrawablePadding = dp(8)
        setPadding(dp(if (compact) 14 else 18), 0, dp(if (compact) 14 else 18), 0)
        doOnLayout {
            val pill = CoPlaySurfaceViews.glassTileDrawable(this@CoPlayViewBuilders, palette, active = false, radiusDp = CoPlayUiTokens.PILL_RADIUS_DP)
            background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), pill, null)
            foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
            // Use the same text alignment reference as other buttons in this locale.
            if (baseline >= 0 && text.isNotEmpty()) {
                val glyphCentre = textAlignmentCentreY()
                val drawableCentre = paddingTop + (height - paddingTop - paddingBottom) / 2f
                val offset = (glyphCentre - drawableCentre).roundToInt()
                drawable?.setBounds(0, offset, iconSize, iconSize + offset)
                // Move the aligned icon/text group to the button's visual centre.
                contentOffsetY = drawableCentre - glyphCentre
                invalidate()
            }
        }
    }


    protected fun button(title: String, primary: Boolean, click: () -> Unit) = SettingButton(this, MUTED, ACCENT).apply {
        val choiceRow = !primary && title.contains(VALUE_SEPARATOR)
        val fill = when {
            primary -> ACCENT
            choiceRow -> palette.surfaceElevated
            else -> BUTTON
        }
        val stroke = when {
            primary -> ACCENT
            choiceRow -> palette.divider
            else -> BORDER
        }
        fun shapeFor(h: Int) = if (primary) {
            val radius = if (h > 0) minOf(dp(16).toFloat(), h * 0.28f) else layoutCornerRadius()
            CoPlaySurfaceViews.primaryGradientDrawable(this@CoPlayViewBuilders, palette, radius)
        } else {
            buttonShape(fill, stroke, h)
        }
        isAllCaps = false; textSize = 17f; setTextColor(if (primary) ON_ACCENT else TEXT)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), shapeFor(0), null)
        setPadding(dp(18), 0, dp(18), 0); minHeight = dp(54); stateListAnimator = null
        compoundDrawablePadding = dp(12)
        foreground = buttonFocusRing()
        text = title
        searchIndexSink?.add(title.substringBefore(VALUE_SEPARATOR))
        setOnClickListener { click() }
        doOnLayout {
            val shape = shapeFor(height)
            background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), shape, null)
            foreground = focusRing((shape.cornerRadius / resources.displayMetrics.density).roundToInt())
        }
    }

    protected fun compactActionButton(title: String, primary: Boolean, click: () -> Unit) =
        button(title, primary, click).apply {
            action = true
            text = title
            textSize = 15f
            minHeight = dp(46)
            setPadding(dp(20), 0, dp(20), 0)
        }

    protected fun iconButton(icon: Int, description: String, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(ACCENT)
        contentDescription = description
        scaleType = ImageView.ScaleType.CENTER
        setPadding(dp(12), dp(12), dp(12), dp(12))
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        stateListAnimator = null
        background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(RIPPLE),
            CoPlaySurfaceViews.glassTileDrawable(this@CoPlayViewBuilders, palette, active = false, radiusDp = CoPlayUiTokens.PILL_RADIUS_DP),
            null,
        )
        foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
        setOnClickListener { click() }
    }

    // For an action whose label happens to contain the separator, such as "Turn on … · ADB".
    protected fun actionButton(title: String, primary: Boolean, click: () -> Unit) =
        button(title, primary, click).apply { action = true; text = title }

    // Remote and D-pad users need to see where they are; touch mode never shows it.
    protected fun matchButton(top: Int = 0, height: Int = 68) = LinearLayout.LayoutParams(-1, dp(height)).apply { topMargin = dp(top) }
    protected fun space(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)); tag = SPACER }
    protected fun toggle(parent: LinearLayout, title: String, description: String, value: Boolean, enabled: Boolean = true, save: (Boolean) -> Unit): Switch {
        searchIndexSink?.add(title)
        val result = SettingsWidgets.createSwitchRow(
            context = this,
            label = title,
            description = description,
            checked = value,
            theme = SettingsTheme.card(palette),
            contentDescription = title,
            enabled = enabled,
            onChanged = save,
        )
        parent.addView(result.rowView)
        return result.switch
    }

    /**
     * The one-line explanation under a choice row: same 16 dp inset as the control's text so the two
     * line up, and a bottom gap so the note does not touch the control below it.
     */
    protected fun choiceNote(value: String) = label(value, 13, MUTED).apply {
        setPadding(
            dp(SETTINGS_CONTROL_INSET_DP), 0,
            dp(SETTINGS_CONTROL_INSET_DP), dp(SETTINGS_NOTE_GAP_DP),
        )
    }
}
