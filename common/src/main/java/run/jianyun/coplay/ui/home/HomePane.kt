package run.jianyun.coplay.ui.home

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import kotlin.math.roundToInt

internal class HomePane(context: Context, connection: View, actions: View) : LinearLayout(context) {
    init {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        orientation = if (landscape) HORIZONTAL else VERTICAL
        gravity = Gravity.TOP
        val gap = (20 * resources.displayMetrics.density).roundToInt()
        if (landscape) {
            addView(connection, LayoutParams(0, LayoutParams.WRAP_CONTENT, .62f))
            addView(actions, LayoutParams(0, LayoutParams.WRAP_CONTENT, .38f).apply { marginStart = gap })
        } else {
            addView(connection, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        }
    }
}
