// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.overlay

import android.annotation.SuppressLint
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.SeekBar
import run.jianyun.coplay.CoPlayViewBuilders

@SuppressLint("ViewConstructor")
internal class OverlaySliderRow(
    owner: CoPlayViewBuilders,
    title: String,
    steps: List<Int>,
    current: Int,
    describe: (Int) -> String,
) : LinearLayout(owner) {
    var onSave: (Int) -> Unit = {}
    var onCommit: () -> Unit = {}
    val slider: SeekBar

    init {
        orientation = VERTICAL
        owner.searchIndexSink?.invoke(title)

        val valueLabel = owner.label(describe(current), 16, owner.ACCENT, bold = true)
        val heading = owner.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(owner.label(title, 16, owner.TEXT, bold = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(valueLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        addView(heading, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = owner.dp(12)
        })

        val sliderHeight = owner.dp(44)
        slider = SeekBar(owner).apply {
            minimumHeight = sliderHeight
            max = steps.lastIndex
            progress = steps.indexOf(current).coerceAtLeast(0)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    val value = steps[progress]
                    valueLabel.text = describe(value)
                    if (fromUser) onSave(value)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    onCommit()
                }
            })
        }
        addView(slider, LayoutParams(LayoutParams.MATCH_PARENT, sliderHeight))
    }
}
