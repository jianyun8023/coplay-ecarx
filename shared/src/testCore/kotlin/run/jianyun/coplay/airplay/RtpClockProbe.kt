package run.jianyun.coplay.airplay

internal class RtpClockProbe(
    private val windowNs: Long = 3_000_000_000L,
    private val warmupNs: Long = 1_000_000_000L,
) {
    private var streamStartNs = 0L
    private var firstSample = 0L
    private var firstNs = 0L
    private var seen = false
    private var started = false
    private var done = false

    @Synchronized
    fun observe(sample: Int, nowNs: Long): Int? {
        if (done) return null
        val unsigned = sample.toLong() and 0xffff_ffffL
        if (!seen) {
            seen = true
            streamStartNs = nowNs
        }
        if (!started) {
            if (nowNs - streamStartNs < warmupNs) return null
            started = true
            firstSample = unsigned
            firstNs = nowNs
            return null
        }
        val elapsedNs = nowNs - firstNs
        if (elapsedNs < windowNs) return null
        done = true
        val ticks = (unsigned - firstSample) and 0xffff_ffffL
        return Math.round(ticks * 1_000_000_000.0 / elapsedNs).toInt()
    }
}
