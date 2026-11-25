package run.jianyun.coplay.hud

import android.car.hardware.CarPropertyValue
import android.os.Handler
import android.os.Looper
import com.ecarx.xui.adaptapi.FunctionStatus
import com.ecarx.xui.adaptapi.binder.IConnectable
import com.ecarx.xui.adaptapi.car.ICar
import com.ecarx.xui.adaptapi.car.sensor.ISensor
import run.jianyun.coplay.transport.VehicleGear
import run.jianyun.coplay.transport.VehicleSpeedSample
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EcarxVehicleSpeedSourceTest {
    private lateinit var vendor: FakeVendorCar
    private var now = 1_000L

    @Before fun setUp() {
        android.car.Car.reset()
        vendor = FakeVendorCar()
        com.ecarx.xui.adaptapi.car.Car.instance = vendor
        android.car.Car.available = true
        android.car.Car.seeded[GEAR] = 8
    }

    @After fun tearDown() {
        android.car.Car.reset()
        com.ecarx.xui.adaptapi.car.Car.instance = null
    }

    private fun source(logs: MutableList<String> = mutableListOf()) =
        EcarxVehicleSpeedSource(RuntimeEnvironment.getApplication(), { logs += it }, { now }).apply {
            newWorker = { EcarxVehicleSpeedSource.Worker(Handler(Looper.getMainLooper())) {} }
        }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun reportsDriveSpeedAndGearInMetersPerSecond() {
        vendor.sensor.value = 12.5f
        val source = source()
        source.start()
        idle()

        vendor.watcher!!.onConnected()
        idle()

        val reading = source.drain()
        assertEquals(VehicleGear.DRIVE, reading!!.gear)
        assertEquals(1, reading.samples.size)
        assertEquals(1_000L, reading.samples[0].elapsedMillis)
        assertEquals(12.5, reading.samples[0].metersPerSecond, 1e-9)

        now = 2_000L
        vendor.sensor.value = 13.5f
        vendor.sensor.listener!!.onSensorValueChanged(SPEED, 13.5f)
        idle()
        val pushed = source.drain()!!
        assertEquals(13.5, pushed.samples.last().metersPerSecond, 1e-9)
        assertEquals(2_000L, pushed.samples.last().elapsedMillis)

        source.stop()
        idle()
        assertNull(source.drain())
        assertTrue(vendor.sensor.unregistered)
        assertTrue(android.car.Car.last!!.disconnected)
    }

    @Test fun mapsEverySelectedGearAndDropsUnknownOrErroredSelections() {
        val source = source()
        source.start()
        idle()
        vendor.watcher!!.onConnected()
        idle()

        val properties = android.car.Car.last!!.properties
        for ((raw, expected) in listOf(4 to VehicleGear.PARK, 2 to VehicleGear.REVERSE,
            1 to VehicleGear.NEUTRAL, 8 to VehicleGear.DRIVE)) {
            properties.listener!!.onChangeEvent(CarPropertyValue(GEAR, raw))
            idle()
            vendor.sensor.value = 3.0f
            vendor.sensor.listener!!.onSensorValueChanged(SPEED, 3.0f)
            idle()
            assertEquals(expected, source.drain()!!.gear)
        }

        properties.listener!!.onChangeEvent(CarPropertyValue(GEAR, 0))
        idle()
        assertNull(source.drain())
        properties.listener!!.onChangeEvent(CarPropertyValue(GEAR, 8, 1))
        idle()
        assertNull(source.drain())
    }

    @Test fun resumesSamplingAfterTheServiceReconnects() {
        vendor.sensor.value = 5.0f
        val source = source()
        source.start()
        idle()
        vendor.watcher!!.onConnected()
        idle()
        assertEquals(5.0, source.drain()!!.samples.last().metersPerSecond, 1e-9)

        vendor.watcher!!.onDisConnected()
        idle()
        assertNull(source.drain())

        vendor.watcher!!.onConnected()
        idle()
        now = 3_000L
        vendor.sensor.value = 7.0f
        vendor.sensor.listener!!.onSensorValueChanged(SPEED, 7.0f)
        idle()
        val reading = source.drain()!!
        assertEquals(7.0, reading.samples.last().metersPerSecond, 1e-9)
        assertEquals(VehicleGear.DRIVE, reading.gear)
    }

    @Test fun fallsBackToNoSpeedWhenTheSensorIsNotActive() {
        val source = source()
        source.start()
        idle()
        vendor.watcher!!.onConnected()
        idle()

        vendor.sensor.supported = FunctionStatus.notactive
        vendor.sensor.value = 9.0f
        vendor.sensor.listener!!.onSensorValueChanged(SPEED, 9.0f)
        idle()
        assertNull(source.drain())
        assertTrue(source.status()!!.contains("gear=D"))
    }

    @Test fun discardsUndrainedSpeedWhenTheServiceDisconnects() {
        vendor.sensor.value = 5.0f
        val source = source()
        source.start()
        idle()
        vendor.watcher!!.onConnected()
        idle()

        now = 2_000L
        vendor.sensor.value = 6.0f
        vendor.sensor.listener!!.onSensorValueChanged(SPEED, 6.0f)
        idle()
        vendor.watcher!!.onDisConnected()
        idle()
        assertNull(source.drain())

        now = 3_000L
        vendor.sensor.value = 7.0f
        vendor.sensor.listener!!.onSensorValueChanged(SPEED, 7.0f)
        idle()
        assertNull(source.drain())

        now = 4_000L
        vendor.sensor.value = 8.0f
        vendor.watcher!!.onConnected()
        idle()
        val resumed = source.drain()!!
        assertEquals(VehicleGear.DRIVE, resumed.gear)
        assertEquals(listOf(VehicleSpeedSample(4_000L, 8.0)), resumed.samples)
        source.stop()
        idle()
    }

    @Test fun rereadsGearAndResubscribesAfterThePropertyServiceReconnects() {
        vendor.sensor.value = 5.0f
        val source = source()
        source.start()
        idle()
        vendor.watcher!!.onConnected()
        idle()
        val car = android.car.Car.last!!
        val oldListener = car.properties.listener!!

        car.disconnectService()
        idle()
        assertNull(source.drain())
        now = 2_000L
        vendor.sensor.value = 6.0f
        vendor.sensor.listener!!.onSensorValueChanged(SPEED, 6.0f)
        oldListener.onChangeEvent(CarPropertyValue(GEAR, 8))
        idle()
        assertNull(source.drain())

        car.properties.values[GEAR] = 2
        now = 3_000L
        vendor.sensor.value = 1.0f
        car.connect()
        idle()
        val resumed = source.drain()!!
        assertEquals(VehicleGear.REVERSE, resumed.gear)
        assertEquals(listOf(VehicleSpeedSample(3_000L, 1.0)), resumed.samples)
        assertEquals(GEAR, car.properties.listenedProperty)

        now = 4_000L
        vendor.sensor.value = 0.0f
        car.properties.listener!!.onChangeEvent(CarPropertyValue(GEAR, 4))
        idle()
        val parked = source.drain()!!
        assertEquals(VehicleGear.PARK, parked.gear)
        assertEquals(listOf(VehicleSpeedSample(4_000L, 0.0)), parked.samples)
        source.stop()
        idle()
        assertNull(car.properties.listener)
        assertTrue(car.disconnected)
    }

    @Test fun doesNotAdvertiseSupportOffTheCar() {
        assertFalse(EcarxVehicleSpeedSource.supported(RuntimeEnvironment.getApplication()))
    }

    private class FakeSensor : ISensor {
        var value = 0f
        var supported = FunctionStatus.active
        var listener: ISensor.ISensorListener? = null
        var unregistered = false

        override fun isSensorSupported(sensor: Int): FunctionStatus = supported

        override fun getSensorLatestValue(sensor: Int): Float = value

        override fun registerListener(listener: ISensor.ISensorListener, sensor: Int, rate: Int): Boolean {
            this.listener = listener
            return true
        }

        override fun unregisterListener(listener: ISensor.ISensorListener) {
            this.listener = null
            unregistered = true
        }
    }

    private class FakeVendorCar : ICar, IConnectable {
        val sensor = FakeSensor()
        var watcher: IConnectable.IConnectWatcher? = null

        override fun getSensorManager(): ISensor = sensor

        override fun registerConnectWatcher(watcher: IConnectable.IConnectWatcher) {
            this.watcher = watcher
        }

        override fun unregisterConnectWatcher() {
            watcher = null
        }
    }

    private companion object {
        const val SPEED = 1048832
        const val GEAR = 289408000
    }
}
