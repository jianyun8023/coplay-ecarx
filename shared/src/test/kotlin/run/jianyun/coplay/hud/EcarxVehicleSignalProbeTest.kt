package run.jianyun.coplay.hud

import android.car.Car
import android.car.hardware.CarPropertyValue
import run.jianyun.coplay.hud.EcarxVehicleSignalProbe.Door
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EcarxVehicleSignalProbeTest {
    @After fun clearCar() = Car.reset()

    private val modes = mutableListOf<Int?>()
    private val doors = mutableListOf<Pair<Door, Boolean?>>()

    private fun probe(logs: MutableList<String>) =
        EcarxVehicleSignalProbe(RuntimeEnvironment.getApplication(), { logs += it }, { modes += it }) { door, open ->
            doors += door to open
        }

    @Test fun logsCurrentValuesAndListensToEverySignal() {
        Car.available = true
        Car.seeded[557843202] = 13
        Car.seeded[560993300] = byteArrayOf(8, 1, 0x20, 2)
        val logs = mutableListOf<String>()
        val probe = probe(logs)
        assertTrue(probe.start())
        val properties = Car.last!!.properties
        assertEquals(EcarxVehicleSignalProbe.SIGNALS.map { it.id }, properties.listenedProperties)
        assertTrue(logs.toString(), "Vehicle signal usageMode current raw=13" in logs)
        assertTrue(logs.toString(), "Vehicle signal doorDriver current raw=08012002" in logs)
        // An unreadable signal says why and is still listened to.
        assertTrue(logs.toString(), logs.any { it.startsWith("Vehicle signal doorPassenger current failed: IllegalStateException") })

        properties.listener!!.onChangeEvent(CarPropertyValue(557843202, 2))
        properties.listener!!.onChangeEvent(CarPropertyValue(560993300, byteArrayOf(8, 1, 0x20, 4)))
        properties.listener!!.onChangeEvent(CarPropertyValue(557843202, 13, 1))
        properties.listener!!.onErrorEvent(560993302, 0)
        assertTrue(logs.toString(), "Vehicle signal usageMode changed raw=2" in logs)
        assertTrue(logs.toString(), "Vehicle signal doorDriver changed raw=08012004" in logs)
        assertTrue(logs.toString(), "Vehicle signal doorPassenger error area=0" in logs)
        // Unavailable VHAL samples and callback errors invalidate the previous reading.
        assertEquals(listOf(13, 2, null), modes)
        assertEquals(listOf(Door.DRIVER to true, Door.DRIVER_REAR to null, Door.PASSENGER to null,
            Door.PASSENGER_REAR to null, Door.TAILGATE to null, Door.DRIVER to false, Door.PASSENGER to null), doors)

        // Unknown door bytes and service loss both invalidate readings.
        properties.listener!!.onChangeEvent(CarPropertyValue(560993300, byteArrayOf(8, 1, 0x20, 0)))
        assertEquals(Door.DRIVER to null, doors.last())

        probe.stop()
        assertNull(properties.listener)
        assertTrue(Car.last!!.disconnected)
    }

    @Test fun disconnectInvalidatesAllSignalsBeforeNewInitialValues() {
        Car.available = true
        val probe = probe(mutableListOf())
        assertTrue(probe.start())
        modes.clear()
        doors.clear()
        val car = Car.last!!
        car.disconnectService()
        assertEquals(listOf<Int?>(null), modes)
        assertEquals(Door.entries.map { it to null }, doors)
        car.properties.values[557843202] = 11
        car.properties.values[560993304] = byteArrayOf(4)
        car.connect()
        assertEquals(11, modes.last())
        assertEquals(Door.TAILGATE to false, doors.last())
        probe.stop()
    }

    @Test fun reportsAMissingCarService() {
        assertFalse(probe(mutableListOf()).start())
    }

    @Test fun rendersValuesForTheReport() {
        assertEquals("null", EcarxVehicleSignalProbe.render(null))
        assertEquals("0a00ff", EcarxVehicleSignalProbe.render(byteArrayOf(10, 0, -1)))
        assertEquals("[1,2]", EcarxVehicleSignalProbe.render(intArrayOf(1, 2)))
        assertEquals("id=7", EcarxVehicleSignalProbe.nameOf(7))
    }
}
