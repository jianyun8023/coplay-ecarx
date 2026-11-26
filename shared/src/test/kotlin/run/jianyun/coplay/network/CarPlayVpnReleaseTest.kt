package run.jianyun.coplay.network

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.os.ParcelFileDescriptor
import run.jianyun.coplay.airplay.*
import run.jianyun.coplay.transport.NcmUsbBridge
import run.jianyun.coplay.transport.TransportFailureKind
import run.jianyun.coplay.orchestration.VpnAttachmentCore
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import run.jianyun.coplay.testcore.buildBoundVpnService
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, shadows = [NcmDataPathListenerShadow::class, VpnReleaseNcmShadow::class])
class CarPlayVpnReleaseTest {
    private val config = AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480), port = 0)
    private val identity = AirPlayIdentity(ByteArray(32), ByteArray(32), "test")

    @Before fun reset() {
        NcmDataPathBoundary.reset()
        NcmDataPathBoundary.bind = { VpnReleaseBoundary.bind() }
        VpnReleaseBoundary.bind = { ServerSocket(0, 1, InetAddress.getLoopbackAddress()) }
        VpnReleaseBoundary.closeNcm = {}
    }

    @Test fun bindingKeepsTheSameLazyAttachmentStateAcrossRebind() {
        val host = Robolectric.buildService(CarPlayVpnService::class.java).create()
        val service = host.get()
        val binder = service.onBind(null) as CarPlayVpnService.LocalBinder
        val owner = AirPlayListenerIdentity(1)
        var creations = 0
        try {
            assertSame(service, binder.bindAttachmentState { creations++; VpnAttachmentCore() })
            service.detach()
            assertFalse(service.isAttached())
            assertEquals(0, creations)
            assertSame(service, binder.bindAttachmentState { error("rebind replaced the factory") })
            assertEquals(CarPlayVpnService.AttachResult.Started, attach(service, owner))
            assertEquals(1, creations)
            assertSame(service, binder.bindAttachmentState { error("rebind replaced the state") })
            assertTrue(service.isWirelessAttached(owner))
        } finally {
            host.destroy()
        }
    }

    @Test fun detachUnpublishesThenClosesAndNotifiesOutsideBothMonitorsWithoutTouchingReplacement() {
        val host = buildBoundVpnService()
        val service = host.get()
        val oldOwner = AirPlayListenerIdentity(1)
        val newOwner = AirPlayListenerIdentity(2)
        val sessionsLock = ReflectionHelpers.getField<Any>(service, "sessionsLock")
        val calls = CopyOnWriteArrayList<String>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pipe = ParcelFileDescriptor.createPipe()
        val oldTun = pipe[0].fileDescriptor
        var newClosed = false
        val newSession = session(object : AirPlayMediaHandler {
            override fun onSessionClosed(session: AirPlaySession) { newClosed = true }
        })
        val oldSession = session(object : AirPlayMediaHandler {
            override fun onSessionClosed(session: AirPlaySession) {
                assertFalse(Thread.holdsLock(service))
                assertFalse(Thread.holdsLock(sessionsLock))
                assertFalse(service.isAttached())
                assertNull(ReflectionHelpers.getField<Any?>(service, "bridge"))
                assertNull(ReflectionHelpers.getField<Any?>(service, "tun"))
                calls += "media-enter"
                service.detachWireless(oldOwner)
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                calls += "media-return"
            }
        }, object : AirPlaySessionListener {
            override fun onSessionEnded(session: AirPlaySession) {
                assertFalse(Thread.holdsLock(service))
                assertFalse(Thread.holdsLock(sessionsLock))
                calls += "ended"
            }
        })
        var cleanup: FutureTask<Unit>? = null
        try {
            assertEquals(CarPlayVpnService.AttachResult.Started, attach(service, oldOwner))
            ReflectionHelpers.setField(service, "additionalServers", listOf(object : ServerSocket() {
                override fun close() { assertFalse(Thread.holdsLock(service)); calls += "listener"; super.close() }
            }))
            ReflectionHelpers.setField(service, "bridge", ncm())
            ReflectionHelpers.setField(service, "tun", pipe[0])
            VpnReleaseBoundary.closeNcm = {
                assertFalse(Thread.holdsLock(service))
                assertTrue("TUN stays open until NCM has stopped", oldTun.valid())
                calls += "ncm"
            }
            val sessions = ReflectionHelpers.getField<MutableSet<AirPlaySession>>(service, "sessions")
            synchronized(sessionsLock) { sessions += oldSession }
            cleanup = background { service.detachWireless(oldOwner); calls += "complete" }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            background {
                synchronized(service) { synchronized(sessionsLock) { assertTrue(sessions.isEmpty()); calls += "locks-acquired" } }
            }.get(2, TimeUnit.SECONDS)
            assertEquals(listOf("listener", "media-enter", "locks-acquired"), calls)
            assertEquals(CarPlayVpnService.AttachResult.Started, attach(service, newOwner))
            val replacementServer = ReflectionHelpers.getField<ServerSocket>(service, "serverSocket")
            synchronized(sessionsLock) { sessions += newSession }
            release.countDown()
            cleanup.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("listener", "media-enter", "locks-acquired", "media-return", "ended", "ncm", "complete"), calls)
            assertFalse(oldTun.valid())
            service.detachWireless(oldOwner)
            assertTrue(service.isWirelessAttached(newOwner))
            assertFalse(replacementServer.isClosed)
            assertFalse(newClosed)
            assertEquals(1, calls.count { it == "ncm" })
        } finally {
            release.countDown()
            cleanup?.get(5, TimeUnit.SECONDS)
            host.destroy()
            oldSession.close()
            newSession.close()
            pipe.forEach { it.close() }
        }
    }

    @Test fun blockedBindDoesNotHoldServiceMonitorAndItsLateResultCannotReplaceANewerListener() {
        val host = buildBoundVpnService()
        val service = host.get()
        val oldOwner = AirPlayListenerIdentity(1)
        val newOwner = AirPlayListenerIdentity(2)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val oldServer = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        VpnReleaseBoundary.bind = {
            assertFalse(Thread.holdsLock(service))
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            oldServer
        }
        val pending = FutureTask { attach(service, oldOwner) }.also { Thread(it).start() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            background { service.detachWireless(oldOwner) }.get(2, TimeUnit.SECONDS)
            val replacementEntered = CountDownLatch(1)
            VpnReleaseBoundary.bind = {
                assertTrue("A new setup cannot start before disposal of the old SDK result", oldServer.isClosed)
                replacementEntered.countDown()
                ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            }
            val replacing = FutureTask { attach(service, newOwner) }.also { Thread(it).start() }
            assertFalse(replacementEntered.await(200, TimeUnit.MILLISECONDS))
            release.countDown()
            assertEquals(CarPlayVpnService.AttachResult.Superseded, pending.get(5, TimeUnit.SECONDS))
            assertEquals(CarPlayVpnService.AttachResult.Started, replacing.get(5, TimeUnit.SECONDS))
            val replacement = ReflectionHelpers.getField<ServerSocket>(service, "serverSocket")
            assertTrue(oldServer.isClosed)
            assertTrue(service.isWirelessAttached(newOwner))
            assertSame(replacement, ReflectionHelpers.getField(service, "serverSocket"))
            assertFalse(replacement.isClosed)
        } finally { release.countDown(); pending.get(5, TimeUnit.SECONDS); host.destroy(); oldServer.close() }
    }

    @Test fun transportFailureStillNotifiesItsOwnerAfterReleaseAndCanAttachFromTheCallback() {
        val host = buildBoundVpnService()
        val service = host.get()
        val completed = java.util.concurrent.CompletableFuture<Unit>()
        val replacementOwner = AirPlayListenerIdentity(2)
        try {
            assertEquals(CarPlayVpnService.AttachResult.Started, service.attachWireless(
                InetAddress.getLoopbackAddress(), config, identity, PairingStore(), null,
                object : AirPlaySessionListener {
                    override fun onTransportError(message: String, kind: TransportFailureKind) {
                        runCatching {
                            assertFalse(Thread.holdsLock(service))
                            assertFalse(service.isAttached())
                            assertEquals("old failure", message)
                            assertEquals(CarPlayVpnService.AttachResult.Started, attach(service, replacementOwner))
                        }.fold({ completed.complete(Unit) }, { completed.completeExceptionally(it) })
                    }
                }, object : AirPlayMediaHandler {}, listenerIdentity = AirPlayListenerIdentity(1),
            ))
            val attachment = ReflectionHelpers.getField<Any>(service, "attachment")
            val listener = ReflectionHelpers.getField<AirPlaySessionListener>(attachment, "listener")
            val generation = ReflectionHelpers.getField<Lazy<VpnAttachmentCore>>(service, "transportState").value.generation
            service.javaClass.getDeclaredMethod("onTransportError", Int::class.javaPrimitiveType,
                AirPlaySessionListener::class.java, Throwable::class.java).apply { isAccessible = true }
                .invoke(service, generation, listener, java.io.IOException("old failure"))
            completed.get(5, TimeUnit.SECONDS)
            assertTrue(service.isWirelessAttached(replacementOwner))
        } finally { host.destroy() }
    }

    private fun attach(service: CarPlayVpnService, owner: AirPlayListenerIdentity) = service.attachWireless(
        InetAddress.getLoopbackAddress(), config, identity, PairingStore(), null,
        object : AirPlaySessionListener {}, object : AirPlayMediaHandler {}, listenerIdentity = owner,
    )

    private fun session(media: AirPlayMediaHandler, listener: AirPlaySessionListener = object : AirPlaySessionListener {}) =
        AirPlaySession(Socket(), config, identity, PairingStore(), null, listener, media)

    private fun background(action: () -> Unit): FutureTask<Unit> = FutureTask(action).also { Thread(it).start() }

    private fun ncm(): NcmUsbBridge {
        val connection = ReflectionHelpers.callConstructor(UsbDeviceConnection::class.java,
            ClassParameter.from(UsbDevice::class.java, null))
        fun endpoint(address: Int): UsbEndpoint = ReflectionHelpers.callConstructor(UsbEndpoint::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, address), ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(Int::class.javaPrimitiveType, 512), ClassParameter.from(Int::class.javaPrimitiveType, 0))
        return NcmUsbBridge(connection, endpoint(4), endpoint(0x85), null, emptyList(), null)
    }
}

object VpnReleaseBoundary {
    @Volatile var bind: () -> ServerSocket = { ServerSocket() }
    var closeNcm: () -> Unit = {}
}

@Implements(NcmUsbBridge::class, isInAndroidSdk = false)
class VpnReleaseNcmShadow {
    @Implementation fun close() = VpnReleaseBoundary.closeNcm()
}
