package run.jianyun.coplay.telecom

import android.content.Context
import android.os.Build
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Why CoPlay wants the car in its phone audio state. */
enum class PhoneAudioReason {
    CARPLAY_CALL,

    VOIP_APP,
}

internal interface PhoneAudioBackend {
    fun start(): Boolean

    fun stop()

    fun isActive(): Boolean
}

internal interface RouteScheduler {
    fun execute(block: () -> Unit)

    fun schedule(delayMillis: Long, block: () -> Unit): () -> Unit
}

internal class PhoneAudioRouteController(
    private val backend: PhoneAudioBackend,
    private val scheduler: RouteScheduler,
    private val enabled: (PhoneAudioReason) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val releaseDelayMillis: Long = RELEASE_DELAY_MILLIS,
    private val failureBackoffMillis: Long = FAILURE_BACKOFF_MILLIS,
) {
    private val lock = Any()
    private val wanted = mutableSetOf<PhoneAudioReason>()
    private var held = false
    private var cancelRelease: (() -> Unit)? = null
    @Volatile private var failedAt = NEVER

    fun setWanted(reason: PhoneAudioReason, value: Boolean) {
        synchronized(lock) { if (value) wanted += reason else wanted -= reason }
        evaluate()
    }

    fun settingsChanged() = evaluate()

    fun carPlayCallsUseCarAudio(): Boolean = enabled(PhoneAudioReason.CARPLAY_CALL) && !failedRecently()

    private fun failedRecently(): Boolean = failedAt != NEVER && now() - failedAt < failureBackoffMillis

    private fun needed(): Boolean =
        synchronized(lock) { wanted.toList() }.any(enabled) && !failedRecently()

    private fun evaluate() {
        scheduler.execute {
            if (needed()) {
                cancelRelease?.invoke()
                cancelRelease = null
                if (!held || !backend.isActive()) {
                    held = false
                    if (backend.start()) {
                        held = true
                        Log.i(TAG, "car phone audio state on")
                    } else {
                        failedAt = now()
                        Log.w(TAG, "Telecom refused the call that selects the car's phone audio state")
                    }
                }
            } else if (held && cancelRelease == null) {
                cancelRelease = scheduler.schedule(releaseDelayMillis) {
                    cancelRelease = null
                    if (!needed()) {
                        backend.stop()
                        held = false
                        Log.i(TAG, "car phone audio state off")
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "CoPlay-PhoneAudio"
        private const val NEVER = Long.MIN_VALUE

        const val RELEASE_DELAY_MILLIS = 2_000L
        const val FAILURE_BACKOFF_MILLIS = 5 * 60_000L
    }
}

object PhoneAudioRoute {
    private const val TAG = "CoPlay-PhoneAudio"

    private val executor: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { Thread(it, "coplay-phone-audio").apply { isDaemon = true } }
    }
    @Volatile private var controller: PhoneAudioRouteController? = null
    private var watcher: VoipCallWatcher? = null
    @Volatile private var carPlayCallActive = false

    @Synchronized
    fun attach(context: Context) {
        val app = context.applicationContext
        if (controller == null) {
            controller = PhoneAudioRouteController(
                backend = TelecomPhoneAudioBackend(app),
                scheduler = object : RouteScheduler {
                    override fun execute(block: () -> Unit) {
                        executor.execute { runCatching(block).onFailure { Log.w(TAG, "phone audio step failed", it) } }
                    }

                    override fun schedule(delayMillis: Long, block: () -> Unit): () -> Unit {
                        val task = executor.schedule(
                            { runCatching(block).onFailure { Log.w(TAG, "phone audio step failed", it) } },
                            delayMillis,
                            TimeUnit.MILLISECONDS,
                        )
                        return { task.cancel(false) }
                    }
                },
                enabled = { reason -> enabledFor(app, reason) },
            )
        }
        syncWatcher(app)
    }

    fun carPlayCall(active: Boolean) {
        carPlayCallActive = active
        controller?.setWanted(PhoneAudioReason.CARPLAY_CALL, active)
    }

    internal fun voipApp(active: Boolean) {
        controller?.setWanted(PhoneAudioReason.VOIP_APP, active)
    }

    fun settingsChanged(context: Context) {
        attach(context)
        controller?.settingsChanged()
    }

    fun carPlayCallsUseCarAudio(): Boolean = controller?.carPlayCallsUseCarAudio() == true

    internal fun ownCarPlayCallActive(): Boolean = carPlayCallActive

    private fun enabledFor(context: Context, reason: PhoneAudioReason): Boolean = when (reason) {
        PhoneAudioReason.CARPLAY_CALL -> PhoneAudioRouteSettings.carPlayCalls(context)
        PhoneAudioReason.VOIP_APP -> PhoneAudioRouteSettings.voipApps(context)
    }

    @Synchronized
    private fun syncWatcher(context: Context) {
        val wantWatcher = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && PhoneAudioRouteSettings.voipApps(context)
        if (wantWatcher && watcher == null) {
            watcher = VoipCallWatcher(context) { active -> voipApp(active) }.also { it.start() }
            Log.i(TAG, "watching for voice-over-IP calls in other apps")
        } else if (!wantWatcher && watcher != null) {
            watcher?.stop()
            watcher = null
            voipApp(false)
        }
    }
}
