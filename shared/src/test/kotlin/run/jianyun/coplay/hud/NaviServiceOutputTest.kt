package run.jianyun.coplay.hud

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import ecarx.naviservice.external.ExternalInteraction
import ecarx.naviservice.external.ExternalNaviFrame
import ecarx.naviservice.external.INaviExternalSource
import ecarx.naviservice.external.INaviExternalSourceRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

internal class RecordingNavigationRegistry : INaviExternalSourceRegistry.Stub() {
    val frames = CopyOnWriteArrayList<ExternalNaviFrame>()
    @Volatile var registration = 0
    @Volatile var releases = 0
    @Volatile var renewals = 0
    var grant = 11
    lateinit var callback: INaviExternalSource

    override fun getContractVersion() = 1
    override fun registerSource(id: String, caps: Int, token: IBinder, cb: INaviExternalSource, window: PendingIntent?): Int {
        assertEquals(0x1f, caps)
        callback = cb
        registration++
        return grant
    }
    override fun renewSource(id: String, generation: Long) { assertEquals(grant.toLong(), generation); renewals++ }
    override fun unregisterSource(id: String, generation: Long) { assertEquals(grant.toLong(), generation); releases++ }
    override fun pushFrame(id: String, generation: Long, frame: ExternalNaviFrame) {
        assertEquals(grant.toLong(), generation)
        frames.add(frame)
    }
    override fun requestWindow(id: String, generation: Long) = Unit
    override fun clearNavigation(id: String, generation: Long) = Unit
}

internal fun awaitNavigation(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition() && System.nanoTime() < deadline) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(5)
    }
    assertTrue("navigation output timed out", condition())
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class NaviServiceOutputTest {
    private val api = RecordingNavigationRegistry()
    @Volatile private var cancels = 0
    private lateinit var connection: ServiceConnection
    private val component = ComponentName("ecarx.naviservice", "Registry")
    private val app = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun bindService(intent: Intent, conn: ServiceConnection, flags: Int): Boolean {
            assertEquals(component.packageName, intent.`package`)
            assertEquals("ecarx.naviservice.NAVI_EXTERNAL_SOURCE", intent.action)
            connection = conn
            conn.onServiceConnected(component, api)
            return true
        }
        override fun unbindService(conn: ServiceConnection) { assertSame(connection, conn) }
    }
    private val output = NaviServiceOutput(app, {}, { cancels++ })
    private val cruise = ServiceClusterFrame(false, null, "", emptyList(), true)
    @After fun close() { output.close() }

    @Test fun cruiseRouteAndCruiseUseOneLease() {
        output.update(cruise.copy(showMap = false))
        awaitNavigation { api.frames.size == 1 }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        awaitNavigation { api.renewals > 0 }
        assertEquals(0, api.frames.first().navigationStatus)
        assertEquals(ExternalNaviFrame.PRESENTATION_OFF, api.frames.first().presentation)
        output.update(cruise)
        val guide = EcarxDimApi.Guidance(turnId = 102, distanceToNextMeters = 90, nextGuidancePointName = "River")
        output.update(cruise.copy(routeActive = true, guidance = guide, lanes = listOf(EcarxDimApi.Lane(1, 33))))
        awaitNavigation { api.frames.last().navigationStatus == 1 && api.frames.last().frameType == ExternalNaviFrame.TYPE_STATUS }
        assertEquals(102, api.frames.single { it.frameType == ExternalNaviFrame.TYPE_GUIDANCE }.turnId)
        assertArrayEquals(intArrayOf(33), api.frames.single { it.frameType == ExternalNaviFrame.TYPE_LANES }.laneIconIds)
        api.callback.onInteraction(ExternalInteraction().apply { action = 2 })
        awaitNavigation { cancels == 1 }
        output.update(cruise)
        awaitNavigation { api.frames.last().navigationStatus == 0 && api.frames.last().presentation == ExternalNaviFrame.PRESENTATION_ON }
        assertEquals(1, api.frames.count { it.frameType == ExternalNaviFrame.TYPE_LIFECYCLE })
        assertEquals(1, api.registration)
        assertEquals(0, api.releases)
        output.update(null)
        awaitNavigation { api.releases == 1 }
    }

    @Test fun revokedSessionStaysSilentUntilNextSession() {
        output.update(cruise)
        awaitNavigation { api.frames.isNotEmpty() }
        val oldCallback = api.callback
        oldCallback.onRevoked(3, 400)
        awaitNavigation { !output.granted && api.releases == 1 }
        assertEquals(NavigationServiceAvailability.LEASE_UNAVAILABLE, output.issue)
        oldCallback.onInteraction(ExternalInteraction().apply { action = 2 })
        output.update(null)
        output.update(cruise)
        output.close()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, api.registration)
        assertEquals(0, cancels)
    }

    @Test fun denialAndDisconnectWithdrawOutput() {
        api.grant = 0
        output.update(cruise)
        awaitNavigation { output.status == "lease denied" }
        assertEquals(NavigationServiceAvailability.LEASE_UNAVAILABLE, output.issue)
        output.update(cruise)
        output.close()
        assertTrue(api.frames.isEmpty())
        assertEquals(1, api.registration)
        api.grant = 22
        val next = NaviServiceOutput(app, {}, {})
        try {
            next.update(cruise)
            awaitNavigation { next.granted }
            assertNull(next.issue)
            connection.onServiceDisconnected(component)
            awaitNavigation { next.status == "service disconnected" }
            assertEquals(NavigationServiceAvailability.SERVICE_UNAVAILABLE, next.issue)
            assertFalse(next.granted)
        } finally {
            next.close()
        }
    }
}
