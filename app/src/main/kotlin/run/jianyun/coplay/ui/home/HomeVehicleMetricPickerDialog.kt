// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageButton
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.appDialogWidth
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens

/**
 * Automotive 2-column tile picker letting the user choose exactly 4 vehicle metrics from the 8-item pool.
 */
internal object HomeVehicleMetricPickerDialog {
    private data class ChoiceTile(
        val view: LinearLayout,
        val check: CheckBox,
        val earlier: ImageButton,
        val later: ImageButton,
    )

    fun show(
        context: Context,
        dialogBuilder: AlertDialog.Builder,
        palette: CoPlayPalette,
        currentSelection: List<HomeVehicleMetric>,
        applySystemBars: (Window) -> Unit,
        onSaved: (List<HomeVehicleMetric>) -> Unit,
    ): AlertDialog {
        fun dp(value: Int) = CoPlayUiTokens.dp(context, value)
        val chosen = HomeVehicleMetric.normalize(currentSelection).toMutableList()
        val counterView = TextView(context).apply {
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val ph = dp(12)
            val pv = dp(5)
            setPadding(ph, pv, ph, pv)
        }
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(12))
            addView(counterView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(10))
        }
        val targetWidth = context.appDialogWidth()
        val columns = if (targetWidth >= dp(710) && context.resources.configuration.fontScale < 1.3f) 2 else 1
        val tileHolders = linkedMapOf<HomeVehicleMetric, ChoiceTile>()
        var displayedOrder = emptyList<HomeVehicleMetric>()
        var dialogRef: AlertDialog? = null

        fun refreshState() {
            val count = chosen.size
            val complete = count == HomeVehicleMetric.SLOT_COUNT
            counterView.text = context.getString(R.string.home_vehicle_picker_count, count)
            counterView.setTextColor(if (complete) palette.accent else palette.warning)
            counterView.background = CoPlaySurfaceViews.surfaceDrawable(
                context,
                fill = if (complete) palette.accentSoft else palette.warningSoft,
                stroke = null,
                radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
            )
            val atLimit = count >= HomeVehicleMetric.SLOT_COUNT
            val focused = listContainer.findFocus()
            val order = chosen + HomeVehicleMetric.entries.filterNot { it in chosen }
            if (order != displayedOrder) {
                listContainer.removeAllViews()
                order.chunked(columns).forEachIndexed { rowIndex, metrics ->
                    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    metrics.forEachIndexed { col, metric ->
                        val tile = tileHolders.getValue(metric).view
                        (tile.parent as? ViewGroup)?.removeView(tile)
                        row.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                            if (col > 0) marginStart = dp(12)
                        })
                    }
                    listContainer.addView(row, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { if (rowIndex > 0) topMargin = dp(10) })
                }
                displayedOrder = order
            }
            for ((metric, holder) in tileHolders) {
                val (tile, box, earlier, later) = holder
                val index = chosen.indexOf(metric)
                val isSelected = index >= 0
                earlier.visibility = if (isSelected) View.VISIBLE else View.GONE
                later.visibility = earlier.visibility
                earlier.isEnabled = index > 0
                later.isEnabled = isSelected && index < chosen.lastIndex
                earlier.alpha = if (earlier.isEnabled) 1f else 0.3f
                later.alpha = if (later.isEnabled) 1f else 0.3f
                if (box.isChecked != isSelected) box.isChecked = isSelected
                val enabled = isSelected || !atLimit
                box.isEnabled = enabled
                tile.isEnabled = enabled
                tile.alpha = if (enabled) 1f else 0.48f
                tile.background = RippleDrawable(
                    ColorStateList.valueOf(palette.ripple),
                    CoPlaySurfaceViews.glassTileDrawable(
                        context,
                        palette,
                        active = isSelected,
                        radiusDp = 14,
                    ),
                    GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = dp(14).toFloat()
                    },
                )
            }
            if (focused != null && !focused.isInTouchMode) {
                if (focused.isEnabled && focused.isShown) focused.requestFocus()
                else (focused.parent as? View)?.requestFocus()
            }
            dialogRef?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = complete
        }

        for (metric in HomeVehicleMetric.entries) {
            val check = CheckBox(context).apply {
                isChecked = metric in chosen
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(palette.accent, palette.automotiveSecondaryText),
                )
                isClickable = false
                isFocusable = false
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = context.getString(metric.labelRes)
                        textSize = 16f
                        setTextColor(palette.primaryText)
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                addView(
                    TextView(context).apply {
                        text = context.getString(metric.descriptionRes)
                        textSize = 13f
                        setTextColor(palette.automotiveSecondaryText)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(2) },
                )
            }
            val tile = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(68)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                isClickable = true
                isFocusable = true
                foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, 14)
                addView(check, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(
                    textCol,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(10)
                    },
                )
                setOnClickListener {
                    if (metric in chosen) {
                        chosen.remove(metric)
                        refreshState()
                    } else if (chosen.size < HomeVehicleMetric.SLOT_COUNT) {
                        chosen.add(metric)
                        refreshState()
                    }
                }
            }
            fun moveButton(step: Int): ImageButton {
                val earlier = step < 0
                val edge = dp(48)
                return ImageButton(context).apply {
                    setImageResource(R.drawable.ic_cp_chevron_right)
                    rotation = if (columns == 1) {
                        if (earlier) -90f else 90f
                    } else if (earlier != (context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)) 180f else 0f
                    imageTintList = ColorStateList.valueOf(palette.accent)
                    background = CoPlaySurfaceViews.automotiveRipple(context, palette, palette.accentSoft)
                    isFocusable = true
                    contentDescription = context.getString(
                        if (earlier) R.string.home_vehicle_move_earlier else R.string.home_vehicle_move_later,
                        context.getString(metric.labelRes),
                    )
                    setOnClickListener {
                        val from = chosen.indexOf(metric)
                        val to = from + step
                        if (from >= 0 && to in chosen.indices) {
                            chosen.add(to, chosen.removeAt(from))
                            refreshState()
                        }
                    }
                    tile.addView(this, LinearLayout.LayoutParams(edge, edge).apply { marginStart = dp(4) })
                }
            }
            tileHolders[metric] = ChoiceTile(tile, check, moveButton(-1), moveButton(1))
        }

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(headerRow)
            addView(ScrollView(context).apply { addView(listContainer) })
        }

        val dialog = dialogBuilder
            .setTitle(R.string.home_vehicle_picker_title)
            .setView(body)
            .setNeutralButton(R.string.home_vehicle_picker_reset, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                if (chosen.size == HomeVehicleMetric.SLOT_COUNT) onSaved(chosen.toList())
            }
            .create()
        dialogRef = dialog
        dialog.setOnShowListener {
            dialog.window?.let { window ->
                window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
                applySystemBars(window)
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                chosen.clear()
                chosen.addAll(HomeVehicleMetric.DEFAULTS)
                refreshState()
            }
            refreshState()
        }
        refreshState()
        dialog.window?.let(applySystemBars)
        dialog.show()
        return dialog
    }
}
