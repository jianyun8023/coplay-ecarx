// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.components

import android.content.Context
import android.graphics.Rect
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.graphics.ColorUtils
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import kotlin.math.roundToInt

/** The three exported illustrations occupy independent regions of the home screen. */
internal object CoPlayArtwork {
    fun pageBackground(context: Context, palette: CoPlayPalette): Drawable {
        val scenic = if (palette.systemBarIconsAreDark) R.drawable.art_home_scenic_light else R.drawable.art_home_scenic_dark
        return LayerDrawable(arrayOf(CoPlaySurfaceViews.canvasDrawable(palette), context.getDrawable(scenic)!!)).apply {
            setLayerGravity(1, Gravity.TOP or Gravity.FILL_HORIZONTAL)
            setLayerHeight(1, CoPlayTokens.dp(context, CoPlayTokens.Size.headerHeight))
        }
    }

    fun cardSurface(context: Context, palette: CoPlayPalette): GradientDrawable =
        CoPlaySurfaceViews.cockpitCardDrawable(context, palette, CoPlayTokens.Radius.card).apply {
            orientation = GradientDrawable.Orientation.TL_BR
            colors = intArrayOf(palette.surfaceTop, palette.surface, ColorUtils.blendARGB(palette.panelTop, palette.blue, 0.06f))
            setStroke(CoPlayTokens.dp(context, CoPlayTokens.Border.width), ColorUtils.blendARGB(palette.border, palette.blue, 0.14f))
        }

    fun connectionSurface(context: Context, palette: CoPlayPalette): Drawable {
        val glow = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(ColorUtils.setAlphaComponent(palette.blue, if (palette.systemBarIconsAreDark) 46 else 90), Color.TRANSPARENT)
            setGradientCenter(0.88f, 0.28f)
            cornerRadius = CoPlayTokens.dpf(context, CoPlayTokens.Radius.card.toFloat())
        }
        return object : LayerDrawable(arrayOf(cardSurface(context, palette), glow)) {
            override fun onBoundsChange(bounds: Rect) {
                super.onBoundsChange(bounds)
                glow.gradientRadius = bounds.width() * 0.56f
            }
        }
    }

    fun connectionIllustration(context: Context, palette: CoPlayPalette): Drawable {
        val car = if (palette.systemBarIconsAreDark) R.drawable.art_home_car_light else R.drawable.art_home_car_dark
        val image = context.getDrawable(car)!!
        return object : LayerDrawable(arrayOf(image)) {
            override fun getMinimumWidth() = 0
            override fun getMinimumHeight() = 0

            // Reserve the upper right of the introduction. The action buttons are siblings below it.
            override fun onBoundsChange(bounds: Rect) {
                super.onBoundsChange(bounds)
                val width = (bounds.width() * 0.50f).roundToInt()
                val height = width * image.intrinsicHeight / image.intrinsicWidth
                val top = bounds.bottom - height
                image.setBounds(bounds.right - width, top, bounds.right, bounds.bottom)
            }
        }
    }

    fun navigationCard(context: Context, palette: CoPlayPalette): Drawable {
        val route = if (palette.systemBarIconsAreDark) R.drawable.art_home_map_light else R.drawable.art_home_map_dark
        val image = context.getDrawable(route)!!
        val surface = cardSurface(context, palette)
        return object : LayerDrawable(arrayOf(surface, image)) {
            override fun onBoundsChange(bounds: Rect) {
                super.onBoundsChange(bounds)
                val height = (bounds.height() * 0.78f).roundToInt()
                val width = height * image.intrinsicWidth / image.intrinsicHeight
                val top = bounds.top + (bounds.height() - height) / 2
                image.setBounds(bounds.right - width, top, bounds.right, top + height)
            }
        }
    }

    fun clipToOutline(view: View) {
        view.outlineProvider = ViewOutlineProvider.BACKGROUND
        view.clipToOutline = true
    }
}
