package run.jianyun.coplay.orchestration

import run.jianyun.coplay.airplay.AirPlayConfig
import run.jianyun.coplay.airplay.AirPlayDisplayConfig
import run.jianyun.coplay.airplay.AirPlayIdentity
import run.jianyun.coplay.airplay.AirPlayMediaHandler
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.airplay.AirPlaySessionListener
import run.jianyun.coplay.airplay.PairingStore
import run.jianyun.coplay.transport.Iap2IdentificationConfig
import run.jianyun.coplay.transport.Iap2WiredControlProgress
import java.net.Socket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Regression coverage for the two conditions behind the wired reconnect fix:
 * StartSession progress without AirPlay RECORD must not remember the enumeration, and an AirPlay
 * session becoming active must.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class WiredSessionMemoryRegressionTest {
    private val deviceName = "/dev/bus/usb/001/005"

    @After fun clearMemory() {
        WiredSessionMemory.clear()
    }

    @Test fun startSessionProgressWithoutAirPlayRecordDoesNotRememberTheEnumeration() {
        val controller = controller()
        try {
            ReflectionHelpers.setField(controller, "wiredDeviceName", deviceName)
            val watchdog = WiredStartWatchdog({ _, _ -> {} }, {})
            progress(controller, Iap2WiredControlProgress.StartSessionSent, watchdog, beginRun(controller))

            assertFalse(WiredSessionMemory.startedOn(deviceName))
            // A failed first attempt must retry on the configuration the iPhone already offers.
            assertEquals(
                WiredConfigurationAction.USE,
                WiredConfigurationAction.choose(
                    found = true,
                    carPlayMode = true,
                    transitionsTried = 0,
                    maximumTransitions = 2,
                    sessionAlreadyStarted = WiredSessionMemory.startedOn(deviceName),
                ),
            )
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test fun diagnosticWordingAndRepeatedFactsDoNotChangeTheWatchdogDeadline() {
        for (diagnostic in listOf(
            "iap2 tx=0x4301 carplay-start-session",
            "iap2 tx=0x4301 carplay-start-session again: no AirPlay connection since the USB network opened",
            "已发送启动请求；等待手机连接",
            "",
        )) {
            val controller = controller()
            val timers = mutableListOf<() -> Unit>()
            val delays = mutableListOf<Long>()
            var cancelled = 0
            var timeouts = 0
            val watchdog = WiredStartWatchdog(
                schedule = { delay, action -> delays += delay; timers += action; { cancelled++ } },
                onTimeout = { timeouts++ },
            )
            try {
                val run = beginRun(controller)
                val lifecycle = ReflectionHelpers.getField<ControllerLifecycleCore>(controller, "lifecycle")
                val log = controller.javaClass.getDeclaredMethod("debugLog", String::class.java)
                    .apply { isAccessible = true }
                repeat(2) { log.invoke(controller, "wired $diagnostic") }
                assertNull(lifecycle.wiredStartSentAtNanos)
                assertTrue(timers.isEmpty())
                // Setup milestones and diagnostics do not imply a StartSession write.
                progress(controller, Iap2WiredControlProgress.IdentificationAccepted, watchdog, run)
                progress(controller, Iap2WiredControlProgress.AuthenticationAccepted, watchdog, run)
                progress(controller, Iap2WiredControlProgress.PowerSubscriptionsSent(2400), watchdog, run)
                progress(controller, Iap2WiredControlProgress.StartSessionSentAgain, watchdog, run)
                assertTrue(timers.isEmpty())

                progress(controller, Iap2WiredControlProgress.StartSessionSent, watchdog, run)
                val firstStart = lifecycle.wiredStartSentAtNanos
                assertTrue(firstStart != null)
                repeat(3) {
                    log.invoke(controller, "wired $diagnostic")
                    progress(controller, Iap2WiredControlProgress.StartSessionSent, watchdog, run)
                }
                assertEquals(firstStart, lifecycle.wiredStartSentAtNanos)
                assertEquals(listOf(WiredStartWatchdog.TIMEOUT_MILLIS), delays)
                assertEquals(0, cancelled)

                repeat(3) { progress(controller, Iap2WiredControlProgress.StartSessionSentAgain, watchdog, run) }
                assertEquals(List(2) { WiredStartWatchdog.TIMEOUT_MILLIS }, delays)
                assertEquals(1, cancelled)
                timers.first()()
                assertEquals(0, timeouts)
                repeat(2) { timers.last()() }
                assertEquals(1, timeouts)
            } finally {
                watchdog.terminate()
                controller.close()
                assertTrue(controller.awaitClosed(2_000))
            }
        }
    }

    @Test fun lateFactsFromAnOldRunCannotSupplyTheNewRunsStartTimeOrArmEitherWatchdog() {
        val controller = controller()
        val oldTimers = mutableListOf<() -> Unit>()
        val newTimers = mutableListOf<() -> Unit>()
        var newTimeouts = 0
        val oldWatchdog = WiredStartWatchdog({ _, action -> oldTimers += action; {} }, {})
        val newWatchdog = WiredStartWatchdog({ _, action -> newTimers += action; {} }, { newTimeouts++ })
        try {
            val oldRun = beginRun(controller)
            progress(controller, Iap2WiredControlProgress.StartSessionSent, oldWatchdog, oldRun)
            val newRun = beginRun(controller)
            val lifecycle = ReflectionHelpers.getField<ControllerLifecycleCore>(controller, "lifecycle")
            assertNull(lifecycle.wiredStartSentAtNanos)
            repeat(2) {
                progress(controller, Iap2WiredControlProgress.StartSessionSent, oldWatchdog, oldRun)
                progress(controller, Iap2WiredControlProgress.StartSessionSentAgain, oldWatchdog, oldRun)
            }
            assertNull(lifecycle.wiredStartSentAtNanos)
            assertEquals(1, oldTimers.size)
            assertTrue(newTimers.isEmpty())

            progress(controller, Iap2WiredControlProgress.StartSessionSent, newWatchdog, newRun)
            val firstStart = lifecycle.wiredStartSentAtNanos
            val timer = newTimers.single()
            progress(controller, Iap2WiredControlProgress.StartSessionSentAgain, oldWatchdog, oldRun)
            assertEquals(firstStart, lifecycle.wiredStartSentAtNanos)
            assertSame(timer, newTimers.single())
            assertEquals(1, oldTimers.size)
            timer()
            assertEquals(1, newTimeouts)
        } finally {
            oldWatchdog.terminate()
            newWatchdog.terminate()
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test fun progressAfterControllerCloseCannotArmTheWatchdog() {
        val controller = controller()
        val run = beginRun(controller)
        controller.close()
        assertTrue(controller.awaitClosed(2_000))
        var scheduled = 0
        val watchdog = WiredStartWatchdog({ _, _ -> scheduled++; {} }, {})
        progress(controller, Iap2WiredControlProgress.StartSessionSent, watchdog, run)
        progress(controller, Iap2WiredControlProgress.StartSessionSentAgain, watchdog, run)
        assertEquals(0, scheduled)
    }

    private fun beginRun(controller: CarPlayController): Int {
        val lifecycle = ReflectionHelpers.getField<ControllerLifecycleCore>(controller, "lifecycle")
        assertTrue(lifecycle.beginIphone())
        return requireNotNull(lifecycle.beginDataPaths()).also {
            assertTrue(lifecycle.beginWiredControl(it))
            // The real RUN_CONTROL action clears these before starting the client.
            lifecycle.sessionActive(false)
            lifecycle.startSent(null)
        }
    }

    private fun progress(controller: CarPlayController, progress: Iap2WiredControlProgress,
        watchdog: WiredStartWatchdog, run: Int) {
        controller.javaClass.getDeclaredMethod("handleWiredControlProgress", Iap2WiredControlProgress::class.java,
            WiredStartWatchdog::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(controller, progress, watchdog, run)
    }

    @Test fun airPlaySessionBecomingActiveRemembersTheEnumeration() {
        val controller = controller()
        val session = session()
        try {
            ReflectionHelpers.setField(controller, "wiredDeviceName", deviceName)
            val listener = ReflectionHelpers.getField<AirPlaySessionListener>(controller, "sessionListener")

            listener.onSessionActive(session)

            assertTrue(WiredSessionMemory.startedOn(deviceName))
            // A genuinely active session still keeps the #335 transition behaviour.
            assertEquals(
                WiredConfigurationAction.REQUEST_TRANSITION,
                WiredConfigurationAction.choose(
                    found = true,
                    carPlayMode = true,
                    transitionsTried = 0,
                    maximumTransitions = 2,
                    sessionAlreadyStarted = WiredSessionMemory.startedOn(deviceName),
                ),
            )
        } finally {
            session.close()
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    private fun controller() = CarPlayController(
        RuntimeEnvironment.getApplication(),
        CarPlayRuntimeConfig(
            mfiTarget = MfiTarget.LOCAL,
            transport = CarPlayTransport.WIRED,
            identification = Iap2IdentificationConfig(
                name = "test", modelIdentifier = "test", manufacturer = "test",
                serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1",
                carPlayUsbInterfaceNumber = 3,
            ),
        ),
        AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
        AirPlayIdentity.generate(),
        PairingStore(),
        object : AirPlaySessionListener {},
        object : AirPlayMediaHandler {},
        {},
    )

    private fun session() = AirPlaySession(
        Socket(),
        AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
        AirPlayIdentity.generate(),
        PairingStore(),
        null,
        object : AirPlaySessionListener {},
        object : AirPlayMediaHandler {},
    )
}
