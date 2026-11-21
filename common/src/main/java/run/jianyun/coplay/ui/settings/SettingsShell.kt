package run.jianyun.coplay.ui.settings

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import run.jianyun.coplay.SettingsLayoutPolicy
import kotlin.math.roundToInt

/** Keeps the settings navigation and reconnect action visible while the selected pane scrolls. */
internal class SettingsShell(
    context: Context,
    background: Int,
    header: View,
    reconnect: View,
    destinations: View,
    pane: ScrollView,
    railHeightChanged: (Int) -> Unit,
) : LinearLayout(context) {
    val rail = ScrollView(context)

    init {
        fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
        orientation = VERTICAL
        setBackgroundColor(background)
        setPadding(dp(32), dp(24), dp(32), 0)
        addView(header)
        addView(reconnect, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(24)
            bottomMargin = dp(12)
        })
        rail.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, 0, 0, dp(12))
            addView(destinations)
        })
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            addOnLayoutChangeListener { view, _, top, _, bottom, _, oldTop, _, oldBottom ->
                val height = bottom - top
                if (height != oldBottom - oldTop) view.post { railHeightChanged(height) }
            }
            addView(rail, LayoutParams(dp(SettingsLayoutPolicy.railWidthDp(resources.configuration.fontScale)), -2))
            addView(pane, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(24) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }
}
