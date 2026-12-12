package run.jianyun.coplay.orchestration

import run.jianyun.coplay.orchestration.ConnectionRecovery.MenuExit
import run.jianyun.coplay.orchestration.ConnectionRecovery.MenuFailureDecision
import run.jianyun.coplay.orchestration.HostUsbRecovery.FallbackAction
import run.jianyun.coplay.transport.ConnectionFailureCause
import run.jianyun.coplay.network.WirelessStartupFailure
import run.jianyun.coplay.transport.TransportFailure
import run.jianyun.coplay.transport.TransportFailureKind
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ConnectionRecoveryTest {
    @Test fun usbTakeoverHonorsWirelessPreferenceAndFallbackPriority() {
        assertFalse(HostUsbRecovery.shouldTakeOver(true, true, false, false))
        assertTrue(HostUsbRecovery.shouldTakeOver(false, true, false, false))
        assertTrue(HostUsbRecovery.shouldTakeOver(true, false, false, false))
        assertTrue(HostUsbRecovery.shouldTakeOver(true, true, true, false))
        assertTrue(HostUsbRecovery.shouldTakeOver(true, true, false, true))

        val usb = HostUsbRecovery()
        assertEquals(FallbackAction.DEFER, usb.fallbackAction(true, false, false))
        assertEquals(FallbackAction.DEFER, usb.fallbackAction(true, true, false))
        assertEquals(FallbackAction.STOP, usb.fallbackAction(false, false, false))
        assertEquals(FallbackAction.RESTART, usb.fallbackAction(false, true, true))
        assertEquals(FallbackAction.START, usb.fallbackAction(false, true, false))
        assertNull(usb.delayMillis(false))
        assertEquals(2_000L, usb.delayMillis(true))
        usb.waiting()
        assertTrue(usb.reenumerating)
        assertEquals(10_000L, usb.delayMillis(true))
        usb.failed()
        assertFalse(usb.reenumerating)
        usb.waiting()
        usb.running()
        assertEquals(2_000L, usb.delayMillis(true))
        usb.waiting()
        usb.disconnected()
        assertEquals(2_000L, usb.delayMillis(true))
    }

    @Test fun resumingDoesNotReleaseTheUsbBlockOrForgetStartupFailures() {
        val state = HostFailureState()
        assertTrue(state.duplicateStartup(-1))
        for (generation in listOf(Int.MIN_VALUE, 0, Int.MAX_VALUE, -1)) {
            assertFalse("generation=$generation", state.duplicateStartup(generation))
            assertTrue(state.duplicateStartup(generation))
            state.stopUsb(generation)
            assertTrue(state.stopped)
            assertTrue(state.usbBlocks(generation))
            assertFalse(state.usbBlocks(generation.inv()))
            state.resume()
            assertFalse(state.stopped)
            assertTrue(state.usbBlocks(generation))
            state.usbFallback()
            assertFalse(state.usbBlocks(generation))
            assertTrue(state.duplicateStartup(generation))
        }
    }

    @Test fun retainedBackgroundFailureIsConsumedOnceOrClearedByForeground() {
        val state = BackgroundAttemptState()
        assertFalse(state.consumeFailure())
        state.keep()
        state.keep()
        assertTrue(state.consumeFailure())
        assertFalse(state.consumeFailure())
        state.keep()
        state.foreground()
        assertFalse(state.consumeFailure())
    }

    @Test fun menuExitPrioritizesDeferredFailureThenHandshakeThenRestart() {
        assertEquals(MenuFailureDecision(true, false), ConnectionRecovery.menuFailure(false, false))
        assertEquals(MenuFailureDecision(true, true), ConnectionRecovery.menuFailure(false, true))
        assertEquals(MenuFailureDecision(false, false), ConnectionRecovery.menuFailure(true, false))
        assertEquals(MenuFailureDecision(false, true), ConnectionRecovery.menuFailure(true, true))

        fun exit(hasFailure: Boolean = false, startup: Boolean = false, manual: Boolean = false,
            reconnect: Boolean = false, handshake: Boolean = false, pending: Boolean = hasFailure, controller: Boolean = false) =
            ConnectionRecovery.menuExit(hasFailure, startup, manual, reconnect, handshake, pending, controller)

        assertEquals(MenuExit.REPLAY_FAILURE, exit(hasFailure = true, startup = true, handshake = true))
        assertEquals(MenuExit.REPLAY_FAILURE, exit(hasFailure = true, manual = true))
        assertEquals(MenuExit.HANDSHAKE_IN_PROGRESS, exit(reconnect = true, handshake = true))
        assertEquals(MenuExit.RESTART, exit(hasFailure = true, manual = true, reconnect = true, controller = true))
        assertEquals(MenuExit.RESTART, exit(hasFailure = true, controller = true))
        assertEquals(MenuExit.RESTART, exit(reconnect = true, controller = true))
        assertEquals(MenuExit.RESTART, exit(pending = true, controller = true))
        assertEquals(MenuExit.START_IF_READY, exit(pending = true))
        assertEquals(MenuExit.START_IF_READY, exit(reconnect = true))
        assertEquals(MenuExit.START_IF_READY, exit(controller = true))
    }

    @Test fun recoveryRequiresProgressSinceSnapshotWithoutAnotherLoss() {
        val state = ControlRecoveryState()
        val initial = state.snapshot()
        state.loss()
        assertFalse(state.recoveredSince(initial))
        val afterLoss = state.snapshot()
        state.running()
        assertTrue(state.recoveredSince(initial))
        assertTrue(state.recoveredSince(afterLoss))
        state.loss()
        assertFalse(state.recoveredSince(initial))
        state.running()
        assertTrue(state.recoveredSince(initial))
    }

    @Test fun startupFailuresKeepTheirSeparateBudgetEligibility() {
        for (cause in WirelessStartupFailure.entries) {
            val expected = when (cause) {
                WirelessStartupFailure.HOTSPOT_NOT_READY, WirelessStartupFailure.FIRST_TCP_TIMEOUT -> ConnectionRecovery.STARTUP_RETRY
                else -> ConnectionRecovery.STARTUP_STOP
            }
            val decision = CarPlayStatus.Failed("localized", startupFailure = cause).recovery
            assertEquals(expected, decision.action)
            assertFalse(decision.requiresUserAction)
        }
    }

    @Test fun terminalPrecedenceAlsoPreservesMenuDeferral() {
        val rejected = CarPlayStatus.Failed("拒绝", automaticRetryAllowed = false)
        assertEquals(ConnectionRecovery.USER_ACTION, rejected.recovery.action)
        assertTrue(rejected.recovery.requiresUserAction)
        assertEquals(ConnectionRecovery.USB_PAIRING,
            rejected.copy(usbPairingFailure = UsbPairingFailure.TRUST_REFUSED).recovery.action)
        val unavailable = CarPlayStatus.Failed("unavailable", knownCause = ConnectionFailureCause.WIRELESS_CARPLAY_UNAVAILABLE)
        assertEquals(ConnectionRecovery.USER_ACTION, unavailable.recovery.action)
    }

    @Test fun transportKindsSurviveWrappingAndDoNotInterpretMessageText() {
        val radio = IOException("outer", TransportFailure(TransportFailureKind.BLUETOOTH_OFF, "蓝牙已关闭"))
        assertEquals(TransportFailureKind.BLUETOOTH_OFF, TransportFailureKind.from(radio))
        assertTrue(WirelessBootstrapRecovery.requiresUserAction(radio))
        assertFalse(WirelessBootstrapRecovery.retryable(radio))
        assertEquals(TransportFailureKind.OTHER, TransportFailureKind.from(IOException("AirPlay iAP tunnel")))
        assertFalse(WirelessBootstrapRecovery.requiresUserAction(IOException("Turn on Bluetooth")))
        val tunnel = IOException("outer", TransportFailure(TransportFailureKind.IAP_TUNNEL, "隧道已关闭"))
        assertEquals(15_000L, HostRetryState().schedule(startup = false,
            tunnel = TransportFailureKind.from(tunnel) == TransportFailureKind.IAP_TUNNEL))
    }

    @Test fun normalBackoffHasNoAttemptLimitAndTunnelDelayRemainsFixed() {
        val state = HostRetryState()
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L),
            (0..5).map { state.schedule(startup = false, tunnel = false) })
        repeat(3) {
            assertEquals(ConnectionRecovery.RETRY, CarPlayStatus.Failed("lost").recovery.action)
            assertEquals(15_000L, state.schedule(startup = false, tunnel = true))
        }
    }
}
