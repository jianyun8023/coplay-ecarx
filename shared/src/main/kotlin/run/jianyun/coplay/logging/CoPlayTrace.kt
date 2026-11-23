package run.jianyun.coplay.logging

import android.util.Log

/**
 * Gate for high-volume protocol traces.
 *
 * Frame/RTSP payload traces on the legacy `coplay-usb` logcat tag are DEBUG-gated through a
 * separate property tag, so they stay off by default. Enable on demand with:
 *
 *   adb shell setprop log.tag.coplay-trace DEBUG
 *
 * `setprop log.tag.coplay-trace WARN` (or a reboot) turns it back off. The logcat target stays
 * "coplay-usb" so existing filters keep working. Errors and lifecycle events must not go
 * through this object; they must remain visible without changing any property.
 */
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
