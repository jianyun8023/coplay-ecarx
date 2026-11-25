package run.jianyun.coplay.media

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MicrophoneConfigHandoffContractTest {
    @Test
    fun reuseOnlyAfterACommittedConfigurationAndReplaceOtherwise() {
        val handoff = NativeMicrophone.uplinkConfigCreate()
        try {
            assertEquals(1, NativeMicrophone.uplinkConfigDecide(handoff, "cfg-a", "key-a"))
            NativeMicrophone.uplinkConfigCommit(handoff, "cfg-a", "key-a")
            assertEquals(0, NativeMicrophone.uplinkConfigDecide(handoff, "cfg-a", "key-a"))
            assertEquals(2, NativeMicrophone.uplinkConfigDecide(handoff, "cfg-b", "key-a"))
            assertEquals(1, NativeMicrophone.uplinkConfigDecide(handoff, "cfg-c", "key-b"))
        } finally {
            NativeMicrophone.uplinkConfigDestroy(handoff)
        }
    }
}
