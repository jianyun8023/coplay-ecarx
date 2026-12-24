package run.jianyun.coplay.airplay

import android.util.Log
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.math.BigInteger
import java.net.ServerSocket
import java.net.Socket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal enum class BufferedControlAction { NONE, SET_RATE, GET_ANCHOR, FLUSH }
internal data class BufferedControlPlan(val action: BufferedControlAction, val timestamp: Long?, val rate: Int)

internal object BufferedAudioControlPolicy {
    init { NativeMedia.requireAvailable() }
    fun plan(method: String, body: Map<String, Any?>): BufferedControlPlan {
        val values = NativeMedia.bufferedPlan(method, body)
        return BufferedControlPlan(BufferedControlAction.entries[values[0].toInt()],
            values[2].takeIf { values[1] != 0L }, values[3].toInt())
    }
}

internal class BufferedAudioStream(
    private val key: ByteArray,
    private val format: AudioFormat,
    private val sink: MediaSink,
    private val log: (String) -> Unit = {},
    private val nanoTime: () -> Long = System::nanoTime,
    private val expectedPeer: InetAddress = InetAddress.getLoopbackAddress(),
) : Closeable {
    init { NativeMedia.requireAvailable() }

    private val id = AudioStreamId(format.payloadType, format.audioType)
    private val closed = AtomicBoolean(false)
    private var cleanupStarted = false
    @Volatile internal var outputCleanupComplete = false
        private set
    private val pendingListener = AtomicReference<ServerSocket?>(ServerSocket(0))
    @Volatile private var client: Socket? = null
    private val lock = Object()
    private var nativeCore = NativeMedia.bufferedCreate(format.sampleRate).also { check(it != 0L) }
    private var nativeReceiver = 0L
    val port: Int = checkNotNull(pendingListener.get()).localPort

    fun start() {
        val server = pendingListener.getAndSet(null) ?: return
        Thread({ receive(server) }, "airplay-buffered-rx").apply { isDaemon = true; start() }
        Thread({ feed() }, "airplay-buffered-feed").apply { isDaemon = true; start() }
    }

    private fun receive(server: ServerSocket) {
        try {
            val socket = server.use {
                it.soTimeout = ACCEPT_POLL_MILLIS
                acceptPeer(it)
            } ?: return
            synchronized(lock) {
                if (closed.get()) return
                val fd = ParcelFileDescriptor.fromSocket(socket).detachFd()
                nativeReceiver = NativeMedia.bufferedStart(nativeCore, fd, key, object : NativeStreamCallbacks() {
                    override fun onPacket(handle: Long, size: Int, flags: Int, a: Long, b: Long) {
                        NativeMedia.packetRelease(handle)
                        error("buffered receiver must deliver into its core queue")
                    }
                    override fun onLog(level: Int, line: String) { log(line) }
                    override fun onReport(line: String) { log(line) }
                    override fun onEnded(error: String?) {
                        synchronized(lock) {
                            runCatching { client?.close() }
                            client = null
                        }
                        if (!closed.get() && error != null) log("Buffered audio: connection ended ($error)")
                        if (error?.startsWith("invalid frame length") == true) close()
                    }
                })
                if (nativeReceiver == 0L) {
                    ParcelFileDescriptor.adoptFd(fd).close()
                    close()
                } else log("Buffered audio: connected impl=rust")
            }
        } catch (error: Exception) {
            if (!closed.get()) log("Buffered audio: connection ended (${error.javaClass.simpleName})")
            close()
        }
    }

    private fun acceptPeer(server: ServerSocket): Socket? {
        while (!closed.get()) {
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            }
            val accepted = synchronized(lock) {
                if (closed.get()) {
                    runCatching { socket.close() }
                    return null
                }
                if (socket.inetAddress != expectedPeer) {
                    runCatching { socket.close() }
                    log("Buffered audio: rejected sender outside the control session")
                    false
                } else {
                    client = socket
                    true
                }
            }
            if (accepted) return socket
        }
        return null
    }

    private fun feed() {
        val step = LongArray(3)
        try {
            while (!closed.get()) synchronized(lock) {
                if (closed.get()) return
                val handle = NativeMedia.bufferedNext(nativeCore, nanoTime(), step)
                if (handle == 0L) lock.wait(FEED_POLL_MILLIS)
                else {
                    val packet = NativePacket(handle, NativeMedia.packetSize(handle))
                    try {
                        if (step[1] != 0L) sink.onAudioStarted(id, format, step[0].toInt())
                        if (!closed.get() && NativeMedia.bufferedCommit(nativeCore, step[2])) {
                            sink.onAudioPacket(id, format, packet.share(), step[0].toInt())
                        }
                    } finally { packet.release() }
                }
            }
        } catch (_: InterruptedException) {
        } catch (error: Exception) {
            if (!closed.get()) Log.w(TAG, "buffered audio feed failed", error)
            close()
        }
    }

    fun setRate(rtpTime: Long?, newRate: Int, nowNtp: BigInteger): Map<String, Any?>? = synchronized(lock) {
        if (closed.get()) return@synchronized null
        nativeControl(1, rtpTime, newRate, nowNtp)
    }

    fun anchor(): Map<String, Any?>? = synchronized(lock) {
        if (closed.get()) null else nativeControl(0)
    }

    fun flush(untilTimestamp: Long?) = synchronized(lock) {
        if (!closed.get()) nativeControl(2, untilTimestamp)
    }

    fun feedback(nowNtp: BigInteger, connectionId: Any?): Map<String, Any?> = synchronized(lock) {
        val now = nanoTime()
        val position = if (closed.get()) -1L else {
            val values = LongArray(5)
            NativeMedia.bufferedControl(nativeCore, 3, false, 0, 0, 0, 0, now, values)
            values[0]
        }
        NativeMedia.bufferedFeedback(format.payloadType, format.sampleRate, position,
            if (position >= 0) unsignedPlistInteger(connectionId) else null, nowNtp, now)
    }

    private fun nativeControl(op: Int, timestamp: Long? = null, newRate: Int = 0,
        ntp: BigInteger = BigInteger.ZERO): Map<String, Any?>? {
        val values = LongArray(5)
        NativeMedia.bufferedControl(nativeCore, op, timestamp != null, timestamp ?: 0L, newRate,
            ntp.shiftRight(32).toLong(), ntp.and(BigInteger.valueOf(U32)).toLong(), nanoTime(), values)
        if (values[4] != 0L) runCatching { sink.onAudioStopped(id) }
            .onFailure { log("Buffered audio: output cleanup failed (${it.javaClass.simpleName})") }
        lock.notifyAll()
        return NativeMedia.bufferedAnchor(values)
    }

    override fun close() {
        closed.set(true)
        runCatching { pendingListener.getAndSet(null)?.close() }
        synchronized(lock) {
            if (cleanupStarted) return
            cleanupStarted = true
            try {
                runCatching { client?.close() }
                client = null
                val handle = nativeCore
                nativeCore = 0L
                val stopOutput = NativeMedia.bufferedDestroy(handle)
                if (nativeReceiver != 0L) NativeMedia.stop(nativeReceiver)
                nativeReceiver = 0L
                if (stopOutput) runCatching { sink.onAudioStopped(id) }
                    .onFailure { log("Buffered audio: output cleanup failed (${it.javaClass.simpleName})") }
            } finally {
                outputCleanupComplete = true
                lock.notifyAll()
            }
        }
    }

    companion object {
        private const val TAG = "coplay-usb"
        const val STREAM_TYPE = 103
        private const val ACCEPT_POLL_MILLIS = 50
        private const val FEED_POLL_MILLIS = 20L
        private const val U32 = 0xffff_ffffL
    }
}
