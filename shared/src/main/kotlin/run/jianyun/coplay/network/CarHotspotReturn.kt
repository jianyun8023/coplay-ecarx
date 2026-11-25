package run.jianyun.coplay.network

internal object CarHotspotReturn {
    enum class Outcome { ON, UNKNOWN, TIMED_OUT, CANCELLED }

    fun await(
        state: () -> Boolean?,
        isCurrent: () -> Boolean,
        timeoutMillis: Long,
        nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
        pause: (Long) -> Unit = Thread::sleep,
        log: (String) -> Unit = {},
    ): Outcome {
        val started = nowMillis()
        var waiting = false
        while (true) {
            if (Thread.currentThread().isInterrupted || !isCurrent()) return Outcome.CANCELLED
            when (state()) {
                true -> {
                    if (waiting) log("car hotspot back on waitMs=${nowMillis() - started}")
                    return Outcome.ON
                }
                null -> return Outcome.UNKNOWN
                false -> Unit
            }
            if (!waiting) log("car hotspot still off; waiting for the car to turn it back on budgetMs=$timeoutMillis")
            waiting = true
            val remaining = NativeHotspotRecovery.returnWait(started, timeoutMillis, nowMillis())
            if (remaining <= 0) return Outcome.TIMED_OUT
            try {
                pause(remaining)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return Outcome.CANCELLED
            }
        }
    }

}

object CarRadioOutage {
    private val state = NativeHotspotRecovery.outageCreate()

    @Synchronized fun mark(nowMillis: Long = android.os.SystemClock.elapsedRealtime()) {
        NativeHotspotRecovery.outageEvent(state, 0, nowMillis, 0)
    }

    @Synchronized fun clear() { NativeHotspotRecovery.outageEvent(state, 1, 0, 0) }

    @Synchronized fun active(nowMillis: Long = android.os.SystemClock.elapsedRealtime(), budgetMillis: Long = BUDGET_MILLIS): Boolean =
        NativeHotspotRecovery.outageEvent(state, 2, nowMillis, budgetMillis)

    const val BUDGET_MILLIS = 30 * 60_000L
}
