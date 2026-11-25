package run.jianyun.coplay

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline
import run.jianyun.coplay.orchestration.ManualHotspotValidation
import run.jianyun.coplay.orchestration.WirelessHotspotMode
import run.jianyun.coplay.setup.SetupGuide

internal object BootCarPlayLaunch {
    private const val TAG = "coplay-boot"

    enum class Decision { CARPLAY, HOME }

    data class Inputs(
        val autoConnect: Boolean,
        val wireless: Boolean,
        val phoneChosen: Boolean,
        val setupGuidePending: Boolean,
        val authenticationReady: Boolean,
        val sessionRunning: Boolean,
        val mode: WirelessHotspotMode,
        val hotspotDetailsValid: Boolean,
        val hotspotReportedOff: Boolean,
        val appStartsHotspot: Boolean,
        val notificationPermissionPending: Boolean,
    )

    fun decide(inputs: Inputs): Decision = with(inputs) {
        val ready = autoConnect && wireless && phoneChosen && !setupGuidePending && authenticationReady &&
            !sessionRunning && !notificationPermissionPending && when (mode) {
                WirelessHotspotMode.EXISTING_WIFI -> true
                WirelessHotspotMode.MANUAL -> hotspotDetailsValid && (!hotspotReportedOff || appStartsHotspot)
                else -> false
            }
        if (ready) Decision.CARPLAY else Decision.HOME
    }

    private fun inputs(context: Context): Inputs {
        val mode = AirPlayPersistence.loadWirelessHotspotMode(context)
        val phoneChosen = CoPlayPreferences.phoneAddress(context) != null
        val appStartsHotspot = CarHotspotSettings.shouldEnable(context, true, mode) && CarHotspotTethering.permitted(context)
        return Inputs(
            autoConnect = CoPlayPreferences.autoConnect(context),
            wireless = CoPlayPreferences.autoConnectWireless(context),
            phoneChosen = phoneChosen,
            setupGuidePending = SetupGuide.shouldOpenOnLaunch(SetupGuide.seen(context), phoneChosen),
            authenticationReady = runCatching {
                CoPlayBootstrap.ensure(context, AirPlayPersistence.loadMfiTarget(context))
            }.isSuccess,
            sessionRunning = CarPlayBackgroundSession.hasSession(),
            mode = mode,
            hotspotDetailsValid = ManualHotspotValidation.error(
                AirPlayPersistence.loadManualHotspotSsid(context),
                AirPlayPersistence.loadManualHotspotPassphrase(context),
            ) == null,
            hotspotReportedOff = CarHotspotSettings.reportedOff(context, CarHotspotStatus.isEnabled(context)),
            appStartsHotspot = appStartsHotspot,
            notificationPermissionPending = Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED,
        )
    }

    fun open(context: Context, early: Boolean = false): Boolean {
        if (CarPlayScreen.current() != null) {
            Log.i(TAG, "Boot: CarPlay screen already open")
            if (!early) StartupDiagnosticSnapshot.launchResult(context, target = "carplay-already-open")
            return true
        }
        val inputs = runCatching { inputs(context) }.getOrElse {
            Log.w(TAG, "Boot CarPlay checks failed; opening CoPlay home", it)
            return false
        }
        if (decide(inputs) != Decision.CARPLAY) return false
        CarPlayStartupTimeline.record(context,
            if (early) CarPlayStartupTimeline.Stage.UNLOCK_DIRECT_HOST else CarPlayStartupTimeline.Stage.BOOT_DIRECT_HOST,
            inputs.mode)
        ConnectionDiagnostics.record(context, ConnectionDiagnostics.Source.BOOT, ConnectionDiagnostics.Event.PROJECTION_REQUESTED)
        AirPlayPersistence.saveWirelessEnabled(context, true)
        return try {
            context.startActivity(CarPlayScreen.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            StartupDiagnosticSnapshot.launchResult(context, target = if (early) "carplay-unlock" else "carplay")
            if (inputs.mode == WirelessHotspotMode.MANUAL && inputs.appStartsHotspot) StartupHotspot.start(context)
            runCatching { run.jianyun.coplay.update.BackgroundUpdateScheduler.schedule(context.applicationContext) }
            true
        } catch (error: RuntimeException) {
            Log.w(TAG, "Boot could not open the CarPlay screen; opening CoPlay home", error)
            false
        }
    }
}
