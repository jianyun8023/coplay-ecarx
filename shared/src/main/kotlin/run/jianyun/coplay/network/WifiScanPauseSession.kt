package run.jianyun.coplay.network

internal enum class WifiScanSwitchResult(val reason: String, val changedNothing: Boolean) {
    DONE("done", false),

    ALREADY_OFF("already-off", true),
    UNSUPPORTED("unsupported-firmware", true),

    DENIED("denied", true),

    UNKNOWN("no-reply", false),
}

internal class WifiScanPauseJournal(initialPending: Boolean, private val commit: (Boolean) -> Boolean) {
    var pending = initialPending
        private set

    fun save(value: Boolean): Boolean = commit(value).also { committed ->
        if (committed) pending = value
    }
}

internal class WifiScanPauseSession(
    private val setEnabled: (Boolean) -> WifiScanSwitchResult,
    private val loadJournal: () -> Boolean,
    private val saveJournal: (Boolean) -> Boolean,
) {
    class Outcome(val paused: Boolean, val reason: String)

    private val owners = mutableSetOf<Any>()
    private var pauseConfirmed = false

    fun acquire(owner: Any, current: () -> Boolean): Outcome {
        if (!current()) return Outcome(false, CANCELLED)
        owners.add(owner)
        if (pauseConfirmed) return Outcome(true, WifiScanSwitchResult.DONE.reason)
        var reply: WifiScanSwitchResult? = null
        var acquired = false
        try {
            val earlierPause = loadJournal()
            if (!earlierPause && !saveJournal(true)) return Outcome(false, JOURNAL_FAILED)
            val result = setEnabled(false).also { reply = it }
            pauseConfirmed = result == WifiScanSwitchResult.DONE ||
                (result == WifiScanSwitchResult.ALREADY_OFF && earlierPause)
            acquired = pauseConfirmed && current()
            if (!pauseConfirmed && result.changedNothing && !earlierPause) saveJournal(false)
        } finally {
            if (!acquired) owners.remove(owner)
        }
        if (acquired) return Outcome(true, WifiScanSwitchResult.DONE.reason)
        val reason = if (pauseConfirmed) CANCELLED else reply?.reason ?: WifiScanSwitchResult.UNKNOWN.reason
        recover()
        return Outcome(false, reason)
    }

    fun release(owner: Any): Boolean {
        owners.remove(owner)
        return recover()
    }

    fun recover(): Boolean {
        if (owners.isNotEmpty()) return true
        pauseConfirmed = false
        if (!loadJournal()) return true
        if (setEnabled(true) != WifiScanSwitchResult.DONE) return false
        return saveJournal(false)
    }

    fun recoveryPending(): Boolean = owners.isEmpty() && loadJournal()

    private companion object {
        const val CANCELLED = "cancelled"
        const val JOURNAL_FAILED = "journal-failed"
    }
}
