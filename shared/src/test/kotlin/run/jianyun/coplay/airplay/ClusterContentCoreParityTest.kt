package run.jianyun.coplay.airplay

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ClusterContentCoreParityTest {
    @Test fun transitionsMatchIndependentKotlin() = ClusterContentCoreContract.transitionsMatchIndependentKotlin()
    @Test fun retainedUtf16AndLateResults() = ClusterContentCoreContract.retainedUtf16AndLateResultsKeepTheOldContract()
}
