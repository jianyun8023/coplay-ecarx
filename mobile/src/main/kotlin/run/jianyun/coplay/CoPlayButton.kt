package run.jianyun.coplay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.Button
import androidx.core.graphics.ColorUtils

internal enum class CoPlayButtonKind {
    PRIMARY,
    SECONDARY,
    DANGER,
    TONAL_DANGER,
    SEGMENT_ACTIVE,
    SEGMENT_IDLE,
}

/**
 * Button for views built in code outside `CoPlayActivity`, whose own `button()` stays private.
 * Uses crisp Lynk & Co automotive corner radii with touch-safe ripple and D-pad focus rings.
 */
@SuppressLint("AppCompatCustomView")
internal class CoPlayButton(context: Context) : Button(context) {
    private var kind = CoPlayButtonKind.SECONDARY
    private var palette: CoPlayPalette? = null
    private var overlay = false

    init {
        isAllCaps = false
        stateListAnimator = null
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** [overlay] picks the in-car menu colours instead of the app chrome colours. */
    fun style(kind: CoPlayButtonKind, palette: CoPlayPalette, overlay: Boolean) {
        this.kind = kind
        this.palette = palette
        this.overlay = overlay
        repaint()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h != oldh) repaint()
    }

    private fun repaint() {
        val palette = palette ?: return
        val density = resources.displayMetrics.density
        val fill: Int
        val text: Int
        val stroke: Int
        val strokeWidth = (1 * density).toInt().coerceAtLeast(1)
        when (kind) {
            CoPlayButtonKind.PRIMARY -> {
                fill = if (overlay) palette.overlayAccent else palette.accent
                text = if (overlay) palette.overlayOnAccent else palette.onAccent
                stroke = fill
            }
            CoPlayButtonKind.SECONDARY -> {
                fill = if (overlay) palette.overlayTrackOff else palette.button
                text = if (overlay) palette.overlayPrimaryText else palette.primaryText
                stroke = if (overlay) fill else palette.outline
            }
            CoPlayButtonKind.DANGER -> {
                fill = palette.overlayDanger
                text = Color.WHITE
                stroke = fill
            }
            CoPlayButtonKind.TONAL_DANGER -> {
                val surface = if (overlay) palette.overlayBackground else palette.surface
                fill = ColorUtils.blendARGB(surface, palette.overlayDanger, 0.16f)
                text = if (ColorUtils.calculateLuminance(surface) < 0.5)
                    ColorUtils.blendARGB(palette.overlayDanger, Color.WHITE, 0.40f)
                else palette.overlayDanger
                stroke = ColorUtils.blendARGB(surface, palette.overlayDanger, 0.48f)
            }
            CoPlayButtonKind.SEGMENT_ACTIVE -> {
                fill = palette.segmentedActive
                text = palette.accent
                stroke = palette.segmentedActiveOutline
            }
            CoPlayButtonKind.SEGMENT_IDLE -> {
                fill = Color.TRANSPARENT
                text = palette.secondaryText
                stroke = Color.TRANSPARENT
            }
        }
        val radius = when (kind) {
            CoPlayButtonKind.SEGMENT_ACTIVE, CoPlayButtonKind.SEGMENT_IDLE -> 10f * density
            else -> minOf(15f * density, (if (height > 0) height else minHeight) * 0.28f)
        }
        setTextColor(text)
        val shape = if (kind == CoPlayButtonKind.PRIMARY && !overlay) {
            run.jianyun.coplay.ui.components.CoPlaySurfaceViews.primaryGradientDrawable(context, palette, radius)
        } else {
            GradientDrawable().apply {
                setColor(fill)
                cornerRadius = radius
                if (stroke != Color.TRANSPARENT) setStroke(strokeWidth, stroke)
            }
        }
        background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            shape,
            GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = radius
            },
        )
        // Remote and D-pad users need to see where they are; touch mode never shows it.
        foreground = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = radius
                setStroke((3 * density).toInt().coerceAtLeast(1), palette.focusRing)
            })
        }
    }
}
