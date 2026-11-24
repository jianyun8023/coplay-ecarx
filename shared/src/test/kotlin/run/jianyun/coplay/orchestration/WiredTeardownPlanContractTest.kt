package run.jianyun.coplay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contracts session::wired_stack's real native release order and its phase-specific action ids. */
class WiredTeardownPlanContractTest {
    private val catchActions = listOf(
        0 to WiredCatchAction.CLOSE_CSM,
        1 to WiredCatchAction.CLOSE_MUX,
        2 to WiredCatchAction.CLOSE_NCM,
        3 to WiredCatchAction.DETACH_VPN,
    )
    private val finallyActions = listOf(
        4 to WiredFinallyAction.TERMINATE_WATCHDOG,
        5 to WiredFinallyAction.CLOSE_OWNED_IF_STALE,
        6 to WiredFinallyAction.CLOSE_USB_SESSION,
        7 to WiredFinallyAction.CLOSE_NCM,
    )

    private fun pack(vararg actions: Int): Long {
        var p = 0L
        actions.forEachIndexed { i, a -> p = p or ((a.toLong() + 1) shl (4 * i)) }
        return p
    }

    @Test fun everyActionIdDecodesInItsOwningPhase() {
        assertEquals(WiredCatchAction.entries.toSet(), catchActions.map { it.second }.toSet())
        assertEquals(WiredFinallyAction.entries.toSet(), finallyActions.map { it.second }.toSet())
        for ((id, action) in catchActions) {
            assertEquals(listOf(action), NativeWiredStack.decodeCatchPlan(pack(id)))
        }
        for ((id, action) in finallyActions) {
            assertEquals(listOf(action), NativeWiredStack.decodeFinallyPlan(pack(id)))
        }
        assertEquals(catchActions.map { it.second }, NativeWiredStack.decodeCatchPlan(0x4321))
        assertEquals(finallyActions.map { it.second }, NativeWiredStack.decodeFinallyPlan(0x8765))
    }

    @Test
    fun catchPlanClosesCsmThenMuxThenNcmOrDetachesVpn() {
        assertEquals(
            listOf(WiredCatchAction.CLOSE_CSM, WiredCatchAction.CLOSE_MUX, WiredCatchAction.CLOSE_NCM),
            NativeWiredStack.catchPlan(ncmOwnedLocally = true),
        )
        assertEquals(
            listOf(WiredCatchAction.CLOSE_CSM, WiredCatchAction.CLOSE_MUX, WiredCatchAction.DETACH_VPN),
            NativeWiredStack.catchPlan(ncmOwnedLocally = false),
        )
    }

    @Test
    fun finallyPlanReflectsEveryCombinationOfStaleAndOwnershipFacts() {
        for (stale in listOf(false, true)) for (ncm in listOf(false, true)) for (usb in listOf(false, true)) {
            val expected = buildList {
                add(WiredFinallyAction.TERMINATE_WATCHDOG)
                if (stale) add(WiredFinallyAction.CLOSE_OWNED_IF_STALE)
                if (usb) add(WiredFinallyAction.CLOSE_USB_SESSION)
                if (ncm) add(WiredFinallyAction.CLOSE_NCM)
            }
            assertEquals(expected, NativeWiredStack.finallyPlan(stale, ncm, usb))
        }
    }

    @Test fun unknownAndOtherPhaseActionsFailBeforeAnyCleanupExecutes() {
        // The entire remaining nibble space is either another phase's action or an unknown id.
        for (id in 4..14) {
            var executed = 0
            val error = assertThrows(WiredStackContractException::class.java) {
                NativeWiredStack.decodeCatchPlan(pack(0, id)).forEach { executed++ }
            }
            assertTrue(error.message!!.contains("action $id"))
            assertEquals(0, executed)
        }
        for (id in (0..3) + (8..14)) {
            var executed = 0
            val error = assertThrows(WiredStackContractException::class.java) {
                NativeWiredStack.decodeFinallyPlan(pack(4, id)).forEach { executed++ }
            }
            assertTrue(error.message!!.contains("action $id"))
            assertEquals(0, executed)
        }
    }

    @Test fun embeddedEndMarkersAreContractErrors() {
        assertEquals(emptyList<WiredCatchAction>(), NativeWiredStack.decodeCatchPlan(0))
        assertEquals(emptyList<WiredFinallyAction>(), NativeWiredStack.decodeFinallyPlan(0))
        for (raw in listOf(0x10L, 0x101L, Long.MIN_VALUE)) {
            assertThrows(WiredStackContractException::class.java) { NativeWiredStack.decodeCatchPlan(raw) }
        }
        for (raw in listOf(0x50L, 0x505L, Long.MIN_VALUE)) {
            assertThrows(WiredStackContractException::class.java) { NativeWiredStack.decodeFinallyPlan(raw) }
        }
    }
}
