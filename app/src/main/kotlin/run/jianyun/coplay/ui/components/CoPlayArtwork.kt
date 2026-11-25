// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BitmapShader
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.PaintDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.EcarxVehicleModel
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import kotlin.math.roundToInt

/** Static cockpit artwork and the finishes used by its native controls. */
internal object CoPlayArtwork {
    fun headerPanorama(context: Context, palette: CoPlayPalette): Drawable =
        context.getDrawable(if (palette.systemBarIconsAreDark) R.drawable.art_home_scenic_light else R.drawable.art_home_scenic_dark)!!

    fun pageBackground(context: Context, palette: CoPlayPalette): Drawable {
        return LayerDrawable(arrayOf(CoPlaySurfaceViews.canvasDrawable(palette), headerPanorama(context, palette))).apply {
            setLayerGravity(1, Gravity.TOP or Gravity.FILL_HORIZONTAL)
            setLayerHeight(1, CoPlayTokens.dp(context, CoPlayTokens.Size.headerHeight))
        }
    }

    fun cardSurface(context: Context, palette: CoPlayPalette): Drawable {
        val face = CoPlaySurfaceViews.cockpitCardDrawable(context, palette, CoPlayTokens.Radius.card).apply {
            orientation = GradientDrawable.Orientation.TL_BR
            colors = intArrayOf(palette.surfaceTop, palette.surface, ColorUtils.blendARGB(palette.surface, palette.blue, 0.035f))
            setStroke(CoPlayTokens.dp(context, CoPlayTokens.Border.width), ColorUtils.blendARGB(palette.border, palette.surfaceTop, 0.46f))
        }
        return material(context, palette, face, CoPlayTokens.Radius.card, grain = true)
    }

    /** Kit v2 settings rows: subtle raised fill, clear selected border, no nested card shadow. */
    fun settingsRowSurface(context: Context, palette: CoPlayPalette, selected: Boolean = false): Drawable {
        val radius = CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP
        val face = CoPlaySurfaceViews.panelTileDrawable(context, palette, radius).apply {
            if (selected) {
                colors = intArrayOf(ColorUtils.blendARGB(palette.panelTop, palette.accentSoft, 0.65f), palette.accentSoft)
                setStroke(CoPlayTokens.dp(context, CoPlayTokens.Border.width), palette.accent)
            }
        }
        return RippleDrawable(ColorStateList.valueOf(palette.ripple), face,
            CoPlaySurfaceViews.surfaceDrawable(context, palette.primaryText, null, radius))
    }

    /** The tappable tile used inside the Home vehicle card and cockpit pickers. */
    fun tileSurface(context: Context, palette: CoPlayPalette, selected: Boolean = false): Drawable {
        val radius = CoPlayTokens.Radius.tile
        val face = CoPlaySurfaceViews.panelTileDrawable(context, palette, radius)
        if (selected) {
            face.colors = intArrayOf(ColorUtils.blendARGB(palette.panelTop, palette.accentSoft, 0.65f), palette.accentSoft)
            face.setStroke(CoPlayTokens.dp(context, CoPlayTokens.Border.width), palette.accent)
        }
        return RippleDrawable(ColorStateList.valueOf(palette.ripple), material(context, palette, face, radius),
            CoPlaySurfaceViews.surfaceDrawable(context, palette.primaryText, null, radius))
    }

    /** Baked contact shadow, tiled grain and a narrow top reflection. No per-frame blur or mask. */
    fun material(
        context: Context,
        palette: CoPlayPalette,
        face: GradientDrawable,
        radiusDp: Int,
        accentShadow: Boolean = false,
        grain: Boolean = false,
        circular: Boolean = false,
    ): Drawable {
        val light = palette.systemBarIconsAreDark
        val shadow = context.getDrawable(if (circular) R.drawable.art_home_round_shadow else R.drawable.art_home_soft_shadow)!!.mutate()
        val shadowColor = if (accentShadow) palette.accent else palette.shadow
        // RippleDrawable changes its children's alpha during a press. Keep the contact strength in the tint.
        shadow.setTint(ColorUtils.setAlphaComponent(shadowColor, if (accentShadow) 74 else if (light) 83 else 100))
        val layers = mutableListOf(shadow, face)
        val radius = CoPlayTokens.dpf(context, radiusDp.toFloat())
        if (grain) {
            val texture = context.getDrawable(if (light) R.drawable.art_home_grain_light else R.drawable.art_home_grain_dark) as BitmapDrawable
            layers += PaintDrawable().apply {
                setCornerRadius(radius)
                paint.shader = BitmapShader(texture.bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
        }
        layers += context.getDrawable(if (light) R.drawable.art_home_edge_light else R.drawable.art_home_edge_dark)!!
        val side = CoPlayTokens.dp(context, CoPlayTokens.Material.side)
        val top = CoPlayTokens.dp(context, CoPlayTokens.Material.top)
        val bottom = CoPlayTokens.dp(context, CoPlayTokens.Material.bottom)
        return object : LayerDrawable(layers.toTypedArray()) {
            override fun getPadding(padding: Rect): Boolean {
                padding.setEmpty()
                return false
            }
            override fun getMinimumWidth() = 0
            override fun getMinimumHeight() = 0
            override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, radius)
        }.apply {
            paddingMode = LayerDrawable.PADDING_MODE_STACK
            for (index in 1 until layers.lastIndex) setLayerInset(index, side, top, side, bottom)
            val rim = side + CoPlayTokens.dp(context, CoPlayTokens.Material.edgeWidthInset)
            setLayerInset(layers.lastIndex, rim, top, rim, 0)
            val edgeHeight = if (grain && !light) CoPlayTokens.Material.darkCardEdgeHeight else CoPlayTokens.Material.edgeHeight
            setLayerHeight(layers.lastIndex, CoPlayTokens.dp(context, edgeHeight))
            setLayerGravity(layers.lastIndex, Gravity.TOP or Gravity.FILL_HORIZONTAL)
        }
    }

    fun connectionSurface(context: Context, palette: CoPlayPalette): Drawable {
        val glow = context.getDrawable(if (palette.systemBarIconsAreDark) R.drawable.art_home_ambient_light else R.drawable.art_home_ambient_dark)!!
        glow.alpha = if (palette.systemBarIconsAreDark) 148 else 92
        return object : LayerDrawable(arrayOf(cardSurface(context, palette), glow)) {
            override fun getMinimumWidth() = 0
            override fun getMinimumHeight() = 0
            override fun onBoundsChange(bounds: Rect) {
                super.onBoundsChange(bounds)
                val size = bounds.width()
                val left = bounds.left + size / 4
                val top = bounds.top - size / 5
                glow.setBounds(left, top, left + size, top + size)
            }
        }
    }

    fun connectionIllustration(context: Context, palette: CoPlayPalette, widthFraction: Float): Drawable {
        val light = palette.systemBarIconsAreDark
        val car = when (EcarxVehicleModel.read()) {
            EcarxVehicleModel.LYNK_CO_01 -> if (light) R.drawable.art_home_car_01_light else R.drawable.art_home_car_01_dark
            EcarxVehicleModel.LYNK_CO_05 -> if (light) R.drawable.art_home_car_05_light else R.drawable.art_home_car_05_dark
            EcarxVehicleModel.UNKNOWN -> if (light) R.drawable.art_home_car_light else R.drawable.art_home_car_dark
        }
        val image = context.getDrawable(car)!!
        val lighting = context.getDrawable(if (light) R.drawable.art_home_car_lighting_light else R.drawable.art_home_car_lighting_dark)!!
        return object : LayerDrawable(arrayOf(lighting, image)) {
            override fun getMinimumWidth() = 0
            override fun getMinimumHeight() = 0

            // Reserve the upper right of the introduction. The action buttons are siblings below it.
            override fun onBoundsChange(bounds: Rect) {
                super.onBoundsChange(bounds)
                val scale = minOf(
                    bounds.width() * widthFraction / image.intrinsicWidth,
                    bounds.height() * 0.92f / image.intrinsicHeight,
                )
                val width = (image.intrinsicWidth * scale).roundToInt()
                val height = (image.intrinsicHeight * scale).roundToInt()
                val lightWidth = (width * 1.46f).roundToInt()
                val lightHeight = (height * 1.19f).roundToInt().coerceAtMost(bounds.height())
                lighting.setBounds(bounds.right - lightWidth, bounds.bottom - lightHeight, bounds.right, bounds.bottom)
                image.setBounds(bounds.right - width, bounds.bottom - height, bounds.right, bounds.bottom)
            }
        }
    }

    fun clipToOutline(view: View) {
        view.outlineProvider = ViewOutlineProvider.BACKGROUND
        view.clipToOutline = true
    }
}
