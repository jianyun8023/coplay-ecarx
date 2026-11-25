package run.jianyun.coplay.orchestration

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class RfcommPreconnect<T : Any>(
    private val targetAddress: String,
    private val isCurrent: () -> Boolean,
    private val createSocket: () -> T,
    private val connectSocket: (T) -> Long,
    private val closeSocket: (T) -> Unit = {},
    private val log: (String) -> Unit = {},
) {
    sealed interface Outcome<out T : Any> {
        class Adopted<T : Any>(val socket: T, val connectMillis: Long) : Outcome<T>

        class Failed(val error: Throwable) : Outcome<Nothing>

        object Unavailable : Outcome<Nothing>
    }

    private val done = CountDownLatch(1)
    private val consumed = AtomicBoolean(false)

    private val lock = Any()
    private var outcome: Outcome<T> = Outcome.Unavailable
    private var abandoned = false

    fun run() {
        try {
            if (!isCurrent()) return
            val socket = createSocket()
            val connectMillis = connectSocket(socket)
            val orphaned = synchronized(lock) {
                if (!abandoned) outcome = Outcome.Adopted(socket, connectMillis)
                abandoned
            }
            if (orphaned) {
                log("rfcomm preconnect finished after it was abandoned; closing it")
                runCatching { closeSocket(socket) }
            }
        } catch (error: Throwable) {
            synchronized(lock) { outcome = Outcome.Failed(error) }
        } finally {
            done.countDown()
        }
    }

    fun start(): Thread = Thread(::run, THREAD_NAME).apply {
        isDaemon = true
        start()
    }

    fun consume(address: String, awaitMillis: Long): Outcome<T> {
        if (!consumed.compareAndSet(false, true)) return Outcome.Unavailable
        if (!address.equals(targetAddress, ignoreCase = true)) {
            log("rfcomm preconnect skipped: attempt target differs from preconnect target")
            return Outcome.Unavailable
        }
        try {
            if (!done.await(awaitMillis, TimeUnit.MILLISECONDS)) {
                abandon()
                throw IOException("Timed out after ${awaitMillis}ms waiting for the RFCOMM preconnect")
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            abandon()
            throw IOException("Interrupted while waiting for the RFCOMM preconnect", error)
        }
        return synchronized(lock) { outcome }
    }

    fun abandon() {
        consumed.set(true)
        val socket = synchronized(lock) {
            abandoned = true
            (outcome as? Outcome.Adopted)?.socket.also { outcome = Outcome.Unavailable }
        }
        if (socket != null) runCatching { closeSocket(socket) }
    }

    private companion object {
        const val THREAD_NAME = "wireless-rfcomm-preconnect"
    }
}
