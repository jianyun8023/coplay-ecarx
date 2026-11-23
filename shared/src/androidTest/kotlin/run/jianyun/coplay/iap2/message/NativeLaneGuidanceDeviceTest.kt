package run.jianyun.coplay.iap2.message

import run.jianyun.coplay.airplay.NativeMedia
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeLaneGuidanceDeviceTest {
    @Test fun laneParsingMatchesThePlatformContract() {
        assertTrue(NativeMedia.available)
        LaneGuidanceCoreContract.verify()
    }
}
