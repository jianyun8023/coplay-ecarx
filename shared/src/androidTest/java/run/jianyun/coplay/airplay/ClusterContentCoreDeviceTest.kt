package run.jianyun.coplay.airplay

import org.junit.Test

class ClusterContentCoreDeviceTest {
    @Test fun transitionsMatchIndependentKotlin() = ClusterContentCoreContract.transitionsMatchIndependentKotlin()
    @Test fun retainedUtf16AndLateResults() = ClusterContentCoreContract.retainedUtf16AndLateResultsKeepTheOldContract()
}
