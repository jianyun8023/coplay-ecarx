package run.jianyun.coplay.hud

import android.util.Log

internal class EcarxReportSink(private val tag: String) {
    private val lock = Any()
    private var sink: ((String) -> Unit)? = null
    private val pending = ArrayDeque<String>()

    fun attach(sink: (String) -> Unit) = synchronized(lock) {
        this.sink = sink
        pending.forEach(sink)
        pending.clear()
    }

    fun line(message: String) {
        Log.i(tag, message)
        synchronized(lock) {
            val current = sink
            if (current != null) {
                current(message)
            } else {
                while (pending.size >= 32) pending.removeFirst()
                pending.addLast(message)
            }
        }
    }
}
