package run.jianyun.coplay.network

import org.junit.Test

class HotspotAddressCoreParityTest {
    @Test fun addressSelectionMatchesTheKotlinContract() = HotspotAddressCoreContract.verifySelection()
    @Test fun recoveryClocksWaitsAndCancellationMatchTheKotlinContract() = HotspotAddressCoreContract.verifyRecovery()
}
