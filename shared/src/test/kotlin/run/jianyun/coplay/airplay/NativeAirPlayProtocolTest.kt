package run.jianyun.coplay.airplay

import org.junit.Test

class NativeAirPlayProtocolTest {
    @Test fun cornerMaskTraversalPreservesDepthOrderAndOpaqueLeaves() = AirPlayProtocolContract.cornerMasks()
    @Test fun commandsAndBonjourMatchIndependentContracts() = AirPlayProtocolContract.commandsAndBonjour()
    @Test fun declarationsMatchIndependentKotlin() = AirPlayProtocolContract.declarations()
}
