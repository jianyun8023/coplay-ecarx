package run.jianyun.coplay.airplay

import org.junit.Assert.*
import org.junit.Test

class AirPlayTouchSlotsTest {
    @Test fun theFingerThatStaysKeepsItsSlotAndTheOtherIsReleasedWhereItWas() {
        val slots = KotlinAirPlayTouchSlots(2)
        assertEquals(listOf(c(0, .6, .5)), slots.assign(listOf(c(0, .6, .5))))
        assertEquals(listOf(c(0, .6, .5), c(1, .4, .3)), slots.assign(listOf(c(0, .6, .5), c(1, .4, .3))))
        assertEquals(listOf(c(0, .55, .45, down = false), c(1, .42, .35)),
            slots.assign(listOf(c(0, .55, .45, down = false), c(1, .42, .35))))
        assertEquals(listOf(c(1, .43, .36)), slots.assign(listOf(c(1, .43, .36))))
        assertEquals(listOf(c(1, .43, .36, down = false)), slots.assign(listOf(c(1, .43, .36, down = false))))
        assertEquals(emptyList<AirPlayContact>(), slots.assign(emptyList()))
    }

    @Test fun anEmptyListReleasesEveryFingerWhereItWas() {
        val slots = KotlinAirPlayTouchSlots(2)
        slots.assign(listOf(c(3, .1, .2), c(5, .7, .8)))
        assertEquals(listOf(c(0, .1, .2, down = false), c(1, .7, .8, down = false)), slots.assign(emptyList()))
        assertEquals(emptyList<AirPlayContact>(), slots.assign(emptyList()))
    }

    @Test fun aFingerMissingFromTheNextEventIsReleasedWhereItWas() {
        val slots = KotlinAirPlayTouchSlots(2)
        slots.assign(listOf(c(0, .1, .2), c(1, .7, .8)))
        assertEquals(listOf(c(0, .15, .25), c(1, .7, .8, down = false)), slots.assign(listOf(c(0, .15, .25))))
    }

    @Test fun aThirdFingerWaitsForAFreeSlot() {
        val slots = KotlinAirPlayTouchSlots(2)
        slots.assign(listOf(c(0, .1, .1), c(1, .2, .2)))
        assertEquals(listOf(c(0, .1, .1), c(1, .2, .2)),
            slots.assign(listOf(c(0, .1, .1), c(1, .2, .2), c(2, .3, .3))))
        assertEquals(listOf(c(0, .1, .1, down = false), c(1, .2, .2)),
            slots.assign(listOf(c(0, .1, .1, down = false), c(1, .2, .2), c(2, .3, .3))))
        assertEquals(listOf(c(0, .3, .3), c(1, .2, .2)), slots.assign(listOf(c(1, .2, .2), c(2, .3, .3))))
    }

    @Test fun aReleaseOfAFingerThatWasNeverReportedIsLeftOut() {
        assertEquals(emptyList<AirPlayContact>(), KotlinAirPlayTouchSlots(2).assign(listOf(c(4, .5, .5, down = false))))
    }

    @Test fun eachContactGoesInTheSlotItsIdNames() {
        assertArrayEquals(byteArrayOf(0, 0, 0, 0, 0, 0, 1, 1, 0x2c, 0x01, 0x90.toByte(), 0x01),
            AirPlayHid.touchReport(listOf(AirPlayContact(1, 300.0, 400.0, true))))
    }

    private fun c(id: Int, x: Double, y: Double, down: Boolean = true) = AirPlayContact(id, x, y, down)
}
