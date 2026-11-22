package run.jianyun.coplay.ui.home

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import run.jianyun.coplay.ui.components.CoPlayUiTokens

/**
 * Full-viewport two-column automotive Home layout:
 * - Left (46%): Iconic CarPlay hero stage, connection details, and primary CarPlay actions.
 * - Right (54%): Live projected navigation/media glance + customizable 4-slot vehicle basics.
 * Both columns stretch to equal height in landscape so their bottom edges align flush.
 */
internal class HomePane(
    context: Context,
    connection: View,
    rightStack: View,
) : LinearLayout(context) {
    init {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            resources.configuration.screenWidthDp >= 720
        orientation = if (landscape) HORIZONTAL else VERTICAL
        gravity = Gravity.TOP
        val gap = CoPlayUiTokens.dp(context, 24)
        if (landscape) {
            addView(connection, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.46f))
            addView(
                rightStack,
                LayoutParams(0, LayoutParams.MATCH_PARENT, 0.54f).apply { marginStart = gap },
            )
        } else {
            addView(connection, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(
                rightStack,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap },
            )
        }
    }
}
