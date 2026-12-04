package run.jianyun.coplay

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class GeelyWheelKeyCodesTest {
    @Test fun geelyOnlySubscribesToTheVoiceKey() {
        assertArrayEquals(intArrayOf(200231), GeelyWheelKeyCodes.SIRI_ONLY)
    }
}
