package run.jianyun.coplay.orchestration

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import run.jianyun.coplay.airplay.*
import run.jianyun.coplay.iap2.session.Iap2Session
import run.jianyun.coplay.iap2.wire.Iap2Frame
import run.jianyun.coplay.mfi.MfiAuthenticator
import run.jianyun.coplay.network.CarPlayVpnService
import run.jianyun.coplay.transport.*
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Real executor, Rust action plan, mux, CSM and watchdog; substitute phone/VPN I/O only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, shadows = [
    WiredLifetimeUsbConnectionShadow::class, WiredLifetimeUsbRequestShadow::class,
    ExecutorCarKitShadow::class, ExecutorControlShadow::class, ExecutorVpnShadow::class,
    ExecutorNcmShadow::class,
])
class WiredRunExecutorTest {
    @Before fun reset() { WiredLifetimeUsb.reset(); ExecutorIo.reset() }

    @Test fun openedStackIsReleasedExactlyOnceEvenWhenCloseIsRepeated() = checkClose(false)

    @Test fun failedMuxCloseDoesNotRetryItOrSkipTheRemainingResources() = checkClose(true)

    private fun checkClose(failMuxClose: Boolean) = withRun { executor, publication, timer, execute ->
        var muxCloses = 0
        WiredLifetimeUsb.onClose = { name ->
            assertFalse(Thread.holdsLock(ExecutorIo.lock))
            if (name == "usb") {
                muxCloses++
                if (failMuxClose) throw IOException("USB release failed")
            }
        }
        execute()
        assertNotNull(publication.resources.csm)
        assertNotNull(publication.resources.mux)
        assertNotNull(publication.resources.vpn)
        assertTrue(timer.queue.isEmpty()) // The control loop's finally terminated its watchdog.
        repeat(3) { executor.close() }
        executor.awaitResourcesReleased()
        assertEquals(WiredResources(), publication.resources)
        assertEquals(1, ExecutorIo.csmCloses)
        assertEquals(1, ExecutorIo.streamCloses)
        assertEquals(1, muxCloses)
        assertEquals(1, ExecutorIo.detaches)
        assertEquals(1, ExecutorIo.ncmCloses)
    }

    @Test fun failureBeforeVpnTakesNcmClosesOnlyTheLocallyOwnedBridge() {
        ExecutorIo.failBeforeTake = true
        withRun { executor, publication, _, execute ->
            execute()
            repeat(2) { executor.close() }
            executor.awaitResourcesReleased()
            assertEquals(WiredResources(), publication.resources)
            assertEquals(1, ExecutorIo.csmCloses)
            assertEquals(1, ExecutorIo.ncmCloses)
            assertEquals(0, ExecutorIo.detaches)
            assertEquals(listOf("usb", "ncm"), WiredLifetimeUsb.closes)
        }
    }

    @Test fun failureAfterVpnTakesNcmDoesNotCloseTheServicesBridgeAgain() {
        ExecutorIo.failAfterTake = true
        withRun { executor, publication, _, execute ->
            execute()
            repeat(2) { executor.close() }
            executor.awaitResourcesReleased()
            assertEquals(WiredResources(), publication.resources)
            assertEquals(1, ExecutorIo.csmCloses)
            assertEquals(1, ExecutorIo.ncmCloses)
            assertEquals(1, ExecutorIo.detaches)
            assertEquals(listOf("ncm", "usb"), WiredLifetimeUsb.closes)
        }
    }

    @Test fun handoffTransfersCsmMuxVpnAndArmedWatchdogOutOfTheOldExecutor() = withRun { executor, publication, timer, execute ->
        lateinit var release: WiredRunExecutor.Release
        lateinit var csm: Iap2Session
        ExecutorIo.onControl = {
            csm = publication.resources.csm!!
            release = executor.handoff()
            assertEquals(WiredResources(), publication.resources)
            assertNull(publication.watchdog)
            repeat(2) { executor.close() }
            assertFalse(csm.isClosed)
            assertTrue(WiredLifetimeUsb.closes.isEmpty())
            assertEquals(1, timer.queue.size)
        }
        execute() // Its old finally must not close any resource already handed off.
        assertFalse(csm.isClosed)
        assertEquals(0, ExecutorIo.csmCloses)
        assertEquals(0, ExecutorIo.detaches)
        assertEquals(1, timer.queue.size)
        repeat(3) { release.close() }
        executor.awaitResourcesReleased()
        assertTrue(csm.isClosed)
        assertTrue(timer.queue.isEmpty())
        assertEquals(1, ExecutorIo.csmCloses)
        assertEquals(1, ExecutorIo.streamCloses)
        assertEquals(1, ExecutorIo.ncmCloses)
        assertEquals(1, ExecutorIo.detaches)
        assertEquals(listOf("usb", "ncm"), WiredLifetimeUsb.closes)
    }

    @Test fun staleAttachResultDetachesVpnBeforeCatchClosesCsmAndMux() {
        ExecutorIo.retireAt = "attach-return"
        checkStaleVpnRelease()
    }

    @Test fun rustAbortDetachesVpnBeforeFinallyClosesCsmAndMux() {
        ExecutorIo.retireAt = "wired NCM/VPN AirPlay transport attached"
        checkStaleVpnRelease()
    }

    private fun checkStaleVpnRelease() = withRun { executor, publication, _, execute ->
        execute()
        repeat(2) { executor.close() }
        executor.awaitResourcesReleased()
        assertEquals(listOf("vpn", "ncm", "csm"), ExecutorIo.releaseOrder)
        assertEquals(listOf("ncm", "usb"), WiredLifetimeUsb.closes)
        assertEquals(WiredResources(), publication.resources)
        assertEquals(1, ExecutorIo.detaches)
        assertEquals(1, ExecutorIo.ncmCloses)
    }

    private fun withRun(check: (WiredRunExecutor, Published, ScheduledThreadPoolExecutor, () -> Unit) -> Unit) {
        val serviceHost = Robolectric.buildService(CarPlayVpnService::class.java).create()
        val service = serviceHost.get()
        val lifecycle = ControllerLifecycleCore(false, false)
        assertTrue(lifecycle.beginIphone())
        val run = requireNotNull(lifecycle.beginDataPaths())
        ExecutorIo.retire = { assertTrue(lifecycle.beginIphone()); assertNotNull(lifecycle.beginDataPaths()) }
        val publication = Published()
        val timer = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
        fun connection(name: String) = ReflectionHelpers.callConstructor(UsbDeviceConnection::class.java,
            ClassParameter.from(UsbDevice::class.java, null)).also { WiredLifetimeUsb.connections[it] = name }
        fun endpoint(address: Int): UsbEndpoint = ReflectionHelpers.callConstructor(UsbEndpoint::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, address), ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(Int::class.javaPrimitiveType, 512), ClassParameter.from(Int::class.javaPrimitiveType, 0))
        val pipe = Iap2UsbSession(connection("usb"), endpoint(0x04), endpoint(0x85))
        val ncm = NcmUsbBridge(connection("ncm"), endpoint(0x06), endpoint(0x87), null, emptyList(), null)
        val executor = WiredRunExecutor(
            run, lifecycle, ExecutorIo.lock, publication,
            CarPlayRuntimeConfig(mfiTarget = MfiTarget.LOCAL, transport = CarPlayTransport.WIRED,
                identification = Iap2IdentificationConfig(name = "test", modelIdentifier = "test", manufacturer = "test",
                    serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1", carPlayUsbInterfaceNumber = 3)),
            AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
            AirPlayIdentity(ByteArray(32), ByteArray(32), "test"), PairingStore(),
            mfi = { object : MfiAuthenticator {
                override fun protocolMajor() = 2
                override fun readCertificate(maximumOutputLength: Int) = byteArrayOf(1)
                override fun signChallenge(challenge: ByteArray) = byteArrayOf(2)
            } },
            awaitVpnService = { assertFalse(Thread.holdsLock(ExecutorIo.lock)); service },
            sessionListener = object : AirPlaySessionListener {}, media = object : AirPlayMediaHandler {},
            startupTimer = timer, hostId = "host", systemBuid = "system",
            loadPairRecord = { LockdownPairRecord.restore("host", "system", "mac",
                byteArrayOf(1), byteArrayOf(1), byteArrayOf(1), byteArrayOf(1), byteArrayOf(1), byteArrayOf(1)) },
            savePairRecord = {}, clearPairRecord = {}, locationProvider = null, vehicleStatusProvider = null,
            observer = object : WiredRunExecutor.Observer {
                override fun status(status: CarPlayStatus) = Unit
                override fun failure(error: Throwable) { ExecutorIo.failure = error }
                override fun debug(message: String, error: Throwable?) {
                    if (message == ExecutorIo.retireAt) ExecutorIo.retire()
                    if (message == "IAP2 CLOSE [wired]") {
                        ExecutorIo.csmCloses++
                        ExecutorIo.releaseOrder += "csm"
                    }
                }
                override fun diagnostic(message: String) = Unit
                override fun artwork(artwork: Iap2ArtworkTransfer) = Unit
                override fun incoming(frame: Iap2Frame) = Unit
                override fun progress(progress: Iap2WiredControlProgress, watchdog: WiredStartWatchdog) {
                    watchdog.startSessionSent()
                }
            },
        )
        try { check(executor, publication, timer) { executor.execute(pipe) { ncm } } } finally {
            executor.close()
            timer.shutdownNow()
            serviceHost.destroy()
            // Only fixture fallback cleanup: assertions above count executor/service calls beforehand.
            pipe.close()
            ncm.close()
        }
    }

    private class Published : WiredRunExecutor.Publication {
        var resources = WiredResources()
        var watchdog: WiredStartWatchdog? = null
        private var owner: WiredRunExecutor? = null
        override fun replaceMux(owner: WiredRunExecutor, mux: Iap2UsbMuxHost): WiredRunExecutor.Release? {
            val previous = this.owner?.handoff()
            this.owner = owner
            resources = resources.copy(mux = mux)
            return previous
        }
        override fun publishCsm(csm: Iap2Session) { resources = resources.copy(csm = csm) }
        override fun publishVpn(vpn: CarPlayVpnService.WiredOwner) { resources = resources.copy(vpn = vpn) }
        override fun publishWatchdog(watchdog: WiredStartWatchdog) { this.watchdog = watchdog }
        override fun takeOwnedWiredResources(expected: WiredResources): WiredResources {
            assertTrue(Thread.holdsLock(ExecutorIo.lock))
            val taken = WiredResources(resources.csm?.takeIf { it === expected.csm },
                resources.mux?.takeIf { it === expected.mux }, resources.vpn?.takeIf { it === expected.vpn })
            resources = WiredResources(resources.csm.takeUnless { it === taken.csm },
                resources.mux.takeUnless { it === taken.mux }, resources.vpn.takeUnless { it === taken.vpn })
            return taken
        }
        override fun takeWatchdog(expected: WiredStartWatchdog): Boolean {
            if (watchdog !== expected) return false
            watchdog = null
            return true
        }
        override fun isWatchdogCurrent(expected: WiredStartWatchdog) = watchdog === expected
    }
}

object ExecutorIo {
    val lock = Any()
    var csmCloses = 0
    var streamCloses = 0
    var ncmCloses = 0
    var detaches = 0
    var failBeforeTake = false
    var failAfterTake = false
    var failure: Throwable? = null
    var onControl: () -> Unit = {}
    var retireAt: String? = null
    var retire: () -> Unit = {}
    val releaseOrder = mutableListOf<String>()
    fun reset() {
        csmCloses = 0; streamCloses = 0; ncmCloses = 0; detaches = 0
        failBeforeTake = false; failAfterTake = false; failure = null; onControl = {}
        retireAt = null; retire = {}; releaseOrder.clear()
    }
}

@Implements(LockdownCarKitClient::class, isInAndroidSdk = false)
class ExecutorCarKitShadow {
    @Implementation fun open(record: LockdownPairRecord, label: String): BlockingDuplexByteStream {
        assertFalse(Thread.holdsLock(ExecutorIo.lock))
        return object : BlockingDuplexByteStream {
            private val closed = CountDownLatch(1)
            override fun send(data: ByteArray) = Unit
            override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? =
                if (closed.await(timeoutMillis, TimeUnit.MILLISECONDS)) byteArrayOf() else null
            override fun close() {
                assertFalse(Thread.holdsLock(ExecutorIo.lock))
                ExecutorIo.streamCloses++
                closed.countDown()
            }
        }
    }
}

@Implements(Iap2WiredControlClient::class, isInAndroidSdk = false)
class ExecutorControlShadow {
    @Implementation fun run(identification: Iap2IdentificationConfig, endpoint: Iap2WiredCarPlayEndpoint,
        availableCurrentMilliAmps: Int, timeoutMillis: Long, locationProvider: Iap2LocationProvider?,
        vehicleStatusProvider: VehicleStatusProvider?, onIncoming: (Iap2Frame) -> Unit,
        onProgress: (Iap2WiredControlProgress) -> Unit, onDiagnostic: (String) -> Unit,
        startSessionAgain: () -> Iap2WiredControlClient.StartAgain): Iap2WiredControlResult {
        assertFalse(Thread.holdsLock(ExecutorIo.lock))
        onProgress(Iap2WiredControlProgress.StartSessionSent)
        ExecutorIo.onControl()
        return Iap2WiredControlResult(Iap2WiredControlTerminal.TIMED_OUT, Iap2WiredControlStage.CARPLAY_START_SENT, 0, 1)
    }
}

@Implements(CarPlayVpnService::class, isInAndroidSdk = false)
class ExecutorVpnShadow : org.robolectric.shadows.ShadowService() {
    private var bridge: NcmUsbBridge? = null
    private var owner: CarPlayVpnService.WiredOwner? = null
    @Implementation fun attach(ncm: NcmUsbBridge, linkLocal: String, hostMac: ByteArray, config: AirPlayConfig,
        identity: AirPlayIdentity, pairings: PairingStore, mfi: MfiAuthenticator?, listener: AirPlaySessionListener,
        media: AirPlayMediaHandler, owner: CarPlayVpnService.WiredOwner?, onNcmTaken: () -> Unit): CarPlayVpnService.AttachResult {
        assertFalse(Thread.holdsLock(ExecutorIo.lock))
        if (ExecutorIo.failBeforeTake) return CarPlayVpnService.AttachResult.Failed("before transfer")
        bridge = ncm
        this.owner = owner
        onNcmTaken()
        if (ExecutorIo.failAfterTake) {
            bridge = null
            ncm.close()
            return CarPlayVpnService.AttachResult.Failed("after transfer")
        }
        if (ExecutorIo.retireAt == "attach-return") ExecutorIo.retire()
        return CarPlayVpnService.AttachResult.Started
    }
    @Implementation fun detachWired(owner: CarPlayVpnService.WiredOwner) {
        assertFalse(Thread.holdsLock(ExecutorIo.lock))
        ExecutorIo.detaches++
        ExecutorIo.releaseOrder += "vpn"
        if (this.owner === owner) {
            val ncm = bridge
            bridge = null
            ncm?.close()
        }
    }
}

@Implements(NcmUsbBridge::class, isInAndroidSdk = false)
class ExecutorNcmShadow {
    @RealObject private lateinit var bridge: NcmUsbBridge
    @Implementation fun close() {
        assertFalse(Thread.holdsLock(ExecutorIo.lock))
        ExecutorIo.ncmCloses++
        ExecutorIo.releaseOrder += "ncm"
        Shadow.directlyOn<Unit, NcmUsbBridge>(bridge, NcmUsbBridge::class.java, "close")
    }
}
