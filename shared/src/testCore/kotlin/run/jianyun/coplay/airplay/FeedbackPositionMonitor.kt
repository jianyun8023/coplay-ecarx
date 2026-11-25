package run.jianyun.coplay.airplay

internal class FeedbackPositionMonitor(
    private val sampleRate: Int,
    private val repeatNs: Long = 10_000_000_000L,
) {
    private var received: Long? = null
    private var baselineLogged = false
    private var lastOverrunNs: Long? = null

    @Synchronized
    fun observeRtp(sample: Int) {
        val unsigned = sample.toLong() and 0xffff_ffffL
        val current = received
        if (current == null || samplesAhead(unsigned, current) > 0) received = unsigned
    }

    @Synchronized
    fun onFeedback(type: Int, connectionId: Any?, reported: Long, nowNs: Long): String? {
        val received = received ?: return null
        val ahead = samplesAhead(reported, received)
        val overrun = ahead > OVERRUN_SECONDS * sampleRate
        val first = !baselineLogged
        if (!first && !overrun) return null
        if (!first && lastOverrunNs?.let { nowNs - it < repeatNs } == true) return null
        baselineLogged = true
        if (overrun) lastOverrunNs = nowNs
        return "Audio: feedback type=$type id=${connectionId ?: 0} reported=$reported received=$received " +
            "aheadMs=${ahead * 1000 / sampleRate}" + if (overrun) " overrun=true" else ""
    }

    internal companion object {
        const val OVERRUN_SECONDS = 0.1

        fun samplesAhead(sample: Long, base: Long): Long = ((sample - base) and 0xffff_ffffL).toInt().toLong()
    }
}
