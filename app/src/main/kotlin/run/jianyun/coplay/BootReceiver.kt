package run.jianyun.coplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.UserManager
import android.util.Log
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.telecom.PhoneAudioRoute
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> onLockedBoot(context)
            Intent.ACTION_BOOT_COMPLETED -> onBootCompleted(context)
            else -> return
        }
    }

    private fun onLockedBoot(context: Context) {
        val launchEnabled = BootStartupPreferences.loadAutoStartOnBoot(context)
        StartupDiagnosticSnapshot.lockedBootReceived(context, launchEnabled)
        if (!launchEnabled) return
        Log.i(TAG, "LOCKED_BOOT_COMPLETED received; process warmed for boot auto-start")
        val app = context.applicationContext
        if (userUnlocked(app)) {
            openAtUnlock(app)
            return
        }
        runCatching {
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(receiverContext: Context, unlocked: Intent) {
                    runCatching { app.unregisterReceiver(this) }
                    openAtUnlock(app)
                }
            }, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        }.onFailure { Log.w(TAG, "Could not wait for user unlock", it) }
    }

    private fun openAtUnlock(context: Context) {
        if (!userUnlocked(context)) return
        if (run.jianyun.coplay.hud.EcarxCapabilities.detect(context).identified) {
            EcarxLauncherStartup.afterFirstBatch(context) { waitedMs, seen ->
                Log.i(TAG, "Launcher first batch seen=$seen waitedMs=$waitedMs; opening CarPlay")
                CarPlayStartupTimeline.record(context,
                    if (seen) CarPlayStartupTimeline.Stage.LAUNCHER_FIRST_BATCH else CarPlayStartupTimeline.Stage.LAUNCHER_FIRST_BATCH_MISSED,
                    AirPlayPersistence.loadWirelessHotspotMode(context))
                openCarPlayAtUnlock(context)
            }
        } else openCarPlayAtUnlock(context)
    }

    private fun openCarPlayAtUnlock(context: Context) {
        runCatching {
            if (!AirPlayPersistence.loadAutoStartOnBoot(context)) return@runCatching
            CarBluetoothProfileGuard.recoverIfStale(context)
            if (BootCarPlayLaunch.open(context, early = true)) {
                Log.i(TAG, "CarPlay opened at user unlock")
            }
        }.onFailure { Log.w(TAG, "CarPlay at user unlock failed; BOOT_COMPLETED will retry", it) }
    }

    private fun userUnlocked(context: Context): Boolean = runCatching {
        context.getSystemService(UserManager::class.java)?.isUserUnlocked == true
    }.getOrDefault(false)

    private fun onBootCompleted(context: Context) {
        if (!userUnlocked(context)) return
        val pendingResult = goAsync()
        val hold = BroadcastHold(RESTORE_HOLD_MILLIS) { pendingResult?.finish() }
        NavigationOutputs.recoverFactoryNavigationIfIdle(context, onSettled = hold::release)
        val mode = AirPlayPersistence.loadWirelessHotspotMode(context)
        CarPlayStartupTimeline.record(context, CarPlayStartupTimeline.Stage.BOOT_BROADCAST, mode)
        PhoneAudioRoute.attach(context)
        val launchEnabled = AirPlayPersistence.loadAutoStartOnBoot(context)
        runCatching { BootStartupPreferences.saveAutoStartOnBoot(context, launchEnabled) }
        StartupDiagnosticSnapshot.received(context, launchEnabled)
        CarBluetoothProfileGuard.recoverIfStale(context)
        if (!launchEnabled) return
        if (BootCarPlayLaunch.open(context)) return

        val launch = Intent(context, CoPlayActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        try {
            context.startActivity(launch)
            StartupDiagnosticSnapshot.launchResult(context)
        } catch (error: RuntimeException) {
            StartupDiagnosticSnapshot.launchResult(context, error)
            Log.w(TAG, "Boot auto-start could not launch CoPlayActivity", error)
        }
    }

    private companion object {
        const val TAG = "coplay-boot"
        const val RESTORE_HOLD_MILLIS = 9_000L
    }
}
