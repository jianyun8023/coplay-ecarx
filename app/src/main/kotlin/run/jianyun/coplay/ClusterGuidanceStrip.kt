package run.jianyun.coplay

import android.content.Context
import run.jianyun.coplay.glance.CarPlayGlance
import java.text.SimpleDateFormat
import java.util.Date

internal object ClusterGuidanceStrip {
    data class Line(val arrival: String, val detail: String) {
        val text: String
            get() = when {
                arrival.isEmpty() -> detail
                detail.isEmpty() -> arrival
                else -> "$arrival · $detail"
            }
    }

    fun content(context: Context, snapshot: CarPlayGlance.Snapshot): Line? {
        if (!snapshot.connected) return null
        val arrival = snapshot.arrivalEpochSeconds?.let { epoch ->
            val locale = context.resources.configuration.locales[0]
            val time = SimpleDateFormat("HH:mm", locale).format(Date(epoch * 1000))
            context.getString(R.string.turn_card_info_arrival, time)
        }
        val detail = listOfNotNull(
            snapshot.remainingSeconds?.let { GlanceText.duration(context, it) },
            snapshot.remainingMeters?.let { GlanceText.distance(context, it) },
        ).joinToString(" · ")
        if (arrival == null && detail.isEmpty()) return null
        return Line(arrival.orEmpty(), detail)
    }
}
