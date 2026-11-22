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
        assertEquals("-- kPa", HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.TIRE_PRESSURE, empty, true).value)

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
                1 to HomeVehicleTelemetry.TireReading(1, 240f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
                3 to HomeVehicleTelemetry.TireReading(3, 245f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
            ),
        )
        val fuel = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.FUEL_LEVEL, live, true)
        assertEquals("39.4 L", fuel.value)
        assertEquals(HomeVehicleTelemetry.Tone.ACCENT, fuel.tone)

        val lowFuel = HomeVehicleTelemetry.formatTile(
            context, HomeVehicleMetric.FUEL_LEVEL, live.copy(fuelLiters = 5.2f), true,
        )
        assertEquals(HomeVehicleTelemetry.Tone.WARNING, lowFuel.tone)

        val range = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.RANGE, live, true)
        assertEquals("400 km", range.value)

        val speedGear = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.SPEED_GEAR, live, true)
        assertEquals("42 km/h · D", speedGear.value)

        val doorsOpen = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.DOORS, live, true)
        assertEquals(HomeVehicleTelemetry.Tone.WARNING, doorsOpen.tone)
        assertTrue(doorsOpen.value.contains(context.getString(R.string.home_vehicle_door_passenger)))

        val doorsClosed = HomeVehicleTelemetry.formatTile(
            context, HomeVehicleMetric.DOORS, live.copy(doorsOpen = mapOf(HomeVehicleTelemetry.DOOR_DRIVER to false)), true,
        )
        assertEquals(HomeVehicleTelemetry.Tone.SUCCESS, doorsClosed.tone)
        assertEquals(context.getString(R.string.home_vehicle_doors_all_closed), doorsClosed.value)

        val tiresOk = HomeVehicleTelemetry.formatTile(context, HomeVehicleMetric.TIRE_PRESSURE, live, true)
        assertEquals("240–245 kPa", tiresOk.value)
        assertEquals(HomeVehicleTelemetry.Tone.SUCCESS, tiresOk.tone)

        val tiresAlarm = HomeVehicleTelemetry.formatTile(
            context,
            HomeVehicleMetric.TIRE_PRESSURE,
            live.copy(
                tires = mapOf(
                    1 to HomeVehicleTelemetry.TireReading(1, 180f, HomeVehicleTelemetry.TIRE_WARN_HARD, true),
                ),
            ),
            true,
        )
        assertEquals(HomeVehicleTelemetry.Tone.DANGER, tiresAlarm.tone)
    }
}
