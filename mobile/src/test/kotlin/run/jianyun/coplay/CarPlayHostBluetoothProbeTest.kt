package run.jianyun.coplay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowBluetoothAdapter
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [CarPlayHostBluetoothProbeTest.ProbeAdapter::class])
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayHostBluetoothProbeTest {
    private lateinit var host: CarPlayHostActivity
    private val loop get() = shadowOf(Looper.getMainLooper())

    @Before fun setup() {
        CarPlayBackgroundSession.clear()
        ProbeAdapter.requests.clear()
        ProbeAdapter.closed.clear()
        host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
    }

    @After fun cleanup() {
        ReflectionHelpers.getField<Handler>(host, "mainHandler").removeCallbacksAndMessages(null)
        for (name in listOf("teardownExecutor", "airPlayCommandExecutor"))
            ReflectionHelpers.getField<ExecutorService>(host, name).shutdownNow()
        CarPlayBackgroundSession.clear()
    }

    @Test fun probesImmediatelyAndOnceAtThirtySecondsWithoutRepeating() {
        ReflectionHelpers.callInstanceMethod<Void>(host, "logCarBluetoothAudio")
        assertEquals(listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET), ProbeAdapter.requests.map { it.first })
        loop.idleFor(29, TimeUnit.SECONDS)
        assertEquals(2, ProbeAdapter.requests.size)
        loop.idleFor(1, TimeUnit.SECONDS)
        assertEquals(4, ProbeAdapter.requests.size)
        loop.idleFor(60, TimeUnit.SECONDS)
        assertEquals(4, ProbeAdapter.requests.size)
    }

    @Test fun destroyCancelsAllQueuedProbesButOutstandingProxiesStillClose() {
        // A Host can build more than one connection configuration before it is destroyed.
        repeat(2) { ReflectionHelpers.callInstanceMethod<Void>(host, "logCarBluetoothAudio") }
        assertEquals(4, ProbeAdapter.requests.size)
        ReflectionHelpers.callInstanceMethod<Void>(host, "onDestroy")
        loop.idleFor(30, TimeUnit.SECONDS)
        assertEquals(4, ProbeAdapter.requests.size)
        for ((profile, listener) in ProbeAdapter.requests) {
            val proxy = mock(BluetoothProfile::class.java)
            `when`(proxy.connectedDevices).thenReturn(emptyList())
            listener.onServiceConnected(profile, proxy)
            assertTrue(ProbeAdapter.closed.any { it.first == profile && it.second === proxy })
        }
        assertEquals(4, ProbeAdapter.closed.size)
    }

    @Test fun proxyIsReleasedEvenWhenReadingItsDevicesFailsAfterDestroy() {
        ReflectionHelpers.callInstanceMethod<Void>(host, "logCarBluetoothAudio")
        ReflectionHelpers.callInstanceMethod<Void>(host, "onDestroy")
        val (profile, listener) = ProbeAdapter.requests.first()
        val proxy = mock(BluetoothProfile::class.java)
        val failure = IllegalStateException("profile disconnected")
        `when`(proxy.connectedDevices).thenThrow(failure)
        assertSame(failure, runCatching { listener.onServiceConnected(profile, proxy) }.exceptionOrNull())
        assertEquals(listOf(profile to proxy), ProbeAdapter.closed)
    }

    @Implements(BluetoothAdapter::class)
    class ProbeAdapter : ShadowBluetoothAdapter() {
        @Implementation override fun getProfileProxy(context: Context, listener: BluetoothProfile.ServiceListener,
            profile: Int): Boolean {
            requests += profile to listener
            return true
        }
        @Implementation override fun closeProfileProxy(profile: Int, proxy: BluetoothProfile) {
            closed += profile to proxy
        }
        companion object {
            val requests = mutableListOf<Pair<Int, BluetoothProfile.ServiceListener>>()
            val closed = mutableListOf<Pair<Int, BluetoothProfile>>()
        }
    }
}
