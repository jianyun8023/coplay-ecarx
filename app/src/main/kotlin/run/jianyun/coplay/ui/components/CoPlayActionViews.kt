// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.components

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.ui.theme.CoPlayTheme
import run.jianyun.coplay.ui.tokens.CoPlayTokens

/**
 * Pill-shaped status chip shared by the connection, navigation and media cards.
 *
 * Renders "● 文案" (optional leading dot) from semantic [Tone] only, so a palette or token change
 * reaches every chip at once. Tones never come from the component itself: the caller passes the
 * business state (connected, guiding, warning …) and the chip maps it to tokens.
 */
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

/**
 * Primary / secondary / danger action button built from tokens.
 *
 * `PRIMARY` uses the kit's `accent -> accentEnd` gradient with a trailing chevron, `SECONDARY` the
 * panel surface, `DANGER` the danger-soft surface. Every variant keeps a >= 64dp touch target.
 */
internal class ActionButton @JvmOverloads constructor(
    context: Context,
    private var palette: CoPlayPalette,
    kind: Kind = Kind.PRIMARY,
    private val radiusDp: Int = CoPlayTokens.Radius.control,
) : com.google.android.material.button.MaterialButton(context), CoPlayTheme.Aware {

    enum class Kind { PRIMARY, SECONDARY, DANGER }

    private var kind: Kind = kind

    init {
        isAllCaps = false
        stateListAnimator = null
        gravity = Gravity.CENTER
        iconGravity = ICON_GRAVITY_TEXT_START
        iconPadding = CoPlayTokens.dp(context, CoPlayTokens.Space.gapTiny)
        iconSize = CoPlayTokens.dp(context, if (kind == Kind.PRIMARY) CoPlayTokens.Icon.sheet else CoPlayTokens.Icon.control)
        backgroundTintList = null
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
        icon = iconRes?.let { context.getDrawable(it)?.mutate() }
        if (onClick != null) setOnClickListener { onClick() }
        paint()
    }

    override fun applyTheme(colors: CoPlayPalette) {
        palette = colors
        paint()
    }

    private fun paint() {
        applyCockpitAction(palette, kind, radiusDp)
        iconTint = android.content.res.ColorStateList.valueOf(currentTextColor)
    }
}

internal fun android.widget.Button.applyCockpitAction(
    palette: CoPlayPalette,
    kind: ActionButton.Kind,
    radiusDp: Int = CoPlayTokens.Radius.control,
) {
    val textColor: Int
    val fill: android.graphics.drawable.GradientDrawable
    when (kind) {
        ActionButton.Kind.PRIMARY -> {
            textColor = palette.onAccent
            fill = CoPlaySurfaceViews.primaryGradientDrawable(
                context,
                palette,
                CoPlayTokens.dpf(context, radiusDp.toFloat()),
            )
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, CoPlayTokens.Type.action)
        }
        ActionButton.Kind.SECONDARY -> {
            textColor = palette.primaryText
            fill = CoPlaySurfaceViews.surfaceDrawable(
                context,
                palette.button,
                palette.border,
                radiusDp,
            )
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (resources.configuration.fontScale >= 1.25f) CoPlayTokens.Type.actionCompact else CoPlayTokens.Type.actionSecondary)
        }
        ActionButton.Kind.DANGER -> {
            textColor = palette.automotiveDanger
            fill = CoPlaySurfaceViews.surfaceDrawable(
                context,
                palette.automotiveDangerSurface,
                palette.automotiveDanger,
                radiusDp,
            )
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (resources.configuration.fontScale >= 1.25f) CoPlayTokens.Type.actionCompact else CoPlayTokens.Type.actionSecondary)
        }
    }
    setTextColor(textColor)
    background = object : android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(palette.ripple),
        CoPlayArtwork.material(context, palette, fill, radiusDp, accentShadow = kind == ActionButton.Kind.PRIMARY),
        CoPlaySurfaceViews.surfaceDrawable(context, Color.WHITE, null, radiusDp),
    ) {
        // The reflection bitmap stretches to fit. A wrap-content button sizes to its label.
        override fun getIntrinsicWidth() = -1
        override fun getIntrinsicHeight() = -1
    }
    setForeground(CoPlaySurfaceViews.focusRingDrawable(context, palette, radiusDp))
}
