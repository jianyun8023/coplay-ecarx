package run.jianyun.coplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Test

class CarPlayDisplayScaleTest {
    @Test fun arbitraryPercentagesPreserveEvenDimensionsAndPhysicalSize() {
        val native = AirPlayDisplayConfig(widthPixels = 1920, heightPixels = 978)
        val scaled = CarPlayDisplayScale.applyPercent(native, 55)
        assertEquals(1056, scaled.widthPixels)
        assertEquals(538, scaled.heightPixels)
        assertEquals(native.widthPhysicalMm, scaled.widthPhysicalMm)
        assertEquals(native.heightPhysicalMm, scaled.heightPhysicalMm)
    }

    @Test fun customPercentagesReachTheConfiguredMaximum() {
        val native = AirPlayDisplayConfig(widthPixels = 1920, heightPixels = 978)

        val widened = CarPlayDisplayScale.applyPercent(native, CarPlayDisplayScale.MAX_PERCENT)

        assertEquals(160, CarPlayDisplayScale.MAX_PERCENT)
        assertEquals(3072, widened.widthPixels)
        assertEquals(1566, widened.heightPixels)
        assertEquals(native.widthPhysicalMm, widened.widthPhysicalMm)
        assertEquals(widened, CarPlayDisplayScale.applyPercent(native, CarPlayDisplayScale.MAX_PERCENT + 60))
    }
}
