package run.jianyun.coplay.orchestration

import run.jianyun.coplay.airplay.AirPlayConfig
import run.jianyun.coplay.airplay.AirPlayIdentity
import run.jianyun.coplay.airplay.AirPlayMediaHandler
import run.jianyun.coplay.airplay.AirPlaySessionListener
import run.jianyun.coplay.airplay.PairingStore
import run.jianyun.coplay.iap2.session.Iap2Session
import run.jianyun.coplay.mfi.Iap2MfiAuthenticationClient
import run.jianyun.coplay.mfi.MfiAuthenticator
import run.jianyun.coplay.network.CarPlayVpnService
import run.jianyun.coplay.transport.BlockingDuplexByteStream
import run.jianyun.coplay.transport.Iap2ArtworkTransfer
import run.jianyun.coplay.transport.Iap2LocationProvider
import run.jianyun.coplay.transport.Iap2UsbMuxHost
import run.jianyun.coplay.transport.Iap2UsbSession
import run.jianyun.coplay.transport.Iap2WiredCarPlayEndpoint
import run.jianyun.coplay.transport.Iap2WiredControlClient
import run.jianyun.coplay.transport.Iap2WiredControlProgress
import run.jianyun.coplay.transport.Iap2WiredControlTerminal
import run.jianyun.coplay.transport.IphoneUsbException
import run.jianyun.coplay.transport.LockdownCarKitClient
import run.jianyun.coplay.transport.LockdownPairingClient
import run.jianyun.coplay.transport.LockdownPairRecord
import run.jianyun.coplay.transport.NcmUsbBridge
import run.jianyun.coplay.transport.TransportFailureKind
import run.jianyun.coplay.transport.VehicleStatusProvider
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Published references are borrowed. Only the executor or its handed-off Release may close them. */
internal data class WiredResources(
    val csm: Iap2Session? = null,
    val mux: Iap2UsbMuxHost? = null,
    val vpn: CarPlayVpnService.WiredOwner? = null,
)

/** Executes one Rust wired plan and owns every platform result until adoption, handoff or disposal. */
internal class WiredRunExecutor(
    private val run: Int,
    private val lifecycle: ControllerLifecycleCore,
    private val resourceLock: Any,
    private val publication: Publication,
    private val config: CarPlayRuntimeConfig,
    private val airPlayConfig: AirPlayConfig,
    private val identity: AirPlayIdentity,
    private val pairings: PairingStore,
    private val mfi: () -> MfiAuthenticator?,
    private val awaitVpnService: () -> CarPlayVpnService?,
    private val sessionListener: AirPlaySessionListener,
    private val media: AirPlayMediaHandler,
    private val startupTimer: ScheduledExecutorService,
    private val hostId: String,
    private val systemBuid: String,
    private val loadPairRecord: () -> LockdownPairRecord?,
    private val savePairRecord: (LockdownPairRecord) -> Unit,
    private val clearPairRecord: () -> Unit,
    private val locationProvider: Iap2LocationProvider?,
    private val vehicleStatusProvider: VehicleStatusProvider?,
    private val observer: Observer,
) : Closeable {
    /** These operations only read/revoke/publish references under resourceLock; no platform I/O. */
    interface Publication {
        fun replaceMux(owner: WiredRunExecutor, mux: Iap2UsbMuxHost): Release?
        fun publishCsm(csm: Iap2Session)
        fun publishVpn(vpn: CarPlayVpnService.WiredOwner)
        fun publishWatchdog(watchdog: WiredStartWatchdog)
        fun takeOwnedWiredResources(expected: WiredResources): WiredResources
        fun takeWatchdog(expected: WiredStartWatchdog): Boolean
        fun isWatchdogCurrent(expected: WiredStartWatchdog): Boolean
    }

    interface Observer {
        fun status(status: CarPlayStatus)
        fun failure(error: Throwable)
        fun debug(message: String, error: Throwable? = null)
        fun diagnostic(message: String)
        fun artwork(artwork: Iap2ArtworkTransfer)
        fun incoming(frame: run.jianyun.coplay.iap2.wire.Iap2Frame)
        fun progress(progress: Iap2WiredControlProgress, watchdog: WiredStartWatchdog)
    }

    // Only published resources participate in identity-based claiming. Unpublished USB/NCM/open
    // results stay with execute's worker until the next Rust gate, including after Controller.close.
    private var owned = WiredResources()
    private var ownedStartWatchdog: WiredStartWatchdog? = null
    private var attachedService: CarPlayVpnService? = null
    @Volatile private var handedOff = false
    private var platformWork = 0
    private var releases = 0
    private val resourcesReleased = CountDownLatch(1)
    private val closed: Boolean get() = lifecycle.closed
    private val wiredStartSentAtNanos: Long? get() = lifecycle.wiredStartSentAtNanos
    private val wiredSessionActive: Boolean get() = lifecycle.wiredSessionActive

    private fun isCurrent(): Boolean = !handedOff && lifecycle.wiredCurrent(run)
    private fun debugLog(message: String) = observer.debug(message)
    private fun debugLog(message: String, error: Throwable) = observer.debug(message, error)
    private fun connectionDiagnostic(message: String) = observer.diagnostic(message)

    private inline fun <T> withPlatformWork(action: () -> T): T {
        synchronized(resourceLock) { platformWork++ }
        try { return action() } finally {
            synchronized(resourceLock) { platformWork--; finishResourceRelease() }
        }
    }

    private fun finishResourceRelease() {
        if (handedOff && platformWork == 0 && releases == 0) resourcesReleased.countDown()
    }

    fun awaitResourcesReleased() = resourcesReleased.await()

    /** Revoke publication and transfer release rights atomically; the receiver performs I/O later. */
    fun handoff(): Release = synchronized(resourceLock) {
        val resources = publication.takeOwnedWiredResources(owned)
        owned = WiredResources()
        val watchdog = ownedStartWatchdog
        ownedStartWatchdog = null
        watchdog?.let(publication::takeWatchdog)
        handedOff = true
        releases++
        Release(resources, watchdog, attachedService).also { attachedService = null }
    }

    override fun close() = handoff().close()

    /** A single-use resource transfer, also used by the controller's ordered teardown plan. */
    inner class Release internal constructor(
        private var resources: WiredResources,
        private var watchdog: WiredStartWatchdog?,
        private val service: CarPlayVpnService?,
    ) : Closeable {
        private var work = 0
        private var complete = false

        private fun release(name: String, take: () -> (() -> Unit)?) {
            val action = synchronized(resourceLock) {
                if (complete) return
                take().also { work++ }
            }
            try { if (action != null) closeBestEffort(name, action) } finally {
                synchronized(resourceLock) {
                    work--
                    if (!complete && work == 0 && resources == WiredResources() && watchdog == null) {
                        complete = true
                        releases--
                        finishResourceRelease()
                    }
                }
            }
        }

        fun awaitResourcesReleased() = this@WiredRunExecutor.awaitResourcesReleased()

        fun terminateWatchdog() = release("wired watchdog") {
            watchdog?.let { value -> watchdog = null; { value.terminate() } }
        }
        fun closeCsm() = release("CSM") {
            resources.csm?.let { value -> resources = resources.copy(csm = null); { value.close() } }
        }
        fun closeMux() = release("USBMUX") {
            resources.mux?.let { value -> resources = resources.copy(mux = null); { value.close() } }
        }
        // CLOSE_NCM means the service never took the bridge; there is no VPN transport to detach.
        fun forgetUnattachedVpn() = release("VPN lease") { resources = resources.copy(vpn = null); null }
        fun detachVpn() = release("VPN/NCM") {
            resources.vpn?.let { value -> resources = resources.copy(vpn = null); { service?.detachWired(value); Unit } }
        }
        override fun close() {
            terminateWatchdog()
            closeCsm()
            closeMux()
            detachVpn()
        }
    }

    fun execute(usbSession: Iap2UsbSession, openNcm: () -> NcmUsbBridge) = withPlatformWork {
        if (!isCurrent()) {
            closeBestEffort("USBMUX") { usbSession.close() }
            close()
            return@withPlatformWork
        }
        val ncm = try { openNcm() } catch (error: Throwable) {
            closeBestEffort("USBMUX") { usbSession.close() }
            close()
            observer.failure(error)
            return@withPlatformWork
        }
        runStack(usbSession, ncm)
    }

    private fun runStack(usbSession: Iap2UsbSession, ncm: NcmUsbBridge) {
        fun report(status: CarPlayStatus) = observer.status(status)
        var usbOwnedLocally = true
        var ncmOwnedLocally = true
        var mux: Iap2UsbMuxHost? = null
        var openedCsm: Iap2Session? = null
        var csm: Iap2Session? = null
        var carkit: BlockingDuplexByteStream? = null
        var pairingClient: LockdownPairingClient? = null
        var savedPairRecord: LockdownPairRecord? = null
        var pairRecord: LockdownPairRecord? = null
        var endpoint: Iap2WiredCarPlayEndpoint? = null
        var failureRelease: Release? = null
        try {
            // The core owns the bring-up order and its abort gates; this loop executes each action's
            // I/O and reports the gate fact back. The guard only defends against a broken transition.
            var action = NativeWiredStack.BRING_UP_BEGIN
            var guard = 0
            while (true) {
                if (++guard > 32) throw IllegalStateException("wired bring-up did not converge")
                action = when (action) {
                    NativeWiredStack.BRING_UP_BEGIN -> {
                        val ok = synchronized(resourceLock) { isCurrent() && lifecycle.beginWiredControl(run) }
                        NativeWiredStack.advance(action, if (ok) 1 else 0)
                    }
                    NativeWiredStack.BRING_UP_OPEN_MUX -> {
                        // The factory owns the pipe from here, including when its handshake throws.
                        usbOwnedLocally = false
                        mux = Iap2UsbMuxHost.open(usbSession, onDiagnostic = ::connectionDiagnostic)
                        NativeWiredStack.advance(action, 1)
                    }
                    NativeWiredStack.BRING_UP_ADOPT_MUX -> {
                        val opened = mux!!
                        var previous: Release? = null
                        val adopted = synchronized(resourceLock) {
                            if (!isCurrent()) false else {
                                previous = publication.replaceMux(this, opened)
                                owned = owned.copy(mux = opened)
                                true
                            }
                        }
                        if (adopted) {
                            previous?.let { it.close(); it.awaitResourcesReleased() }
                            debugLog("wired USBMUX host opened")
                        }
                        NativeWiredStack.advance(action, if (adopted) 1 else 0)
                    }
                    NativeWiredStack.BRING_UP_LOAD_PAIR -> {
                        report(CarPlayStatus.Pairing)
                        val client = LockdownPairingClient(mux!!)
                        pairingClient = client
                        savedPairRecord = loadPairRecord()
                        pairRecord = savedPairRecord ?: pairNewRecord(client)
                        debugLog(
                            if (savedPairRecord != null) {
                                "wired using saved Lockdown pair record"
                            } else {
                                "wired created a new Lockdown pair record"
                            },
                        )
                        NativeWiredStack.advance(action, 1)
                    }
                    NativeWiredStack.BRING_UP_OPEN_CARKIT -> {
                        report(CarPlayStatus.ConnectingControl)
                        val carKitClient = LockdownCarKitClient(mux!!)
                        carkit = try {
                            carKitClient.open(pairRecord!!, config.label)
                        } catch (error: Throwable) {
                            if (NativeWiredStack.carkitErrorAction(savedPairRecord != null, rejectedPairRecordErrorCode(error)) != 1) {
                                throw error
                            }
                            debugLog("saved Lockdown pair record rejected by Lockdown; clearing and pairing again")
                            clearPairRecord()
                            pairRecord = pairNewRecord(pairingClient!!)
                            carKitClient.open(pairRecord!!, config.label)
                        }
                        debugLog("wired com.apple.carkit.service stream opened")
                        NativeWiredStack.advance(action, 1)
                    }
                    NativeWiredStack.BRING_UP_OPEN_CSM -> {
                        val openedCarkit = carkit!!
                        // Lab transport diagnostics: packet headers only, never certificate or challenge data.
                        fun wireSummary(bytes: ByteArray): String {
                            if (bytes.size < 9 || bytes[0].toInt() and 0xff != 0xff ||
                                bytes[1].toInt() and 0xff != 0x5a) return "bytes=${bytes.size}"
                            fun value(index: Int) = bytes[index].toInt() and 0xff
                            return "bytes=${bytes.size} length=${(value(2) shl 8) or value(3)} " +
                                "flags=${value(4)} seq=${value(5)} ack=${value(6)} session=${value(7)}"
                        }
                        val tracedCarkit = object : BlockingDuplexByteStream {
                            private val io = ConnectionIoDiagnostics(::connectionDiagnostic)
                            override fun send(data: ByteArray) {
                                val started = System.nanoTime()
                                var result = ConnectionIoDiagnostics.Result.FAILED
                                try {
                                    debugLog("wired link TX begin ${wireSummary(data)}")
                                    // Bound each TLS write while diagnosing the stalled certificate transfer.
                                    for (offset in data.indices step 256) {
                                        openedCarkit.send(data.copyOfRange(offset, minOf(offset + 256, data.size)))
                                    }
                                    debugLog("wired link TX completed bytes=${data.size}")
                                    result = ConnectionIoDiagnostics.Result.COMPLETED
                                } finally {
                                    io.record(ConnectionIoDiagnostics.Operation.WRITE, result, elapsedMillis(started))
                                }
                            }
                            override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? {
                                val started = System.nanoTime()
                                var result = ConnectionIoDiagnostics.Result.FAILED
                                try {
                                    return openedCarkit.recv(maxBytes, timeoutMillis).also { bytes ->
                                        result = when {
                                            bytes == null -> ConnectionIoDiagnostics.Result.TIMED_OUT
                                            bytes.isEmpty() -> ConnectionIoDiagnostics.Result.ENDED
                                            else -> ConnectionIoDiagnostics.Result.COMPLETED
                                        }
                                        if (bytes != null) debugLog("wired link RX ${wireSummary(bytes)}")
                                    }
                                } finally {
                                    io.record(ConnectionIoDiagnostics.Operation.READ, result, elapsedMillis(started))
                                }
                            }
                            override fun close() {
                                try { openedCarkit.close() } finally { io.finish() }
                            }
                        }
                        val opened = Iap2Session.open(
                            tracedCarkit,
                            traceContext = "wired",
                            onTrace = ::debugLog,
                            onArtwork = observer::artwork,
                            isShuttingDown = { closed },
                        )
                        openedCsm = opened
                        val adopted = synchronized(resourceLock) {
                            if (!isCurrent()) false else {
                                publication.publishCsm(opened)
                                owned = owned.copy(csm = opened)
                                true
                            }
                        }
                        if (adopted) {
                            csm = opened
                            debugLog("wired iAP2 CSM channel opened")
                        }
                        NativeWiredStack.advance(action, if (adopted) 1 else 0)
                    }
                    NativeWiredStack.BRING_UP_ATTACH_VPN -> {
                        val ncmHostMac = ncm.hostMac ?: config.hostMac
                        debugLog("ncm using hostMac=${ncmHostMac.macString()}")
                        val owner = CarPlayVpnService.WiredOwner(run) { isCurrent() }
                        if (!attachVpn(ncm, ncmHostMac, owner) { ncmOwnedLocally = false }) {
                            throw IphoneUsbException.DeviceUnavailable("Could not attach the NCM/VPN AirPlay transport")
                        }
                        debugLog("wired NCM/VPN AirPlay transport attached")
                        NativeWiredStack.advance(action, if (isCurrent()) 1 else 0)
                    }
                    NativeWiredStack.BRING_UP_BUILD_ENDPOINT -> {
                        if (mfi() == null) {
                            throw IphoneUsbException.DeviceUnavailable("MFi coprocessor client is unavailable")
                        }
                        endpoint = Iap2WiredCarPlayEndpoint(
                            ipv6Addresses = listOf(config.linkLocal),
                            airPlayPort = attachedService?.boundPort() ?: airPlayConfig.port,
                            publicKey = identity.publicKeyHex,
                            sourceVersion = airPlayConfig.sourceVersion,
                            deviceIdentifier = (ncm.hostMac ?: config.hostMac).macString(),
                        )
                        NativeWiredStack.advance(action, 1)
                    }
                    NativeWiredStack.BRING_UP_RUN_CONTROL -> {
                        val liveCsm = csm!!
                        val target = endpoint!!
                        val mfi = mfi()
                            ?: throw IphoneUsbException.DeviceUnavailable("MFi coprocessor client is unavailable")
                        report(CarPlayStatus.RunningControl)
                        lifecycle.sessionActive(false)
                        lifecycle.startSent(null)
                        fun startAgain(): Iap2WiredControlClient.StartAgain {
                            val opened = ncm.linkOpenedAtNanos
                            return WiredStartAgain.decide(
                                nowNanos = System.nanoTime(),
                                startSentAtNanos = wiredStartSentAtNanos ?: System.nanoTime(),
                                linkOpenedAtNanos = opened,
                                sessionActive = wiredSessionActive,
                                connectionAttemptSinceLinkOpened =
                                    opened != null && ncm.connectionAttemptSince(target.airPlayPort, opened),
                            )
                        }
                        lateinit var startWatchdog: WiredStartWatchdog
                        startWatchdog = WiredStartWatchdog(
                            schedule = { delay, action2 ->
                                val future = runCatching {
                                    startupTimer.schedule({ action2() }, delay, TimeUnit.MILLISECONDS)
                                }.getOrNull()
                                val cancel: () -> Unit = { future?.cancel(false); Unit }
                                cancel
                            },
                            onTimeout = {
                                if (!closed && publication.isWatchdogCurrent(startWatchdog)) {
                                    val waitedSeconds = wiredStartSentAtNanos?.let {
                                        TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - it)
                                    }
                                    debugLog(
                                        "wired start: no AirPlay session $waitedSeconds s " +
                                            "after carplay-start-session; NCM ${ncm.trafficSummary(target.airPlayPort)}",
                                    )
                                    observer.failure(IphoneUsbException.TimedOut("The iPhone did not open CarPlay over USB in time"))
                                }
                            },
                            secondRequestCanStillGoOut = { startAgain() != Iap2WiredControlClient.StartAgain.DONE },
                            onHold = {
                                debugLog(
                                    "wired start: no AirPlay session ${WiredStartWatchdog.TIMEOUT_MILLIS / 1000} s " +
                                        "after carplay-start-session; holding the limit until " +
                                        "${WiredStartWatchdog.HELD_TIMEOUT_MILLIS / 1000} s for the second request; " +
                                        "NCM ${ncm.trafficSummary(target.airPlayPort)}",
                                )
                            },
                        )
                        val watchdogAdopted = synchronized(resourceLock) {
                            if (!isCurrent()) false else {
                                ownedStartWatchdog = startWatchdog
                                publication.publishWatchdog(startWatchdog)
                                true
                            }
                        }
                        if (!watchdogAdopted) { startWatchdog.terminate(); return }
                        debugLog(
                            "wired iAP2 runtime control starting " +
                                "location=${config.identification.locationInformationEnabled} " +
                                "vehicleStatus=${config.identification.vehicleStatusEnabled}",
                        )
                        val result = Iap2WiredControlClient(liveCsm, Iap2MfiAuthenticationClient(mfi)).run(
                            identification = config.identification,
                            endpoint = target,
                            availableCurrentMilliAmps = config.availableCurrentMilliAmps,
                            timeoutMillis = lifecycle.controlLoopTimeout(),
                            locationProvider = locationProvider,
                            vehicleStatusProvider = vehicleStatusProvider,
                            onIncoming = observer::incoming,
                            onProgress = { progress -> observer.progress(progress, startWatchdog) },
                            onDiagnostic = { message -> debugLog("wired $message") },
                            startSessionAgain = ::startAgain,
                        )
                        val terminalCode = when (result.terminal) {
                            Iap2WiredControlTerminal.CHANNEL_CLOSED -> 0
                            Iap2WiredControlTerminal.TIMED_OUT -> 1
                        }
                        report(
                            if (NativeWiredStack.terminalOutcome(terminalCode) == 1) {
                                CarPlayStatus.Failed("CarPlay control channel closed")
                            } else {
                                CarPlayStatus.ControlEnded
                            },
                        )
                        NativeWiredStack.advance(action, 1)
                    }
                    NativeWiredStack.BRING_UP_ABORT_CLOSE_MUX -> {
                        closeBestEffort("USBMUX") { mux?.close() }
                        return
                    }
                    NativeWiredStack.BRING_UP_ABORT_CLOSE_CSM -> {
                        closeBestEffort("stale CSM") { openedCsm?.close() }
                        return
                    }
                    NativeWiredStack.BRING_UP_ABORT_DETACH_VPN -> {
                        detachOwnedVpn()
                        return
                    }
                    else -> return
                }
            }
        } catch (error: Throwable) {
            debugLog("wired bring-up failed", error)
            // Stop control and USBMUX before releasing NCM back to the kernel driver. The core owns
            // the release order and the NCM-close vs VPN-detach branch.
            val failed = handoff()
            for (action in NativeWiredStack.catchPlan(ncmOwnedLocally)) {
                when (action) {
                    WiredCatchAction.CLOSE_CSM -> failed.closeCsm()
                    WiredCatchAction.CLOSE_MUX -> failed.closeMux()
                    WiredCatchAction.CLOSE_NCM -> {
                        closeBestEffort("NCM") { ncm.close() }
                        ncmOwnedLocally = false
                        failed.forgetUnattachedVpn()
                    }
                    WiredCatchAction.DETACH_VPN ->
                        failed.detachVpn()
                }
            }
            failureRelease = failed
            observer.failure(error)
        } finally {
            for (action in NativeWiredStack.finallyPlan(
                stale = !lifecycle.wiredCurrent(run),
                ncmOwnedLocally = ncmOwnedLocally,
                usbOwnedLocally = usbOwnedLocally,
            )) {
                when (action) {
                    WiredFinallyAction.TERMINATE_WATCHDOG -> {
                        failureRelease?.terminateWatchdog()
                        val watchdog = synchronized(resourceLock) {
                            ownedStartWatchdog.also { ownedStartWatchdog = null; it?.let(publication::takeWatchdog) }
                        }
                        watchdog?.terminate()
                    }
                    WiredFinallyAction.CLOSE_OWNED_IF_STALE ->
                        handoff().close()
                    WiredFinallyAction.CLOSE_USB_SESSION -> closeBestEffort("USBMUX") { usbSession.close() }
                    WiredFinallyAction.CLOSE_NCM -> ncm.close()
                }
            }
        }
    }

    private fun pairNewRecord(client: LockdownPairingClient): LockdownPairRecord =
        client.pair(
            label = config.label,
            hostId = hostId,
            systemBuid = systemBuid,
            totalTimeoutMillis = ControllerLifecycleCore.timingPolicy(6),
            isCancelled = { closed },
            onTrustPending = { observer.status(CarPlayStatus.WaitingForIphoneTrust) },
        ).pairRecord.also(savePairRecord)

    /** Reads the core's structured CarKit rejection code (1 = invalid pair record, 2 = invalid host id). */
    private fun rejectedPairRecordErrorCode(error: Throwable): Int {
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is IphoneUsbException.CarkitRejected) return cause.reason
            cause = cause.cause
        }
        return 0
    }

    /** The abort action detaches VPN before finally releases CSM/MUX; claim only this identity. */
    private fun detachOwnedVpn() {
        val release = synchronized(resourceLock) {
            val vpn = owned.vpn ?: return
            owned = owned.copy(vpn = null)
            releases++
            Release(publication.takeOwnedWiredResources(WiredResources(vpn = vpn)), null, attachedService)
        }
        release.detachVpn()
    }

    private fun attachVpn(ncm: NcmUsbBridge, hostMac: ByteArray, owner: CarPlayVpnService.WiredOwner, onNcmTaken: () -> Unit): Boolean {
        fun report(status: CarPlayStatus) = observer.status(status)
        synchronized(resourceLock) {
            if (!isCurrent()) return false
            owned = owned.copy(vpn = owner)
            publication.publishVpn(owner)
        }
        report(CarPlayStatus.AttachingNetwork)
        val service = awaitVpnService() ?: run {
            debugLog("wired VPN service bind failed")
            return false
        }
        synchronized(resourceLock) {
            if (!isCurrent()) return false
            attachedService = service
        }
        debugLog("wired VPN service bound; attaching NCM transport")
        val result = try {
            service.attach(
                ncm = ncm,
                linkLocal = config.linkLocal,
                hostMac = hostMac,
                config = airPlayConfig,
                identity = identity,
                pairings = pairings,
                mfi = mfi(),
                listener = sessionListener,
                media = media,
                owner = owner,
                onNcmTaken = onNcmTaken,
            )
        } catch (error: Throwable) {
            report(CarPlayStatus.Failed(error.message ?: error.javaClass.simpleName, transportFailure = TransportFailureKind.from(error)))
            return false
        }
        return when (result) {
            CarPlayVpnService.AttachResult.Started -> {
                if (!isCurrent()) {
                    detachOwnedVpn()
                    return false
                }
                debugLog("wired VPN/NCM transport attach result=started")
                true
            }
            CarPlayVpnService.AttachResult.AlreadyStarted -> {
                debugLog("wired VPN/NCM transport attach result=already-started")
                false
            }
            CarPlayVpnService.AttachResult.Superseded -> false
            is CarPlayVpnService.AttachResult.Failed -> {
                debugLog("wired VPN/NCM transport attach result=failed ${result.message} detail=${service.lastAttachFailure}")
                report(CarPlayStatus.Failed(result.message))
                false
            }
        }
    }

    private fun closeBestEffort(name: String, close: () -> Unit) {
        val started = System.nanoTime()
        var completed = false
        try {
            close()
            completed = true
        } catch (error: Throwable) {
            debugLog("$name teardown failed", error)
        } finally {
            connectionDiagnostic("teardown resource=$name completed=$completed elapsedMs=${elapsedMillis(started)}")
        }
    }

}
