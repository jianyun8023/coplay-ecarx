package run.jianyun.coplay.media

import org.junit.Assert.assertEquals
import org.junit.Test

/** Independent old algorithms exercise the production JNI facade, rather than a second active core. */
class VideoTimingContractTest {
    @Test fun recoveryPreservesStartupAcrossResetAndWrappedNanoTimes() {
        val reference = KotlinVideoBacklogRecovery()
        val actual = VideoBacklogRecovery()
        for (start in listOf(0L, -5_000_000_000, Long.MAX_VALUE - 5_000_000_000, Long.MIN_VALUE)) {
            reference.decoderStarted(start); actual.decoderStarted(start)
            reference.reset(); actual.reset()
            for (elapsed in listOf(0L, 1_000_000_000, 2_999_999_999, 3_000_000_000, 3_750_000_000)) {
                val now = start + elapsed
                val received = now - 400_000_000
                val newest = received + 200_000_000 + elapsed / 10
                assertEquals(reference.observe(now, received, 8, newest), actual.observe(now, received, 8, newest))
            }
            assertEquals(reference.observe(start, start, -1, null), actual.observe(start, start, -1, null))
        }
    }
}
