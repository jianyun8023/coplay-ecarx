package run.jianyun.coplay.hud

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log

object EcarxKeyBroadcasts {
    private const val TAG = "CoPlay-Ecarx-SwKey"
    private const val ACTION_VOICE = "ecarx.intent.action.ECARX_KEY_RVOICEASSIST_EVENT"
    private const val ACTION_CALL = "ecarx.intent.action.ECARX_KEY_RCALL_EVENT"
    private const val EXTRA_ACTION_TYPE = "ecarx.extra.ECARX_KEY_ACTION_TYPE"
    private const val EXTRA_HY = "ecarx.extra.HY"

    private fun pressLabel(type: Int) = when (type) {
        0 -> "short"
        1 -> "long"
        else -> "unknown($type)"
    }

    // The voice event comes from the ECARX key service. The legacy overload is used only before API 33.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun registerVoice(context: Context, takesPress: (Int) -> Boolean = { it == 0 },
        shouldHandle: () -> Boolean, onPress: (ordered: Boolean) -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != ACTION_VOICE) return
                val press = intent.getIntExtra(EXTRA_ACTION_TYPE, -1)
                val hy = intent.getIntExtra(EXTRA_HY, 0)
                val pass = when {
                    hy == 1 -> "pass reason=hy-marker"
                    !takesPress(press) -> "pass reason=press-not-owned"
                    !shouldHandle() -> "pass reason=not-eligible"
                    else -> null
                }
                if (pass != null) {
                    Log.i(TAG, "voice broadcast press=${pressLabel(press)} hy=$hy $pass")
                    return
                }
                if (isOrderedBroadcast) abortBroadcast()
                Log.i(TAG, "voice broadcast press=${pressLabel(press)} hy=$hy take ordered=$isOrderedBroadcast")
                onPress(isOrderedBroadcast)
            }
        }
        val filter = IntentFilter(ACTION_VOICE).apply {
            priority = Int.MAX_VALUE
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
        Log.i(TAG, "voice broadcast receiver registered priority=MAX")
        return receiver
    }

    // The call event comes from the ECARX key service. The legacy overload is used only before API 33.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun registerCall(context: Context, onPress: () -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != ACTION_CALL) return
                abortBroadcast()
                Log.i(TAG, "call key take ordered=$isOrderedBroadcast")
                onPress()
            }
        }
        val filter = IntentFilter(ACTION_CALL).apply { priority = IntentFilter.SYSTEM_HIGH_PRIORITY }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
        Log.i(TAG, "call key receiver registered priority=${filter.priority}")
        return receiver
    }
}
