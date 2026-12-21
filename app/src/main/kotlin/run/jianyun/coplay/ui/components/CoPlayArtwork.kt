// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.BitmapShader
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.PaintDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.EcarxVehicleModel
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.tokens.CoPlayTokens.DarkMaterial
import kotlin.math.roundToInt
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens

internal fun Context.requireDrawable(@DrawableRes id: Int): Drawable =
    getDrawable(id) ?: throw Resources.NotFoundException("Drawable resource ID #0x${Integer.toHexString(id)}")

internal object CoPlayArtwork {
    fun headerPanorama(context: Context, palette: CoPlayPalette): Drawable {
        if (palette.systemBarIconsAreDark) return context.requireDrawable(R.drawable.art_home_scenic_light).mutate().apply { alpha = 46 }
        val facet = context.requireDrawable(R.drawable.art_cockpit_header_facet).mutate().apply { alpha = 145 }
        return LayerDrawable(arrayOf(ColorDrawable(palette.backgroundTop), facet)).apply {
            setLayerWidth(1, CoPlayTokens.dp(context, CoPlayTokens.HomeDesign.headerFacetWidth))
            setLayerGravity(1, Gravity.START or Gravity.FILL_VERTICAL)
        }
    }

    fun pageBackground(context: Context, palette: CoPlayPalette): Drawable {
        if (!palette.systemBarIconsAreDark) return ColorDrawable(palette.background)
        val sky = headerPanorama(context, palette)
        return LayerDrawable(arrayOf(CoPlaySurfaceViews.canvasDrawable(palette), sky)).apply {
            setLayerGravity(1, Gravity.TOP or Gravity.FILL_HORIZONTAL)
            setLayerHeight(1, CoPlayTokens.dp(context, CoPlayTokens.Size.headerHeight))
        }
    }

    fun cardSurface(context: Context, palette: CoPlayPalette): Drawable {
        if (!palette.systemBarIconsAreDark) {
            return CoPlaySurfaceViews.cockpitCardDrawable(context, palette, DarkMaterial.cardRadius).apply {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(ColorUtils.blendARGB(palette.surfaceTop, palette.primaryText, 0.024f), palette.surface)
            }
        }
        val face = CoPlaySurfaceViews.cockpitCardDrawable(context, palette, CoPlayTokens.Radius.card).apply {
            orientation = GradientDrawable.Orientation.TL_BR
            colors = intArrayOf(palette.surfaceTop, palette.surface, ColorUtils.blendARGB(palette.surface, palette.blue, 0.035f))
            setStroke(CoPlayTokens.dp(context, CoPlayTokens.Border.width), ColorUtils.blendARGB(palette.border, palette.surfaceTop, 0.68f))
        }
        return material(context, palette, face, CoPlayTokens.Radius.card, grain = true)
    }

    fun settingsRowSurface(context: Context, palette: CoPlayPalette, selected: Boolean = false): Drawable {
        val radius = CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP
        val fill = if (selected) palette.accentSoft else ColorUtils.blendARGB(
            palette.surfaceTop, palette.primaryText, if (palette.systemBarIconsAreDark) 0.04f else 0.055f,
        )
        val stroke = if (selected) ColorUtils.setAlphaComponent(palette.accent, 155) else null
        return CoPlaySurfaceViews.automotiveRipple(context, palette, fill, stroke, radius)
    }

    fun tileSurface(context: Context, palette: CoPlayPalette, selected: Boolean = false): Drawable {
        val radius = if (palette.systemBarIconsAreDark) CoPlayTokens.Radius.tile else DarkMaterial.tileRadius
        val face = CoPlaySurfaceViews.panelTileDrawable(context, palette, radius)
        if (selected) {
            face.colors = intArrayOf(ColorUtils.blendARGB(palette.panelTop, palette.accentSoft, 0.65f), palette.accentSoft)
            face.setStroke(CoPlayTokens.dp(context, CoPlayTokens.Border.width), palette.accent)
        }
        return RippleDrawable(ColorStateList.valueOf(palette.ripple), material(context, palette, face, radius),
            CoPlaySurfaceViews.surfaceDrawable(context, palette.primaryText, null, radius))
    }

    fun material(
        context: Context,
        palette: CoPlayPalette,
        face: GradientDrawable,
        radiusDp: Int,
        accentShadow: Boolean = false,
        grain: Boolean = false,
        circular: Boolean = false,
    ): Drawable {
        if (!palette.systemBarIconsAreDark) return face
        val shadow = context.requireDrawable(if (circular) R.drawable.art_home_round_shadow else R.drawable.art_home_soft_shadow).mutate()
        val shadowColor = if (accentShadow) palette.accent else palette.shadow
        shadow.setTint(ColorUtils.setAlphaComponent(shadowColor, if (accentShadow) 64 else 55))
        val layers = mutableListOf(shadow, face)
        val radius = CoPlayTokens.dpf(context, radiusDp.toFloat())
        if (grain) {
            val texture = context.getDrawable(R.drawable.art_home_grain_light) as BitmapDrawable
            layers += PaintDrawable().apply {
                setCornerRadius(radius)
                paint.shader = BitmapShader(texture.bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
        }
        layers += context.requireDrawable(R.drawable.art_home_edge_light)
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
            setLayerHeight(layers.lastIndex, CoPlayTokens.dp(context, CoPlayTokens.Material.edgeHeight))
            setLayerGravity(layers.lastIndex, Gravity.TOP or Gravity.FILL_HORIZONTAL)
        }
    }

    fun connectionSurface(context: Context, palette: CoPlayPalette): Drawable {
        if (!palette.systemBarIconsAreDark) return cardSurface(context, palette)
        val glow = context.requireDrawable(R.drawable.art_home_ambient_light)
        glow.alpha = 84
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

    fun vehicleIllustrationResource(light: Boolean, matte: Boolean): Int {
        val model = EcarxVehicleModel.read().let {
            if (it == EcarxVehicleModel.UNKNOWN && Build.MODEL.equals("Lynkco 01 DCY11", ignoreCase = true)) {
                EcarxVehicleModel.LYNK_CO_01
            } else it
        }
        return when (model) {
            EcarxVehicleModel.LYNK_CO_01 -> when {
                light -> R.drawable.art_home_car_01_light
                matte -> R.drawable.art_home_car_01_matte
                else -> R.drawable.art_home_car_01_dark
            }
            EcarxVehicleModel.LYNK_CO_05 -> when {
                light -> R.drawable.art_home_car_05_light
                matte -> R.drawable.art_home_car_05_matte
                else -> R.drawable.art_home_car_05_dark
            }
            EcarxVehicleModel.UNKNOWN -> when {
                light -> R.drawable.art_home_car_light
                matte -> 0
                else -> R.drawable.art_home_car_dark
            }
        }
    }

    fun connectionIllustration(context: Context, palette: CoPlayPalette, widthFraction: Float): Drawable? {
        val light = palette.systemBarIconsAreDark
        val imageResource = vehicleIllustrationResource(light = false, matte = true)
        if (imageResource == 0) return null
        val image = context.requireDrawable(imageResource).mutate()
        if (!light) image.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.45f) })
        val lighting = context.requireDrawable(if (light) R.drawable.art_home_car_lighting_light else R.drawable.art_home_car_matte_shadow)
        return object : LayerDrawable(arrayOf(lighting, image)) {
            override fun getMinimumWidth() = 0
            override fun getMinimumHeight() = 0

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
                val bottom = bounds.centerY() + height / 2
                lighting.setBounds(bounds.right - lightWidth, bottom - lightHeight, bounds.right, bottom)
                image.setBounds(bounds.right - width, bottom - height, bounds.right, bottom)
            }
        }
    }

    fun clipToOutline(view: View) {
        view.outlineProvider = ViewOutlineProvider.BACKGROUND
        view.clipToOutline = true
    }
}
