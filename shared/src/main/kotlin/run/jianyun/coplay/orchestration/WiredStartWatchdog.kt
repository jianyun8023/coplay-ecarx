package run.jianyun.coplay.orchestration

internal class WiredStartWatchdog(
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val onTimeout: () -> Unit,
    private val secondRequestCanStillGoOut: () -> Boolean = { false },
    private val onHold: () -> Unit = {},
    private val timeoutMillis: Long = TIMEOUT_MILLIS,
) {
    private val core = StartupWatchdogCore(0, timeout = timeoutMillis)
    private var cancelTimer: (() -> Unit)? = null

    @Synchronized fun startSessionSent() {
        val result = core.event(1)
        if (result.has(StartupWatchdogCore.ARM)) arm(result)
    }

    @Synchronized fun startSessionSentAgain() {
        val result = core.event(2)
        if (!result.has(StartupWatchdogCore.ACCEPTED)) return
        cancel()
        arm(core.event(15))
    }

    @Synchronized fun sessionActive() { core.event(3); cancel() }
    @Synchronized fun terminate() { core.event(3); cancel() }

    private fun arm(result: StartupWatchdogCore.Step) {
        val generation = result.generation
        cancelTimer = schedule(result.delay) { expire(generation) }
    }

    private fun expire(armedGeneration: Int) {
        val holding = synchronized(this) {
            val decision = core.event(4, armedGeneration).flags
            if (decision == 0) return
            val result = core.event(5, condition = decision == 2 && secondRequestCanStillGoOut())
            if (result.has(StartupWatchdogCore.HOLD)) {
                arm(result)
                true
            } else {
                cancelTimer = null
                false
            }
        }
        if (holding) onHold() else onTimeout()
    }

    private fun cancel() { cancelTimer?.invoke(); cancelTimer = null }

    companion object {
        val TIMEOUT_MILLIS: Long get() = ControllerLifecycleCore.timingPolicy(14)

        val HELD_TIMEOUT_MILLIS: Long get() = ControllerLifecycleCore.timingPolicy(15)
    }
}
