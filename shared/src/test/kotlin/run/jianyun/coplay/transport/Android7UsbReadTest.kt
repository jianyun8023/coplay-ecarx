package run.jianyun.coplay.transport

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Android 7.x has no timed requestWait or queue(ByteBuffer); USBMUX uses the older calls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE,
    shadows = [CompatibilityUsbConnectionShadow::class, CompatibilityUsbRequestShadow::class])
class Android7UsbReadTest {
    @Before fun reset() { UsbQueueReplay.reset() }

    @Test fun usbmuxReadsThroughTheBlockingWait() {
        val pipe = Iap2UsbSession(connection(), endpoint(0x04), endpoint(0x85))
        try {
            repeat(2) { assertArrayEquals(UsbReadQueueCompatibilityTest.payload, pipe.read(1_000)) }
        } finally { pipe.close() }
        assertEquals(listOf(65_536, 65_536), UsbQueueReplay.sizes)
        assertEquals(2, UsbQueueReplay.untimedWaits)
    }

    private fun connection(): UsbDeviceConnection = ReflectionHelpers.callConstructor(
        UsbDeviceConnection::class.java, ClassParameter.from(UsbDevice::class.java, null))
    private fun endpoint(address: Int): UsbEndpoint = ReflectionHelpers.callConstructor(
        UsbEndpoint::class.java, ClassParameter.from(Int::class.javaPrimitiveType, address),
        ClassParameter.from(Int::class.javaPrimitiveType, 2),
        ClassParameter.from(Int::class.javaPrimitiveType, 512),
        ClassParameter.from(Int::class.javaPrimitiveType, 0))
}
