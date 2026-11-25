package run.jianyun.coplay

import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.util.concurrent.CopyOnWriteArraySet

internal object MapMirrors {
    const val CARD = "card"

    const val PHYSICAL_STREAM_ASPECT = 8.0 / 3

    const val VIRTUAL_STREAM_ASPECT = 16.0 / 9

    var streamAspect: Double = PHYSICAL_STREAM_ASPECT
        set(value) {
            require(value.isFinite() && value > 0)
            if (field == value) return
            field = value
            main.post { aspectListeners.forEach { it() } }
        }

    val STREAM_ASPECT: Double get() = streamAspect

    private val main = Handler(Looper.getMainLooper())
    private val surfaces = LinkedHashMap<String, Surface>()
    private val aspectListeners = CopyOnWriteArraySet<() -> Unit>()
    private val streamListeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

    var sink: ((String, Surface?) -> Unit)? = null

    fun reapply() {
        val apply = sink ?: return
        surfaces.forEach { (key, surface) -> apply(key, surface) }
    }

    var onChanged: (() -> Unit)? = null

    var streamActive = false
        private set

    fun set(key: String, surface: Surface?) {
        if (surface == null) {
            if (surfaces.remove(key) == null) return
        } else {
            surfaces[key] = surface
        }
        sink?.invoke(key, surface)
        onChanged?.invoke()
    }

    val any: Boolean get() = surfaces.isNotEmpty()

    val launcherShowsMap: Boolean get() = surfaces.keys.any { it != CARD }

    fun setStreamActive(active: Boolean) {
        main.post {
            if (streamActive == active) return@post
            streamActive = active
            streamListeners.forEach { it(active) }
        }
    }

    fun addAspectListener(listener: () -> Unit) { aspectListeners.add(listener) }

    fun removeAspectListener(listener: () -> Unit) { aspectListeners.remove(listener) }

    fun addStreamListener(listener: (Boolean) -> Unit) { streamListeners.add(listener) }

    fun removeStreamListener(listener: (Boolean) -> Unit) { streamListeners.remove(listener) }
}
