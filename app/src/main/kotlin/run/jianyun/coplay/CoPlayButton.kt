package run.jianyun.coplay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.Button
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayTokens

internal enum class CoPlayButtonKind {
    PRIMARY,
    SECONDARY,
    DANGER,
    TONAL_DANGER,
    SEGMENT_ACTIVE,
    SEGMENT_IDLE,
}

@SuppressLint("AppCompatCustomView")
internal class CoPlayButton(context: Context) : Button(context) {
    private data class Colors(val label: Int, val surface: Int, val border: Int = surface)

    private data class Style(val kind: CoPlayButtonKind, val palette: CoPlayPalette, val overlay: Boolean) {
        fun colors(): Colors = with(palette) {
            when (kind) {
                CoPlayButtonKind.PRIMARY -> if (overlay) Colors(overlayOnAccent, overlayAccent) else Colors(onAccent, accent)
                CoPlayButtonKind.SECONDARY -> if (overlay) {
                    Colors(overlayPrimaryText, overlayTrackOff)
                } else {
                    Colors(primaryText, button, outline)
                }
                CoPlayButtonKind.DANGER -> Colors(Color.WHITE, overlayDanger)
                CoPlayButtonKind.TONAL_DANGER -> {
                    val base = if (overlay) overlayBackground else surface
                    val label = if (ColorUtils.calculateLuminance(base) >= 0.5) {
                        overlayDanger
                    } else {
                        ColorUtils.blendARGB(overlayDanger, Color.WHITE, 0.40f)
                    }
                    Colors(
                        label = label,
                        surface = ColorUtils.blendARGB(base, overlayDanger, 0.16f),
                        border = ColorUtils.blendARGB(base, overlayDanger, 0.48f),
                    )
                }
                CoPlayButtonKind.SEGMENT_ACTIVE -> Colors(accent, segmentedActive, segmentedActiveOutline)
                CoPlayButtonKind.SEGMENT_IDLE -> Colors(secondaryText, Color.TRANSPARENT)
            }
        }
    }

    private var buttonStyle: Style? = null

    init {
        isAllCaps = false
        stateListAnimator = null
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun style(kind: CoPlayButtonKind, palette: CoPlayPalette, overlay: Boolean) {
        buttonStyle = Style(kind, palette, overlay)
        applyAppearance()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h != oldh) applyAppearance()
    }

    private fun applyAppearance() {
        val style = buttonStyle ?: return
        val (kind, palette, overlay) = style
        val colors = style.colors()
        val density = resources.displayMetrics.density
        val controlHeight = if (height > 0) height else minHeight
        val radius = when (kind) {
            CoPlayButtonKind.SEGMENT_ACTIVE, CoPlayButtonKind.SEGMENT_IDLE -> 10f * density
            else -> (controlHeight * 0.28f).coerceAtMost(15f * density)
        }

        setTextColor(colors.label)
        val surface = when {
            kind == CoPlayButtonKind.PRIMARY && !overlay ->
                CoPlaySurfaceViews.primaryGradientDrawable(context, palette, radius)
            else -> GradientDrawable().apply {
                cornerRadius = radius
                setColor(colors.surface)
                if (colors.border != Color.TRANSPARENT) {
                    setStroke((CoPlayTokens.Border.width * density).toInt().coerceAtLeast(1), colors.border)
                }
            }
        }
        background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            surface,
            GradientDrawable().apply {
                cornerRadius = radius
                setColor(Color.WHITE)
            },
        )

        val focusOutline = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(palette.focusRing, Color.TRANSPARENT),
        )
        foreground = GradientDrawable().apply {
            cornerRadius = radius
            setStroke((CoPlayTokens.Border.focusWidth * density).toInt().coerceAtLeast(1), focusOutline)
        }
    }
}
