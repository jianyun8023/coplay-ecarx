// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.theme

import android.content.Context
import run.jianyun.coplay.AirPlayPersistence
import run.jianyun.coplay.AppAppearance
import run.jianyun.coplay.CoPlayPalette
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
