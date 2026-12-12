// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.Context
import android.content.pm.ApplicationInfo
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Looper
import run.jianyun.coplay.airplay.CarPlaySize
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import run.jianyun.coplay.hud.EcarxCapabilities
import run.jianyun.coplay.hud.EcarxHicarControl
import run.jianyun.coplay.hud.EcarxSwKeyIntercept
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.network.CarWifiClientGuard
import run.jianyun.coplay.network.ManualHotspotControl
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry
import run.jianyun.coplay.update.UpdateAvailability
import java.io.File

private val utcLogHeader = Regex("""^CoPlay log started \d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z """)

internal fun diagnosticReportText(
    appContext: Context,
    setupReady: Boolean,
    connectionPhase: String? = null,
): String {
    check(Looper.myLooper() != Looper.getMainLooper()) { "Generate diagnostics on a worker thread." }
    val createdAt = System.currentTimeMillis()
    val sdk = Build.VERSION.SDK_INT
    val saved = AirPlayPersistence
    val session = CarPlayBackgroundSession.snapshot()
    val controller = session?.controller
    val active = CarPlayBackgroundSession.active
    val hasOwner = CarPlayBackgroundSession.hasSession()
    val ecarx = EcarxCapabilities.detect(appContext)

    return buildString {
        appendLine("CoPlay ${BuildConfig.VERSION_NAME} · private beta diagnostic report")
        appendLine(LastConnectionProblem.report(appContext))
        appendLine("Report createdAt=${diagnosticTimestamp(createdAt)}")
        appendLine("Android ${Build.VERSION.RELEASE} / API $sdk")
        val debuggable = appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        appendLine("App: package=${appContext.packageName} debuggable=$debuggable ${DiagnosticBuild.description}")
        appendLine(PermissionDiagnosticSnapshot.read(appContext).report())
        appendLine(runCatching {
            val manager = appContext.getSystemService(UsbManager::class.java)
            if (manager == null) {
                "USB devices: unavailable"
            } else {
                val devices = manager.deviceList.values
                buildString {
                    append("USB devices: count=${devices.size}")
                    for (device in devices) {
                        appendLine()
                        append("  id=${device.deviceId} vendorId=${device.vendorId} productId=${device.productId} " +
                            "interfaces=${device.interfaceCount} permission=${manager.hasPermission(device)}")
                    }
                }
            }
        }.getOrElse { "USB devices: unavailable=${it.javaClass.simpleName}" })
        appendLine()

        appendLine("Head unit: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Head-unit board: ${Build.BOARD}; hardware: ${Build.HARDWARE}; build: ${Build.DISPLAY}")
        appendLine("Firmware: product=${Build.PRODUCT} device=${Build.DEVICE} fingerprint=${Build.FINGERPRINT}")
        appendLine("Connection: ${if (saved.loadWirelessEnabled(appContext)) "wireless" else "USB"}")
        appendLine("Authentication: local experimental beta identity; no remote fallback")
        appendLine("CarPlay setup: ${if (setupReady) "ready" else "authentication unavailable"}")
        val sessionState = when {
            active -> "active"
            hasOwner -> "connecting"
            else -> "stopped"
        }
        appendLine("Session: $sessionState")
        connectionPhase?.let { appendLine("Connection phase: $it") }
        appendLine(runCatching { CarWifiClientGuard.diagnostic(appContext) }
            .getOrElse { "Car Wi-Fi client: unavailable=${it.javaClass.simpleName}" })
        appendLine(ConnectionDiagnostics.report(appContext))
        appendLine(PhoneWakeDiagnostics.report(appContext))
        appendLine("CarPlay screen: ${CarPlayScreen.report()}")
        appendLine()

        val codec = if (saved.loadHevcEnabled(appContext)) "HEVC" else "H.264"
        appendLine("Saved video preference (may differ from active session): $codec; ${saved.loadFps(appContext)} fps")
        val mediaKeyFocus = if (saved.loadDisableMediaKeyAudioFocus(appContext)) "disabled" else "enabled"
        appendLine("Media-key audio focus: $mediaKeyFocus")
        val widthMm = saved.loadWidthPhysicalMm(appContext)
        appendLine("CarPlay size: ${CarPlaySize.exact(widthMm)?.label ?: "Custom"}, $widthMm mm")
        val displayScale = saved.loadDisplayScalePercent(appContext)
        appendLine("Saved resolution preference (may differ from active session): $displayScale%")
        appendLine("--- Last display negotiation (timestamps distinguish it from current settings) ---")
        appendLine(DisplayDiagnosticSnapshot.report(appContext))
        appendLine(AudioDiagnosticSnapshot.report(appContext))
        session?.sink?.diagnosticReport()?.let { appendLine(it) }
        appendLine("Media integration savedMode=${MediaSessionSettings.mode(appContext)} " +
            "hyArtworkBroadcast=${MediaSessionSettings.hyArtworkBroadcast(appContext)}")
        appendLine(CarPlayMediaSession.diagnosticReport())
        appendLine(CarPlayMediaSession.mediaCenterDiagnosticReport())
        appendLine(SystemMediaSessionDiagnostics.report(appContext))
        appendLine("Cluster output: ${CarPlayBackgroundSession.clusterDiagnostics(controller)}")
        appendLine(CarPlayMediaSession.artworkDiagnosticReport())
        if (ecarx.identified) {
            appendLine(NavigationOutputs.diagnosticReport(appContext))
            appendLine(HomeVehicleTelemetry.gearDiagnosticReport())
        }
        appendLine()

        appendLine(runCatching {
            val hicar = EcarxHicarControl.state(appContext)
            if (hicar == null) "Factory HiCar: visible=false (not installed or not visible to this app)" else
                "Factory HiCar: visible=true disabled=${hicar.disabled} canChange=${hicar.canChange}"
        }.getOrElse { "Factory HiCar: unavailable=${it.javaClass.simpleName}" })
        appendLine(BluetoothDiagnosticSnapshot.report(appContext))
        appendLine("Bluetooth settings: carAudio=${saved.loadCarBluetoothAudio(appContext)} " +
            "mediaOnlyYield=${CarBluetoothProfileGuard.mediaOnlyEnabled(appContext)} " +
            "adapterYield=${CarBluetoothProfileGuard.adapterEnabled(appContext)}")
        val hotspotOn = runCatching { CarHotspotStatus.isEnabled(appContext) }.getOrNull()
        appendLine("Car hotspot control: autoEnable=${CarHotspotSettings.enabled(appContext)} " +
            "hotspotPermission=${CarHotspotTethering.permitted(appContext)} hotspotOn=$hotspotOn")
        val hotspot = ManualHotspotControl(appContext)
        appendLine("Manual hotspot: capability=${hotspot.capability()} state=${hotspot.observe()}")
        appendLine(SettingsActionDiagnostics.report(appContext))
        appendLine()

        appendLine("Startup settings: openAfterBoot=${saved.loadAutoStartOnBoot(appContext)} " +
            "connectWhenOpened=${CoPlayPreferences.autoConnect(appContext)}")
        appendLine("Boot receiver: state=${BootReceiverSettings.state(appContext)} " +
            "enabled=${BootReceiverSettings.isEnabled(appContext)} (0=manifest default, 1=explicitly enabled)")
        appendLine("--- Last received boot and app-launch result ---")
        appendLine(StartupDiagnosticSnapshot.report(appContext))
        appendLine(CarPlayStartupTimeline.report(appContext))
        appendLine(ShutdownDiagnosticSnapshot.report(appContext))
        appendLine("Wheel Siri enabled=${MediaSessionSettings.wheelSiriEnabled(appContext)} " +
            "voicePress=${MediaSessionSettings.voiceKeyPress(appContext)} " +
            "hyKey=${MediaSessionSettings.hySiriKey(appContext)}")
        appendLine(WheelKeyService.report(appContext))
        WheelKeyLog.report(WheelKeyService.connected()).forEach { appendLine(it) }
        appendLine(EcarxSwKeyIntercept.diagnosticReport())
        appendLine()
        MediaPowerDiagnostics.report().forEach { appendLine(it) }
        appendLine(UpdateAvailability.report(appContext, createdAt))
        appendLine("Platform permission build: Android 9 native grants")
        appendLine("--- Recent own-app process exits (Android 11+) ---")
        appendLine(ProcessExitDiagnostics.report(appContext))
        appendLine("--- Last crash recorded by CoPlay ---")
        appendLine(CrashRecord.report(appContext))
        appendLine()

        val directory = File(appContext.filesDir, "logs")
        appendLine(SessionLogFile.exportHealth(directory))
        appendLine("The latest log may grow during export.")
        for ((index, name) in SessionLogFile.REPORT_NAMES.withIndex()) {
            val file = File(directory, name)
            if (file.isFile) appendReportLog(file, latest = index == 0)
        }
        appendLine("Log export finishedAt=${diagnosticTimestamp()}")
    }
}

private fun StringBuilder.appendReportLog(file: File, latest: Boolean) {
    appendLine()
    appendLine("--- ${file.name} ---")
    runCatching {
        val modifiedAt = file.lastModified()
        val bytes = file.length()
        file.bufferedReader().use { reader ->
            val first = reader.readLine()?.let(DiagnosticRedactor::redact)
            val header = first?.takeIf { it.startsWith("CoPlay log started ") }
            val scope = if (latest) "latest" else "history"
            val buildMatch = header?.let(DiagnosticBuild::relationToLog) ?: "unknown"
            val timestamps = if (header != null && utcLogHeader.containsMatchIn(header)) "UTC" else "legacy"
            appendLine("Log file scope=$scope buildMatch=$buildMatch timestamps=$timestamps " +
                "modifiedAt=${diagnosticTimestamp(modifiedAt)} bytesAtReadStart=$bytes")
            if (header == null || " version=" !in header) {
                appendLine("Log identity: version=unknown revision=unknown (legacy file; report version does not apply)")
            }
            first?.let { appendLine(it) }
            reader.lineSequence().mapNotNull(DiagnosticRedactor::redact).forEach { appendLine(it) }
        }
    }.onFailure { appendLine("Log file read failed class=${it.javaClass.simpleName}") }
}
