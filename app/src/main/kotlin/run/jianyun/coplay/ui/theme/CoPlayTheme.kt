// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.theme

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.AirPlayPersistence
import run.jianyun.coplay.AppAppearance
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.R
import run.jianyun.coplay.resolveAppNightNow

internal object CoPlayTheme {

    interface Aware {
        fun applyTheme(colors: CoPlayPalette)
    }

    fun colors(context: Context): CoPlayPalette = CoPlayPalette.of(context.resolveAppNightNow())

    fun toggle(context: Context) {
        val appearance = if (context.resolveAppNightNow()) AppAppearance.LIGHT else AppAppearance.DARK
        AirPlayPersistence.saveAppAppearance(context, appearance)
    }
}

internal fun wrapHomeMaterialContext(context: Context, palette: CoPlayPalette): Context {
    val ta = context.obtainStyledAttributes(intArrayOf(R.attr.coplayCardBackground))
    val hasTheme = try {
        ta.hasValue(0)
    } finally {
        ta.recycle()
    }
    if (hasTheme) return context
    val styleRes = if (ColorUtils.calculateLuminance(palette.surface) < 0.5) R.style.Theme_CoPlay_Home_Dark else R.style.Theme_CoPlay_Home_Light
    return ContextThemeWrapper(context, styleRes)
}
