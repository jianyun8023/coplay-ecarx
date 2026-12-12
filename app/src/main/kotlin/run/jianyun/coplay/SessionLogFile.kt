package run.jianyun.coplay

import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal class SessionLogFile(val file: File) : Closeable {
    private val path = file.absoluteFile
    private val lock = Any()
    @Volatile private var closed = false
    private var size = UNKNOWN_SIZE
    private var header = "Log identity unknown (legacy writer)"
    @Volatile private var writeFailures = 0L
    @Volatile private var lastFailure = "none"
    private val rejectedAfterClose = AtomicLong()
    private val writer: BoundedDiagnosticWriter<String> = BoundedDiagnosticWriter<String>(MAX_PENDING, ::drain)
    private var reportedDrops = 0L

    fun reset(header: String) = synchronized(lock) {
        if (!closed) synchronized(storageLock) {
            this.header = header
            current[path] = this
            runCatching {
                file.parentFile?.mkdirs()
                rotate()
                file.writeText("")
                size = 0
                write(header)
            }.onFailure {
                size = UNKNOWN_SIZE
                writeFailures++
                lastFailure = it.javaClass.simpleName
            }
        }
    }

    fun append(line: String) {
        if (DiagnosticRedactor.neverExported(line)) return
        if (closed || !writer.enqueue(line)) rejectedAfterClose.incrementAndGet()
    }

    private fun drain(line: String): Unit = synchronized(lock) {
        val dropped = writer.droppedCount
        if (dropped > reportedDrops) {
            write("${diagnosticTimestamp()}  ${dropped - reportedDrops} lines dropped")
            reportedDrops = dropped
        }
        write(line)
    }

    fun appendNow(line: String) {
        synchronized(lock) {
            if (closed) rejectedAfterClose.incrementAndGet() else write(line)
        }
    }

    private fun write(line: String) {
        val safe = DiagnosticRedactor.redact(line) ?: return
        synchronized(storageLock) {
            val owner = current.putIfAbsent(path, this)
            if (owner != null && owner !== this) {
                supersededWrites.incrementAndGet()
                return
            }
            runCatching {
                val bytes = (safe + "\n").toByteArray()
                if (size == UNKNOWN_SIZE) size = file.length()
                if (size > MAX_BYTES) {
                    rotate()
                    val identity = DiagnosticRedactor.redact(header).orEmpty() + "\n"
                    file.writeText(identity)
                    size = identity.toByteArray().size.toLong()
                }
                file.appendBytes(bytes)
                size += bytes.size
            }.onFailure {
                size = UNKNOWN_SIZE
                writeFailures++
                lastFailure = it.javaClass.simpleName
            }
        }
    }

    internal fun awaitIdle(timeoutMillis: Long): Boolean = writer.awaitIdle(timeoutMillis)

    private fun rotate() {
        if (!file.exists() || file.length() == 0L) return
        for (index in ARCHIVE_NAMES.lastIndex downTo 1) {
            val source = File(file.parentFile, ARCHIVE_NAMES[index - 1])
            val destination = File(file.parentFile, ARCHIVE_NAMES[index])
            if (source.exists()) source.copyTo(destination, overwrite = true)
        }
        file.copyTo(File(file.parentFile, ARCHIVE_NAMES.first()), overwrite = true)
    }
    override fun close() {
        closed = true
        writer.close()
        writer.awaitIdle(CLOSE_FLUSH_MILLIS)
    }
    companion object {
        private val storageLock = Any()
        private val current = ConcurrentHashMap<File, SessionLogFile>()
        private val supersededWrites = AtomicLong()

        fun exportHealth(directory: File): String {
            val asyncFlushed = AsyncDiagnosticLog.awaitIdle(CLOSE_FLUSH_MILLIS)
            val log = current[File(directory, "coplay.log").absoluteFile]
            val flushed = log?.awaitIdle(CLOSE_FLUSH_MILLIS)
            return "Log capture observedAt=${diagnosticTimestamp()} asyncFlushed=$asyncFlushed " +
                "fileFlushed=${flushed ?: "unknown"} pending=${log?.writer?.pendingCount ?: "unknown"} " +
                "dropped=${log?.writer?.droppedCount ?: "unknown"} writeFailures=${log?.writeFailures ?: "unknown"} " +
                "lastFailure=${log?.lastFailure ?: "unknown"} rejectedAfterClose=${log?.rejectedAfterClose?.get() ?: "unknown"} " +
                "supersededScope=process supersededWrites=${supersededWrites.get()} " +
                AsyncDiagnosticLog.health()
        }
        const val MAX_BYTES = 512 * 1024L
        private const val MAX_PENDING = 4096
        private const val CLOSE_FLUSH_MILLIS = 250L
        private const val UNKNOWN_SIZE = -1L
        private val ARCHIVE_NAMES = listOf("previous.log") + (2..7).map { "previous-$it.log" }
        val REPORT_NAMES = listOf("coplay.log") + ARCHIVE_NAMES
    }
}
