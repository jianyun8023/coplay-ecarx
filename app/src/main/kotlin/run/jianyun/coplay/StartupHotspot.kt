package run.jianyun.coplay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.network.CarWifiClientGuard
import run.jianyun.coplay.network.HotspotHeadStart
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline

internal object StartupHotspot {
    private const val TAG = "CoPlay-Hotspot"
    private val waiting = mutableListOf<() -> Unit>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun isRunning(): Boolean = HotspotHeadStart.isRunning()

    fun start(context: Context): Boolean {
        if (!HotspotHeadStart.begin()) return false
        val app = context.applicationContext
        val mode = AirPlayPersistence.loadWirelessHotspotMode(app)
        CarPlayStartupTimeline.record(app, CarPlayStartupTimeline.Stage.HOTSPOT_PREPARE_BEGIN, mode)
        Thread({
            var result: CarHotspotTethering.Result? = null
            try {
                CarWifiClientGuard.awaitClientRestore(app, CarWifiClientGuard.CLIENT_RESTORE_WAIT_MILLIS,
                    isCancelled = { !run.jianyun.coplay.network.CarHotspotSettings.enabled(app) })?.let {
                    Log.i(TAG, "Boot hotspot waited for the car Wi-Fi client waitedMs=$it")
                    SettingsActionDiagnostics.record(app, SettingsActionDiagnostics.Action.MANUAL_HOTSPOT,
                        "phase=boot-prepare clientWaitMs=$it")
                }
                result = CarHotspotSetup.prepare(app,
                    isCancelled = { !run.jianyun.coplay.network.CarHotspotSettings.enabled(app) },
                    onProgress = { phase ->
                        SettingsActionDiagnostics.record(app, SettingsActionDiagnostics.Action.MANUAL_HOTSPOT,
                            "phase=boot-prepare state=$phase")
                    },
                    log = {
                        Log.i(TAG, it)
                        if (it.startsWith("car Wi-Fi client")) SettingsActionDiagnostics.record(app,
                            SettingsActionDiagnostics.Action.MANUAL_HOTSPOT, "phase=boot-prepare $it")
                    })
            } catch (error: RuntimeException) {
                Log.w(TAG, "Boot hotspot start failed", error)
            } finally {
                if (result == CarHotspotTethering.Result.READY) {
                    CarPlayStartupTimeline.record(app, CarPlayStartupTimeline.Stage.HOTSPOT_PREPARE_END, mode)
                }
                Log.i(TAG, "Boot hotspot start finished result=${result ?: "error"}")
                finish()
            }
        }, "coplay-boot-hotspot").start()
        return true
    }

    fun whenIdle(action: () -> Unit) {
        val runNow = synchronized(waiting) {
            if (HotspotHeadStart.isRunning()) { waiting += action; false } else true
        }
        if (runNow) action()
    }

    private fun finish() {
        val ready = synchronized(waiting) {
            HotspotHeadStart.finish()
            waiting.toList().also { waiting.clear() }
        }
        ready.forEach { main.post(it) }
    }
}
