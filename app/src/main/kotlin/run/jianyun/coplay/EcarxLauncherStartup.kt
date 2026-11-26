package run.jianyun.coplay

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

internal object EcarxLauncherStartup {
    private const val TAG = "coplay-boot"
    private const val ACTION_FIRST_BATCH = "com.ecarx.intent.action.EAS_LAUNCH_BAT_0ST"
    const val WAIT_MILLIS = 5_000L

    // ECARX sends this broadcast from another package. The legacy overload is used only before API 33.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun afterFirstBatch(context: Context, action: (waitedMs: Long, seen: Boolean) -> Unit) {
        val app = context.applicationContext
        val started = SystemClock.elapsedRealtime()
        val handler = Handler(Looper.getMainLooper())
        val done = AtomicBoolean(false)
        lateinit var receiver: BroadcastReceiver
        fun finish(seen: Boolean) {
            if (!done.compareAndSet(false, true)) return
            runCatching { app.unregisterReceiver(receiver) }
            val waited = SystemClock.elapsedRealtime() - started
            Log.i(TAG, "launcher first batch seen=$seen waitedMs=$waited")
            action(waited, seen)
        }
        receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (intent.action == ACTION_FIRST_BATCH) handler.post { finish(true) }
            }
        }
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) app.registerReceiver(receiver, IntentFilter(ACTION_FIRST_BATCH), Context.RECEIVER_EXPORTED)
            else app.registerReceiver(receiver, IntentFilter(ACTION_FIRST_BATCH))
        }.isSuccess
        if (!registered) {
            finish(false)
            return
        }
        handler.postDelayed({ finish(false) }, WAIT_MILLIS)
    }
}
