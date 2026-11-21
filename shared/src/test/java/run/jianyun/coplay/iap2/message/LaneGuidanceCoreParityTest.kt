package run.jianyun.coplay.iap2.message

import org.junit.Test

class LaneGuidanceCoreParityTest {
    @Test fun laneParsingMatchesTheKotlinContract() = LaneGuidanceCoreContract.verify()
}
