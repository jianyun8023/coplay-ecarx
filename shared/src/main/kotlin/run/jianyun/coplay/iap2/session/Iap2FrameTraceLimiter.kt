package run.jianyun.coplay.iap2.session

import run.jianyun.coplay.iap2.trace.Iap2TraceDirection
import java.util.concurrent.ConcurrentHashMap

internal class Iap2FrameTraceLimiter(
    private val initialFrames: Long = 3,
    private val heartbeatNanos: Long = 60_000_000_000L,
) {
    data class Decision(val detail: Boolean, val suppressed: Long)

    private data class EndpointKey(val messageId: Int, val direction: Iap2TraceDirection)

    private class State {
        var seen: Long = 0
        var lastLoggedNs: Long? = null
        var suppressed: Long = 0
    }

    private val states = ConcurrentHashMap<EndpointKey, State>()

    fun select(
        direction: Iap2TraceDirection,
        messageId: Int,
        nowNs: Long,
        detailed: Boolean,
    ): Decision? {
        var decision: Decision? = null
        states.compute(EndpointKey(messageId, direction)) { _, existing ->
            val state = existing ?: State()
            state.seen++
            val heartbeatDue = state.lastLoggedNs?.let { nowNs - it >= heartbeatNanos } == true
            if (detailed || state.seen <= initialFrames || heartbeatDue) {
                decision = Decision(detail = detailed, suppressed = state.suppressed)
                state.suppressed = 0
                state.lastLoggedNs = nowNs
            } else {
                state.suppressed++
            }
            state
        }
        return decision
    }
}
