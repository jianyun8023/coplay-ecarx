// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.overlay

import android.os.Build
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.SeekBar
import run.jianyun.coplay.CoPlayViewBuilders

/**
 * A titled stepped slider row used by the floating overlay controls. Extracted from CoPlayActivity
 * (C2 refactor); reuses the internal [CoPlayViewBuilders] kit supplied via [owner].
 */
internal class OverlaySliderRow(
    private val owner: CoPlayViewBuilders,
    title: String,
    private val steps: List<Int>,
    current: Int,
    private val describe: (Int) -> String,
) : LinearLayout(owner) {
    var onSave: (Int) -> Unit = {}
    /** Fired once when the finger leaves the slider, for saves that need a reconnect. */
    var onCommit: () -> Unit = {}
    val slider: SeekBar

    init {
        owner.searchIndexSink?.add(title)
        orientation = VERTICAL
        val valueView = owner.label(describe(current), 16, owner.ACCENT, true)
        val head = owner.row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, owner.dp(12), 0, 0) }
        head.addView(owner.label(title, 16, owner.TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(valueView)
        addView(head)
        slider = SeekBar(owner).apply {
            max = steps.lastIndex
            progress = steps.indexOf(current).coerceIn(steps.indices)
            // ProgressBar.setMinHeight needs API 29; the view minimum keeps the touch target before that.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) minHeight = owner.dp(44) else minimumHeight = owner.dp(44)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = steps[progress.coerceIn(steps.indices)]
                    valueView.text = describe(value)
                    if (fromUser) onSave(value)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) { onCommit() }
            })
        }
        addView(slider, LinearLayout.LayoutParams(-1, owner.dp(44)))
    }
}
