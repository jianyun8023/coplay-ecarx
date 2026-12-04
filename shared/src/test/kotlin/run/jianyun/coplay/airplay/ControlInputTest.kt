package run.jianyun.coplay.airplay

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ControlInputTest {
    @Test fun encryptedSplits() = ControlInputContract.everySplitPreservesCipherAndRtspResidue()
    @Test fun activationLimitsAndClose() = ControlInputContract.activationLimitsAndCloseKeepTheirExistingBoundary()
}
