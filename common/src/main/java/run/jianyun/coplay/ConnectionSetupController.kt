package run.jianyun.coplay

import run.jianyun.coplay.storage.PreferenceFiles

import run.jianyun.coplay.ConnectionDiagnostics.Event as ConnectionTraceEvent
import run.jianyun.coplay.ConnectionDiagnostics.Source as ConnectionTraceSource

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.view.Window
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.util.Linkify
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.doOnLayout
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import run.jianyun.coplay.airplay.AirPlayDisplaySettings
import run.jianyun.coplay.airplay.CarPlayClusterDisplay
import run.jianyun.coplay.airplay.CarPlayDisplayScale
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.backup.SettingsBackupCodec
import run.jianyun.coplay.backup.SettingsBackupEndpoint
import run.jianyun.coplay.backup.SettingsBackupServer
import run.jianyun.coplay.backup.SettingsQrCode
import run.jianyun.coplay.compat.closeCompat
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.hud.EcarxHicarControl
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.telecom.PhoneAudioRoute
import run.jianyun.coplay.telecom.PhoneAudioRouteSettings
import run.jianyun.coplay.host.R
import run.jianyun.coplay.network.CarHotspotConfigRead
import run.jianyun.coplay.network.CarHotspotConfigWrite
import run.jianyun.coplay.network.CarHotspotSavedCredentials
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.network.CarWifiClientGuard
import run.jianyun.coplay.network.HotspotCredentials
import run.jianyun.coplay.network.WifiP2pChannels
import run.jianyun.coplay.orchestration.ManualHotspotSecurity
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline
import run.jianyun.coplay.orchestration.ManualHotspotValidation
import run.jianyun.coplay.orchestration.MfiTarget
import run.jianyun.coplay.orchestration.WirelessHotspotMode
import run.jianyun.coplay.settings.SettingsTheme
import run.jianyun.coplay.settings.SettingsWidgets
import run.jianyun.coplay.setup.SetupGuide
import run.jianyun.coplay.update.BackgroundUpdateScheduler
import run.jianyun.coplay.update.UpdateAvailability
import run.jianyun.coplay.update.UpdateMirror
import run.jianyun.coplay.update.UpdateRelease
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.feature.DiagnosticsReportFormatter
import run.jianyun.coplay.feature.CoPlayFormatters
import run.jianyun.coplay.app.AppServices
import run.jianyun.coplay.ui.home.HomeVehicleController
import run.jianyun.coplay.ui.overlay.OverlaySliderRow
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.ui.components.CockpitAmbientGlowView
import run.jianyun.coplay.ui.components.CockpitHeroMedallionView
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.home.MediaCard
import run.jianyun.coplay.ui.home.NavigationCard
import run.jianyun.coplay.ui.home.VehicleCard
import run.jianyun.coplay.ui.home.HomeVehicleMetric
import run.jianyun.coplay.ui.home.HomeVehicleMetricPickerDialog
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry
import run.jianyun.coplay.ui.home.wrapHomeMaterialContext
import run.jianyun.coplay.ui.settings.MaxWidthSettingsContainer
import run.jianyun.coplay.ui.settings.SettingsShell
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

    internal fun CoPlayActivity.carHotspotOff(): Boolean =
        AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            CarHotspotSettings.reportedOff(this, run.jianyun.coplay.network.CarHotspotStatus.isEnabled(this)) &&
            !(CarHotspotSettings.enabled(this) && CarHotspotTethering.permitted(this))

    internal fun CoPlayActivity.openWriteSettingsAccess() =
        openSystem(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))

    internal fun CoPlayActivity.openHotspotProbe() {
        if (hotspotProbeDialog?.isShowing == true) return
        val controls = hotspotProbeControls ?: HotspotProbeControls(this,
            connectionBusy = { CarPlayBackgroundSession.hasSession() || projectionRequested || hotspotStartupRunning ||
                manualHotspotControls?.isBusy == true },
            labelFactory = { label(it, 15, MUTED) },
            buttonFactory = { title, click -> button(title, false, click) })
            .also { hotspotProbeControls = it }
        val content = column().apply {
            setPadding(dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP),
                dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP))
            setBackgroundColor(SURFACE)
            addView(label(getString(R.string.settings_hotspot_probe_title), 22, TEXT, true))
            addView(ScrollView(this@openHotspotProbe).apply { addView(controls.build()) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(button(getString(R.string.close), false) { hotspotProbeDialog?.dismiss() }, matchButton(CoPlayActivity.CONTROL_GAP_DP, CoPlayActivity.CONTROL_HEIGHT_DP))
        }
        val dialog = appDialog().apply { setContentView(content) }
        hotspotProbeDialog = dialog
        dialog.setOnDismissListener { controls.cancelPending(); hotspotProbeDialog = null }
        dialog.show()
        val metrics = resources.displayMetrics
        dialog.window?.setLayout((metrics.widthPixels * 0.9f).toInt(), (metrics.heightPixels * 0.9f).toInt())
    }

    internal fun CoPlayActivity.startCarHotspotOnLaunch(connectSource: ConnectionTraceSource? = null) {
        if (!startupHotspotEligible() && !(connectSource != null && autoHotspotWanted())) return
        // A second start while the boot receiver's is running would only get BUSY back.
        if (StartupHotspot.isRunning()) {
            StartupHotspot.whenIdle { if (!isFinishing && !isDestroyed) startCarHotspotOnLaunch(connectSource) }
            return
        }
        if (hotspotStartupRunning) {
            if (connectSource != null) hotspotConnectSource = connectSource
            return
        }
        if (manualHotspotBusy()) {
            if (connectSource != null) toast(getString(R.string.settings_manual_hotspot_working))
            return
        }
        hotspotConnectSource = connectSource
        startupHotspotCancelled = false
        hotspotStartupRunning = true
        hotspotStartupResult = null
        hotspotStartupPhase = CarHotspotSetup.Phase.CHECKING
        CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.HOTSPOT_PREPARE_BEGIN,
            AirPlayPersistence.loadWirelessHotspotMode(this))
        render()
        val app = applicationContext
        Thread({
            val result = prepareHotspot(
                { startupHotspotCancelled || !CarHotspotSettings.enabled(app) },
                { phase -> runOnUiThread {
                    if (!startupHotspotCancelled && !isFinishing && !isDestroyed) {
                        SettingsActionDiagnostics.record(app, SettingsActionDiagnostics.Action.MANUAL_HOTSPOT,
                            "phase=prepare state=$phase")
                        hotspotStartupPhase = phase
                        render()
                    }
                } },
            )
            val saved = if (result == CarHotspotTethering.Result.READY && Build.VERSION.SDK_INT == 28 &&
                !startupHotspotCancelled) CarHotspotConfigRead.read(app,
                    log = { Log.i("CoPlay-Hotspot", it) }).credentials else null
            if (saved != null && !startupHotspotCancelled) {
                AirPlayPersistence.saveManualHotspotSsid(app, saved.ssid)
                AirPlayPersistence.saveManualHotspotPassphrase(app, saved.passphrase)
                AirPlayPersistence.saveManualHotspotSecurity(app, saved.security)
            }
            runOnUiThread {
                hotspotStartupRunning = false
                val source = hotspotConnectSource
                hotspotConnectSource = null
                if (isFinishing || isDestroyed || startupHotspotCancelled || result == CarHotspotTethering.Result.CANCELLED) {
                    hotspotStartupPhase = null
                    return@runOnUiThread
                }
                hotspotStartupResult = result
                if (result == CarHotspotTethering.Result.READY) {
                    CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.HOTSPOT_PREPARE_END,
                        AirPlayPersistence.loadWirelessHotspotMode(this))
                }
                hotspotStartupPhase = if (result == CarHotspotTethering.Result.READY) CarHotspotSetup.Phase.READY else null
                if (saved != null) {
                    pendingCarHotspotSetup = false
                    AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.MANUAL)
                }
                render()
                if (source != null) {
                    // Unknown AP state is not readiness. Let the controller validate the saved
                    // credentials and actual interface, as it does without this launcher preflight.
                    val manualFallback = result == CarHotspotTethering.Result.UNSUPPORTED &&
                        run.jianyun.coplay.network.CarHotspotStatus.isEnabled(app) == null
                    if (result == CarHotspotTethering.Result.READY || manualFallback) connectPreparedWithSource(true, source)
                    else {
                        leaveCarPlayStartingPage()
                        toast(hotspotResultText(result))
                    }
                }
            }
        }, "coplay-hotspot-startup").start()
    }

    internal fun CoPlayActivity.autoHotspotWanted(): Boolean = CarHotspotSettings.enabled(this) &&
        (pendingCarHotspotSetup || AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL)

    internal fun CoPlayActivity.checkHotspotOnEntry() {
        if (hotspotEntryChecked) return
        hotspotEntryChecked = true
        handler.post {
            if (!isFinishing && !isDestroyed && (page == "connection" || page == "setup" || page == "settings" && settingsCategory == SettingsCategory.CONNECTION) && autoHotspotWanted()) {
                startCarHotspotOnLaunch()
            }
        }
    }

    internal fun CoPlayActivity.invalidateCarHotspotConfig() {
        carHotspotConfigGeneration++
        carHotspotConfigStatus = null
    }

    internal fun CoPlayActivity.importCarHotspotConfig(edit: Boolean = false) {
        if (isFinishing || isDestroyed) return
        if (manualHotspotBusy() || CarPlayBackgroundSession.hasSession() || projectionRequested || hotspotStartupRunning) {
            toast(getString(R.string.settings_manual_hotspot_disconnect))
            return
        }
        if (edit && Build.VERSION.SDK_INT == 28 &&
            run.jianyun.coplay.network.CarHotspotStatus.isEnabled(this) != false) {
            toast(getString(R.string.settings_hotspot_modify_when_off))
            return
        }
        carHotspotConfigBusy = true
        carHotspotConfigStatus = R.string.settings_hotspot_reading
        val generation = carHotspotConfigGeneration
        render()
        val app = applicationContext
        Thread({
            val read = CarHotspotConfigRead.read(app, log = { Log.i("CoPlay-Hotspot", it) })
            Log.i("CoPlay-Hotspot", "car hotspot config read: credentials=${read.credentials != null} reason=${read.reason}")
            val saved = read.credentials
            runOnUiThread {
                carHotspotConfigBusy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (generation != carHotspotConfigGeneration) { render(); return@runOnUiThread }
                if (saved != null && !edit) {
                    AirPlayPersistence.saveManualHotspotSsid(app, saved.ssid)
                    AirPlayPersistence.saveManualHotspotPassphrase(app, saved.passphrase)
                    AirPlayPersistence.saveManualHotspotSecurity(app, saved.security)
                    AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.MANUAL)
                }
                carHotspotConfigStatus = when {
                    saved != null && edit -> null
                    saved != null -> R.string.settings_car_hotspot_config_imported
                    else -> R.string.settings_hotspot_read_failed
                }
                if (saved != null && !edit) {
                    pendingCarHotspotSetup = false
                    markReconnectNeeded()
                }
                render()
                if (saved != null && edit) askHotspotCredentials(carCredentials = saved) { ssid, password, security, _ ->
                    if (generation == carHotspotConfigGeneration) {
                        writeCarHotspotConfigNow(HotspotCredentials(ssid, password, security,
                            AirPlayPersistence.loadManualHotspotBand(this)))
                    }
                }
            }
        }, "coplay-hotspot-config-read").start()
    }

    internal fun CoPlayActivity.writeCarHotspotConfigNow(credentials: HotspotCredentials) {
        if (isFinishing || isDestroyed) return
        if (manualHotspotBusy() || CarPlayBackgroundSession.hasSession() || projectionRequested || hotspotStartupRunning) {
            toast(getString(R.string.settings_manual_hotspot_disconnect))
            return
        }
        if (Build.VERSION.SDK_INT == 28 && run.jianyun.coplay.network.CarHotspotStatus.isEnabled(this) != false) {
            toast(getString(R.string.settings_hotspot_modify_when_off))
            return
        }
        carHotspotConfigBusy = true
        carHotspotConfigStatus = R.string.settings_manual_hotspot_working
        val generation = carHotspotConfigGeneration
        render()
        val app = applicationContext
        Thread({
            val outcome = CarHotspotConfigWrite.write(app, credentials, log = { Log.i("CoPlay-Hotspot", it) })
            Log.i("CoPlay-Hotspot", "car hotspot config write: ${outcome.result}")
            runOnUiThread {
                carHotspotConfigBusy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (generation != carHotspotConfigGeneration) { render(); return@runOnUiThread }
                if (outcome.result == CarHotspotConfigWrite.Result.WRITTEN) {
                    AirPlayPersistence.saveManualHotspotSsid(app, outcome.ssid ?: credentials.ssid)
                    AirPlayPersistence.saveManualHotspotPassphrase(app, credentials.passphrase)
                    AirPlayPersistence.saveManualHotspotSecurity(app, credentials.security)
                    AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.MANUAL)
                }
                carHotspotConfigStatus = when (outcome.result) {
                    CarHotspotConfigWrite.Result.WRITTEN -> {
                        pendingCarHotspotSetup = false
                        markReconnectNeeded()
                        toast(getString(R.string.settings_car_hotspot_config_effect))
                        R.string.settings_car_hotspot_config_written
                    }
                    CarHotspotConfigWrite.Result.SKIPPED -> R.string.settings_car_hotspot_config_wpa3
                    CarHotspotConfigWrite.Result.OPEN_REJECTED -> R.string.settings_car_hotspot_config_open
                    else -> R.string.settings_car_hotspot_config_failed
                }
                render()
            }
        }, "coplay-hotspot-config-write").start()
    }

    internal fun CoPlayActivity.startupHotspotEligible(): Boolean =
        CarHotspotSetup.shouldStartOnLaunch(applicationContext, CarPlayBackgroundSession.hasSession()) ||
            pendingCarHotspotSetup && autoHotspotWanted() && !CarPlayBackgroundSession.hasSession()

    internal fun CoPlayActivity.hotspotResultText(result: CarHotspotTethering.Result): String = getString(when (result) {
        CarHotspotTethering.Result.READY -> R.string.hotspot_control_on
        CarHotspotTethering.Result.PERMISSION_REQUIRED -> R.string.hotspot_control_missing
        CarHotspotTethering.Result.UNSUPPORTED -> R.string.hotspot_control_unsupported
        CarHotspotTethering.Result.TIMED_OUT -> R.string.hotspot_control_timeout
        else -> R.string.hotspot_control_failed
    })

    internal fun CoPlayActivity.carHotspotOffDialog() {
        appDialogBuilder().setTitle(getString(R.string.car_hotspot_is_off))
            .setMessage(getString(R.string.msg_car_hotspot_connect, AirPlayPersistence.loadManualHotspotSsid(this)))
            .setPositiveButton(getString(R.string.open_car_settings)) { _, _ -> openCarWifiSettings() }
            .setNeutralButton(getString(R.string.connect)) { _, _ ->
                // The driver sees the hotspot on: trust that over Android's report, or this dialog would
                // come back on every tap (#604).
                CarHotspotSettings.setOffReportIgnored(this, true)
                connect(true)
            }
            .setNegativeButton(getString(R.string.cancel), null).show()
    }

    /** Opens the head unit's Bluetooth screen, falling back to the standard settings page. */
    internal fun CoPlayActivity.openBluetoothSettings() = openSystem(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    internal fun CoPlayActivity.openCarWifiSettings() {
        val tether = "com.android.settings.WIFI_TETHER_SETTINGS"
        if (runCatching { startActivity(Intent(tether)) }.isSuccess) return
        openSystem(Intent(Settings.ACTION_WIRELESS_SETTINGS))
    }

    internal fun CoPlayActivity.openCarClientWifiSettings() {
        val wifi = Intent(Settings.ACTION_WIFI_SETTINGS)
        if (settingsLiveInLauncher(packageManager.resolveActivity(wifi, 0)?.activityInfo?.packageName)) {
            goHomeFirst()
        }
        openSystem(wifi)
    }

    /**
     * Some head units implement their settings screens inside the launcher. Starting one of those
     * activities while another app is in front is silently ignored, so the launcher has to be
     * brought forward first. Detected by comparing packages rather than by naming a vendor.
     */
    internal fun CoPlayActivity.settingsLiveInLauncher(packageName: String?): Boolean {
        if (packageName == null) return false
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(home, 0)?.activityInfo?.packageName == packageName
    }

    internal fun CoPlayActivity.goHomeFirst() {
        runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
    }

    internal fun CoPlayActivity.openSetupGuide(fromSettings: Boolean) {
        setupState.setupFromSettings = fromSettings
        setupState.setupStep = SetupGuide.STEP_CONNECTION
        page = "setup"
        render()
    }

    internal fun CoPlayActivity.closeSetupGuide(connectNow: Boolean = false) {
        SetupGuide.markSeen(this)
        page = if (setupState.setupFromSettings) "settings" else "home"
        setupState.setupFromSettings = false
        setupState.setupStep = SetupGuide.STEP_CONNECTION
        render()
        if (connectNow) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    internal fun CoPlayActivity.setupGuide(content: LinearLayout) {
        val step = setupState.setupStep.coerceIn(SetupGuide.STEP_CONNECTION, SetupGuide.STEP_DONE)
        content.addView(label(getString(R.string.setup_step_of, step + 1, SetupGuide.STEP_COUNT), 13, ACCENT, true)
            .apply { letterSpacing = .12f })
        val progress = row().apply { setPadding(0, dp(10), 0, dp(20)) }
        repeat(SetupGuide.STEP_COUNT) { index ->
            progress.addView(View(this).apply {
                background = GradientDrawable().apply {
                    setColor(if (index <= step) ACCENT else BUTTON); cornerRadius = dp(3).toFloat()
                }
            }, LinearLayout.LayoutParams(0, dp(6), 1f).apply { if (index > 0) marginStart = dp(8) })
        }
        content.addView(progress)
        when (step) {
            SetupGuide.STEP_CONNECTION -> setupConnectionStep(content)
            SetupGuide.STEP_IPHONE -> setupIphoneStep(content)
            SetupGuide.STEP_FEATURES -> setupFeaturesStep(content)
            else -> setupDoneStep(content)
        }
        if (step == SetupGuide.STEP_DONE) return
        val footer = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0) }
        footer.addView(button(getString(R.string.setup_skip), false) { closeSetupGuide() },
            LinearLayout.LayoutParams(0, dp(60), 1f))
        footer.addView(space(16), LinearLayout.LayoutParams(dp(16), 1))
        footer.addView(button(getString(R.string.setup_next), true) {
            setupState.setupStep = step + 1; render()
        },
            LinearLayout.LayoutParams(0, dp(60), 1f))
        content.addView(footer)
    }

    internal fun CoPlayActivity.setupTitle(content: LinearLayout, title: Int, description: String) {
        content.addView(label(getString(title), 34, TEXT, true))
        content.addView(label(description, 17, MUTED).apply { setPadding(0, dp(8), 0, dp(24)) })
    }

    internal fun CoPlayActivity.setupConnectionStep(content: LinearLayout) {
        checkHotspotOnEntry()
        setupTitle(content, R.string.setup_connection_title, getString(R.string.setup_connection_description))
        val card = card()
        wirelessLinkControls(card)
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP) })
    }

    /** "Choose iPhone · <name>" once an iPhone is chosen. Before that there is no name to show, only "Choose iPhone". */
    internal fun CoPlayActivity.chooseIphoneTitle(): String =
        if (CoPlayPreferences.phoneAddress(this) == null) getString(R.string.choose_iphone)
        else "${getString(R.string.choose_iphone_prefix)}${CoPlayPreferences.phoneName(this)}"

    internal fun CoPlayActivity.setupIphoneStep(content: LinearLayout) {
        setupTitle(content, R.string.setup_iphone_title, getString(R.string.keep_bluetooth_and_wi_fi_on_your_iphone_pair_with_the_car))
        val card = card()
        val chosen = CoPlayPreferences.phoneAddress(this) != null
        card.addView(label(if (chosen) CoPlayPreferences.phoneName(this) else getString(R.string.setup_iphone_none), 22,
            if (chosen) READY else TEXT, true))
        card.addView(button(chooseIphoneTitle(), !chosen) {
            choosePhone()
        }, matchButton(16, 60))
        card.addView(button(getString(R.string.review_app_permissions), false) {
            openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, matchButton(12, 60))
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP) })
    }

    internal fun CoPlayActivity.appOpenActionControl(card: LinearLayout) {
        val modes = DefaultConnectionMode.entries
        val labels = modes.map { mode ->
            getString(when (mode) {
                DefaultConnectionMode.HOME -> R.string.connection_open_home
                DefaultConnectionMode.LAST_USED -> R.string.default_connection_last_used
                DefaultConnectionMode.WIRELESS -> R.string.default_connection_wireless
                DefaultConnectionMode.USB -> R.string.default_connection_usb
            })
        }
        choice(card, getString(R.string.default_connection_mode), labels,
            modes.indexOf(CoPlayPreferences.defaultConnectionMode(this)), reconnects = false) { index ->
            CoPlayPreferences.saveDefaultConnectionMode(this, modes[index])
        }
    }

    /** The optional features, with how well each one is proven on this head unit. */
    internal fun CoPlayActivity.setupFeaturesStep(content: LinearLayout) {
        setupTitle(content, R.string.setup_features_title, getString(R.string.setup_features_description))
        val card = card()
        SetupGuide.features().forEach { entry ->
            val before = card.childCount
            when (entry.feature) {
                SetupGuide.Feature.AUTO_CONNECT -> appOpenActionControl(card)
                SetupGuide.Feature.LOCATION -> toggle(card, getString(R.string.report_location_to_iphone),
                    getString(R.string.sends_precise_android_location_as_carplay_gps_data_when_th),
                    AirPlayPersistence.loadLocationReportingEnabled(this), save = ::onLocationReportingChanged)
            }
            if (card.childCount > before) card.addView(setupBadges(entry))
        }
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP) })
    }

    internal fun CoPlayActivity.setupBadges(entry: SetupGuide.Entry): LinearLayout = row().apply {
        setPadding(0, dp(2), 0, dp(14))
        fun badge(text: String, color: Int) = label(text, 12, color, true).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = dp(10).toFloat(); setStroke(dp(1), color)
            }
            setPadding(dp(10), dp(3), dp(10), dp(3))
        }
        val tested = entry.status == SetupGuide.Status.TESTED
        addView(badge(getString(if (tested) R.string.setup_badge_tested else R.string.setup_badge_experimental),
            if (tested) READY else WARNING), LinearLayout.LayoutParams(-2, -2))
    }

    internal fun CoPlayActivity.setupDoneStep(content: LinearLayout) {
        setupTitle(content, R.string.setup_done_title, getString(R.string.setup_done_description))
        val card = card()
        card.addView(button(getString(R.string.connect_phone), true) { closeSetupGuide(connectNow = true) }, matchButton(0, 60))
        card.addView(button(getString(R.string.settings), false) {
            SetupGuide.markSeen(this)
            setupState.setupFromSettings = false
            setupState.setupStep = SetupGuide.STEP_CONNECTION
            page = "settings"
            render()
        }, matchButton(12, 60))
        card.addView(button(getString(R.string.done), false) { closeSetupGuide() }, matchButton(12, 60))
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP) })
    }

    internal fun CoPlayActivity.connectionSetup(content: LinearLayout) {
        checkHotspotOnEntry()
        content.addView(label(getString(R.string.connection_setup), 34, TEXT, true))
        content.addView(label(getString(R.string.set_up_once_your_details_stay_saved_for_the_next_drive_cha), 17, MUTED).apply { setPadding(0, dp(8), 0, dp(24)) })
        section(content, getString(R.string.s_1_choose_your_connection)) { card -> wirelessLinkControls(card) }
        section(content, getString(R.string.s_2_pair_your_iphone)) { card ->
            card.addView(label(getString(R.string.keep_bluetooth_and_wi_fi_on_your_iphone_pair_with_the_car), 16, MUTED))
            card.addView(button(chooseIphoneTitle(), false) { choosePhone() }, matchButton(12, 60))
            card.addView(button(getString(R.string.review_app_permissions), false) {
                openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }, matchButton(12, 60))
        }
        section(content, getString(R.string.s_3_connect)) { card ->
            card.addView(label(getString(R.string.connection_return_from_car_settings_hint), 16, MUTED))
            card.addView(button(getString(R.string.connect_phone), true) { connect(true) }, matchButton(12, 60))
        }
        section(content, getString(R.string.prefer_a_cable)) { card ->
            card.addView(label(getString(R.string.use_a_usb_data_cable_and_the_car_s_usb_data_port_unlock_yo), 16, MUTED))
            card.addView(button(getString(R.string.connect_with_usb), false) { connect(false) }, matchButton(12, 60))
        }
    }

    internal fun CoPlayActivity.wirelessLinkControls(parent: LinearLayout) {
        val mode = if (pendingCarHotspotSetup) WirelessHotspotMode.MANUAL else AirPlayPersistence.loadWirelessHotspotMode(this)
        val modes = AirPlayPersistence.wirelessHotspotModes
        val titles = listOf(getString(R.string.settings_built_in_car_hotspot_recommended), getString(R.string.wifi_direct), getString(R.string.existing_wifi_title))
        val automotive = page == "settings"
        fun choose(candidate: WirelessHotspotMode) {
            if (candidate == WirelessHotspotMode.MANUAL) {
                invalidateCarHotspotConfig()
                pendingCarHotspotSetup = true
                render()
                if (CarHotspotSettings.enabled(this)) Handler(Looper.getMainLooper()).post { startCarHotspotOnLaunch() }
            } else if (candidate == WirelessHotspotMode.EXISTING_WIFI) {
                askHotspotCredentials(existingWifi = true) { ssid, password, _, interfaceName ->
                    AirPlayPersistence.saveExistingWifiCredentials(this, ssid, password)
                    AirPlayPersistence.saveExistingWifiInterface(this, interfaceName)
                    pendingCarHotspotSetup = false
                    applyWirelessLink(candidate)
                }
            } else {
                pendingCarHotspotSetup = false
                applyWirelessLink(candidate)
            }
        }
        if (automotive) {
            val labels = titles.mapIndexed { index, title -> if (modes[index] == mode) "✓  $title" else title }
            searchIndexSink?.addAll(titles)
            parent.addView(CoPlaySurfaceViews.createSegmentedTrack(
                this, palette, labels, modes.indexOf(mode),
                automotive = true, selectOnClick = false,
            ) { choose(modes[it]) })
        } else {
            val wide = resources.configuration.screenWidthDp >= 850
            val choices = if (wide) row().apply {
                gravity = Gravity.CENTER_VERTICAL
                val pad = dp(CoPlayUiTokens.SEGMENT_TRACK_PAD_DP)
                setPadding(pad, pad, pad, pad)
                background = CoPlaySurfaceViews.surfaceDrawable(
                    this@wirelessLinkControls, palette.track, BORDER, CoPlayUiTokens.SEGMENT_TRACK_RADIUS_DP,
                )
            } else column()
            parent.addView(choices)
            modes.forEachIndexed { index, candidate ->
                val selected = mode == candidate
                val labelText = "${if (selected) "✓  " else ""}${titles[index]}"
                val onClick = { choose(candidate) }
                if (wide) {
                    val segmentHeight = dp(CoPlayUiTokens.SEGMENT_HEIGHT_DP)
                    val btn = CoPlayButton(this).apply {
                        text = labelText
                        textSize = 15f
                        minHeight = segmentHeight
                        minimumHeight = segmentHeight
                        setPadding(dp(12), 0, dp(12), 0)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        isSelected = selected
                        style(
                            if (selected) CoPlayButtonKind.SEGMENT_ACTIVE else CoPlayButtonKind.SEGMENT_IDLE,
                            palette,
                            overlay = false,
                        )
                        searchIndexSink?.add(titles[index])
                        setOnClickListener { onClick() }
                    }
                    choices.addView(btn, LinearLayout.LayoutParams(0, segmentHeight, 1f).apply {
                        if (index > 0) marginStart = dp(4)
                    })
                } else {
                    val option = column()
                    choices.addView(option, LinearLayout.LayoutParams(-1, -2))
                    option.addView(button(labelText, selected, onClick), matchButton(CoPlayActivity.CONTROL_GAP_DP, 56))
                }
            }
        }
        if (mode == WirelessHotspotMode.MANUAL) {
            val detailsMissing = carHotspotDetailsMissing()
            val hotspotHeader = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(14), dp(12))
                background = CoPlaySurfaceViews.surfaceDrawable(this@wirelessLinkControls, palette.surfaceElevated, palette.divider, 12)
                val infoCol = column().apply {
                    addView(if (automotive) settingsLabel(getString(R.string.hotspot_setup), AutomotiveText.ROW_TITLE)
                        else label(getString(R.string.hotspot_setup), 16, TEXT, true))
                    val detail = when {
                        !detailsMissing -> storedSsid()
                        !CarHotspotConfigWrite.supported() -> getString(R.string.settings_car_hotspot_config_unsupported)
                        else -> null
                    }
                    if (detail != null) {
                        val color = if (detailsMissing) palette.automotiveSecondaryText else ACCENT
                        addView((if (automotive) settingsLabel(detail, AutomotiveText.BODY, color)
                        else label(detail, if (detailsMissing) 14 else 15, if (detailsMissing) MUTED else ACCENT, !detailsMissing)).apply {
                            setPadding(0, dp(if (automotive) CoPlayUiTokens.COMPACT_GAP_DP else 2), 0, 0)
                        })
                    }
                }
                addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))
                if (CarHotspotConfigWrite.supported()) {
                    addView(
                        compactActionButton(getString(R.string.settings_car_hotspot_config_title), primary = false) {
                            importCarHotspotConfig()
                        }.apply { isEnabled = !carHotspotConfigBusy },
                        LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(12) },
                    )
                }
            }
            parent.addView(hotspotHeader)
            if (!detailsMissing && !CarHotspotConfigWrite.supported()) {
                parent.addView(label(getString(R.string.settings_car_hotspot_config_unsupported), 14, MUTED))
            }
            carHotspotConfigStatus?.let { parent.addView(label(getString(it), 14, MUTED)) }
            toggle(parent, getString(R.string.auto_car_hotspot_title),
                getString(R.string.settings_auto_hotspot_short), CarHotspotSettings.enabled(this)) { enabled ->
                CarHotspotSettings.setEnabled(this, enabled)
                if (!enabled) startupHotspotCancelled = true
                else if (!CarHotspotTethering.permitted(this)) {
                    hotspotStartupResult = CarHotspotTethering.Result.PERMISSION_REQUIRED
                    openWriteSettingsAccess()
                } else Handler(Looper.getMainLooper()).post { startCarHotspotOnLaunch() }
            }
            val phaseText = if (hotspotStartupRunning) when (hotspotStartupPhase) {
                CarHotspotSetup.Phase.CHECKING -> R.string.settings_hotspot_checking
                CarHotspotSetup.Phase.STARTING -> R.string.settings_hotspot_starting
                CarHotspotSetup.Phase.WAITING_FOR_NETWORK -> R.string.settings_hotspot_waiting_network
                else -> null
            } else null
            phaseText?.let { parent.addView(label(getString(it), 15, MUTED)) }
            if (detailsMissing) parent.addView(button(getString(R.string.save_hotspot_details_and_use_this_mode), false) {
                askHotspotCredentials { ssid, password, security, interfaceName ->
                    saveHotspotCredentials(ssid, password, security, interfaceName)
                    pendingCarHotspotSetup = false
                    applyWirelessLink(WirelessHotspotMode.MANUAL)
                }
            }, matchButton(CoPlayActivity.CONTROL_GAP_DP, CoPlayActivity.CONTROL_HEIGHT_DP))
            settingsDetails(parent, R.string.settings_hotspot_more,
                hotspotDetailsExpanded || settingsState.settingsSearchQuery.isNotBlank(), { hotspotDetailsExpanded = it }) { more ->
                // Android 9 only: there the car settings app turns its Wi-Fi client on, which stops the hotspot.
                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P && CarHotspotSettings.enabled(this)) {
                    toggle(more, getString(R.string.settings_keep_car_wifi_off_title),
                        getString(R.string.settings_keep_car_wifi_off_description), CarWifiClientGuard.keepOff(this)) { keepOff ->
                        CarWifiClientGuard.setKeepOff(this, keepOff)
                        if (!keepOff) {
                            val inUse = CarPlayBackgroundSession.hasSession() || hotspotStartupRunning
                            when (CarWifiClientGuard.restore(this, inUse)) {
                                CarWifiClientGuard.Restore.NOW -> toast(getString(R.string.settings_keep_car_wifi_off_restored))
                                CarWifiClientGuard.Restore.NEXT_START -> toast(getString(R.string.settings_keep_car_wifi_off_restored_later))
                                CarWifiClientGuard.Restore.FAILED -> toast(getString(R.string.settings_keep_car_wifi_off_restore_failed))
                                CarWifiClientGuard.Restore.NOT_NEEDED -> Unit
                            }
                        }
                    }
                }
                val manual = manualHotspotControls ?: ManualHotspotControls(this,
                    connectionBusy = { CarPlayBackgroundSession.hasSession() || projectionRequested || hotspotStartupRunning || carHotspotConfigBusy },
                    openSettings = ::openCarWifiSettings, requestPermission = ::openWriteSettingsAccess,
                    labelFactory = { label(it, 15, MUTED) },
                    buttonFactory = { title, click -> button(title, false, click) })
                    .also { manualHotspotControls = it }
                more.addView(manual.build())
                if (CarHotspotConfigWrite.supported()) more.addView(button(getString(R.string.settings_hotspot_modify), false) {
                    importCarHotspotConfig(edit = true)
                }.apply { isEnabled = !carHotspotConfigBusy }, matchButton(CoPlayActivity.CONTROL_GAP_DP, CoPlayActivity.CONTROL_HEIGHT_DP))
                if (!detailsMissing) more.addView(button("${getString(R.string.edit_saved_hotspot_prefix)}${storedSsid()}", false) {
                    askHotspotCredentials { ssid, password, security, interfaceName ->
                        saveHotspotCredentials(ssid, password, security, interfaceName)
                        pendingCarHotspotSetup = false
                        applyWirelessLink(WirelessHotspotMode.MANUAL)
                    }
                }, matchButton(CoPlayActivity.CONTROL_GAP_DP, CoPlayActivity.CONTROL_HEIGHT_DP))
            }
        } else if (mode == WirelessHotspotMode.EXISTING_WIFI) {
            parent.addView(label(getString(R.string.existing_wifi_instructions), 16, MUTED))
            parent.addView(button(getString(R.string.open_car_wi_fi_settings), false) { openCarClientWifiSettings() }, matchButton(12, 60))
            parent.addView(button(getString(R.string.existing_wifi_details), false) {
                askHotspotCredentials(existingWifi = true) { ssid, password, _, interfaceName ->
                    AirPlayPersistence.saveExistingWifiCredentials(this, ssid, password)
                    AirPlayPersistence.saveExistingWifiInterface(this, interfaceName)
                    toast(getString(R.string.saved_for_your_next_connection))
                }
            }, matchButton(12, 60))
        } else {
            parent.addView(label(getString(R.string.turn_the_car_s_wi_fi_switch_on_allow_location_nearby_devic), 16, MUTED))
            wifiDirectChannelControl(parent)
            // #755: the pause also stops the car joining a known network, such as the phone's hotspot, by itself.
            toggle(parent, getString(R.string.settings_wifi_direct_scan_pause),
                getString(R.string.settings_wifi_direct_scan_pause_description),
                AirPlayPersistence.loadWifiDirectScanPause(this)) {
                AirPlayPersistence.saveWifiDirectScanPause(this, it)
                markReconnectNeeded()
            }
            parent.addView(button(getString(R.string.open_car_wi_fi_settings), false) { openCarClientWifiSettings() }, matchButton(12, 60))
        }
    }

    internal fun CoPlayActivity.wifiDirectChannelLabel(channel: Int): String = if (channel == WifiP2pChannels.AUTO) {
        getString(R.string.auto)
    } else if (channel == WifiP2pChannels.AUTO_5_GHZ || channel == WifiP2pChannels.AUTO_2_4_GHZ) {
        getString(R.string.settings_wifi_direct_auto_band,
            getString(if (channel == WifiP2pChannels.AUTO_5_GHZ) R.string.s_5_ghz else R.string.s_2_4_ghz))
    } else {
        getString(R.string.wifi_direct_channel_choice, channel,
            getString(if (channel < 36) R.string.s_2_4_ghz else R.string.s_5_ghz))
    }

    internal fun CoPlayActivity.wifiDirectChannelControl(parent: LinearLayout) {
        val summary: (Int) -> String = {
            getString(R.string.wifi_direct_channel_summary, wifiDirectChannelLabel(it))
        }
        val control = button(summary(AirPlayPersistence.loadWifiP2pPreferredChannel(this)), false) {}
        control.setOnClickListener {
            val choices = listOf(WifiP2pChannels.AUTO) + WifiP2pChannels.bandChoices + WifiP2pChannels.channels
            val current = AirPlayPersistence.loadWifiP2pPreferredChannel(this)
            var selection = current
            appDialogBuilder().setTitle(R.string.wifi_direct_channel_title)
                .setSingleChoiceItems(choices.map(::wifiDirectChannelLabel).toTypedArray(),
                    choices.indexOf(current)) { _, which -> selection = choices[which] }
                .setPositiveButton(R.string.save) { _, _ ->
                    if (selection != current) {
                        AirPlayPersistence.saveWifiP2pPreferredChannel(this, selection)
                        control.text = summary(selection)
                        toast(getString(R.string.saved_for_your_next_connection))
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        parent.addView(control, matchButton(12, 60))
        parent.addView(label(getString(R.string.wifi_direct_channel_description), 15, MUTED).apply {
            setPadding(0, dp(6), 0, dp(6))
        })
        parent.addView(label(getString(R.string.settings_wifi_direct_band_note), 15, MUTED).apply {
            setPadding(0, 0, 0, dp(12))
        })
    }

    internal fun CoPlayActivity.mediaChannelControl(parent: LinearLayout) {
        val summary: (Int) -> String = {
            getString(R.string.contrib_audio_home_choice_summary, getString(R.string.contrib_audio_home_media_channel_label), CoPlayFormatters.channelLabel(it))
        }
        val control = button(summary(AirPlayPersistence.loadMediaAudioChannel(this)), false) {}
        control.setOnClickListener {
            val current = AirPlayPersistence.loadMediaAudioChannel(this)
            showChannelDialog(
                title = getString(R.string.contrib_audio_home_media_channel_label),
                current = current,
                onApply = { value -> applyMediaChannel(value, current, control, summary) },
            )
        }
        parent.addView(control, matchButton(12, 60))
    }

    internal fun CoPlayActivity.navigationChannelControl(parent: LinearLayout) {
        val summary: (Int) -> String = {
            getString(R.string.contrib_audio_home_choice_summary, getString(R.string.contrib_audio_home_nav_channel_label), CoPlayFormatters.channelLabel(it))
        }
        val control = button(summary(AirPlayPersistence.loadNavigationAudioChannel(this)), false) {}
        control.setOnClickListener {
            val current = AirPlayPersistence.loadNavigationAudioChannel(this)
            showChannelDialog(
                title = getString(R.string.contrib_audio_home_nav_channel_label),
                current = current,
                onApply = { value -> applyNavigationChannel(value, current, control, summary) },
            )
        }
        parent.addView(control, matchButton(10, 60))
        parent.addView(label(getString(R.string.contrib_audio_home_nav_channel_note), 14, MUTED).apply {
            setPadding(0, dp(8), 0, dp(18))
        })
    }

    internal fun CoPlayActivity.showChannelDialog(title: String, current: Int, onApply: (Int) -> Unit) {
        val channels = AirPlayPersistence.AUDIO_CHANNELS
        val labels = channels.map(Int::toString).toTypedArray()
        var selection = current.coerceIn(channels.first, channels.last)
        appDialogBuilder().setTitle(title)
            .setSingleChoiceItems(labels, selection) { _, which -> selection = which }
            .setPositiveButton(R.string.save) { _, _ ->
                onApply(selection)
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    internal fun CoPlayActivity.applyMediaChannel(value: Int, previous: Int, control: Button, summary: (Int) -> String) {
        if (value == previous) return
        AirPlayPersistence.saveMediaAudioChannel(this, value)
        control.text = summary(value)
        markReconnectNeeded()
    }

    internal fun CoPlayActivity.applyNavigationChannel(value: Int, previous: Int, control: Button, summary: (Int) -> String) {
        if (value == previous) return
        AirPlayPersistence.saveNavigationAudioChannel(this, value)
        control.text = summary(value)
        markReconnectNeeded()
    }


    internal fun CoPlayActivity.storedSsid() = AirPlayPersistence.loadManualHotspotSsid(this)
    internal fun CoPlayActivity.storedInterface() = AirPlayPersistence.loadManualHotspotInterface(this)
    internal fun CoPlayActivity.storedPassword() = AirPlayPersistence.loadManualHotspotPassphrase(this)
    internal fun CoPlayActivity.hotspotError(ssid: String, password: String) =
        run.jianyun.coplay.orchestration.ManualHotspotValidation.error(ssid, password)?.let { getString(it.messageResource()) }

    /** True until a usable car hotspot name and password are saved, as on a first run. */
    internal fun CoPlayActivity.carHotspotDetailsMissing() = pendingCarHotspotSetup || hotspotError(storedSsid(), storedPassword()) != null

    internal fun CoPlayActivity.saveHotspotCredentials(
        ssid: String,
        password: String,
        security: ManualHotspotSecurity,
        interfaceName: String,
    ) {
        AirPlayPersistence.saveManualHotspotSsid(this, ssid)
        AirPlayPersistence.saveManualHotspotPassphrase(this, password)
        AirPlayPersistence.saveManualHotspotSecurity(this, security)
        AirPlayPersistence.saveManualHotspotBand(this, run.jianyun.coplay.orchestration.ManualHotspotBand.AUTO)
        AirPlayPersistence.saveManualHotspotChannel(this, 0)
        AirPlayPersistence.saveManualHotspotInterface(this, interfaceName)
        markReconnectNeeded()
    }

    internal fun CoPlayActivity.askHotspotCredentials(
        existingWifi: Boolean = false,
        carCredentials: CarHotspotSavedCredentials? = null,
        done: (String, String, ManualHotspotSecurity, String) -> Unit,
    ) {
        val dialogContext = appDialogContext()
        val fields = column().apply { setPadding(dp(24), dp(12), dp(24), dp(12)) }
        fields.addView(label(getString(when {
            existingWifi -> R.string.existing_wifi_instructions
            carCredentials != null -> R.string.settings_hotspot_modify_description
            else -> R.string.settings_hotspot_manual_description
        }), 16, MUTED))
        val ssid = EditText(dialogContext).apply {
            hint = getString(if (existingWifi) R.string.existing_wifi_ssid else R.string.hotspot_name)
            setText(carCredentials?.ssid ?: if (existingWifi) AirPlayPersistence.loadExistingWifiSsid(this@askHotspotCredentials) else storedSsid())
            setSingleLine()
        }
        val password = EditText(dialogContext).apply {
            hint = getString(if (existingWifi) R.string.existing_wifi_password else R.string.hotspot_password)
            setText(carCredentials?.passphrase ?: if (existingWifi) AirPlayPersistence.loadExistingWifiPassphrase(this@askHotspotCredentials) else storedPassword())
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        ssid.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NEXT or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        password.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        fun hideKeyboard() {
            val token = password.windowToken ?: ssid.windowToken
            (this.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(token, 0)
            ssid.clearFocus(); password.clearFocus()
        }
        ssid.setOnEditorActionListener { _, action, _ ->
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) { password.requestFocus(); true } else false
        }
        password.setOnEditorActionListener { _, action, _ ->
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { hideKeyboard(); true } else false
        }
        val nameWarning = label(getString(R.string.settings_hotspot_name_non_english), 14, WARNING)
        fun updateNameWarning() {
            nameWarning.visibility = if (!existingWifi &&
                run.jianyun.coplay.orchestration.ManualHotspotValidation.nameMayNotReachIphone(ssid.text.toString())
            ) View.VISIBLE else View.GONE
        }
        updateNameWarning()
        ssid.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = updateNameWarning()
        })
        fields.addView(ssid); fields.addView(nameWarning); fields.addView(password)
        // Some head units keep the station LAN or their hotspot on an interface Android never
        // reports as Wi-Fi, for example the eth0.3 VLAN on a QUALCOMM CS11 unit or a USB NIC on
        // eth1 (#573 family). The override is optional: an empty value keeps the automatic choice.
        val interfaceHint = if (existingWifi) R.string.settings_existing_wifi_interface else R.string.settings_hotspot_interface
        val interfaceDescription = if (existingWifi) {
            R.string.settings_existing_wifi_interface_description
        } else {
            R.string.settings_hotspot_interface_description
        }
        val hotspotInterface = EditText(dialogContext).apply {
            hint = getString(interfaceHint)
            setText(if (existingWifi) {
                AirPlayPersistence.loadExistingWifiInterface(this@askHotspotCredentials)
            } else {
                storedInterface()
            })
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        if (carCredentials == null) {
            fields.addView(hotspotInterface)
            fields.addView(label(getString(interfaceDescription), 14, MUTED))
        }
        fields.addView(CheckBox(dialogContext).apply {
            text = getString(R.string.show_password)
            setOnCheckedChangeListener { _, checked ->
                password.transformationMethod = if (checked) null else android.text.method.PasswordTransformationMethod.getInstance()
                password.setSelection(password.text.length)
            }
        })
        val securityModes = listOf(ManualHotspotSecurity.WPA2, ManualHotspotSecurity.WPA3_TRANSITION, ManualHotspotSecurity.WPA3)
        val securityTitles = listOf(getString(R.string.wpa2), getString(R.string.wpa3_transition), getString(R.string.wpa3))
        var protectedSecurity = (carCredentials?.security ?: AirPlayPersistence.loadManualHotspotSecurity(this))
            .takeIf { it in securityModes } ?: ManualHotspotSecurity.WPA2
        if (!existingWifi && carCredentials == null) {
            lateinit var securityControl: Button
            fun updateSecurityControl() {
                val hasPassword = password.text.isNotEmpty()
                val title = if (hasPassword) securityTitles[securityModes.indexOf(protectedSecurity)] else getString(R.string.open)
                securityControl.text = "${getString(R.string.security)} · $title"
                securityControl.isEnabled = hasPassword
            }
            securityControl = button("", false) {
                var pendingSecurity = protectedSecurity
                appDialogBuilder().setTitle(getString(R.string.security))
                    .setSingleChoiceItems(securityTitles.toTypedArray(), securityModes.indexOf(protectedSecurity)) { _, index ->
                        pendingSecurity = securityModes[index]
                    }
                    .setPositiveButton(getString(R.string.save)) { _, _ ->
                        protectedSecurity = pendingSecurity
                        updateSecurityControl()
                    }.setNegativeButton(getString(R.string.cancel), null).show()
            }
            updateSecurityControl()
            password.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) = updateSecurityControl()
            })
            fields.addView(securityControl, matchButton(12, 60))
            fields.addView(label(getString(R.string.saved_for_your_next_connection), 15, MUTED))
        }
        val error = label("", 14, WARNING)
        error.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        fields.addView(error)
        val dialog = appDialogBuilder().setTitle(getString(when {
            existingWifi -> R.string.existing_wifi_details
            carCredentials != null -> R.string.settings_hotspot_modify
            else -> R.string.car_hotspot_details
        }))
            .setView(ScrollView(dialogContext).apply { addView(fields) })
            .setPositiveButton(getString(if (carCredentials != null) R.string.settings_hotspot_save_to_car else R.string.save_details), null)
            .setNegativeButton(getString(R.string.cancel)) { _, _ -> hideKeyboard() }
            .setNeutralButton(getString(R.string.hide_keyboard), null).create()
        dialog.setOnShowListener {
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener { hideKeyboard() }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = if (existingWifi) ssid.text.toString() else ssid.text.toString().trim()
                val secret = password.text.toString()
                val problem = if (carCredentials?.security == ManualHotspotSecurity.WPA2 && secret.isEmpty())
                    getString(R.string.settings_car_hotspot_config_open) else hotspotError(name, secret)
                if (problem != null) error.text = problem
                else {
                    val security = if (secret.isEmpty()) ManualHotspotSecurity.OPEN else protectedSecurity
                    val interfaceName = hotspotInterface?.text?.toString()?.trim().orEmpty()
                    hideKeyboard(); dialog.dismiss(); done(name, secret, security, interfaceName)
                }
            }
        }
        dialog.show()
    }
