package run.jianyun.coplay.airplay

import org.junit.Test

class SharedOutputPolicyContractTest {
    @Test fun nativeDecisionsMatchIndependentKotlinReference() = SharedOutputPolicyContract.verify()
}
