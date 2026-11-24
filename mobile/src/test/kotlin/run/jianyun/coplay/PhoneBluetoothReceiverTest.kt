package run.jianyun.coplay

import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.orchestration.CarPlayController
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class PhoneBluetoothReceiverTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val selected = "12:34:56:78:9A:BC"

    @Before fun reset() {
        app.getSharedPreferences("coplay_diagnostics", 0).edit().clear().commit()
        CoPlayPreferences.saveConnectOnPhoneBluetooth(app, false)
        app.getSharedPreferences("coplay_runtime", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("coplay_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
        CarPlayBackgroundSession.clear()
        // Saved in lowercase on purpose: the receiver must match the (always uppercase) device
        // address case-insensitively; Robolectric refuses to build a lowercase remote device.
        CoPlayPreferences.savePhone(app, selected.lowercase(), "iPhone")
    }

    @After fun cleanup() { CarPlayBackgroundSession.clear() }

    private fun event(address: String): Intent {
        val device = app.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(address)
        return Intent(BluetoothDevice.ACTION_ACL_CONNECTED)
            .putExtra(BluetoothDevice.EXTRA_DEVICE, device)
    }

    @Test fun onlySelectedPhoneWithOptInLaunchesOnce() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val receiver = PhoneBluetoothReceiver()
        receiver.onReceive(context, event(selected))
        assertTrue(launches.isEmpty())
        CoPlayPreferences.saveConnectOnPhoneBluetooth(app, true)
        receiver.onReceive(context, event("AA:BB:CC:DD:EE:FF"))
        assertTrue(launches.isEmpty())
        receiver.onReceive(context, event(selected))
        receiver.onReceive(context, event(selected))
        assertEquals(1, launches.size)
        assertEquals(CoPlayActivity::class.java.name, launches.single().component?.className)
        assertEquals(PhoneBluetoothReceiver.launchToken, launches.single().getStringExtra(PhoneBluetoothReceiver.EXTRA_AUTO_CONNECT))
        assertTrue(PhoneWakeDiagnostics.report(app).contains("result=startActivity-returned"))
        val trace = ConnectionDiagnostics.report(app)
        for (event in listOf("OPT_OUT", "OTHER_DEVICE", "LAUNCH_REQUESTED", "LAUNCH_RETURNED", "THROTTLED")) {
            assertTrue(event, trace.contains("event=$event"))
        }
        assertFalse(trace.contains(selected))
    }
    @Test fun disconnectedOwnerIsReportedWithoutChangingExistingLaunchPolicy() {
        CoPlayPreferences.saveConnectOnPhoneBluetooth(app, true)
        val pending = mock(CarPlayController::class.java)
        CarPlayBackgroundSession.store(pending, mock(AndroidMediaSink::class.java),
            800, 480, Any(), CarPlaySessionDisplay(800, 480, 0, false, false, 800, 480)) { it() }
        CarPlayBackgroundSession.clear(pending, keepOwner = true)
        CarPlayBackgroundSession.active = false
        var launches = 0
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches++ }
        }
        PhoneBluetoothReceiver().onReceive(context, event(selected))
        assertEquals(0, launches)
        assertTrue(CarPlayBackgroundSession.hasSession())
        assertFalse(CarPlayBackgroundSession.active)
        val trace = ConnectionDiagnostics.report(app)
        assertTrue(trace.contains("event=OWNER_PRESENT ownerPresent=true active=false"))
    }

    @Test fun failedLaunchAndSubsequentThrottleAreBothVisibleWithoutPrivateErrorText() {
        CoPlayPreferences.saveConnectOnPhoneBluetooth(app, true)
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { throw SecurityException("private-phone-name secret-key") }
        }
        val receiver = PhoneBluetoothReceiver()
        receiver.onReceive(context, event(selected))
        receiver.onReceive(context, event(selected))
        val trace = ConnectionDiagnostics.report(app)
        assertTrue(trace.contains("event=LAUNCH_FAILED"))
        assertTrue(trace.contains("event=THROTTLED"))
        assertFalse(trace.contains("private-phone-name"))
        assertFalse(trace.contains("secret-key"))
    }

    @Test fun absentDeviceAndSelectionAreDistinctAndDoNotLaunch() {
        CoPlayPreferences.saveConnectOnPhoneBluetooth(app, true)
        val receiver = PhoneBluetoothReceiver()
        receiver.onReceive(app, Intent(BluetoothDevice.ACTION_ACL_CONNECTED))
        app.getSharedPreferences("coplay_identity", 0).edit().remove("phone_address").commit()
        receiver.onReceive(app, event(selected))
        val trace = ConnectionDiagnostics.report(app)
        assertTrue(trace.contains("event=NO_DEVICE"))
        assertTrue(trace.contains("event=NO_SELECTION"))
    }

}
