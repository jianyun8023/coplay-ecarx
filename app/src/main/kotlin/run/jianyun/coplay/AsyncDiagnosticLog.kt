package run.jianyun.coplay

import run.jianyun.coplay.diagnostics.diagnosticTimestamp

internal object AsyncDiagnosticLog {
    private data class Entry(val target: SessionLogFile, val line: String)
    private val writer = BoundedDiagnosticWriter<Entry> { it.target.appendNow(it.line) }

    fun append(target: SessionLogFile?, message: String, nowMillis: Long = System.currentTimeMillis()) {
        if (target == null) return
        val safe = DiagnosticRedactor.redact(message) ?: return
        val timestamp = diagnosticTimestamp(nowMillis)
        runCatching { writer.enqueue(Entry(target, "$timestamp  $safe")) }
    }

    internal fun awaitIdle(timeoutMillis: Long): Boolean = writer.awaitIdle(timeoutMillis)
    internal fun health(): String = "asyncScope=process asyncPending=${writer.pendingCount} asyncDropped=${writer.droppedCount}"
}
