package run.jianyun.coplay.transport

import run.jianyun.coplay.orchestration.CarPlayStatus
import run.jianyun.coplay.orchestration.ConnectionRecovery

import run.jianyun.coplay.network.WirelessStartupException
import run.jianyun.coplay.network.WirelessStartupFailure
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothLinkCheckTest {
    @Test fun anInstantConnectThatStaysSilentLooksUnreal() {
        for (millis in listOf(4L, 6L, 8L, 13L, 17L, 49L)) {
            assertTrue("$millis ms", BluetoothLinkCheck.looksUnreal(connectMillis = millis, bytesReceived = 0))
        }
    }

    @Test fun aConnectThatTookAsLongAsARealOneDoesNot() {
        for (millis in listOf(50L, 100L, 111L, 117L, 162L, 407L, 2206L)) {
            assertFalse("$millis ms", BluetoothLinkCheck.looksUnreal(connectMillis = millis, bytesReceived = 0))
        }
    }

    @Test fun oneByteFromThePhoneSettlesIt() {
        assertFalse(BluetoothLinkCheck.looksUnreal(connectMillis = 6, bytesReceived = 1))
    }

    @Test fun onlyAnInstantControlConnectProvesTheLinkUnreal() {
        assertTrue(BluetoothLinkCheck.controlProvesUnreal(controlConnected = true, controlMillis = 12))
        assertFalse(BluetoothLinkCheck.controlProvesUnreal(controlConnected = false, controlMillis = 12))
        assertFalse(BluetoothLinkCheck.controlProvesUnreal(controlConnected = false, controlMillis = 3_000))
        assertFalse(BluetoothLinkCheck.controlProvesUnreal(controlConnected = true, controlMillis = 400))
    }

    private val noSocketManager = NullPointerException(
        "Attempt to invoke interface method 'android.os.ParcelFileDescriptor " +
            "android.bluetooth.IBluetoothSocketManager.connectSocket(android.bluetooth.BluetoothDevice, int, " +
            "android.os.ParcelUuid, int, int)' on a null object reference",
    )

    @Test fun aMissingSocketManagerIsRecognisedHoweverAndroidReportsIt() {
        assertTrue(BluetoothLinkCheck.socketServiceMissing(noSocketManager))
        assertTrue(BluetoothLinkCheck.socketServiceMissing(IOException("bt get socket manager failed")))
        assertTrue(BluetoothLinkCheck.socketServiceMissing(IOException("Could not connect RFCOMM to phone", noSocketManager)))
    }

    @Test fun otherFailuresAreNotAMissingSocketManager() {
        for (failure in listOf(
            IOException("read failed, socket might closed or timeout, read ret: -1"),
            IOException("Bluetooth is off"),
            IOException("socket closed"),
            IOException("Service discovery failed"),
            IOException(),
            NullPointerException("Attempt to invoke virtual method 'int java.lang.String.length()' on a null object reference"),
            NullPointerException(),
            SecurityException("Need android.permission.BLUETOOTH_CONNECT permission"),
            IllegalStateException("IBluetoothSocketManager"),
        )) {
            assertFalse(failure.toString(), BluetoothLinkCheck.socketServiceMissing(failure))
        }
    }

    @Test fun aMissingSocketManagerStopsTheAttemptsWithItsCause() {
        for (reported in listOf(noSocketManager, IOException("bt get socket manager failed"))) {
            val failure = BluetoothLinkCheck.connectFailure(reported, "phone-address")
            assertTrue(failure is WirelessStartupException)
            assertEquals(WirelessStartupFailure.BLUETOOTH_UNUSABLE, (failure as WirelessStartupException).reason)
            assertEquals(ConnectionRecovery.STARTUP_STOP,
            CarPlayStatus.Failed(failure.message.orEmpty(), startupFailure = failure.reason).recovery.action)
            assertTrue(failure.message, failure.message!!.contains(BluetoothLinkCheck.NO_SOCKETS_MARK))
            assertFalse(failure.message, failure.message!!.contains("phone-address"))
            assertSame(reported, failure.cause)
        }
    }

    @Test fun everyOtherConnectFailureStaysWhatItWas() {
        val refused = IOException("read failed, socket might closed or timeout, read ret: -1")
        assertSame(refused, BluetoothLinkCheck.connectFailure(refused, "phone-address"))
        val other = IllegalStateException("not connected")
        val wrapped = BluetoothLinkCheck.connectFailure(other, "phone-address")
        assertFalse(wrapped is WirelessStartupException)
        assertEquals("Could not connect RFCOMM to phone-address", wrapped.message)
        assertSame(other, wrapped.cause)
    }
}
