package run.jianyun.coplay.logging

import android.util.Log

object CoPlayTrace {
    const val LOGCAT_TAG = "coplay-usb"
    private const val TRACE_TAG = "coplay-trace"

    val enabled: Boolean
        get() = Log.isLoggable(TRACE_TAG, Log.DEBUG)

    fun log(message: String) {
        if (enabled) Log.d(LOGCAT_TAG, message)
    }

    fun log(message: String, error: Throwable) {
        if (enabled) Log.d(LOGCAT_TAG, message, error)
    }
}
