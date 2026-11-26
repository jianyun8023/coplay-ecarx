package run.jianyun.coplay.orchestration

import run.jianyun.coplay.transport.ConnectionFailureCause
import run.jianyun.coplay.transport.Iap2BootstrapPhase

internal class Iap2BootstrapWatchdog(
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val onTimeout: (Iap2BootstrapStall) -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
    private val log: (String) -> Unit = {},
) {
    private val core = StartupWatchdogCore(2, now = nowNanos())
    val finished: Boolean get() = core.finished
    private var cancelTimer: (() -> Unit)? = null

    @Synchronized fun mark(phase: Iap2BootstrapPhase, atNanos: Long = nowNanos()) {
        val progress = core.event(6, phase.ordinal, atNanos)
        if (progress.has(StartupWatchdogCore.DUPLICATE)) {
            log("bootstrap phase=${phase.name} already at=${Iap2BootstrapPhase.entries[progress.reached].name} ignored")
            return
        }
        if (!progress.has(StartupWatchdogCore.PROGRESS)) return
        log("bootstrap phase=${phase.name} sincePreviousMs=${progress.elapsed}")
        val timer = core.event(14, phase.ordinal)
        if (timer.has(StartupWatchdogCore.CANCEL)) cancel()
        if (timer.has(StartupWatchdogCore.ARM)) {
            val generation = timer.generation
            cancelTimer = schedule(timer.delay) { expire(generation) }
        }
    }

    @Synchronized fun terminate(): Boolean {
        val result = core.event(3)
        if (result.has(StartupWatchdogCore.CANCEL)) cancel()
        return result.has(StartupWatchdogCore.ACCEPTED)
    }

    private fun expire(armedGeneration: Int) {
        val stall = synchronized(this) {
            val result = core.event(7, armedGeneration)
            if (!result.has(StartupWatchdogCore.TIMEOUT)) return
            cancelTimer = null
            Iap2BootstrapStall(
                Iap2BootstrapPhase.entries[result.reached], Iap2BootstrapPhase.entries[result.missing],
                StartupWatchdogCore.elapsed(result.baseNanos, nowNanos()),
            )
        }
        onTimeout(stall)
    }

    private fun cancel() { cancelTimer?.invoke(); cancelTimer = null }

}

internal object Iap2BootstrapPolicy {
    val RFCOMM_TO_CSM_MILLIS: Long get() = StartupWatchdogCore.budget(Iap2BootstrapPhase.CSM_ESTABLISHED.ordinal)

    val CSM_TO_MFI_MILLIS: Long get() = StartupWatchdogCore.budget(Iap2BootstrapPhase.MFi_AUTHENTICATED.ordinal)

    val MFI_TO_PROGRESS_MILLIS: Long get() = StartupWatchdogCore.budget(Iap2BootstrapPhase.WIRELESS_CARPLAY_AVAILABLE.ordinal)

    val PARTIAL_PROGRESS_MILLIS: Long get() = StartupWatchdogCore.budget(Iap2BootstrapPhase.TRANSPORT_IDENTIFIED.ordinal)

    fun budgetToReach(missing: Iap2BootstrapPhase): Long = StartupWatchdogCore.budget(missing.ordinal)
}

internal data class Iap2BootstrapStall(
    val reached: Iap2BootstrapPhase,
    val missing: Iap2BootstrapPhase,
    val waitedMillis: Long,
) {
    val cause: ConnectionFailureCause
        get() = if (StartupWatchdogCore.bluetoothStall(reached.ordinal)) ConnectionFailureCause.WIRELESS_BLUETOOTH_LINK_FAILED
            else ConnectionFailureCause.WIRELESS_PHONE_NOT_RESPONDING

    fun message(): String = when (reached) {
        Iap2BootstrapPhase.RFCOMM_CONNECTED ->
            "The Bluetooth link connected but the iPhone never opened an iAP2 control session; " +
                "waited ${waitedMillis}ms for CSM after RFCOMM connected"
        else ->
            "The iPhone stopped responding during the wireless iAP2 handshake after " +
                "${reached.name}; waited ${waitedMillis}ms for ${missing.name}"
    }

    fun logLine(): String = "bootstrap stall reached=${reached.name} missing=${missing.name} waitedMs=$waitedMillis"
}
