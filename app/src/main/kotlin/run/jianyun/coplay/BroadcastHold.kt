package run.jianyun.coplay

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

internal class BroadcastHold(
    timeoutMillis: Long,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val finish: () -> Unit,
) {
    private val released = AtomicBoolean(false)
    private val timeout = Runnable { release() }

    init {
        handler.postDelayed(timeout, timeoutMillis)
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        handler.removeCallbacks(timeout)
        runCatching(finish).onFailure { Log.w(TAG, "Broadcast finish failed", it) }
    }

    private companion object {
        const val TAG = "coplay-boot"
    }
}
