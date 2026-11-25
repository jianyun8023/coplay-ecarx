package run.jianyun.coplay.orchestration

import java.lang.ref.WeakReference

internal class AirPlayCommandLogLimiter {
    private var lastSession: WeakReference<Any>? = null
    private var lastModes: String? = null

    @Synchronized
    fun shouldLog(session: Any, type: String, params: Map<String, Any?>): Boolean {
        if (lastSession?.get() !== session) {
            lastSession = WeakReference(session)
            lastModes = null
        }
        return when (type) {
            "modesChanged" -> {
                val signature = "appStates=" + params["appStates"] + ";resources=" + params["resources"]
                if (signature == lastModes) false else {
                    lastModes = signature
                    true
                }
            }
            "duckAudio", "unduckAudio", "suggestUI" -> false
            else -> true
        }
    }
}
