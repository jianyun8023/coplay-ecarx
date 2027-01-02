package run.jianyun.coplay.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import run.jianyun.coplay.compat.AudioFocusRequestCompat

internal class NavigationPromptFocus(
    context: Context?,
    private val promptFocusEnabled: Boolean,
    private val audioFocusEnabled: Boolean,
    private val attributes: () -> AudioAttributes,
    private val report: (String) -> Unit = {},
    private val clock: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val mixingWithMusic: () -> Boolean = { false },
    private val mediaHoldsFocus: () -> Boolean = { false },
) {
    private val manager = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var request: AudioFocusRequestCompat? = null
    private var pendingRelease: Runnable? = null
    private var mixedDeadline: Long? = null
    private var skipReported = false
    private val promptState = LongArray(3)
    private val diagnostics = LongArray(10)
    private var heldSince = 0L
    private var skipping = false

    @Synchronized
    fun onDuck() {
        if (NativeAudioScheduler.promptFocus(promptState, DUCK, promptFocusEnabled, request != null) != ACQUIRE) return
        if (!acquire("duck", mixed = false)) return
        mixedDeadline = null
        val timeout = NativeAudioScheduler.promptFocus(promptState, DUCK_TIMEOUT, promptFocusEnabled, request != null)
        scheduleRelease("timeout", timeout.toLong())
    }

    @Synchronized
    fun onUnduck() {
        val delay = NativeAudioScheduler.promptFocus(promptState, UNDUCK, promptFocusEnabled, request != null)
        if (delay > 0) scheduleRelease("unduck", delay.toLong())
    }

    @Synchronized
    fun onNavigationAudio(audible: Boolean) {
        val action = NativeAudioScheduler.promptFocus(promptState, if (audible) AUDIBLE else SILENT, promptFocusEnabled, request != null)
        if (action == ACQUIRE) {
            val mixed = mixingWithMusic()
            if (!acquire("audio", mixed)) return
            val event = if (mixed) MIXED_AUDIO_TIMEOUT else AUDIO_TIMEOUT
            val timeout = NativeAudioScheduler.promptFocus(promptState, event, promptFocusEnabled, request != null)
            if (mixed) mixedDeadline = heldSince + timeout
            scheduleRelease("timeout", timeout.toLong())
        } else if (action > 0) {
            scheduleRelease("silence", action.toLong())
        }
    }

    @Synchronized
    fun onMediaFocusGranted() {
        if (mixedDeadline != null && mixingWithMusic() && mediaHoldsFocus()) release("music")
    }

    private fun acquire(trigger: String, mixed: Boolean): Boolean {
        if (!audioFocusEnabled) {
            if (!skipReported) {
                skipReported = true
                runCatching { report("Audio: navigation prompt focus skipped audioFocus=off") }
            }
            return false
        }
        val manager = manager ?: return false
        if (mixed && mediaHoldsFocus()) {
            if (request != null) release("music")
            if (!skipping) {
                skipping = true
                runCatching { report("Audio: navigation prompt focus skipped trigger=$trigger music holds focus") }
            }
            return false
        }
        skipping = false
        if (request != null) return true
        return requestFocus(manager, trigger)
    }

    @Synchronized
    fun state(): String = when {
        !promptFocusEnabled -> "off"
        !audioFocusEnabled -> "skipped-audioFocusOff"
        request != null -> "held"
        skipping -> "skipped-musicHoldsFocus"
        else -> "none"
    }

    @Synchronized fun diagnosticReport(): String = "Focus navigation " +
        NativeAudioScheduler.focusDiagnostics(diagnostics, 0, 0) +
        " trackedRequest=${request != null} state=${state()} platformOwner=unknown" +
        " heldMs=${if (request != null) (clock() - heldSince).coerceAtLeast(0) else 0}"

    @Synchronized
    fun close() {
        if (NativeAudioScheduler.promptFocus(promptState, CLOSE, promptFocusEnabled, request != null) == 0) return
        release("closed")
    }

    private fun requestFocus(manager: AudioManager, trigger: String): Boolean {
        val routeAttributes = runCatching { attributes() }.getOrElse {
            report("Audio: navigation prompt attributes unavailable detail=${it.message}")
            return false
        }
        lateinit var next: AudioFocusRequestCompat
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            synchronized(this) {
                if (request !== next) return@synchronized
                runCatching { report("Audio: navigation prompt focus change=$change") }
                if (change == AudioManager.AUDIOFOCUS_LOSS) release("loss")
            }
        }
        next = AudioFocusRequestCompat(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, routeAttributes, listener, handler,
        )
        val attempt = runCatching { next.request(manager) }
        NativeAudioScheduler.focusDiagnostics(diagnostics, 1, attempt.getOrDefault(Int.MIN_VALUE))
        val result = attempt.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) {
            request = next
            heldSince = clock()
        } else {
            val abandoned = runCatching { next.abandon(manager) }
            NativeAudioScheduler.focusDiagnostics(diagnostics, 2, abandoned.getOrDefault(Int.MIN_VALUE))
        }
        val line = "Audio: navigation prompt focus requested trigger=$trigger " +
            "gain=${AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK} " +
            "usage=${routeAttributes.usage} contentType=${routeAttributes.contentType} granted=$result"
        Log.i(TAG, line)
        runCatching { report(line) }
        return granted
    }

    private fun scheduleRelease(reason: String, delayMillis: Long) {
        cancelRelease()
        val remaining = mixedDeadline?.let { (it - clock()).coerceAtLeast(0) }
        val capped = remaining != null && remaining <= delayMillis
        val task = object : Runnable {
            override fun run() {
                synchronized(this@NavigationPromptFocus) {
                    if (pendingRelease === this) release(if (capped) "mixed-timeout" else reason)
                }
            }
        }
        pendingRelease = task
        handler.postDelayed(task, minOf(delayMillis, remaining ?: delayMillis))
    }

    private fun cancelRelease() {
        pendingRelease?.let(handler::removeCallbacks)
        pendingRelease = null
    }

    private fun release(reason: String) {
        cancelRelease()
        val held = request ?: return
        request = null
        mixedDeadline = null
        val result = manager?.let { runCatching { held.abandon(it) }.getOrNull() }
        if (manager != null) NativeAudioScheduler.focusDiagnostics(diagnostics, 2, result ?: Int.MIN_VALUE)
        val line = "Audio: navigation prompt focus released reason=$reason result=$result " +
            "heldMs=${(clock() - heldSince).coerceAtLeast(0)}"
        Log.i(TAG, line)
        runCatching { report(line) }
    }

    internal companion object {
        private const val DUCK = 0
        private const val UNDUCK = 1
        private const val AUDIBLE = 2
        private const val SILENT = 3
        private const val CLOSE = 4
        private const val DUCK_TIMEOUT = 5
        private const val AUDIO_TIMEOUT = 6
        private const val MIXED_AUDIO_TIMEOUT = 7
        private const val ACQUIRE = 1
        const val TAG = "CoPlay-AudioFocus"
    }
}
