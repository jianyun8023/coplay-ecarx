// SPDX-License-Identifier: AGPL-3.0-only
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
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens

/**
 * Automotive 2-column tile picker letting the user choose exactly 4 vehicle metrics from the 8-item pool.
 */
internal object HomeVehicleMetricPickerDialog {
    fun show(
        context: Context,
        dialogBuilder: AlertDialog.Builder,
        palette: CoPlayPalette,
        currentSelection: List<HomeVehicleMetric>,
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
        val tileHolders = linkedMapOf<HomeVehicleMetric, Pair<LinearLayout, CheckBox>>()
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
            for ((metric, pair) in tileHolders) {
                val (tile, box) = pair
                val isSelected = metric in chosen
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
            dialogRef?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = complete
        }

        val columns = if (context.resources.displayMetrics.widthPixels >= dp(760)) 2 else 1
        HomeVehicleMetric.entries.chunked(columns).forEachIndexed { rowIndex, rowMetrics ->
            val gridRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            rowMetrics.forEachIndexed { colIndex, metric ->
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
                tileHolders[metric] = tile to check
                gridRow.addView(
                    tile,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (colIndex > 0) marginStart = dp(12)
                    },
                )
            }
            listContainer.addView(
                gridRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (rowIndex > 0) topMargin = dp(10)
                },
            )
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
            val targetWidth = dp(860).coerceAtMost((context.resources.displayMetrics.widthPixels * 0.88f).toInt())
            dialog.window?.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                chosen.clear()
                chosen.addAll(HomeVehicleMetric.DEFAULTS)
                refreshState()
            }
            refreshState()
        }
        refreshState()
        dialog.show()
        return dialog
    }
}
