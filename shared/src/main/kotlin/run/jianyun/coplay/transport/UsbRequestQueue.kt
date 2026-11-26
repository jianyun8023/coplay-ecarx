package run.jianyun.coplay.transport

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbRequest
import android.os.Build
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class UsbRequestQueue(private val connection: UsbDeviceConnection, threadName: String) : Closeable {
    private val reaper = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) null else {
        UsbCompletionReaper(threadName) { connection.requestWait() }
    }

    fun queue(request: UsbRequest, buffer: ByteBuffer): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return request.queue(buffer)
        val legacyReaper = checkNotNull(reaper)
        require(buffer.position() == 0) { "Android 7 USB reads must start at buffer position 0" }
        @Suppress("DEPRECATION")
        val queued = request.queue(buffer, buffer.remaining())
        if (queued) legacyReaper.queued()
        return queued
    }

    @Throws(TimeoutException::class)
    fun await(timeoutMillis: Long): UsbRequest? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) connection.requestWait(timeoutMillis)
        else checkNotNull(reaper).await(timeoutMillis)

    override fun close() {
        reaper?.close()
    }
}

internal class UsbCompletionReaper<T : Any>(
    private val threadName: String,
    private val reapBlocking: () -> T?,
) : Closeable {
    private val lock = Object()
    private val completed = ArrayDeque<T>()
    private var inFlight = 0
    private var failed = false
    private var closed = false
    private var thread: Thread? = null

    fun queued() = synchronized(lock) {
        check(!closed) { "USB request reaper is closed" }
        inFlight += 1
        if (thread == null && !failed) {
            thread = Thread(::reapLoop, threadName).apply {
                isDaemon = true
                start()
            }
        }
        lock.notifyAll()
    }

    @Throws(TimeoutException::class)
    fun await(timeoutMillis: Long): T? = synchronized(lock) {
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (completed.isEmpty() && !failed) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw TimeoutException("No USB request completed within $timeoutMillis ms")
            TimeUnit.NANOSECONDS.timedWait(lock, remaining)
        }
        completed.removeFirstOrNull()
    }

    override fun close() = synchronized(lock) {
        closed = true
        lock.notifyAll()
    }

    private fun reapLoop() {
        while (true) {
            synchronized(lock) {
                while (inFlight == 0 && !closed) lock.wait()
                if (inFlight == 0) {
                    thread = null
                    return
                }
            }
            val request = try {
                reapBlocking()
            } catch (_: RuntimeException) {
                null
            }
            synchronized(lock) {
                if (request == null) {
                    failed = true
                    thread = null
                    lock.notifyAll()
                    return
                }
                inFlight -= 1
                completed.addLast(request)
                lock.notifyAll()
            }
        }
    }
}
