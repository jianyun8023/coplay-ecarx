package run.jianyun.coplay.orchestration

import run.jianyun.coplay.airplay.NativeMedia

internal class WiredStackContractException(message: String) :
    IllegalStateException("Wired stack JNI contract violation: $message")

internal enum class WiredCatchAction { CLOSE_CSM, CLOSE_MUX, CLOSE_NCM, DETACH_VPN }
internal enum class WiredFinallyAction { TERMINATE_WATCHDOG, CLOSE_OWNED_IF_STALE, CLOSE_USB_SESSION, CLOSE_NCM }

/** Wired bring-up policy owned by the Rust core; the host only executes the returned action. */
internal object NativeWiredStack {
    init { NativeMedia.requireAvailable() }

    /** 1 = clear the saved pair record and pair again; 0 = rethrow the original failure. */
    @JvmStatic external fun carkitErrorAction(hasSaved: Boolean, rejection: Int): Int

    /** 1 = the control channel failed; 0 = it ended normally. Codes mirror Iap2WiredControlTerminal. */
    @JvmStatic external fun terminalOutcome(terminal: Int): Int

    /** Wired bring-up action codes, shared with session::wired_stack::advance. */
    const val BRING_UP_BEGIN = 0
    const val BRING_UP_OPEN_MUX = 1
    const val BRING_UP_ADOPT_MUX = 2
    const val BRING_UP_LOAD_PAIR = 3
    const val BRING_UP_OPEN_CARKIT = 4
    const val BRING_UP_OPEN_CSM = 5
    const val BRING_UP_ATTACH_VPN = 6
    const val BRING_UP_BUILD_ENDPOINT = 7
    const val BRING_UP_RUN_CONTROL = 8
    const val BRING_UP_DONE = 9
    const val BRING_UP_ABORT_CLOSE_MUX = 10
    const val BRING_UP_ABORT_CLOSE_CSM = 11
    const val BRING_UP_ABORT_DETACH_VPN = 12

    /** Next bring-up action from (current action, approved gate fact); the core owns the order. */
    @JvmStatic external fun advance(action: Int, approved: Int): Int

    fun catchPlan(ncmOwnedLocally: Boolean): List<WiredCatchAction> =
        decodeCatchPlan(teardownPlan(0, if (ncmOwnedLocally) 2 else 0))

    fun finallyPlan(stale: Boolean, ncmOwnedLocally: Boolean, usbOwnedLocally: Boolean): List<WiredFinallyAction> =
        decodeFinallyPlan(teardownPlan(1,
            (if (stale) 1 else 0) or (if (ncmOwnedLocally) 2 else 0) or (if (usbOwnedLocally) 4 else 0)))

    internal fun decodeCatchPlan(raw: Long): List<WiredCatchAction> = decodeTeardownPlan(raw) { id ->
        when (id) {
            0 -> WiredCatchAction.CLOSE_CSM
            1 -> WiredCatchAction.CLOSE_MUX
            2 -> WiredCatchAction.CLOSE_NCM
            3 -> WiredCatchAction.DETACH_VPN
            else -> throw WiredStackContractException("unknown or non-catch teardown action $id")
        }
    }

    internal fun decodeFinallyPlan(raw: Long): List<WiredFinallyAction> = decodeTeardownPlan(raw) { id ->
        when (id) {
            4 -> WiredFinallyAction.TERMINATE_WATCHDOG
            5 -> WiredFinallyAction.CLOSE_OWNED_IF_STALE
            6 -> WiredFinallyAction.CLOSE_USB_SESSION
            7 -> WiredFinallyAction.CLOSE_NCM
            else -> throw WiredStackContractException("unknown or non-finally teardown action $id")
        }
    }

    private inline fun <T> decodeTeardownPlan(raw: Long, action: (Int) -> T): List<T> = buildList {
        var packed = raw
        while (packed != 0L) {
            val nibble = (packed and 0xF).toInt()
            if (nibble == 0) throw WiredStackContractException("teardown actions after end marker")
            add(action(nibble - 1))
            packed = packed ushr 4
        }
    }

    /** Packed ordered teardown plan (nibbles, action+1, 0 = end); the core owns the release order. */
    @JvmStatic private external fun teardownPlan(phase: Int, facts: Int): Long
}
