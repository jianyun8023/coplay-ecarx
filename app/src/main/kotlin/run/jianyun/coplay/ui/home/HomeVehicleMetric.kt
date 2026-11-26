package run.jianyun.coplay.ui.home

import android.content.Context
import run.jianyun.coplay.port.SettingsRepository
import run.jianyun.coplay.R

internal enum class HomeVehicleMetric(
    val key: String,
    val labelRes: Int,
    val descriptionRes: Int,
) {
    FUEL_LEVEL(
        key = "fuel_level",
        labelRes = R.string.home_vehicle_metric_fuel,
        descriptionRes = R.string.home_vehicle_metric_fuel_desc,
    ),
    RANGE(
        key = "range",
        labelRes = R.string.home_vehicle_metric_range,
        descriptionRes = R.string.home_vehicle_metric_range_desc,
    ),
    SPEED_GEAR(
        key = "speed_gear",
        labelRes = R.string.home_vehicle_metric_speed_gear,
        descriptionRes = R.string.home_vehicle_metric_speed_gear_desc,
    ),
    DOORS(
        key = "doors",
        labelRes = R.string.home_vehicle_metric_doors,
        descriptionRes = R.string.home_vehicle_metric_doors_desc,
    ),
    ODOMETER(
        key = "odometer",
        labelRes = R.string.home_vehicle_metric_odometer,
        descriptionRes = R.string.home_vehicle_metric_odometer_desc,
    ),
    TIRE_PRESSURE(
        key = "tire_pressure",
        labelRes = R.string.home_vehicle_metric_tire_pressure,
        descriptionRes = R.string.home_vehicle_metric_tire_pressure_desc,
    ),
    DAY_NIGHT(
        key = "day_night",
        labelRes = R.string.home_vehicle_metric_day_night,
        descriptionRes = R.string.home_vehicle_metric_day_night_desc,
    ),
    LOCATION_SOURCE(
        key = "location_source",
        labelRes = R.string.home_vehicle_metric_location,
        descriptionRes = R.string.home_vehicle_metric_location_desc,
    ),
    ;

    companion object {
        const val SLOT_COUNT = 4

        val DEFAULTS: List<HomeVehicleMetric> = listOf(
            FUEL_LEVEL,
            RANGE,
            SPEED_GEAR,
            DOORS,
        )

        private val byKey = entries.associateBy { it.key }

        fun encode(metrics: List<HomeVehicleMetric>): String =
            normalize(metrics).joinToString(",") { it.key }

        fun decode(raw: String?): List<HomeVehicleMetric> {
            if (raw.isNullOrBlank()) return DEFAULTS
            val parsed = raw.split(",")
                .mapNotNull { byKey[it.trim()] }
            return normalize(parsed)
        }

        fun normalize(metrics: List<HomeVehicleMetric>): List<HomeVehicleMetric> {
            val result = ArrayList<HomeVehicleMetric>(SLOT_COUNT)
            for (metric in metrics) {
                if (metric !in result && result.size < SLOT_COUNT) result.add(metric)
            }
            for (fallback in DEFAULTS) {
                if (fallback !in result && result.size < SLOT_COUNT) result.add(fallback)
            }
            for (fallback in entries) {
                if (fallback !in result && result.size < SLOT_COUNT) result.add(fallback)
            }
            return result
        }

        fun loadSelected(settings: SettingsRepository, context: Context): List<HomeVehicleMetric> =
            decode(settings.loadHomeVehicleMetrics(context))

        fun saveSelected(settings: SettingsRepository, context: Context, metrics: List<HomeVehicleMetric>) {
            settings.saveHomeVehicleMetrics(context, encode(metrics))
        }
    }
}
