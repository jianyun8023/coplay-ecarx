package run.jianyun.coplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AirPlayDisplaySettingsTest {
    @Test fun calibratedWidthIsAppliedToTheCurrentCanvas() {
        assertEquals(AirPlayPhysicalSizeMm(240, 135), AirPlayDisplaySettings.resolvePhysicalSizeMm(1920, 1080, 240))
        assertEquals(AirPlayPhysicalSizeMm(240, 118), AirPlayDisplaySettings.resolvePhysicalSizeMm(1920, 944, 240))
    }

    @Test fun reportedDimensionsStayWithinTheProtocolRange() {
        assertEquals(AirPlayPhysicalSizeMm(1, 1), AirPlayDisplaySettings.resolvePhysicalSizeMm(1920, 1080, -1))
        assertEquals(AirPlayPhysicalSizeMm(2000, 2000), AirPlayDisplaySettings.resolvePhysicalSizeMm(1, 4000, 3000))
        assertThrows(IllegalArgumentException::class.java) {
            AirPlayDisplaySettings.resolvePhysicalSizeMm(0, 1080, 240)
        }
    }
}
