package run.jianyun.coplay.ui.overlay

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import run.jianyun.coplay.CoPlayButton
import run.jianyun.coplay.CoPlayButtonKind
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import kotlin.math.roundToInt

/** Six large controls for the foreground CarPlay session. */
internal class QuickControlSheet(
    context: Context,
    palette: CoPlayPalette,
    toggleNight: () -> Unit,
    picture: () -> Unit,
    toggleClusterMap: () -> Unit,
    settings: () -> Unit,
    launcher: () -> Unit,
    disconnect: () -> Unit,
    close: () -> Unit,
) : FrameLayout(context) {
    init {
        fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
        setBackgroundColor(0x8C000000.toInt())
        isClickable = true
        setOnClickListener { close() }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = GradientDrawable().apply {
                setColor(palette.surface)
                setStroke(dp(1), palette.outline)
                cornerRadius = dp(18).toFloat()
            }
        }
        val actions = listOf(
            R.string.quick_control_night to toggleNight,
            R.string.quick_control_picture to picture,
            R.string.quick_control_cluster to toggleClusterMap,
            R.string.quick_control_settings to settings,
            R.string.quick_control_launcher to launcher,
            R.string.quick_control_disconnect to disconnect,
        )
        actions.chunked(2).forEachIndexed { rowIndex, rowActions ->
            panel.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                rowActions.forEachIndexed { columnIndex, (title, action) ->
                    addView(CoPlayButton(context).apply {
                        text = context.getString(title)
                        textSize = 17f
                        style(if (title == R.string.quick_control_disconnect) CoPlayButtonKind.TONAL_DANGER
                            else CoPlayButtonKind.SECONDARY, palette, overlay = false)
                        setOnClickListener { close(); action() }
                    }, LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                        if (columnIndex != 0) marginStart = dp(12)
                    })
                }
            }, LinearLayout.LayoutParams(-1, -2).apply {
                if (rowIndex != 0) topMargin = dp(12)
            })
        }
        val width = (resources.displayMetrics.widthPixels - dp(48)).coerceIn(1, dp(760))
        addView(panel, LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }
}
