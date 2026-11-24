package run.jianyun.coplay

import android.os.Looper
import run.jianyun.coplay.airplay.*
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.iap2.session.Iap2Session
import run.jianyun.coplay.orchestration.*
import run.jianyun.coplay.transport.*
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 30], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class WiredUsbFailureCleanupTest {
    @Test fun phoneLockedClosesControlAndMuxBeforeReturningNcmToTheKernel() {
        checkFailureCleanup(false)
    }

    @Test fun muxCloseFailureStillClosesNcmAndPreservesThePhoneLockedReason() {
        checkFailureCleanup(true)
    }

    private fun checkFailureCleanup(failMuxClose: Boolean) {
        val events = mutableListOf<String>()
        val pipe = mock(Iap2UsbSession::class.java)
        val ncm = mock(NcmUsbBridge::class.java)
        val control = mock(Iap2Session::class.java)
        val reads = AtomicInteger()
        val version = ByteBuffer.allocate(20).putInt(0).putInt(20).putInt(2).putInt(0).putInt(0).array()
        `when`(pipe.read(anyLong())).thenAnswer {
            if (reads.getAndIncrement() == 0) version else { Thread.sleep(5); null }
        }
        doAnswer { events += "control"; null }.`when`(control).close()
        doAnswer {
            events += "usbmux"
            if (failMuxClose) throw IllegalStateException("USB close failed")
            null
        }.`when`(pipe).close()
        doAnswer { events += "ncm"; null }.`when`(ncm).close()
        val statuses = mutableListOf<CarPlayStatus.Failed>()
        val controller = CarPlayController(RuntimeEnvironment.getApplication(),
            CarPlayRuntimeConfig(mfiTarget = MfiTarget.LOCAL, transport = CarPlayTransport.WIRED,
                identification = Iap2IdentificationConfig(name = "test", modelIdentifier = "test",
                    manufacturer = "test", serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1",
                    carPlayUsbInterfaceNumber = 3)),
            AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
            AirPlayIdentity(ByteArray(32), ByteArray(32), "test"), PairingStore(),
            object : AirPlaySessionListener {}, object : AirPlayMediaHandler {},
            { status -> if (status is CarPlayStatus.Failed) { events += "failed"; statuses += status } },
            loadPairRecord = { throw LockdownPairingException.PasswordProtected })
        try {
            assertTrue(controller.controllerCoreCallForTest("beginIphone"))
            val run = checkNotNull(controller.controllerCoreCallForTest<Int?>("beginDataPaths"))
            val wired = controller.wiredRunWithControlForTest(run, control)
            ReflectionHelpers.callInstanceMethod<Unit>(wired, "execute",
                ClassParameter.from(Iap2UsbSession::class.java, pipe),
                ClassParameter.from(Function0::class.java, { ncm }))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("control", "usbmux", "ncm", "failed"), events)
            assertEquals(UsbPairingFailure.PHONE_LOCKED, statuses.single().usbPairingFailure)
            // The controller's borrowed publications and the executor's release rights are cleared.
            assertNull(ReflectionHelpers.getField<Any?>(controller, "mux"))
            assertNull(ReflectionHelpers.getField<Any?>(controller, "csm"))
            val owned = ReflectionHelpers.getField<Any>(wired, "owned")
            assertNull(ReflectionHelpers.getField<Any?>(owned, "mux"))
            assertNull(ReflectionHelpers.getField<Any?>(owned, "csm"))
            assertSame(wired, ReflectionHelpers.getField<Any?>(controller, "wiredExecutor"))
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
            verify(pipe, times(1)).close()
            verify(ncm, times(1)).close()
            verify(control, times(1)).close()
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
            NavigationOutputs.endNow()
        }
    }
}

/**
 * Use the controller's real factory/publication/observer across shared's internal boundary.
 * start() needs USB/MFi discovery and cannot seed an already-owned control channel before pairing
 * fails. Like controllerCoreCallForTest, this accessor stays entirely in the mobile test source set.
 */
private fun CarPlayController.wiredRunWithControlForTest(run: Int, control: Iap2Session): Any {
    val wired = ReflectionHelpers.callInstanceMethod<Any>(this, "createWiredExecutor",
        ClassParameter.from(Int::class.javaPrimitiveType, run))
    val owned = ReflectionHelpers.getField<Any>(wired, "owned")
    // Seed the pre-existing channel in its owner, not just the controller's borrowed reference.
    val withControl = owned.javaClass.declaredMethods.single { it.name == "copy" }
        .invoke(owned, control, null, null)
    ReflectionHelpers.setField(wired, "owned", withControl)
    ReflectionHelpers.callInstanceMethod<Unit>(ReflectionHelpers.getField<Any>(wired, "publication"),
        "publishCsm", ClassParameter.from(Iap2Session::class.java, control))
    return wired
}
