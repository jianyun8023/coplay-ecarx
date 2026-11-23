package run.jianyun.coplay

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import run.jianyun.coplay.backup.SettingsBackupCodec
import run.jianyun.coplay.host.R
import run.jianyun.coplay.transport.VehicleGear
import run.jianyun.coplay.ui.home.HomeVehicleMetric
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi")
class HomeVehicleTelemetryTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun defaultSelectionStartsWithFuelRangeSpeedDoorsAndPersistsInBackup() {
        assertEquals(
            listOf(
                HomeVehicleMetric.FUEL_LEVEL,
                HomeVehicleMetric.RANGE,
                HomeVehicleMetric.SPEED_GEAR,
                HomeVehicleMetric.DOORS,
            ),
            HomeVehicleMetric.loadSelected(context),
        )

        val custom = listOf(
            HomeVehicleMetric.FUEL_LEVEL,
            HomeVehicleMetric.ODOMETER,
            HomeVehicleMetric.TIRE_PRESSURE,
            HomeVehicleMetric.DAY_NIGHT,
        )
        HomeVehicleMetric.saveSelected(context, custom)
        assertEquals(custom, HomeVehicleMetric.loadSelected(context))

        val backup = SettingsBackupCodec.export(context, "test")
        HomeVehicleMetric.saveSelected(context, HomeVehicleMetric.DEFAULTS)
        assertEquals(HomeVehicleMetric.DEFAULTS, HomeVehicleMetric.loadSelected(context))
        val outcome = SettingsBackupCodec.import(context, backup)
        assertTrue(!outcome.invalid && outcome.applied > 0)
        assertEquals(custom, HomeVehicleMetric.loadSelected(context))
    }

    @Test fun decodeNormalizesCorruptDuplicatesAndShortListsToFourUniqueMetrics() {
        assertEquals(HomeVehicleMetric.DEFAULTS, HomeVehicleMetric.decode(null))
        assertEquals(HomeVehicleMetric.DEFAULTS, HomeVehicleMetric.decode(""))
        assertEquals(
            listOf(
                HomeVehicleMetric.TIRE_PRESSURE,
                HomeVehicleMetric.FUEL_LEVEL,
                HomeVehicleMetric.RANGE,
                HomeVehicleMetric.SPEED_GEAR,
            ),
            HomeVehicleMetric.decode("tire_pressure,tire_pressure,unknown_key"),
        )
    }

    @Test fun sensorParsersConvertUnitsAndRejectInvalidSentinelsWhileKeepingZero() {
        assertEquals(39.4f, HomeVehicleTelemetry.parseFuelLiters(39_400f)!!, 0.01f)
        assertEquals(0f, HomeVehicleTelemetry.parseFuelLiters(0f)!!, 0.001f)
        assertNull(HomeVehicleTelemetry.parseFuelLiters(-1f))
        assertNull(HomeVehicleTelemetry.parseFuelLiters(Float.NaN))
        assertNull(HomeVehicleTelemetry.parseFuelLiters(Float.POSITIVE_INFINITY))
        assertNull(HomeVehicleTelemetry.parseFuelLiters(Float.MIN_VALUE))

        assertEquals(36f, HomeVehicleTelemetry.parseSpeedKmh(10f)!!, 0.01f)
        assertEquals(0f, HomeVehicleTelemetry.parseSpeedKmh(0f)!!, 0.001f)
        assertNull(HomeVehicleTelemetry.parseSpeedKmh(-0.5f))

        assertEquals(VehicleGear.PARK, HomeVehicleTelemetry.decodeGear(4))
        assertEquals(VehicleGear.REVERSE, HomeVehicleTelemetry.decodeGear(2))
        assertEquals(VehicleGear.NEUTRAL, HomeVehicleTelemetry.decodeGear(1))
        assertEquals(VehicleGear.DRIVE, HomeVehicleTelemetry.decodeGear(8))
        assertNull(HomeVehicleTelemetry.decodeGear(0))
    }

    @Test fun formatTileRendersVerifiedReadingsAndGracefulFallbacks() {
        val empty = HomeVehicleTelemetry.Snapshot()
        assertEquals("-- L", HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.FUEL_LEVEL, empty, true).value)
        assertEquals("-- km", HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.RANGE, empty, true).value)
        assertEquals("-- km", HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.ODOMETER, empty, true).value)
        assertEquals("-- km/h", HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.SPEED_GEAR, empty, true).value)
        val emptyTires = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.TIRE_PRESSURE, empty, true)
        assertEquals(context.getString(R.string.home_vehicle_tires_unavailable), emptyTires.detail)

        val live = HomeVehicleTelemetry.Snapshot(
            fuelLiters = 39.4f,
            rangeKm = 400f,
            odometerKm = 63_883f,
            speedKmh = 42f,
            gear = VehicleGear.DRIVE,
            usageMode = 13,
            doorsOpen = mapOf(
                HomeVehicleTelemetry.DOOR_DRIVER to false,
                HomeVehicleTelemetry.DOOR_PASSENGER to true,
            ),
            tires = mapOf(
                1 to HomeVehicleTelemetry.TireReading(240f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
                3 to HomeVehicleTelemetry.TireReading(245f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
            ),
        )
        val fuel = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.FUEL_LEVEL, live, true)
        assertEquals("39.4 L", fuel.value)
        assertEquals(HomeVehicleTelemetry.Tone.ACCENT, fuel.tone)

        val zeroFuel = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.FUEL_LEVEL, live.copy(fuelLiters = 0f), true)
        assertEquals("0.0 L", zeroFuel.value)
        assertEquals("", zeroFuel.detail)
        val odometer = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.ODOMETER,
            live.copy(serviceDistanceKm = 5200f), true)
        assertEquals(context.getString(R.string.home_vehicle_service_distance, "5,200"), odometer.detail)
        val lowFuel = HomeVehicleTelemetry.formatTile(
            context, HomeVehicleMetric.FUEL_LEVEL, live.copy(fuelLiters = null, lowFuelWarning = true), true,
        )
        assertEquals(HomeVehicleTelemetry.Tone.WARNING, lowFuel.tone)

        val range = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.RANGE, live, true)
        assertEquals("400 km", range.value)

        val speedGear = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.SPEED_GEAR, live, true)
        assertEquals("42 km/h · D", speedGear.value)

        val doorsOpen = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.DOORS, live, true)
        assertEquals(HomeVehicleTelemetry.Tone.WARNING, doorsOpen.tone)
        assertTrue(doorsOpen.value.contains(context.getString(R.string.home_vehicle_door_passenger)))

        val partialDoors = HomeVehicleTelemetry.formatTile(
            context, HomeVehicleMetric.DOORS, live.copy(doorsOpen = mapOf(HomeVehicleTelemetry.DOOR_DRIVER to false)), true,
        )
        assertEquals("--", partialDoors.value)
        assertEquals(HomeVehicleTelemetry.Tone.NEUTRAL, partialDoors.tone)
        assertEquals(context.getString(R.string.home_vehicle_doors_reported, 1, 5), partialDoors.detail)
        val allClosed = listOf(HomeVehicleTelemetry.DOOR_DRIVER, HomeVehicleTelemetry.DOOR_DRIVER_REAR,
            HomeVehicleTelemetry.DOOR_PASSENGER, HomeVehicleTelemetry.DOOR_PASSENGER_REAR,
            HomeVehicleTelemetry.DOOR_TAILGATE).associateWith { false }
        val doorsClosed = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.DOORS,
            live.copy(doorsOpen = allClosed), true)
        assertEquals(HomeVehicleTelemetry.Tone.SUCCESS, doorsClosed.tone)
        assertEquals(context.getString(R.string.home_vehicle_doors_all_closed), doorsClosed.value)

        val tiresOk = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.TIRE_PRESSURE, live, true)
        assertTrue(tiresOk.value.contains("${context.getString(R.string.home_vehicle_wheel_fl)} 240 kPa"))
        assertTrue(tiresOk.value.contains("${context.getString(R.string.home_vehicle_wheel_fr)} 245 kPa"))
        assertTrue(tiresOk.value.contains("${context.getString(R.string.home_vehicle_wheel_rl)} ${context.getString(R.string.home_vehicle_signal_unavailable)}"))
        assertEquals(HomeVehicleTelemetry.Tone.NEUTRAL, tiresOk.tone)
        assertEquals(context.getString(R.string.home_vehicle_tires_reported, 2), tiresOk.detail)
        val complete = (1..4).associateWith { HomeVehicleTelemetry.TireReading(240f, 0, false) }
        val allTires = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.TIRE_PRESSURE, live.copy(tires = complete), true)
        assertEquals(HomeVehicleTelemetry.Tone.SUCCESS, allTires.tone)
        assertEquals(context.getString(R.string.home_vehicle_tire_normal), allTires.detail)

        val tiresAlarm = HomeVehicleTelemetry.formatTile(
            context,
            HomeVehicleMetric.TIRE_PRESSURE,
            live.copy(
                tires = mapOf(
                    1 to HomeVehicleTelemetry.TireReading(180f, HomeVehicleTelemetry.TIRE_WARN_HARD, true),
                ),
            ),
            true,
        )
        assertEquals(HomeVehicleTelemetry.Tone.DANGER, tiresAlarm.tone)
        assertTrue(tiresAlarm.detail.contains(context.getString(R.string.home_vehicle_wheel_fl)))
    }
}
