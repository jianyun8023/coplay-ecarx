package run.jianyun.coplay.network

import run.jianyun.coplay.transport.TransportFailureKind

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import run.jianyun.coplay.airplay.AirPlayListenerIdentity
import run.jianyun.coplay.airplay.AirPlayTcpAccepted
import run.jianyun.coplay.airplay.isInternalAirPlayPeer
import run.jianyun.coplay.airplay.AirPlayConfig
import run.jianyun.coplay.airplay.AirPlayIdentity
import run.jianyun.coplay.airplay.AirPlayDeviceInfo
import run.jianyun.coplay.airplay.AirPlayMediaHandler
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.airplay.AirPlaySessionListener
import run.jianyun.coplay.airplay.PairingStore
import run.jianyun.coplay.mfi.MfiAuthenticator
import run.jianyun.coplay.orchestration.VpnAttachmentCore
import run.jianyun.coplay.transport.NcmUsbBridge
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch

/**
 * Hosts the AirPlay TCP listener for both NCM/VPN and local-only Wi-Fi transports.
 *
 * The wired path also owns the Android VPN tunnel and NCM IPv6 bridge. VPN consent is requested
 * with [prepare] before binding.
 */
class CarPlayVpnService : VpnService() {
    inner class LocalBinder : Binder() {
        val service: CarPlayVpnService get() = this@CarPlayVpnService
    }

    sealed class AttachResult {
        data object Started : AttachResult()
        data object AlreadyStarted : AttachResult()
        data object Superseded : AttachResult()
        data class Failed(val message: String) : AttachResult()
    }

    /** Immutable platform lease. The predicate only queries its native owner, never resource locks. */
    class WiredOwner internal constructor(val generation: Int, internal val current: () -> Boolean)

    /** Lifecycle-ending cleanup still reaches its original session; progress requires a live lease. */
    private fun ownedListener(delegate: AirPlaySessionListener, current: () -> Boolean) =
        object : AirPlaySessionListener by delegate {
            override fun onTcpAccepted(event: AirPlayTcpAccepted) { if (current()) delegate.onTcpAccepted(event) }
            override fun onSessionConnecting(session: AirPlaySession) { if (current()) delegate.onSessionConnecting(session) }
            override fun onSessionActive(session: AirPlaySession) { if (current()) delegate.onSessionActive(session) }
            override fun onClusterControlReady(session: AirPlaySession) { if (current()) delegate.onClusterControlReady(session) }
            override fun onVideoFrameRendered(session: AirPlaySession) { if (current()) delegate.onVideoFrameRendered(session) }
            override fun onVideoFrameSample(session: AirPlaySession, elapsedMs: Long, decoderId: Int, epoch: Long) {
                if (current()) delegate.onVideoFrameSample(session, elapsedMs, decoderId, epoch)
            }
            override fun onCornerMask(session: AirPlaySession, png: ByteArray, displayWidth: Int) { if (current()) delegate.onCornerMask(session, png, displayWidth) }
            override fun onTransportError(message: String, kind: TransportFailureKind) { if (current()) delegate.onTransportError(message, kind) }
            override fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) { if (current()) delegate.onDeviceInfo(session, info) }
            override fun onHostUiRequested(session: AirPlaySession) { if (current()) delegate.onHostUiRequested(session) }
            override fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) { if (current()) delegate.onCommand(session, type, params) }
            override fun onRemoteControlMessage(session: AirPlaySession, streamId: Long, message: Map<String, Any?>) { if (current()) delegate.onRemoteControlMessage(session, streamId, message) }
            override fun onVideoPlaybackUiRequested(session: AirPlaySession) { if (current()) delegate.onVideoPlaybackUiRequested(session) }
        }

    private data class AirPlayAttachment(
        val address: InetAddress,
        val config: AirPlayConfig,
        val identity: AirPlayIdentity,
        val pairings: PairingStore,
        val mfi: MfiAuthenticator?,
        val listener: AirPlaySessionListener,
        val media: AirPlayMediaHandler,
        val additionalAddresses: List<InetAddress> = emptyList(),
        val listenerIdentity: AirPlayListenerIdentity? = null,
        val ownerCurrent: () -> Boolean = { true },
    )

    private val binder = LocalBinder()
    // Lazy allocation stays inside attach's platform-worker failure boundary.
    private val transportState = lazy { VpnAttachmentCore() }
    private val transport by transportState
    private val sessionsLock = Any()
    private val sessions = mutableSetOf<AirPlaySession>()
    @Volatile private var attachment: AirPlayAttachment? = null
    private var serverSocket: ServerSocket? = null
    private var additionalServers: List<ServerSocket> = emptyList()
    private var bridge: NcmUsbBridge? = null
    private var tun: ParcelFileDescriptor? = null
    private var wiredOwner: WiredOwner? = null

    /** The exception chain behind the latest [AttachResult.Failed], for the diagnostic log. */
    @Volatile var lastAttachFailure: String? = null
        private set

    override fun onBind(intent: Intent?): IBinder = binder

    fun attach(
        ncm: NcmUsbBridge,
        linkLocal: String,
        hostMac: ByteArray,
        config: AirPlayConfig,
        identity: AirPlayIdentity,
        pairings: PairingStore,
        mfi: MfiAuthenticator?,
        listener: AirPlaySessionListener,
        media: AirPlayMediaHandler,
        owner: WiredOwner? = null,
        // Called at the actual ownership transfer, including when later setup fails.
        onNcmTaken: () -> Unit = {},
    ): AttachResult {
        val current = owner?.current ?: { true }
        val prepared = prepareAttachment(current, owner) ?: return AttachResult.Superseded
        val generation = prepared.generation
        val callbacks = ownedListener(listener, current)
        var localTun: ParcelFileDescriptor? = null
        var localBridge: NcmUsbBridge? = null
        var servers = emptyList<ServerSocket>()
        var adopted = false
        return try {
            prepared.predecessor?.awaitCompletion()
            releaseResources(prepared.previous)
            if (!transport.current(generation, current())) return AttachResult.Superseded
            val address = InetAddress.getByName(linkLocal)
            if (address !is Inet6Address || !address.isLinkLocalAddress) {
                throw IllegalArgumentException("linkLocal must be a link-local IPv6 literal")
            }
            require(hostMac.size == 6) { "hostMac must be 6 bytes" }

            val tunFd = Builder()
                .addAddress(linkLocal, LINK_PREFIX)
                .addRoute(LINK_LOCAL_ROUTE, LINK_PREFIX)
                .setSession(SESSION_NAME)
                .setMtu(TUN_MTU)
                .setBlocking(true)
                // An empty app list routes every UID through this VPN. Scope it before establish;
                // rejection must reach the existing attachment cleanup, never an unscoped retry.
                .addAllowedApplication(packageName)
                .establish()
                ?: throw IOException("VpnService.establish returned null")
            localTun = tunFd

            localBridge = ncm
            onNcmTaken()
            val started = ncm.startNative(tunFd, hostMac, { line -> runCatching { listener.onDebugLog(line) } }) { error ->
                onTransportError(generation, callbacks, error)
            }
            if (!started) throw IOException("Native USB NCM data path could not start")
            runCatching { listener.onDebugLog("wired data path=native") }

            val replacement = AirPlayAttachment(scopedToTunnel(address, listener), config, identity, pairings,
                mfi, callbacks, media, ownerCurrent = current)
            servers = bindAirPlayServers(replacement)
            adopted = publishAttachment(generation, replacement, servers, localBridge, localTun)
            if (adopted) startAcceptLoops(generation, replacement, servers)
            if (adopted && transport.current(generation, replacement.ownerCurrent())) AttachResult.Started
            else { releaseGeneration(generation); AttachResult.Superseded }
        } catch (error: Exception) {
            releaseGeneration(generation)
            lastAttachFailure = attachFailure(error)
            AttachResult.Failed(error.message ?: error.javaClass.simpleName)
        } finally {
            if (!adopted) {
                releaseGeneration(generation)
                releaseResources(ReleasedAttachment(generation, servers, emptyList(), localBridge, localTun))
            }
            releaseResources(prepared.previous)
            completeSetup(prepared)
        }
    }

    /**
     * Starts the AirPlay listener on the local-only Wi-Fi AP address without establishing a VPN or
     * NCM bridge.
     */
    fun attachWireless(
        bindAddress: InetAddress,
        config: AirPlayConfig,
        identity: AirPlayIdentity,
        pairings: PairingStore,
        mfi: MfiAuthenticator?,
        listener: AirPlaySessionListener,
        media: AirPlayMediaHandler,
        additionalBindAddresses: List<InetAddress> = emptyList(),
        listenerIdentity: AirPlayListenerIdentity? = null,
        ownerCurrent: () -> Boolean = { true },
    ): AttachResult {
        val prepared = prepareAttachment(ownerCurrent, listenerIdentity = listenerIdentity)
            ?: return AttachResult.Superseded
        val generation = prepared.generation
        val callbacks = ownedListener(listener, ownerCurrent)
        var servers = emptyList<ServerSocket>()
        var adopted = false
        return try {
            prepared.predecessor?.awaitCompletion()
            releaseResources(prepared.previous)
            if (!transport.current(generation, ownerCurrent())) return AttachResult.Superseded
            val replacement = AirPlayAttachment(bindAddress, config, identity, pairings, mfi, callbacks, media,
                additionalBindAddresses, listenerIdentity, ownerCurrent)
            servers = bindAirPlayServers(replacement)
            adopted = publishAttachment(generation, replacement, servers, null, null)
            if (adopted) startAcceptLoops(generation, replacement, servers)
            if (adopted && transport.current(generation, replacement.ownerCurrent())) AttachResult.Started
            else { releaseGeneration(generation); AttachResult.Superseded }
        } catch (error: Exception) {
            releaseGeneration(generation)
            lastAttachFailure = attachFailure(error)
            AttachResult.Failed(error.message ?: error.javaClass.simpleName)
        } finally {
            if (!adopted) {
                releaseGeneration(generation)
                releaseResources(ReleasedAttachment(generation, servers, emptyList(), null, null))
            }
            releaseResources(prepared.previous)
            completeSetup(prepared)
        }
    }

    /** A setup owns its unpublished SDK results until publication or their actual disposal. */
    private class PreparedAttachment(
        val generation: Int, val previous: ReleasedAttachment?, val predecessor: PreparedAttachment?,
        val worker: Thread = Thread.currentThread(), val complete: CountDownLatch = CountDownLatch(1),
    ) {
        fun awaitCompletion() {
            complete.await()
            predecessor?.awaitCompletion()
        }
    }
    private var pendingSetup: PreparedAttachment? = null

    private fun completeSetup(setup: PreparedAttachment) {
        synchronized(this) {
            setup.complete.countDown()
            if (pendingSetup === setup) {
                var waiting = setup.predecessor
                while (waiting != null && waiting.complete.count == 0L) waiting = waiting.predecessor
                pendingSetup = waiting
            }
        }
    }
    private data class ReleasedAttachment(
        val generation: Int, val servers: List<ServerSocket>, val sessions: List<AirPlaySession>,
        val bridge: NcmUsbBridge?, val tun: ParcelFileDescriptor?,
        var claimed: Boolean = false, var complete: Boolean = false,
    )
    private var listenerOwner: AirPlayListenerIdentity? = null

    private fun prepareAttachment(current: () -> Boolean, owner: WiredOwner? = null,
                                  listenerIdentity: AirPlayListenerIdentity? = null): PreparedAttachment? {
        val ownerCurrent = current()
        return synchronized(this) {
            // A synchronous SDK diagnostic may reenter attach; it cannot wait for its own setup.
            if (pendingSetup?.worker === Thread.currentThread()) return@synchronized null
            val action = transport.prepareAttach(ownerCurrent)
            if (action == 0) return@synchronized null
            val previous = if (action == 2) takeReleasedAttachment() else null
            val generation = transport.beginAttach()
            wiredOwner = owner
            listenerOwner = listenerIdentity
            PreparedAttachment(generation, previous, pendingSetup).also { pendingSetup = it }
        }
    }

    /** Releases only the references claimed under the service monitor. */
    fun detach() {
        val resources = synchronized(this) {
            if (!transportState.isInitialized()) return
            takeReleasedAttachment()
        }
        releaseResources(resources)
    }

    fun detachWired(owner: WiredOwner) {
        val resources = synchronized(this) {
            if (wiredOwner !== owner) return
            takeReleasedAttachment()
        }
        releaseResources(resources)
    }

    fun detachWireless(owner: AirPlayListenerIdentity) {
        val resources = synchronized(this) {
            if (listenerOwner !== owner) return
            takeReleasedAttachment()
        }
        releaseResources(resources)
    }

    private fun releaseGeneration(generation: Int) {
        val resources = synchronized(this) {
            if (!transport.matches(generation)) return
            takeReleasedAttachment()
        }
        releaseResources(resources)
    }

    fun isAttached(): Boolean = transportState.isInitialized() && transport.active && attachment != null

    /** A retained listener may only be reused by the wireless run that attached it. */
    @Synchronized
    fun isWirelessAttached(owner: AirPlayListenerIdentity): Boolean =
        transportState.isInitialized() && transport.active && attachment?.listenerIdentity === owner && serverSocket?.isClosed == false

    /** Port the AirPlay listener actually bound, which may differ from the configured port. */
    fun boundPort(): Int? = attachment?.config?.port

    override fun onDestroy() {
        detach()
        super.onDestroy()
    }

    /**
     * Linux rejects bind() to a link-local IPv6 address without a scope id (EINVAL). Android 8+
     * IoBridge.bind looks the scope up itself, but Android 7.x binds natively in
     * PlainSocketImpl.socketBind and never derives one, so the unscoped wired listener failed with
     * "Invalid argument". Scope it to the tunnel that owns the address on every version; when no
     * interface owns it, keep the unscoped address and the platform's own behavior.
     */
    private fun scopedToTunnel(address: Inet6Address, listener: AirPlaySessionListener): InetAddress {
        if (address.scopeId != 0) return address
        var interfaces = emptyList<TunnelCandidate>()
        repeat(TUN_LOOKUP_ATTEMPTS) { attempt ->
            if (attempt > 0) Thread.sleep(TUN_LOOKUP_DELAY_MILLIS)
            interfaces = tunnelCandidates()
            selectTunnelInterface(address, interfaces)?.let { owner ->
                runCatching { listener.onDebugLog("wired AirPlay listener scope iface=${owner.name} index=${owner.index}") }
                return Inet6Address.getByAddress(null, address.address, owner.index)
            }
        }
        val tunnels = interfaces.filter { it.name.startsWith("tun") }.joinToString(",") { it.name }.ifEmpty { "none" }
        runCatching { listener.onDebugLog("wired AirPlay listener scope iface=not_found tun=$tunnels; binding unscoped") }
        return address
    }

    private fun tunnelCandidates(): List<TunnelCandidate> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty().map { networkInterface ->
            TunnelCandidate(networkInterface.name, networkInterface.index, Collections.list(networkInterface.inetAddresses))
        }
    }.getOrDefault(emptyList())

    private fun bindAirPlayServers(replacement: AirPlayAttachment): List<ServerSocket> =
        if (replacement.additionalAddresses.isEmpty()) {
            listOf(AirPlayPortSelector.bind(replacement.address, replacement.config.port) { busy, bound ->
                Log.w(TAG, "AirPlay port $busy is in use; listening on $bound instead")
            })
        } else {
            AirPlayPortSelector.bindAll(listOf(replacement.address) + replacement.additionalAddresses,
                replacement.config.port) { busy, bound ->
                Log.w(TAG, "AirPlay port $busy is in use; listening on $bound instead")
            }
        }

    private fun publishAttachment(generation: Int, replacement: AirPlayAttachment, servers: List<ServerSocket>,
                                  ncm: NcmUsbBridge?, tunFd: ParcelFileDescriptor?): Boolean {
        val ownerCurrent = replacement.ownerCurrent()
        synchronized(this) {
            if (!transport.current(generation, ownerCurrent)) return false
            attachment = replacement.copy(config = replacement.config.copy(port = servers.first().localPort))
            serverSocket = servers.first()
            additionalServers = servers.drop(1)
            bridge = ncm
            tun = tunFd
        }
        return true
    }

    private fun startAcceptLoops(generation: Int, replacement: AirPlayAttachment, servers: List<ServerSocket>) {
        servers.forEach { bound ->
            runCatching { replacement.listener.onDebugLog(
                "airplay listener ready family=${if (bound.inetAddress is Inet6Address) "IPv6" else "IPv4"} port=${bound.localPort}",
            ) }
            Thread(
                { acceptLoop(generation, bound) },
                "airplay-accept",
            ).apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun acceptLoop(
        generation: Int,
        server: ServerSocket,
    ) {
        try {
            while (transport.active) {
                val socket: Socket = server.accept()
                val acceptedAtNanos = System.nanoTime()
                Log.i(TAG, "airplay connection accepted from ${socket.remoteSocketAddress}")
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.setSoLinger(true, 0)
                val current = synchronized(this) {
                    attachment?.takeIf { transport.matches(generation) &&
                        (serverSocket === server || additionalServers.any { it === server }) }
                }
                if (current == null || !current.ownerCurrent()) {
                    socket.close()
                    return
                }
                val internalPeer = isInternalAirPlayPeer(socket.inetAddress, socket.localAddress)
                current.listenerIdentity?.let { owner ->
                    current.listener.onTcpAccepted(AirPlayTcpAccepted(
                        owner, internalPeer, acceptedAtNanos,
                    ))
                }
                runCatching { current.listener.onDebugLog(
                    "airplay TCP accepted family=${if (socket.inetAddress is Inet6Address) "IPv6" else "IPv4"}",
                ) }
                val session = try { AirPlaySession(
                    socket = socket,
                    config = current.config,
                    identity = current.identity,
                    pairings = current.pairings,
                    mfi = current.mfi,
                    listener = object : AirPlaySessionListener by current.listener {
                        override fun onSessionConnecting(session: AirPlaySession) {
                            if (current.listenerIdentity == null || !internalPeer) current.listener.onSessionConnecting(session)
                        }

                        override fun onSessionActive(session: AirPlaySession) {
                            if (current.listenerIdentity == null || !internalPeer) current.listener.onSessionActive(session)
                        }

                        override fun onRemoteControlMessage(
                            session: AirPlaySession,
                            streamId: Long,
                            message: Map<String, Any?>,
                        ) {
                            current.listener.onRemoteControlMessage(session, streamId, message)
                        }

                        override fun onVideoPlaybackUiRequested(session: AirPlaySession) {
                            current.listener.onVideoPlaybackUiRequested(session)
                        }

                        override fun onSessionEnded(session: AirPlaySession) {
                            removeSession(session)
                            if (current.listenerIdentity == null || !internalPeer) current.listener.onSessionEnded(session)
                        }
                    },
                    media = current.media,
                ) } catch (error: Throwable) {
                    socket.close()
                    throw error
                }
                val accepted = synchronized(this) {
                    if (attachment?.listener === current.listener && transport.matches(generation)) {
                        addSession(session)
                        true
                    } else false
                }
                if (accepted) session.start() else session.close()
            }
        } catch (error: Exception) {
            if (transport.active) {
                attachment?.listener?.let { onTransportError(generation, it, error) }
            }
        }
    }

    private fun addSession(session: AirPlaySession) {
        synchronized(sessionsLock) { sessions.add(session) }
    }

    private fun removeSession(session: AirPlaySession?) {
        if (session == null) return
        synchronized(sessionsLock) { sessions.remove(session) }
    }

    private fun onTransportError(
        generation: Int,
        listener: AirPlaySessionListener,
        error: Throwable,
    ) {
        val message = error.message ?: error.javaClass.simpleName
        Log.e(TAG, "CarPlay transport stopped: $message", error)
        Thread(
            {
                val resources = synchronized(this) {
                    if (!transport.matches(generation)) return@Thread
                    takeReleasedAttachment()
                }
                releaseResources(resources)
                listener.onTransportError(message, TransportFailureKind.from(error))
                val stop = synchronized(this) {
                    if (!resources.complete || !transport.matches(resources.generation) || transport.active || pendingSetup != null) null
                    else PreparedAttachment(resources.generation, null, null).also { pendingSetup = it }
                }
                if (stop != null) {
                    try { stopSelf() } finally { completeSetup(stop) }
                }
            },
            "airplay-teardown",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** Caller holds the service monitor; session cleanup/callbacks never run in either monitor. */
    private fun takeReleasedAttachment(): ReleasedAttachment {
        transport.release()
        val resources = ReleasedAttachment(transport.generation, listOfNotNull(serverSocket) + additionalServers,
            synchronized(sessionsLock) { sessions.toList().also { sessions.clear() } }, bridge, tun)
        wiredOwner = null
        listenerOwner = null
        attachment = null
        serverSocket = null
        additionalServers = emptyList()
        bridge = null
        tun = null
        return resources
    }

    private fun releaseResources(resources: ReleasedAttachment?) {
        if (resources == null) return
        synchronized(this) {
            if (resources.claimed) return
            resources.claimed = true
        }
        try {
            resources.servers.forEach { server -> runCatching { server.close() }.onFailure { Log.w(TAG, "Listener close failed", it) } }
            resources.sessions.forEach { session -> runCatching { session.close() }.onFailure { Log.w(TAG, "AirPlay session replacement failed", it) } }
            runCatching { resources.bridge?.close() }.onFailure { Log.w(TAG, "NCM close failed", it) }
            runCatching { resources.tun?.close() }.onFailure { Log.w(TAG, "TUN close failed", it) }
        } finally {
            synchronized(this) { resources.complete = true }
        }
    }

    companion object {
        private const val TAG = "coplay-usb"
        private const val LINK_PREFIX = 64
        private const val LINK_LOCAL_ROUTE = "fe80::"
        private const val SESSION_NAME = "CoPlay CarPlay"
        private const val TUN_MTU = 1500
        private const val TUN_LOOKUP_ATTEMPTS = 10
        private const val TUN_LOOKUP_DELAY_MILLIS = 50L

        internal data class TunnelCandidate(val name: String, val index: Int, val addresses: List<InetAddress>)

        /**
         * Picks the interface that owns [address]. A tun interface wins when another interface
         * happens to carry the same link-local address.
         */
        internal fun selectTunnelInterface(address: Inet6Address, interfaces: List<TunnelCandidate>): TunnelCandidate? {
            val owners = interfaces.filter { candidate ->
                candidate.index > 0 && candidate.addresses.any { owned ->
                    owned is Inet6Address && owned.address.contentEquals(address.address)
                }
            }
            return owners.firstOrNull { it.name.startsWith("tun") } ?: owners.firstOrNull()
        }

        /** Returns the VPN consent intent, or null when consent is already granted. */
        fun prepare(context: Context): Intent? = VpnService.prepare(context)

        /**
         * Android 7.1 reported only "Invalid argument" when establish failed (#557); name the
         * exception chain and the frame that threw, so the rejected VPN setting can be identified.
         */
        internal fun attachFailure(error: Throwable): String {
            val chain = generateSequence(error) { it.cause }.take(4).joinToString(" <- ") { failure ->
                "${failure.javaClass.simpleName}: ${failure.message ?: "no message"}"
            }
            val origin = error.stackTrace.firstOrNull()
                ?.let { " at ${it.className.substringAfterLast('.')}.${it.methodName}" }.orEmpty()
            return chain + origin
        }
    }
}
