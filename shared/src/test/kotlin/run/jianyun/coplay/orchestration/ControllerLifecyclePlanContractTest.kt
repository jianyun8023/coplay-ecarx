package run.jianyun.coplay.orchestration

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins session::controller's real JNI plans as well as the boundary's rejected action ids. */
class ControllerLifecyclePlanContractTest {
    private val teardown = listOf(
        1 to ControllerTeardownAction.CLOSE_WIRELESS_STACK,
        2 to ControllerTeardownAction.CLOSE_WIFI_SCAN_PAUSE,
        3 to ControllerTeardownAction.CLOSE_CSM,
        4 to ControllerTeardownAction.CLOSE_MUX,
        5 to ControllerTeardownAction.DETACH_VPN,
        6 to ControllerTeardownAction.CLOSE_MFI,
        7 to ControllerTeardownAction.CLOSE_LOCATION,
    )
    private val wireless = listOf(
        1 to WirelessCloseAction.TERMINATE_WATCHDOGS,
        2 to WirelessCloseAction.CLOSE_DIAGNOSTICS,
        3 to WirelessCloseAction.CLEAR_CONNECTION_PROOF,
        4 to WirelessCloseAction.CLEAR_IAP_TUNNEL_HANDLER,
        5 to WirelessCloseAction.DETACH_AIRPLAY_SERVICE,
        6 to WirelessCloseAction.CLOSE_TUNNELS,
        7 to WirelessCloseAction.CLOSE_BLUETOOTH,
        8 to WirelessCloseAction.CLOSE_HOTSPOT,
        9 to WirelessCloseAction.TAKE_BONJOUR,
        10 to WirelessCloseAction.CLEAR_ENDPOINT,
    )

    @Test fun everyActionIdDecodesToItsNamedAction() {
        assertEquals(ControllerTeardownAction.entries.toSet(), teardown.map { it.second }.toSet())
        assertEquals(WirelessCloseAction.entries.toSet(), wireless.map { it.second }.toSet())
        for ((id, action) in teardown) {
            assertEquals(listOf(action), ControllerLifecycleCore.decodeTeardownPlan(intArrayOf(id)))
        }
        for ((id, action) in wireless) {
            assertEquals(listOf(action), ControllerLifecycleCore.decodeWirelessClosePlan(intArrayOf(id)))
        }
    }

    @Test fun nativeControllerPlansPreserveBothTransportOrders() {
        ControllerLifecycleCore.requireNative()
        for ((isWireless, ids) in listOf(
            false to intArrayOf(3, 4, 5, 6, 7),
            true to intArrayOf(1, 2, 4, 6, 7),
        )) {
            for (location in listOf(false, true)) {
                val owner = arrayOf(NativeCarPlayController.create(isWireless, location))
                assertArrayEquals(ids, NativeCarPlayController.teardownPlan(owner))
                assertEquals(ids.map { id -> teardown.single { it.first == id }.second },
                    ControllerLifecycleCore(isWireless, location).teardownPlan())
            }
        }
    }

    @Test fun nativeWirelessPlansOnlyClearTheCurrentRunsTunnelHandler() {
        ControllerLifecycleCore.requireNative()
        for (current in listOf(false, true)) {
            val expected = wireless.filter { current || it.first != 4 }
            assertArrayEquals(expected.map { it.first }.toIntArray(), NativeCarPlayController.wirelessClosePlan(current))
            assertEquals(expected.map { it.second }, ControllerLifecycleCore.wirelessClosePlan(current))
        }
    }

    @Test fun unknownIdsFailBeforeAnyActionIsExecuted() {
        for (id in listOf(Int.MIN_VALUE, -1, 0, 8, 99, Int.MAX_VALUE)) {
            var executed = 0
            val error = assertThrows(ControllerLifecycleContractException::class.java) {
                ControllerLifecycleCore.decodeTeardownPlan(intArrayOf(1, id)).forEach { executed++ }
            }
            assertTrue(error.message!!.contains("action $id"))
            assertEquals(0, executed)
        }
        for (id in listOf(Int.MIN_VALUE, -1, 0, 11, 99, Int.MAX_VALUE)) {
            var executed = 0
            val error = assertThrows(ControllerLifecycleContractException::class.java) {
                ControllerLifecycleCore.decodeWirelessClosePlan(intArrayOf(1, id)).forEach { executed++ }
            }
            assertTrue(error.message!!.contains("action $id"))
            assertEquals(0, executed)
        }
    }
}
