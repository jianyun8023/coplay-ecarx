package run.jianyun.coplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceKeyPairTest {
    @Test fun keysFromDifferentSourcesAreSuppressedForLessThan1500Millis() {
        val pair = VoiceKeyPair()
        assertTrue(pair.allowCarPlayKey(10_000))
        assertFalse(pair.allowGenericKey(11_499))
        assertTrue(pair.allowGenericKey(11_500))
        assertFalse(pair.allowCarPlayKey(12_999))
        assertTrue(pair.allowCarPlayKey(13_000))
    }

    @Test fun pressesOfOneFamilyAreNotSuppressedByEachOther() {
        val pair = VoiceKeyPair()
        assertTrue(pair.allowGenericKey(10_000))
        assertTrue(pair.allowGenericKey(10_100))
        assertTrue(pair.allowCarPlayKey(20_000))
        assertTrue(pair.allowCarPlayKey(20_100))
    }
}
