// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.ui.theme.CoPlayTheme
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.tokens.CoPlayTokens.DarkMaterial

@SuppressLint("ViewConstructor")
internal class StatusChip @JvmOverloads constructor(
    context: Context,
    private var palette: CoPlayPalette,
    text: CharSequence = "",
    tone: Tone = Tone.NEUTRAL,
    withDot: Boolean = true,
) : LinearLayout(context), CoPlayTheme.Aware {

    enum class Tone { NEUTRAL, ACCENT, SUCCESS, WARNING, DANGER }

    private val dot: View = View(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val label: TextView = TextView(context).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, CoPlayTokens.Type.chip)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
    }
    private var tone: Tone = tone
    private val showDot: Boolean = withDot

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = CoPlayTokens.dp(context, CoPlayTokens.Space.gapSmall)
        val padV = CoPlayTokens.dp(context, 6)
        setPadding(padH, padV, padH, padV)
        if (showDot) {
            addView(
                dot,
                LayoutParams(
                    CoPlayTokens.dp(context, CoPlayTokens.Size.accentDot),
                    CoPlayTokens.dp(context, CoPlayTokens.Size.accentDot),
                ).apply { marginEnd = CoPlayTokens.dp(context, 7) },
            )
        }
        addView(label)
        bind(text, tone)
    }

    fun bind(text: CharSequence, tone: Tone) {
        this.tone = tone
        label.text = text
        paint()
    }

    fun text(): CharSequence = label.text

    override fun applyTheme(colors: CoPlayPalette) {
        palette = colors
        paint()
    }

    private fun paint() {
        val (foreground, fill) = when (tone) {
            Tone.NEUTRAL -> palette.secondaryText to palette.button
            Tone.ACCENT -> palette.accent to palette.accentSoft
            Tone.SUCCESS -> palette.success to palette.successSoft
            Tone.WARNING -> palette.warning to palette.warningSoft
            Tone.DANGER -> palette.danger to palette.dangerSoft
        }
        label.setTextColor(foreground)
        dot.visibility = if (showDot) VISIBLE else GONE
        (dot.background as? android.graphics.drawable.GradientDrawable)?.setColor(foreground)
            ?: run {
                dot.background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(foreground)
                }
            }
        background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill,
            null,
            CoPlayTokens.Radius.pill,
        )
        contentDescription = label.text
    }
}

@SuppressLint("ViewConstructor")
internal class ActionButton @JvmOverloads constructor(
    context: Context,
    private var palette: CoPlayPalette,
    kind: Kind = Kind.PRIMARY,
    private val radiusDp: Int = CoPlayTokens.Radius.control,
) : android.widget.Button(context, null, android.R.attr.buttonStyle), CoPlayTheme.Aware {

    enum class Kind { PRIMARY, SECONDARY, DANGER }

    private var kind: Kind = kind

    var icon: Drawable? = null
        set(value) {
            field = value?.mutate()
            updateIcon()
        }
    var iconTint: ColorStateList? = null
        set(value) {
            field = value
            updateIcon()
        }
    var iconSize: Int = 0
        set(value) {
            field = value
            updateIcon()
        }
    var iconPadding: Int = 0
        set(value) {
            field = value
            updateIcon()
        }
    private var iconLeft = 0

    init {
        isAllCaps = false
        stateListAnimator = null
        gravity = Gravity.CENTER
        letterSpacing = LABEL_LETTER_SPACING
        maxWidth = CoPlayTokens.dp(context, MAX_WIDTH_DP)
        iconPadding = CoPlayTokens.dp(context, CoPlayTokens.Space.gapTiny)
        iconSize = CoPlayTokens.dp(context, if (kind == Kind.PRIMARY) CoPlayTokens.Icon.sheet else CoPlayTokens.Icon.control)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        minHeight = CoPlayTokens.dp(context, CoPlayTokens.Touch.minimum)
        minimumHeight = minHeight
        setPadding(
            CoPlayTokens.dp(context, CoPlayTokens.Space.gapSmall),
            0,
            CoPlayTokens.dp(context, CoPlayTokens.Space.gapSmall),
            0,
        )
        paint()
    }

    fun bind(label: CharSequence, iconRes: Int?, kind: Kind = this.kind, onClick: (() -> Unit)? = null) {
        this.kind = kind
        text = label
        icon = iconRes?.let { context.getDrawable(it) }
        if (onClick != null) setOnClickListener { onClick() }
        paint()
    }

    override fun applyTheme(colors: CoPlayPalette) {
        palette = colors
        paint()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        positionIcon()
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        positionIcon()
    }

    private fun paint() {
        applyCockpitAction(palette, kind, radiusDp)
        iconTint = ColorStateList.valueOf(currentTextColor)
    }

    private fun positionIcon() {
        val drawable = icon ?: return
        if (width == 0) return
        val layout = layout
        val textWidth = if (layout == null) 0 else (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) }?.toInt() ?: 0
        val offset = ((width - textWidth - paddingStart - paddingEnd - iconSize - iconPadding) / 2).coerceAtLeast(0)
        val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) -offset else offset
        if (left == iconLeft && drawable.bounds.width() == iconSize) return
        iconLeft = left
        updateIcon()
    }

    private fun updateIcon() {
        val drawable = icon
        if (drawable == null) {
            setCompoundDrawablesRelative(null, null, null, null)
            compoundDrawablePadding = 0
            return
        }
        drawable.setTintList(iconTint)
        val size = if (iconSize > 0) iconSize else drawable.intrinsicWidth
        drawable.setBounds(iconLeft, 0, iconLeft + size, size)
        compoundDrawablePadding = iconPadding
        setCompoundDrawablesRelative(drawable, null, null, null)
    }

    private companion object {
        const val LABEL_LETTER_SPACING = 0.00714286f
        const val MAX_WIDTH_DP = 320
    }
}

internal fun android.widget.Button.applyCockpitAction(
    palette: CoPlayPalette,
    kind: ActionButton.Kind,
    radiusDp: Int = CoPlayTokens.Radius.control,
) {
    val radius = if (palette.systemBarIconsAreDark || radiusDp != CoPlayTokens.Radius.control) radiusDp else DarkMaterial.controlRadius
    val textColor: Int
    val fill: android.graphics.drawable.GradientDrawable
    when (kind) {
        ActionButton.Kind.PRIMARY -> {
            textColor = palette.onAccent
            fill = CoPlaySurfaceViews.primaryGradientDrawable(
                context,
                palette,
                CoPlayTokens.dpf(context, radius.toFloat()),
            )
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, CoPlayTokens.Type.action)
        }
        ActionButton.Kind.SECONDARY -> {
            textColor = palette.primaryText
            fill = CoPlaySurfaceViews.secondaryActionDrawable(context, palette, radius)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (resources.configuration.fontScale >= 1.25f) CoPlayTokens.Type.actionCompact else CoPlayTokens.Type.actionSecondary)
        }
        ActionButton.Kind.DANGER -> {
            textColor = palette.automotiveDanger
            fill = if (palette.systemBarIconsAreDark) {
                CoPlaySurfaceViews.surfaceDrawable(context, palette.automotiveDangerSurface, palette.automotiveDanger, radius)
            } else {
                CoPlaySurfaceViews.panelTileDrawable(context, palette, radius)
            }
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (resources.configuration.fontScale >= 1.25f) CoPlayTokens.Type.actionCompact else CoPlayTokens.Type.actionSecondary)
        }
    }
    setTextColor(textColor)
    background = object : android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(palette.ripple),
        CoPlayArtwork.material(context, palette, fill, radius, accentShadow = kind == ActionButton.Kind.PRIMARY),
        CoPlaySurfaceViews.surfaceDrawable(context, Color.WHITE, null, radius),
    ) {
        override fun getIntrinsicWidth() = -1
        override fun getIntrinsicHeight() = -1
    }
    setForeground(CoPlaySurfaceViews.focusRingDrawable(context, palette, radius))
}
