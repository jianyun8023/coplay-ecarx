package run.jianyun.coplay

import run.jianyun.coplay.app.AppServices
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import run.jianyun.coplay.backup.SettingsBackupCodec
import run.jianyun.coplay.transport.VehicleGear
import run.jianyun.coplay.ui.home.HomeVehicleMetric
import run.jianyun.coplay.hud.EcarxVehicleSignalProbe.Door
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
                HomeVehicleMetric.SPEED,
                HomeVehicleMetric.DOORS,
            ),
            HomeVehicleMetric.loadSelected(AppServices.settings, context),
        )

        val custom = listOf(
            HomeVehicleMetric.SPEED,
            HomeVehicleMetric.ODOMETER,
            HomeVehicleMetric.TIRE_PRESSURE,
            HomeVehicleMetric.DAY_NIGHT,
        )
        assertEquals(custom, HomeVehicleMetric.decode("speed_gear,odometer,tire_pressure,day_night"))
        HomeVehicleMetric.saveSelected(AppServices.settings, context, custom)
        assertEquals(custom, HomeVehicleMetric.loadSelected(AppServices.settings, context))

        val backup = SettingsBackupCodec.export(context, "test")
        HomeVehicleMetric.saveSelected(AppServices.settings, context, HomeVehicleMetric.DEFAULTS)
        assertEquals(HomeVehicleMetric.DEFAULTS, HomeVehicleMetric.loadSelected(AppServices.settings, context))
        val outcome = SettingsBackupCodec.import(context, backup)
        assertTrue(!outcome.invalid && outcome.applied > 0)
        assertEquals(custom, HomeVehicleMetric.loadSelected(AppServices.settings, context))
    }

    @Test fun decodeNormalizesCorruptDuplicatesAndShortListsToFourUniqueMetrics() {
        assertEquals(HomeVehicleMetric.DEFAULTS, HomeVehicleMetric.decode(null))
        assertEquals(HomeVehicleMetric.DEFAULTS, HomeVehicleMetric.decode(""))
        assertEquals(
            listOf(
                HomeVehicleMetric.TIRE_PRESSURE,
                HomeVehicleMetric.FUEL_LEVEL,
                HomeVehicleMetric.RANGE,
                HomeVehicleMetric.SPEED,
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

    @Test fun recordsBothGearPropertiesAndOnlyPublishesSelectorChanges() {
        val properties = GearProperties()
        val snapshots = mutableListOf<HomeVehicleTelemetry.Snapshot>()
        val telemetry = startGearTelemetry(properties, snapshots)
        try {
            assertEquals(VehicleGear.PARK, snapshots.last().gear)
            properties.listeners.getValue(CURRENT_GEAR).onChangeEvent(GearEvent(CURRENT_GEAR, 16, 30))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(VehicleGear.PARK, snapshots.last().gear)

            properties.listeners.getValue(GEAR_SELECTION).onChangeEvent(GearEvent(GEAR_SELECTION, 2, 42))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(VehicleGear.REVERSE, snapshots.last().gear)

            properties.listeners.getValue(GEAR_SELECTION).onChangeEvent(GearEvent(GEAR_SELECTION, 8, 58, status = 1))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(snapshots.last().gear)

            val report = HomeVehicleTelemetry.gearDiagnosticReport()
            assertTrue(report.contains("initial property=GEAR_SELECTION(0x11400400) area=0 status=0 raw=4 timestampNs=0 display=P"))
            assertTrue(report.contains("initial property=CURRENT_GEAR(0x11400401) area=0 status=0 raw=4 timestampNs=0"))
            assertTrue(report.contains("callback property=CURRENT_GEAR(0x11400401) area=0 status=0 raw=16 timestampNs=30"))
            assertTrue(report.contains("callback property=GEAR_SELECTION(0x11400400) area=0 status=1 raw=8 timestampNs=58 display=unavailable"))
        } finally {
            telemetry.stop()
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(properties.listeners.isEmpty())
    }

    @Test fun selectorRegistrationRejectionSkipsPublishingAndKeepsTheComparison() {
        val properties = GearProperties(rejectedProperty = GEAR_SELECTION)
        val snapshots = mutableListOf<HomeVehicleTelemetry.Snapshot>()
        val telemetry = startGearTelemetry(properties, snapshots)
        try {
            assertTrue(snapshots.isEmpty())
            assertEquals(setOf(CURRENT_GEAR), properties.listeners.keys)
            val report = HomeVehicleTelemetry.gearDiagnosticReport()
            assertTrue(report.contains("listen property=GEAR_SELECTION(0x11400400) rate=0 registered=false"))
            assertTrue(report.contains("initial property=GEAR_SELECTION(0x11400400) area=0 status=0 raw=4 timestampNs=0 display=unavailable"))
            assertTrue(report.contains("listen property=CURRENT_GEAR(0x11400401) rate=0 registered=true"))
        } finally {
            telemetry.stop()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun startGearTelemetry(
        properties: GearProperties,
        snapshots: MutableList<HomeVehicleTelemetry.Snapshot>,
    ): HomeVehicleTelemetry {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = "ecarx.naviservice" })
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions("android.car.permission.CAR_POWERTRAIN")
        GearCar.properties = properties
        return HomeVehicleTelemetry(context, loadGearClass = { name ->
            if (name == "android.car.Car") GearCar::class.java else GearListener::class.java
        }) { snapshots.add(it) }.apply {
            newWorker = { HomeVehicleTelemetry.Worker(Handler(Looper.getMainLooper())) {} }
            start()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    interface GearListener {
        fun onChangeEvent(event: GearEvent)
    }

    data class GearEvent(val propertyId: Int, val value: Int, val timestamp: Long, val status: Int = 0) {
        val areaId = 0
    }

    class GearProperties(private val rejectedProperty: Int? = null) {
        val listeners = mutableMapOf<Int, GearListener>()

        fun registerListener(listener: GearListener, id: Int, rate: Float): Boolean {
            check(rate == 0f)
            if (id == rejectedProperty) return false
            listeners[id] = listener
            return true
        }

        fun getProperty(type: Class<*>, id: Int, area: Int): GearEvent {
            check(type == Int::class.javaObjectType && area == 0)
            return GearEvent(id, 4, 0)
        }

        fun unregisterListener(listener: GearListener) {
            listeners.values.removeAll { it === listener }
        }
    }

    class GearCar(private val manager: GearProperties) {
        fun connect() = Unit
        fun isConnected() = true
        fun getCarManager(name: String) = manager.takeIf { name == "property" }
        fun disconnect() = Unit

        companion object {
            lateinit var properties: GearProperties

            @JvmStatic
            fun createCar(context: Context, connection: ServiceConnection, handler: Handler) = GearCar(properties)
        }
    }

    private companion object {
        const val GEAR_SELECTION = 0x11400400
        const val CURRENT_GEAR = 0x11400401
    }

    @Test fun formatTileRendersVerifiedReadingsAndGracefulFallbacks() {
        val empty = HomeVehicleTelemetry.Snapshot()
        assertEquals("-- L", HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.FUEL_LEVEL, empty, true).value)
        assertEquals("-- km", HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.RANGE, empty, true).value)
        assertEquals("-- km", HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.ODOMETER, empty, true).value)
        val emptySpeed = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.SPEED, empty, true)
        assertEquals("-- km/h", emptySpeed.value)
        assertEquals(context.getString(R.string.home_vehicle_signal_unavailable), emptySpeed.detail)
        val emptyTires = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.TIRE_PRESSURE, empty, true)
        assertEquals(context.getString(R.string.home_vehicle_tires_unavailable), emptyTires.detail)

        val live = HomeVehicleTelemetry.Snapshot(
            fuelLiters = 39.4f,
            rangeKm = 400f,
            odometerKm = 63_883f,
            speedKmh = 42f,
            gear = VehicleGear.DRIVE,
            usageMode = 13,
            doorsOpen = mapOf(
                Door.DRIVER to false,
                Door.PASSENGER to true,
            ),
            tires = mapOf(
                1 to HomeVehicleTelemetry.TireReading(240f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
                3 to HomeVehicleTelemetry.TireReading(245f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
            ),
        )
        val fuel = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.FUEL_LEVEL, live, true)
        assertEquals("39.4 L", fuel.value)
        assertEquals(HomeVehicleTelemetry.Tone.ACCENT, fuel.tone)

        val zeroFuel = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.FUEL_LEVEL, live.copy(fuelLiters = 0f), true)
        assertEquals("0.0 L", zeroFuel.value)
        assertEquals("", zeroFuel.detail)
        val odometer = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.ODOMETER,
            live.copy(serviceDistanceKm = 5200f), true)
        assertEquals(context.getString(R.string.home_vehicle_service_distance, "5,200"), odometer.detail)
        val lowFuel = HomeVehicleTelemetry.formatTile(
            AppServices.settings,
            context, HomeVehicleMetric.FUEL_LEVEL, live.copy(fuelLiters = null, lowFuelWarning = true), true,
        )
        assertEquals(HomeVehicleTelemetry.Tone.WARNING, lowFuel.tone)

        val range = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.RANGE, live, true)
        assertEquals("400 km", range.value)

        val speed = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.SPEED, live, true)
        assertEquals("42 km/h", speed.value)
        assertEquals("", speed.detail)
        assertEquals(speed, HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.SPEED, live.copy(gear = null), true))

        val doorsOpen = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.DOORS, live, true)
        assertEquals(HomeVehicleTelemetry.Tone.WARNING, doorsOpen.tone)
        assertTrue(doorsOpen.value.contains(context.getString(R.string.home_vehicle_door_passenger)))

        val partialDoors = HomeVehicleTelemetry.formatTile(
            AppServices.settings,
            context, HomeVehicleMetric.DOORS, live.copy(doorsOpen = mapOf(Door.DRIVER to false)), true,
        )
        assertEquals("--", partialDoors.value)
        assertEquals(HomeVehicleTelemetry.Tone.NEUTRAL, partialDoors.tone)
        assertEquals(context.resources.getQuantityString(R.plurals.home_vehicle_doors_reported, Door.entries.size, 1, 5), partialDoors.detail)
        val allClosed = Door.entries.associateWith { false }
        val doorsClosed = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.DOORS,
            live.copy(doorsOpen = allClosed), true)
        assertEquals(HomeVehicleTelemetry.Tone.SUCCESS, doorsClosed.tone)
        assertEquals(context.getString(R.string.home_vehicle_doors_all_closed), doorsClosed.value)

        val tiresOk = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.TIRE_PRESSURE, live, true)
        assertTrue(tiresOk.value.contains("${context.getString(R.string.home_vehicle_wheel_fl)} 240 kPa"))
        assertTrue(tiresOk.value.contains("${context.getString(R.string.home_vehicle_wheel_fr)} 245 kPa"))
        assertTrue(tiresOk.value.contains("${context.getString(R.string.home_vehicle_wheel_rl)} ${context.getString(R.string.home_vehicle_signal_unavailable)}"))
        assertEquals(HomeVehicleTelemetry.Tone.NEUTRAL, tiresOk.tone)
        assertEquals(context.getString(R.string.home_vehicle_tires_reported, 2), tiresOk.detail)
        val complete = (1..4).associateWith { HomeVehicleTelemetry.TireReading(240f, 0, false) }
        val allTires = HomeVehicleTelemetry.formatTile(AppServices.settings, context, HomeVehicleMetric.TIRE_PRESSURE, live.copy(tires = complete), true)
        assertEquals(HomeVehicleTelemetry.Tone.SUCCESS, allTires.tone)
        assertEquals(context.getString(R.string.home_vehicle_tire_normal), allTires.detail)

        val tiresAlarm = HomeVehicleTelemetry.formatTile(
            AppServices.settings,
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
