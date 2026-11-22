// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.content.Context
import android.os.Build
import android.os.Looper
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.hud.EcarxHicarControl
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.network.CarWifiClientGuard
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline
import run.jianyun.coplay.update.UpdateAvailability
import java.io.File

/**
 * The text of the diagnostic report that Settings → Diagnostics saves and the backup page serves.
 * Built on a background thread from the application context; [setupReady] is whether the Activity
 * found its CarPlay authentication, the one piece of Activity state the report mentions.
 */
internal fun diagnosticReportText(appContext: Context, setupReady: Boolean, connectionPhase: String? = null): String = buildString {
    check(Looper.myLooper() != Looper.getMainLooper()) { "Build diagnostic reports off the main thread" }
    appendLine("CoPlay ${appContext.appVersionName()} · private beta diagnostic report")
    appendLine(LastConnectionProblem.report(appContext))
    appendLine("Report createdAtEpochMs=${System.currentTimeMillis()}")
    appendLine("Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
    appendLine("App: package=${appContext.packageName} " +
        "debuggable=${appContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0}")
    appendLine(PermissionDiagnosticSnapshot.read(appContext).report())
    appendLine(runCatching {
        val usb = appContext.getSystemService(android.hardware.usb.UsbManager::class.java)
        if (usb == null) "USB devices: unavailable" else buildString {
            val devices = usb.deviceList.values
            appendLine("USB devices: attached=${devices.size}")
            devices.forEach { device ->
                appendLine("USB device: vendorId=${device.vendorId} productId=${device.productId} " +
                    "interfaces=${device.interfaceCount} permission=${usb.hasPermission(device)}")
            }
        }
    }.getOrElse { "USB devices: unavailable=${it.javaClass.simpleName}" })
    appendLine("Head unit: ${Build.MANUFACTURER} ${Build.MODEL}")
    appendLine("Connection: ${if (AirPlayPersistence.loadWirelessEnabled(appContext)) "wireless" else "USB"}")
    appendLine("Authentication: local experimental beta identity; no remote fallback")
    appendLine("CarPlay setup: ${if (setupReady) "ready" else "authentication unavailable"}")
    appendLine("Saved video preference (may differ from active session): ${if (AirPlayPersistence.loadHevcEnabled(appContext)) "HEVC" else "H.264"}; ${AirPlayPersistence.loadFps(appContext)} fps")
    appendLine("Media-key audio focus: ${if (AirPlayPersistence.loadDisableMediaKeyAudioFocus(appContext)) "disabled" else "enabled"}")
    appendLine("Native wired data path preference: ${if (AirPlayPersistence.loadNativeWiredDataPath(appContext)) "enabled" else "disabled"}")
    appendLine("CarPlay size: ${AirPlayPersistence.loadWidthPhysicalMm(appContext).let { mm -> "${run.jianyun.coplay.airplay.CarPlaySize.exact(mm)?.label ?: "Custom"}, $mm mm" }}")
    appendLine("Saved resolution preference (may differ from active session): ${AirPlayPersistence.loadDisplayScalePercent(appContext)}%")
    appendLine(runCatching { CarWifiClientGuard.diagnostic(appContext) }.getOrElse { "Car Wi-Fi client: unavailable=${it.javaClass.simpleName}" })
    appendLine("Session: ${if (CarPlayBackgroundSession.active) "active" else if (CarPlayBackgroundSession.hasSession()) "connecting" else "stopped"}")
    if (connectionPhase != null) appendLine("Connection phase: $connectionPhase")
    CarPlayBackgroundSession.snapshot()?.sink?.let { appendLine(it.diagnosticReport()) }
    appendLine("CarPlay screen: ${CarPlayScreen.report()}")
    appendLine(PhoneWakeDiagnostics.report(appContext))
    appendLine(ConnectionDiagnostics.report(appContext))
    appendLine("Media integration savedMode=${MediaSessionSettings.mode(appContext)} " +
        "hyArtworkBroadcast=${MediaSessionSettings.hyArtworkBroadcast(appContext)}")
    appendLine("Wheel Siri enabled=${MediaSessionSettings.wheelSiriEnabled(appContext)} " +
        "voicePress=${MediaSessionSettings.voiceKeyPress(appContext)} hyKey=${MediaSessionSettings.hySiriKey(appContext)}")
    appendLine(CarPlayMediaSession.mediaCenterDiagnosticReport())
    appendLine(CarPlayMediaSession.diagnosticReport())
    appendLine(SystemMediaSessionDiagnostics.report(appContext))
    appendLine("Cluster output: " + CarPlayBackgroundSession.clusterDiagnostics(CarPlayBackgroundSession.snapshot()?.controller))
    if (run.jianyun.coplay.hud.EcarxCapabilities.detect(appContext).identified) {
        appendLine(NavigationOutputs.diagnosticReport(appContext))
    }
    appendLine(CarPlayMediaSession.artworkDiagnosticReport())
    appendLine(AudioDiagnosticSnapshot.report(appContext))
    appendLine(runCatching {
        EcarxHicarControl.state(appContext)?.let {
            "Factory HiCar: visible=true disabled=${it.disabled} canChange=${it.canChange}"
        } ?: "Factory HiCar: visible=false (not installed or not visible to this app)"
    }.getOrElse { "Factory HiCar: unavailable=${it.javaClass.simpleName}" })
    appendLine("Head-unit board: ${Build.BOARD}; hardware: ${Build.HARDWARE}; build: ${Build.DISPLAY}")
    appendLine("Firmware: product=${Build.PRODUCT} device=${Build.DEVICE} fingerprint=${Build.FINGERPRINT}")
    appendLine()
    appendLine(BluetoothDiagnosticSnapshot.report(appContext))
    appendLine("Bluetooth settings: carAudio=${AirPlayPersistence.loadCarBluetoothAudio(appContext)} " +
        "mediaOnlyYield=${CarBluetoothProfileGuard.mediaOnlyEnabled(appContext)} " +
        "adapterYield=${CarBluetoothProfileGuard.adapterEnabled(appContext)}")
    appendLine(SettingsActionDiagnostics.report(appContext))
    appendLine()
    appendLine("--- Last display negotiation (timestamps distinguish it from current settings) ---")
    appendLine(DisplayDiagnosticSnapshot.report(appContext))
    appendLine()
    appendLine("--- Last received boot and app-launch result ---")
    appendLine(StartupDiagnosticSnapshot.report(appContext))
    appendLine(CarPlayStartupTimeline.report(appContext))
    appendLine(ShutdownDiagnosticSnapshot.report(appContext))
    appendLine("Startup settings: openAfterBoot=${AirPlayPersistence.loadAutoStartOnBoot(appContext)} " +
        "connectWhenOpened=${CoPlayPreferences.autoConnect(appContext)}")
    appendLine("Car hotspot control: autoEnable=${CarHotspotSettings.enabled(appContext)} " +
        "hotspotPermission=${CarHotspotTethering.permitted(appContext)} " +
        "hotspotOn=${runCatching { run.jianyun.coplay.network.CarHotspotStatus.isEnabled(appContext) }.getOrNull()}")
    run.jianyun.coplay.network.ManualHotspotControl(appContext).let {
        appendLine("Manual hotspot: capability=${it.capability()} state=${it.observe()}")
    }
    appendLine(WheelKeyService.report(appContext))
    WheelKeyLog.report(WheelKeyService.connected()).forEach { appendLine(it) }
    appendLine(run.jianyun.coplay.hud.EcarxSwKeyIntercept.diagnosticReport())
    appendLine()
    MediaPowerDiagnostics.report().forEach { appendLine(it) }
    appendLine()
    appendLine(UpdateAvailability.report(appContext, System.currentTimeMillis()))
    appendLine()
    appendLine("Platform permission build: Android 9 native grants")
    appendLine()
    appendLine("--- Recent own-app process exits (Android 11+) ---")
    appendLine(ProcessExitDiagnostics.report(appContext))
    appendLine()
    appendLine("--- Last crash recorded by CoPlay ---")
    appendLine(CrashRecord.report(appContext))
    appendLine()
    appendLine(SessionLogFile.exportHealth(File(appContext.filesDir, "logs")))
    appendLine("Logs: current file first, then newest history; each file owns its identity. Missing identity fields are unknown. Live files may advance during export.")
    for (name in SessionLogFile.REPORT_NAMES) {
        val file = File(appContext.filesDir, "logs/$name")
        if (file.isFile) {
            appendLine("--- $name ---")
            appendLine("Log file scope=${if (name == "coplay.log") "current" else "history"} " +
                "modifiedAtEpochMs=${file.lastModified()} bytesAtReadStart=${file.length()}")
            runCatching {
                file.bufferedReader().use { reader ->
                    val first = reader.readLine()
                    if (first?.startsWith("CoPlay log started ") != true || !first.contains(" version=")) {
                        appendLine("Log identity: version=unknown revision=unknown (legacy file; report version does not apply)")
                    }
                    first?.let { DiagnosticRedactor.redact(it)?.let { safe -> appendLine(safe) } }
                    reader.forEachLine { line -> DiagnosticRedactor.redact(line)?.let { appendLine(it) } }
                }
            }.onFailure { appendLine("Log file read failed class=${it.javaClass.simpleName}") }
        }
    }
    appendLine("Log export finishedAtEpochMs=${System.currentTimeMillis()}")
}
