package run.jianyun.coplay.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlayUiTokens as Tokens
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.applyAutomotiveText
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

object SettingsWidgets {

    private fun TextView.applyTextStyle(context: Context, theme: SettingsTheme, bold: Boolean = false) {
        if (theme.isOverlay) {
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            includeFontPadding = false
        } else {
            typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL
            setLineSpacing(theme.dp(context, 3).toFloat(), 1f)
        }
    }

    data class SwitchRowResult(
        val rowView: View,
        val switch: Switch,
    )

    /**
     * Replaces the platform switch with a crisp 60x34dp OEM pill track and 28dp thumb,
     * so ON/OFF state reads clearly at arm's length in both dark and light cockpit lighting.
     */
    fun applyLargeSwitchStyle(switch: Switch, thumbOn: Int, thumbOff: Int, trackOn: Int, trackOff: Int) {
        val density = switch.resources.displayMetrics.density
        fun px(value: Int) = (value * density).roundToInt().coerceAtLeast(1)
        val thumbInset = px(3)
        switch.thumbDrawable = InsetDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(px(28), px(28))
                setColor(Color.WHITE)
            },
            thumbInset,
        )
        switch.trackDrawable = GradientDrawable().apply {
            cornerRadius = px(17).toFloat()
            setSize(px(60), px(34))
            setColor(Color.WHITE)
            alpha = (0.72f * 255).roundToInt()
        }
        switch.switchMinWidth = px(60)
        switch.showText = false
        switch.thumbTintList = switchStates(thumbOn, thumbOff)
        switch.trackTintList = switchStates(trackOn, trackOff)
    }

    private fun switchStates(on: Int, off: Int) = ColorStateList(
        arrayOf(
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(),
        ),
        intArrayOf(ColorUtils.setAlphaComponent(off, 0x61), on, off),
    )

    fun createSwitchRow(
        context: Context,
        label: String,
        description: String,
        checked: Boolean,
        theme: SettingsTheme,
        contentDescription: String = label,
        enabled: Boolean = true,
        onChanged: (Boolean) -> Unit,
    ): SwitchRowResult {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val switch = RowOwnedSwitch(context).apply {
            isChecked = checked
            this.contentDescription = contentDescription
            isEnabled = enabled
            applyLargeSwitchStyle(this, theme.accent, theme.textSecondary, theme.accentTrack, theme.trackOff)
            if (!theme.isOverlay) minHeight = theme.dp(context, 56)
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }

        if (theme.isOverlay) {
            val labelView = TextView(context).apply {
                text = label
                textSize = 18f
                setTextColor(theme.textSecondary)
                applyTextStyle(context, theme)
            }
            row.addView(labelView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(switch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        } else {
            row.setPadding(0, theme.dp(context, 12), 0, theme.dp(context, 12))
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            val labelView = TextView(context).apply {
                text = label
                textSize = 18f
                setTextColor(theme.textPrimary)
                applyTextStyle(context, theme, bold = true)
            }
            val descView = TextView(context).apply {
                text = description
                textSize = 14f
                setTextColor(theme.textSecondary)
                setPadding(0, theme.dp(context, 6), theme.dp(context, 16), 0)
                applyTextStyle(context, theme)
            }
            textCol.addView(labelView)
            textCol.addView(descView.apply { if (description.isBlank()) visibility = View.GONE })
            row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(switch)
            // The whole row is the target; the switch stays out of the focus order so D-pad stops once.
            switch.isFocusable = false
            row.isFocusable = true
            row.background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(theme.ripple), null, android.graphics.drawable.ColorDrawable(Color.WHITE))
            row.foreground = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    cornerRadius = theme.dp(context, 12).toFloat()
                    setStroke(theme.dp(context, 3), theme.focusRing)
                })
            }
            row.setOnClickListener { if (switch.isEnabled) switch.toggle() }
            switch.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            row.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name
                    info.isCheckable = true
                    info.isChecked = switch.isChecked
                    info.isEnabled = switch.isEnabled
                }
            }
        }

        return SwitchRowResult(row, switch)
    }

    private class RowOwnedSwitch(context: Context) : Switch(context) {
        var hitTarget: View? = null
        override fun onTouchEvent(event: MotionEvent): Boolean =
            if (hitTarget == null) super.onTouchEvent(event) else false

        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            hitTarget?.isEnabled = enabled
        }
    }

    /** Upgrades the settings-page variant; keep the safe-area editor and setup guide independent. */
    internal fun applyAutomotiveSwitchRow(row: LinearLayout, palette: CoPlayPalette): Boolean {
        val control = row.getChildAt(1) as? RowOwnedSwitch ?: return false
        val textColumn = row.getChildAt(0) as? LinearLayout ?: return false
        val title = textColumn.getChildAt(0) as? TextView ?: return false
        val detail = textColumn.getChildAt(1) as? TextView ?: return false
        fun dp(value: Int) = Tokens.dp(row.context, value)
        row.minimumHeight = dp(Tokens.SETTINGS_ROW_MIN_HEIGHT_DP)
        row.setPaddingRelative(dp(Tokens.AUTOMOTIVE_INSET_DP), dp(Tokens.COMPACT_GAP_DP),
            dp(Tokens.AUTOMOTIVE_INSET_DP), dp(Tokens.COMPACT_GAP_DP))
        row.background = CoPlaySurfaceViews.automotiveRipple(row.context, palette, palette.surface, stroke = null)
        row.foreground = CoPlaySurfaceViews.focusRingDrawable(row.context, palette, Tokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
        title.applyAutomotiveText(AutomotiveText.ROW_TITLE)
        detail.applyAutomotiveText(AutomotiveText.BODY)
        detail.setTextColor(palette.automotiveSecondaryText)
        detail.setPaddingRelative(0, dp(Tokens.COMPACT_GAP_DP), 0, 0)
        textColumn.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        (control.layoutParams as LinearLayout.LayoutParams).marginStart = dp(Tokens.AUTOMOTIVE_GAP_DP)
        applyLargeSwitchStyle(control, palette.onAccent, Color.WHITE, palette.accent, palette.automotiveOutline)
        control.trackDrawable.alpha = 255
        control.isClickable = false
        control.isLongClickable = false
        control.hitTarget = row
        row.isEnabled = control.isEnabled
        row.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Switch::class.java.name
                info.isCheckable = true
                info.isChecked = control.isChecked
                info.contentDescription = listOf(title.text, detail.text).filter { it.isNotBlank() }.joinToString(". ")
            }
        }
        return true
    }
}
