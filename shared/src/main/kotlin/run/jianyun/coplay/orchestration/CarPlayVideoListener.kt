package run.jianyun.coplay.orchestration

import run.jianyun.coplay.airplay.VideoInCar
import java.io.Closeable

interface CarPlayVideoListener {
    fun readParked(): Boolean?

    fun onVideoAllowedChanged(allowed: Boolean)

    fun onVideoMessage(streamId: Long, message: Map<String, Any?>)

    fun onVideoUiRequested()

    fun onVideoSessionEnded()
}

internal class VideoInCarGate(
    private val readParked: () -> Boolean?,
    private val onChanged: (Boolean) -> Unit,
    private val onObserved: (Boolean?) -> Unit = {},
) : Closeable {
    @Volatile private var closed = false
    private var observed = false
    private var lastParked: Boolean? = null

    fun start() {
        Thread({
            while (!closed) {
                update(runCatching(readParked).getOrNull())
                try {
                    Thread.sleep(POLL_MILLIS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "coplay-video-gate").apply { isDaemon = true }.start()
    }

    internal fun update(parked: Boolean?) {
        if (!observed || parked != lastParked) {
            observed = true
            lastParked = parked
            onObserved(parked)
        }
        val allowed = parked == true
        if (allowed == VideoInCar.allowed || closed) return
        VideoInCar.allowed = allowed
        onChanged(allowed)
    }

    override fun close() {
        closed = true
        VideoInCar.allowed = false
    }

    private companion object {
        const val POLL_MILLIS = 1_000L
    }
}
