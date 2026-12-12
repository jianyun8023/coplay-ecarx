package run.jianyun.coplay.airplay

import run.jianyun.coplay.airplay.NativeAirPlayProtocol.BufferedSetupFailure
import org.junit.Assert.*
import org.junit.Test

class BufferedPolicyReferenceTest {
    @Test fun setupRetainsTheAcceptedKeyAndReturnsSpecificFailureReasons() {
        val key = ByteArray(32)
        val base = mapOf<String, Any?>("shk" to key, "audioFormat" to 0x800000L)
        val ready = NativeAirPlayProtocol.bufferedSetupPlan(base)
        assertEquals(BufferedSetupFailure.NONE, ready.failure)
        assertSame(key, ready.key)
        assertEquals(0x800000L, ready.formatBits)

        for ((field, failure, bits) in listOf(
            Triple("shk" to ByteArray(31), BufferedSetupFailure.KEY, 0L),
            Triple("audioFormat" to 0x70800000L, BufferedSetupFailure.FORMAT, 0x70800000L),
            Triple("ct" to Double.NaN, BufferedSetupFailure.PARAMETERS, 0x800000L),
            Triple("spf" to "wrong", BufferedSetupFailure.PARAMETERS, 0x800000L),
        )) {
            val rejected = NativeAirPlayProtocol.bufferedSetupPlan(base + field)
            assertEquals(field.first, failure, rejected.failure)
            assertEquals(field.first, bits, rejected.formatBits)
            assertNull(field.first, rejected.key)
        }
    }

    @Test fun controlKeepsFullTimestampsAndSelectsTheFieldForEachCommand() {
        val body = mapOf("rtpTime" to Long.MIN_VALUE, "rate" to 1, "flushUntilTS" to Long.MAX_VALUE)
        val play = BufferedControlPlan(BufferedControlAction.SET_RATE, Long.MIN_VALUE, 1)
        val ignore = BufferedControlPlan(BufferedControlAction.NONE, null, 0)
        assertEquals(play, BufferedAudioControlPolicy.plan("SETRATE", body))
        assertEquals(play, BufferedAudioControlPolicy.plan("SETRATEANCHORTIME", body))
        assertEquals(BufferedControlPlan(BufferedControlAction.SET_RATE, null, 0),
            BufferedAudioControlPolicy.plan("SETRATE", mapOf("rate" to -0.0, "rtpTime" to "wrong")))
        assertEquals(BufferedControlPlan(BufferedControlAction.GET_ANCHOR, null, 0),
            BufferedAudioControlPolicy.plan("GETANCHOR", body))
        assertEquals(BufferedControlPlan(BufferedControlAction.FLUSH, Long.MAX_VALUE, 0),
            BufferedAudioControlPolicy.plan("FLUSHBUFFERED", body))
        assertEquals(ignore, BufferedAudioControlPolicy.plan("FLUSHBUFFERED", body - "flushUntilTS"))
        assertEquals(ignore, BufferedAudioControlPolicy.plan("SETRATE", body + ("rate" to 0.5)))
        assertEquals(ignore, BufferedAudioControlPolicy.plan("unknown", body))
    }
}
