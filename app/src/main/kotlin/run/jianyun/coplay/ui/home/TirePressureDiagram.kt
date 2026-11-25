// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.widget.TextViewCompat
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry.TirePosition
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry.TireReading
import run.jianyun.coplay.ui.tokens.CoPlayTokens

/** Physical wheel positions stay fixed with the front of the vehicle at the top. */
internal class TirePressureDiagram(context: Context) : LinearLayout(context) {
    private val values = mutableMapOf<TirePosition, TextView>()
    private val car = ImageView(context).apply {
        id = R.id.tileTireCar
        setImageResource(R.drawable.ic_vehicle_top)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    init {
        id = R.id.tileTireDiagram
        orientation = HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        isBaselineAligned = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

        fun addSide(front: TirePosition, rear: TirePosition) {
            val column = LinearLayout(context).apply { orientation = VERTICAL }
            for (position in listOf(front, rear)) {
                val value = AppCompatTextView(context).apply {
                    typeface = Typeface.DEFAULT_BOLD
                    fontFeatureSettings = "tnum"
                    tag = position
                    gravity = Gravity.CENTER
                    setSingleLine(true)
                    setHorizontallyScrolling(false)
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                        this, CoPlayTokens.Type.tireValueMinimum, CoPlayTokens.Type.tireValue.toInt(), 1, TypedValue.COMPLEX_UNIT_SP,
                    )
                }
                values[position] = value
                column.addView(value, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            }
            addView(column, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }

        addSide(TirePosition.FRONT_LEFT, TirePosition.REAR_LEFT)
        addView(car, LayoutParams(CoPlayTokens.dp(context, CoPlayTokens.Size.tireCarWidth), LayoutParams.MATCH_PARENT))
        addSide(TirePosition.FRONT_RIGHT, TirePosition.REAR_RIGHT)
    }

    fun bind(tires: Map<Int, TireReading>, palette: CoPlayPalette) {
        car.imageTintList = ColorStateList.valueOf(CoPlayTokens.Color.instrumentUnit(palette))
        for ((position, view) in values) {
            val tire = tires[position.sensorId]
            val pressure = tire?.kpa
            val alert = tire?.alert
            val number = pressure?.toString() ?: "--"
            view.text = if (pressure != null && alert != null) "$number!" else number
            view.setTextColor(when (alert?.tone) {
                HomeVehicleTelemetry.Tone.DANGER -> palette.danger
                HomeVehicleTelemetry.Tone.WARNING -> palette.warning
                else -> if (pressure == null) CoPlayTokens.Color.instrumentUnit(palette) else CoPlayTokens.Color.instrumentText(palette)
            })
        }
    }
}
