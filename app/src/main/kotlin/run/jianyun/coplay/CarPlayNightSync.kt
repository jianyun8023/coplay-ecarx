package run.jianyun.coplay

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.hud.EcarxTwilightSensor
import run.jianyun.coplay.hud.EcarxVehicleDayNight
import run.jianyun.coplay.hud.VehicleNightSource
import run.jianyun.coplay.orchestration.CarPlayController
import java.util.concurrent.Executor
import java.util.concurrent.Executors

internal class CarPlayNightSync(
    private val app: Context,
    private val commands: Executor,
    sources: ((String) -> Unit) -> Sources,
) {
    class Sources(
        val light: CarPlayNightModeController.LightSource,
        val scheduler: CarPlayNightModeController.Scheduler,
        val vehicle: VehicleNightSource?,
        val twilight: VehicleNightSource?,
        val time: NightTimeSource = SystemNightTimeSource,
    )

    private data class Settings(
        val mode: CarPlayNightMode,
        val threshold: AmbientLightThreshold,
        val delay: Int,
        val schedule: CarPlayNightSchedule,
    )

    private val main = Handler(Looper.getMainLooper())
    private val holders = mutableListOf<Any>()
    private val observers = linkedMapOf<Any, (Boolean) -> Unit>()
    private var logOwner: Any? = null
    private var log: ((String) -> Unit)? = null
    private var target: CarPlayController? = null
    private var settings: Settings? = null
    private var source = ThemeModeDiagnostics.Source.CARPLAY_MODE
    private var running = false

    var mode: CarPlayNightMode = CarPlayNightMode.SYSTEM
        private set

    private val controller = sources(::diagnostic).let {
        CarPlayNightModeController(it.light, it.scheduler, systemNight() ?: false, ::changed, it.time,
            vehicle = it.vehicle, diagnostic = ::diagnostic, twilight = it.twilight,
            recentNight = { chosen -> AirPlayPersistence.loadRecentNight(app, chosen, System.currentTimeMillis()) },
            rememberNight = { chosen, value -> AirPlayPersistence.saveRecentNight(app, chosen, value, System.currentTimeMillis()) })
    }

    val night: Boolean get() = controller.night

    private val preferences = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (AirPlayPersistence.isCarPlayNightSettingKey(key)) reloadSettings()
    }

    private val configuration = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            nightModeOrNull(newConfig.uiMode)?.let { systemChanged(it, ThemeModeDiagnostics.Source.CALLBACK) }
        }
        override fun onLowMemory() = Unit
    }

    fun hold(owner: Any) {
        if (holders.any { it === owner }) return
        holders += owner
        if (!running) start()
    }

    fun release(owner: Any) {
        if (!holders.removeAll { it === owner }) return
        if (holders.isEmpty() && running) stop()
    }

    fun follow(session: CarPlayController) = onMain {
        val previous = target
        target = session
        hold(session)
        if (previous != null && previous !== session) release(previous)
    }

    fun unfollow(session: CarPlayController) = onMain {
        if (target === session) target = null
        release(session)
    }

    fun sessionActive(session: AirPlaySession) = onMain { send(session, ThemeModeDiagnostics.Source.SESSION_ACTIVE) }

    fun systemChanged(night: Boolean, source: ThemeModeDiagnostics.Source) {
        this.source = source
        try {
            controller.systemChanged(night)
        } finally {
            this.source = ThemeModeDiagnostics.Source.CARPLAY_MODE
        }
    }

    fun reloadSettings() {
        val chosen = Settings(AirPlayPersistence.loadCarPlayNightMode(app), AirPlayPersistence.loadAmbientLightThreshold(app),
            AirPlayPersistence.loadAmbientDelaySeconds(app), AirPlayPersistence.loadCarPlayNightSchedule(app))
        if (chosen == settings) return
        settings = chosen
        mode = chosen.mode
        diagnostic("Night mode settings applied setting=" + chosen.mode.key)
        controller.configure(chosen.mode, systemNight() ?: controller.night, chosen.threshold, chosen.delay, chosen.schedule)
    }

    fun observe(observer: (Boolean) -> Unit): () -> Unit {
        val token = Any()
        observers[token] = observer
        return { observers -= token }
    }

    fun attachLog(owner: Any, sink: (String) -> Unit) {
        logOwner = owner
        log = sink
    }

    fun detachLog(owner: Any) {
        if (logOwner !== owner) return
        logOwner = null
        log = null
    }

    private fun start() {
        running = true
        AirPlayPersistence.preferences(app).registerOnSharedPreferenceChangeListener(preferences)
        app.registerComponentCallbacks(configuration)
        reloadSettings()
        controller.resume(systemNight() ?: controller.night)
        AppAppearanceRuntime.publishHost(this, controller.night)
    }

    private fun stop() {
        running = false
        controller.pause()
        app.unregisterComponentCallbacks(configuration)
        AirPlayPersistence.preferences(app).unregisterOnSharedPreferenceChangeListener(preferences)
        AppAppearanceRuntime.clearHost(this)
    }

    private fun changed(value: Boolean) {
        diagnostic("CarPlay switched to " + (if (value) "night" else "day") + " mode setting=" + mode.key +
            " reason=" + controller.reason)
        if (running) AppAppearanceRuntime.publishHost(this, value)
        observers.values.toList().forEach { it(value) }
        target?.activeAirPlaySession()?.let { send(it, source) }
    }

    private fun send(session: AirPlaySession, source: ThemeModeDiagnostics.Source) {
        val value = controller.night
        commands.execute {
            val result = runCatching { session.setNightMode(value) }
            val line = "THEME_DIAGNOSTIC send source=" + source.label + " applied=" + (if (value) "dark" else "light") +
                " commandWritten=" + result.getOrDefault(false) +
                (result.exceptionOrNull()?.let { " failureClass=" + it.javaClass.simpleName } ?: "")
            main.post { diagnostic(line) }
        }
    }

    private fun diagnostic(line: String) {
        log?.invoke(line)
    }

    private fun systemNight(): Boolean? = nightModeOrNull(app.resources.configuration.uiMode)

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() === main.looper) block() else main.post(block)
    }

    private fun shutdown() {
        holders.clear()
        target = null
        if (running) stop()
    }

    companion object {
        private val lock = Any()
        @SuppressLint("StaticFieldLeak")
        private var shared: CarPlayNightSync? = null

        fun of(context: Context): CarPlayNightSync {
            val app = context.applicationContext
            val previous: CarPlayNightSync?
            val current = synchronized(lock) {
                previous = shared?.takeIf { it.app !== app }
                shared?.takeIf { it.app === app } ?: create(app).also { shared = it }
            }
            previous?.shutdown()
            return current
        }

        internal fun installForTest(sync: CarPlayNightSync?) {
            val previous = synchronized(lock) { shared.also { shared = sync } }
            if (previous !== sync) previous?.shutdown()
        }

        private fun create(app: Context): CarPlayNightSync {
            val commands = Executors.newSingleThreadExecutor { task ->
                Thread(task, "coplay-night-command").apply { isDaemon = true }
            }
            return CarPlayNightSync(app, commands) { diagnostic ->
                Sources(AndroidAmbientLight(app), MainThreadNightModeScheduler(),
                    vehicle = EcarxVehicleDayNight(app, diagnostic),
                    twilight = EcarxTwilightSensor(app, "Outside light twilight", diagnostic))
            }
        }
    }
}
