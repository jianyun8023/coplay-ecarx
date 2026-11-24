// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.Manifest
import android.app.ActivityManager
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.*
import android.net.VpnService
import android.os.*
import android.provider.Settings
import android.util.TypedValue
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.graphics.Insets
import androidx.core.view.*
import run.jianyun.coplay.airplay.*
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.hud.*
import run.jianyun.coplay.location.AndroidCarPlayLocationProvider
import run.jianyun.coplay.media.*
import run.jianyun.coplay.network.*
import run.jianyun.coplay.orchestration.*
import run.jianyun.coplay.transport.*
import run.jianyun.coplay.ui.overlay.QuickControlSheet
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

open class CarPlayHostActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val shuttingDown = AtomicBoolean()
    private val teardownExecutor = Executors.newSingleThreadExecutor()
    private val airPlayCommandExecutor = Executors.newSingleThreadExecutor()

    private var darkMode = false
    private var appNight = false
    private var carPlayNightMode = CarPlayNightMode.SYSTEM
    private var lastConfiguration: Configuration? = null
    private var themeSource = ThemeModeDiagnostics.Source.CARPLAY_MODE
    private val themeDiagnostics = ThemeModeDiagnostics()
    private var appearanceResumed = false
    private var initialLanguage: String? = null
    private val powerLog: (String) -> Unit = ::appendLog
    private var receiversRegistered = false
    private var preferencesRegistered = false
    private val nightModeController: CarPlayNightModeController by lazy {
        CarPlayNightModeController(AndroidAmbientLight(this), MainThreadNightModeScheduler(), darkMode, ::nightChanged,
            vehicle = EcarxVehicleDayNight(this, ::appendLog), diagnostic = ::appendLog,
            twilight = EcarxTwilightSensor(this, "Outside light twilight", ::appendLog),
            recentNight = { AirPlayPersistence.loadRecentNight(this, it, System.currentTimeMillis()) },
            rememberNight = { mode, value -> AirPlayPersistence.saveRecentNight(this, mode, value, System.currentTimeMillis()) })
    }
    private val nightSettingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (AirPlayPersistence.isCarPlayNightSettingKey(key)) reloadNightSettings()
    }
    private val pollConfiguration = object : Runnable {
        override fun run() {
            refreshConfiguration(source = ThemeModeDiagnostics.Source.POLL)
            mainHandler.postDelayed(this, 2000)
        }
    }
    private data class NightSettings(val mode: CarPlayNightMode, val threshold: AmbientLightThreshold,
        val delay: Int, val schedule: CarPlayNightSchedule)
    private var lastNightSettings: NightSettings? = null
    private fun reloadNightSettings() {
        carPlayNightMode = AirPlayPersistence.loadCarPlayNightMode(this)
        val chosen = NightSettings(carPlayNightMode, AirPlayPersistence.loadAmbientLightThreshold(this),
            AirPlayPersistence.loadAmbientDelaySeconds(this), AirPlayPersistence.loadCarPlayNightSchedule(this))
        if (chosen == lastNightSettings) return
        lastNightSettings = chosen
        appendLog("Night mode settings applied setting=" + carPlayNightMode.key)
        nightModeController.configure(chosen.mode, nightModeOrNull(resources.configuration.uiMode) ?: darkMode,
            chosen.threshold, chosen.delay, chosen.schedule)
    }
    private fun nightChanged(value: Boolean) {
        darkMode = value
        if (appearanceResumed) AppAppearanceRuntime.publishHost(this, value)
        refreshAppearance()
        appendLog("CarPlay switched to " + (if (value) "night" else "day") + " mode setting=" + carPlayNightMode.key +
            " reason=" + nightModeController.reason)
        sendNight(themeSource)
    }
    private fun sendNight(source: ThemeModeDiagnostics.Source) {
        val session = activeAirPlaySession ?: return
        val value = darkMode
        val mode = if (value) "dark" else "light"
        val target = sessionLog
        if (airPlayCommandExecutor.isShutdown) return
        airPlayCommandExecutor.execute {
            val result = runCatching { session.setNightMode(value) }
            target?.append("THEME_DIAGNOSTIC send source=" + source.label + " applied=" + mode + " commandWritten=" +
                result.getOrDefault(false) + (result.exceptionOrNull()?.let { " failureClass=" + it.javaClass.simpleName } ?: ""))
        }
    }
    private fun refreshAppearance() {
        val next = resolveAppNightNow(darkMode)
        if (next == appNight) return
        appNight = next
        picturePanel?.applyPalette(CoPlayPalette.of(next))
        val previous = connectionPanel ?: return
        val parent = previous.parent as? ViewGroup ?: return
        val index = parent.indexOfChild(previous)
        val stage = stageStatusView?.text
        val instruction = connectionInstructionsView?.text
        val instructionVisible = connectionInstructionsView?.visibility
        val help = connectionHelpView?.text
        val helpVisible = connectionHelpView?.visibility
        val wifi = wifiRecoveryButton?.visibility
        val retry = startupRetryButton?.visibility
        parent.removeViewAt(index)
        val updated = buildWaitingPanel()
        connectionPanel = updated
        updated.visibility = previous.visibility
        parent.addView(updated, index, previous.layoutParams)
        if (!stage.isNullOrEmpty()) stageStatusView?.text = stage
        connectionInstructionsView?.apply {
            if (instruction != null) text = instruction
            if (instructionVisible != null) visibility = instructionVisible
        }
        if (!help.isNullOrEmpty()) connectionHelpView?.text = help
        helpVisible?.let { connectionHelpView?.visibility = it }
        wifi?.let { wifiRecoveryButton?.visibility = it }
        retry?.let { startupRetryButton?.visibility = it }
        if (menuOpen) replaceSheet()
        safeArea.applyPalette()
    }
    private fun recordTheme(source: ThemeModeDiagnostics.Source) {
        themeDiagnostics.observe(source, lastConfiguration?.uiMode ?: resources.configuration.uiMode, darkMode,
            activeAirPlaySession != null, SystemClock.elapsedRealtime())?.let(::appendLog)
    }
    private fun refreshConfiguration(newConfig: Configuration = resources.configuration, source: ThemeModeDiagnostics.Source) {
        val before = lastConfiguration?.uiMode
        lastConfiguration = Configuration(newConfig)
        if (before != newConfig.uiMode) nightModeOrNull(newConfig.uiMode)?.let {
            themeSource = source
            nightModeController.systemChanged(it)
            themeSource = ThemeModeDiagnostics.Source.CARPLAY_MODE
        }
        recordTheme(source)
    }
    private var sessionLog: SessionLogFile? = null
    private var diagnosticLimiter = SessionLogRepeatLimiter(SystemClock::elapsedRealtime)
    private fun logTo(file: SessionLogFile?, limiter: SessionLogRepeatLimiter, line: String) {
        if (file == null) return
        val lines = if (debugLogs) listOf(line) else limiter.filter(line)
        for (message in lines) file.append(SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date()) + "  " + message)
    }
    private fun appendLog(line: String) = logTo(sessionLog, diagnosticLimiter, line)
    private fun initializeSessionLog() {
        val now = System.currentTimeMillis()
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val version = packageInfo.versionName.orEmpty()
        val revision = Regex("[0-9a-f]{7,40}").find(version)?.value ?: "unknown"
        val boot = runCatching { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
        sessionLog = SessionLogFile(File(filesDir, "logs/coplay.log")).also {
            it.reset("CoPlay log started " + Date(now) + " pid=" + android.os.Process.myPid() + " version=" + version +
                " buildNumber=" + packageInfo.versionCode + " revision=" + revision + " bootCount=" + boot +
                " logId=" + now + " process64Bit=" + android.os.Process.is64Bit())
        }
        diagnosticLimiter = SessionLogRepeatLimiter(SystemClock::elapsedRealtime)
        PermissionDiagnosticSnapshot.log(this, ::appendLog)
    }
    private fun timeline(stage: CarPlayStartupTimeline.Stage) {
        CarPlayStartupTimeline.record(this, stage, wirelessHotspotMode, restartGeneration, System.identityHashCode(this))
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread({ NavigationOutputs.onAppOpened(applicationContext) }, "coplay-navigation-open").start()
        CarPlayScreen.opened(this)
        wirelessHotspotMode = AirPlayPersistence.loadWirelessHotspotMode(this)
        if (AirPlayPersistence.loadWirelessEnabled(this)) timeline(CarPlayStartupTimeline.Stage.HOST_CREATE)
        fun registerSystemReceiver(receiver: BroadcastReceiver, filter: IntentFilter) {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
            else registerReceiver(receiver, filter)
        }
        registerSystemReceiver(bluetoothOnReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        NavigationWidgetUpdater.attach(applicationContext)
        centerMap.attach()
        initialLanguage = AppLocale.preference(this)
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && apple(intent) && shouldTakeOverUsb()) CarPlayBackgroundSession.usbTakeover = true
        registerSystemReceiver(usbConnectionReceiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).also {
            it.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        })
        receiversRegistered = true
        runCatching { CoPlayBootstrap.ensure(this, AirPlayPersistence.loadMfiTarget(this)) }.onFailure {
            OwnScreenStart.start(this, Intent(this, CoPlayActivity::class.java))
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        initializeSessionLog()
        lastConfiguration = Configuration(resources.configuration)
        darkMode = savedInstanceState?.getBoolean("carplay_night_active", nightModeOrNull(resources.configuration.uiMode) ?: false)
            ?: (nightModeOrNull(resources.configuration.uiMode) ?: false)
        appNight = resolveAppNightNow(darkMode)
        loadPersistedSettings()
        directVideoOutput = AirPlayPersistence.loadDirectVideoOutput(this)
        airPlayIdentity = AirPlayPersistence.loadIdentity(this)
        AirPlayPersistence.preferences(this).registerOnSharedPreferenceChangeListener(nightSettingsListener)
        preferencesRegistered = true
        MediaPowerDiagnostics.attach(powerLog)
        MediaPowerDiagnostics.start(applicationContext)
        reloadNightSettings()
        setContentView(buildContentView())
        applyFullscreenMode()
        recordTheme(ThemeModeDiagnostics.Source.CREATE)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    picturePanel != null -> closePicture()
                    safeArea.editorActive -> safeArea.close()
                    menuOpen -> finishSettingsMenu("Back", false)
                    else -> showCoPlayHome()
                }
            }
        })
        registerEcarxSteeringWheel()
        val adopted = adoptBackgroundSession()
        microphonePermissionResolved = granted(Manifest.permission.RECORD_AUDIO)
        if (adopted) updateOverlays() else if (!microphonePermissionResolved) microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        else requestPrerequisites()
    }

    override fun onStart() {
        super.onStart()
        controller?.sampleHostVisibility(true)
        MediaPowerDiagnostics.note("Host started " + MediaPowerDiagnostics.screenState(this))
        backgroundAttempt.foreground()
        if (AirPlayPersistence.loadWirelessEnabled(this)) timeline(CarPlayStartupTimeline.Stage.HOST_START)
        recordTheme(ThemeModeDiagnostics.Source.START)
        mainHandler.removeCallbacks(pollConfiguration)
        mainHandler.post(pollConfiguration)
        centerMap.onHostStarted()
        LauncherBubble.attach(this)
        LauncherBubble.onAppScreenShown()
        if (AirPlayPersistence.loadFpsCounter(this)) fpsOverlay?.start() else fpsOverlay?.stop()
    }
    override fun onResume() {
        super.onResume()
        WheelKeyService.restoreIfNeeded(this)
        appearanceResumed = true
        reloadNightSettings()
        nightModeController.resume(nightModeOrNull(resources.configuration.uiMode) ?: darkMode)
        AppAppearanceRuntime.publishHost(this, darkMode)
        refreshAppearance()
        if (!menuOpen) displayScalePercent = AirPlayPersistence.loadDisplayScalePercent(this)
        if (intent?.getBooleanExtra("picture_controls", false) == true) {
            intent.removeExtra("picture_controls")
            openPicturePanel()
        }
        if (Build.VERSION.SDK_INT < 33 && initialLanguage != null && initialLanguage != AppLocale.preference(this)) {
            recreate()
            return
        }
        if (!menuOpen) {
            loadConnectionSettings()
            advancedMapping = resources.getBoolean(R.bool.config_advanced_audio_channel_mapping) && AirPlayPersistence.loadAdvancedAudioChannelMapping(this)
            gestureFingerCount = AirPlayPersistence.loadSettingsGestureFingers(this)
            hideTopBar = AirPlayPersistence.loadHideTopBar(this)
            hideBottomBar = AirPlayPersistence.loadHideBottomBar(this)
            gestureHint?.text = gestureInstructions()
        }
        scheduleUsbFallback()
        if (!menuOpen && locationReportingEnabled && !granted(Manifest.permission.ACCESS_FINE_LOCATION) && !awaitingLocation) {
            awaitingLocation = true
            locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        if (useWirelessTransport && refusedWireless) {
            val missing = requiredWirelessPermissions().filterNot(::granted)
            refusedWireless = missing.isNotEmpty()
            if (refusedWireless) setConnectionStage(WirelessPermissions.refusalMessage(missing))
        }
        maybeStartCarPlay()
        applyFullscreenMode()
        videoView?.let { v -> v.post { scheduleDisplaySize(v.width, v.height) } }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("carplay_night_active", darkMode)
        super.onSaveInstanceState(outState)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) { refreshConfiguration(source = ThemeModeDiagnostics.Source.WINDOW_FOCUS); applyFullscreenMode() }
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshConfiguration(newConfig, ThemeModeDiagnostics.Source.CALLBACK)
        applyFullscreenMode()
        val maxWidth = (resources.displayMetrics.widthPixels * .78f).toInt()
        stageStatusView?.maxWidth = maxWidth
        connectionHelpView?.maxWidth = maxWidth
        connectionPanel?.requestLayout()
        videoView?.let { v -> v.post { scheduleDisplaySize(v.width, v.height) } }
    }
    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (isInMultiWindowMode) cancelTemporaryBars()
        applyFullscreenMode()
        videoView?.let { v -> v.post { scheduleDisplaySize(v.width, v.height) } }
    }
    override fun onPause() {
        cancelTemporaryBars()
        appearanceResumed = false
        AppAppearanceRuntime.clearHost(this)
        nightModeController.pause()
        super.onPause()
    }
    override fun onStop() {
        controller?.sampleHostVisibility(false)
        MediaPowerDiagnostics.note("Host stopped " + MediaPowerDiagnostics.screenState(this) + " " + CarPlayBackgroundSession.clusterDiagnostics(controller))
        if (AirPlayPersistence.loadWirelessEnabled(this)) timeline(CarPlayStartupTimeline.Stage.HOST_STOP)
        recordTheme(ThemeModeDiagnostics.Source.STOP)
        fpsOverlay?.stop()
        closePicture()
        mainHandler.removeCallbacks(pollConfiguration)
        super.onStop()
        val schedule = !isFinishing && !isChangingConfigurations
        centerMap.onHostStopped(schedule)
        if (schedule) LauncherBubble.scheduleShow()
    }
    override fun onDestroy() {
        CarPlayScreen.destroyed(this)
        if (receiversRegistered) {
            unregisterReceiver(bluetoothOnReceiver)
            unregisterReceiver(usbConnectionReceiver)
        }
        unregisterEcarxSteeringWheel()
        if (!CarPlayBackgroundSession.active) restoreCarBluetooth()
        AppAppearanceRuntime.clearHost(this)
        nightModeController.pause()
        if (preferencesRegistered) AirPlayPersistence.preferences(this).unregisterOnSharedPreferenceChangeListener(nightSettingsListener)
        MediaPowerDiagnostics.detach(powerLog)
        closePicture()
        pictureBinding?.close()
        pictureBinding = null
        discardTouch()
        clearLastPicture()
        clearMask()
        copyThread?.quitSafely()
        videoSurfaceProbe?.let { probe -> videoView?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(probe) }
        fallbackVideoView?.holder?.removeCallback(fallbackSurfaceCallback)
        (videoView as? TextureView)?.surfaceTextureListener = null
        output.clear()
        centerMap.close()
        listOf(restoreBars, menuCheck, sendHeldTouch, pollConfiguration, applySize, noPictureCheck, usbWirelessFallback).forEach(mainHandler::removeCallbacks)
        mainHandler.removeCallbacks(carBluetoothAudioProbe)
        pendingPlay?.let(mainHandler::removeCallbacks)
        delayedSiri?.let(mainHandler::removeCallbacks)
        videoView = null
        fallbackVideoView = null
        diagnosticLimiter.flush()?.let(::appendLog)
        appendLog("Activity destroyed")
        sessionLog?.close()
        super.onDestroy()
    }

    private lateinit var airPlayIdentity: AirPlayIdentity
    private var wirelessEnabled = false
    private val useWirelessTransport: Boolean get() = wirelessEnabled && !CarPlayBackgroundSession.usbTakeover
    private var mfiTarget = MfiTarget.LOCAL
    private var wirelessHotspotMode = WirelessHotspotMode.WIFI_P2P
    private var manualHotspotSsid = ""
    private var manualHotspotPassphrase = ""
    private var manualHotspotBand = ManualHotspotBand.AUTO
    private var manualHotspotChannel = 0
    private var manualHotspotSecurity = ManualHotspotSecurity.WPA2
    private var manualHotspotInterface = ""
    private var existingWifiSsid = ""
    private var existingWifiPassphrase = ""
    private var existingWifiInterface = ""
    private var locationReportingEnabled = false
    private var displayScalePercent = 100
    private var fps = AirPlayDisplaySettings.DEFAULT_FPS
    private var hevcEnabled = false
    private var directVideoOutput = false
    private var hideBottomBar = false
    private var hideTopBar = false
    private var blackCornerRadiusDp = 0
    private var advancedMapping = false
    private var debugLogs = false
    private var negotiatedAreas: CarPlayViewAreas? = null
    private var displayAttempt: String? = null

    private fun loadManualSettings() = with(AirPlayPersistence) {
        manualHotspotSsid = loadManualHotspotSsid(this@CarPlayHostActivity)
        manualHotspotPassphrase = loadManualHotspotPassphrase(this@CarPlayHostActivity)
        manualHotspotBand = loadManualHotspotBand(this@CarPlayHostActivity)
        manualHotspotChannel = loadManualHotspotChannel(this@CarPlayHostActivity)
        manualHotspotSecurity = loadManualHotspotSecurity(this@CarPlayHostActivity)
        manualHotspotInterface = loadManualHotspotInterface(this@CarPlayHostActivity)
    }
    private fun loadConnectionSettings() {
        wirelessEnabled = AirPlayPersistence.loadWirelessEnabled(this)
        mfiTarget = AirPlayPersistence.loadMfiTarget(this)
        wirelessHotspotMode = AirPlayPersistence.loadWirelessHotspotMode(this)
        locationReportingEnabled = AirPlayPersistence.loadLocationReportingEnabled(this)
        existingWifiSsid = AirPlayPersistence.loadExistingWifiSsid(this)
        existingWifiPassphrase = AirPlayPersistence.loadExistingWifiPassphrase(this)
        existingWifiInterface = AirPlayPersistence.loadExistingWifiInterface(this)
        loadManualSettings()
    }
    private fun loadPersistedSettings() {
        loadConnectionSettings()
        val p = AirPlayPersistence
        displayScalePercent = p.loadDisplayScalePercent(this)
        fps = p.loadFps(this)
        hevcEnabled = p.loadHevcEnabled(this)
        hideTopBar = p.loadHideTopBar(this)
        hideBottomBar = p.loadHideBottomBar(this)
        blackCornerRadiusDp = p.loadBlackCornerRadiusDp(this)
        blackCornerOverlay?.radiusDp = if (blackCornerRadiusDp == CarPlayBlackCornerOverlay.IPHONE_MASK) 24 else blackCornerRadiusDp
        if (blackCornerRadiusDp != CarPlayBlackCornerOverlay.IPHONE_MASK) clearMask()
        safeArea.drawOutside = p.loadSafeAreaDrawOutside(this)
        safeArea.mainDisplayDisableSafeArea = p.loadMainDisplayDisableSafeArea(this)
        gestureFingerCount = p.loadSettingsGestureFingers(this)
        carPlayNightMode = p.loadCarPlayNightMode(this)
        advancedMapping = resources.getBoolean(R.bool.config_advanced_audio_channel_mapping) && p.loadAdvancedAudioChannelMapping(this)
        debugLogs = p.loadDebugLogsEnabled(this)
    }

    private fun createRuntimeConfig(): CarPlayRuntimeConfig {
        val p = AirPlayPersistence
        val deviceId = CoPlayBootstrap.deviceId(airPlayIdentity)
        val id = deviceId.replace(":", "")
        return CarPlayRuntimeConfig(
            mfiTarget = mfiTarget,
            ch341Devices = if (mfiTarget == MfiTarget.USB_CH341) listOf(UsbDeviceId(0x1a86, 0x5512)) else emptyList(),
            linuxI2cPath = p.loadMfiI2cPath(this).trim().takeIf { mfiTarget == MfiTarget.I2C },
            remoteMfiServer = p.loadRemoteMfiServer(this).trim().ifEmpty { null },
            remoteMfiToken = p.loadRemoteMfiToken(this).ifEmpty { null },
            hostMac = deviceId.split(':').map { it.toInt(16).toByte() }.toByteArray(),
            identification = Iap2IdentificationConfig("Lynk&Co", p.loadModel(this).trim(), p.loadManufacturer(this).trim(), "COPLAY-" + id,
                "0.1.0", "1.0", 3, locationInformationEnabled = locationReportingEnabled,
                chargingConnectors = EvChargingConnectors.GB_T,
                vehicleSpeedEnabled = locationReportingEnabled && EcarxVehicleSpeedSource.supported(this)),
            label = "Lynk&Co", hostName = "lynkco-" + id.lowercase(Locale.ROOT),
            transport = if (useWirelessTransport) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED,
            wirelessHotspotMode = wirelessHotspotMode,
            manualHotspotSsid = manualHotspotSsid, manualHotspotPassphrase = manualHotspotPassphrase,
            manualHotspotBand = manualHotspotBand, manualHotspotChannel = manualHotspotChannel,
            manualHotspotSecurity = manualHotspotSecurity, manualHotspotInterface = manualHotspotInterface.trim().ifEmpty { null },
            wirelessBluetoothDeviceAddress = CoPlayPreferences.phoneAddress(this), locationReportingEnabled = locationReportingEnabled,
            wifiP2pPreferredChannel = p.loadWifiP2pPreferredChannel(this), existingWifiSsid = existingWifiSsid,
            existingWifiPassphrase = existingWifiPassphrase, existingWifiInterface = existingWifiInterface.trim().ifEmpty { null },
        )
    }

    private fun createAirPlayConfig(size: DisplaySize): AirPlayConfig {
        val p = AirPlayPersistence
        val w = (size.width and -2).coerceAtLeast(2)
        val h = (size.height and -2).coerceAtLeast(2)
        val mm = AirPlayDisplaySettings.resolvePhysicalSizeMm(w, h, p.loadWidthPhysicalMm(this))
        val base = AirPlayDisplayConfig(w, h, mm.widthMm, mm.heightMm, fps,
            if (AndroidTvInputMode.shouldUseKnobAsPrimaryInput(this)) 3 else 1)
        val hevc = HevcSupport.usable(hevcEnabled, HevcSupport.decoders())
        val requested = displayScalePercent
        val candidate = CarPlayDisplayScale.applyPercent(base, requested)
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        var decoderDetails = "not queried"
        val reason = when {
            candidate.widthPixels <= w && candidate.heightPixels <= h -> null
            maxOf(candidate.widthPixels, candidate.heightPixels) > 3840 || minOf(candidate.widthPixels, candidate.heightPixels) > 2160 -> "4k_limit"
            else -> runCatching {
                val codec = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                    !it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, true) }
                } ?: return@runCatching "decoder_unavailable"
                val hardware = if (Build.VERSION.SDK_INT >= 29) codec.isHardwareAccelerated
                    else !codec.name.startsWith("OMX.google.") && !codec.name.startsWith("c2.android.")
                val video = codec.getCapabilitiesForType(mime).videoCapabilities
                decoderDetails = "codec=" + codec.name + " hardware=" + hardware + " alignment=" +
                    video?.widthAlignment + "x" + video?.heightAlignment
                when {
                    !hardware -> "software_decoder"
                    video?.areSizeAndRateSupported(candidate.widthPixels,
                        candidate.heightPixels, candidate.fps.toDouble()) != true -> "size_rate_unsupported"
                    else -> null
                }
            }.getOrElse { "decoder_query_failed" }
        }
        val canvas = if (reason == null) candidate else {
            displayScalePercent = 100
            p.saveDisplayScalePercent(this, 100)
            Toast.makeText(this, R.string.resolution_canvas_unsupported, Toast.LENGTH_LONG).show()
            base
        }
        displayAttempt = DisplayDiagnosticSnapshot.begin(this, "Display request resolution=" + requested + "% window=" +
            size.width + "x" + size.height + " candidate=" + candidate.widthPixels + "x" + candidate.heightPixels + " fps=" + candidate.fps,
            "Decoder " + mime + " " + decoderDetails + " capability=" + (reason ?: "supported"),
            "Display effective resolution=" + displayScalePercent + "% canvas=" + canvas.widthPixels + "x" + canvas.heightPixels +
                " physicalMm=" + canvas.widthPhysicalMm + "x" + canvas.heightPhysicalMm + " fps=" + canvas.fps)
        val masks = blackCornerRadiusDp == CarPlayBlackCornerOverlay.IPHONE_MASK
        val skipSafe = masks || safeArea.mainDisplayDisableSafeArea
        negotiatedAreas = CarPlayViewAreas.build(canvas.widthPixels, canvas.heightPixels, CarPlayDock.load(this))
        val main = canvas.copy(
            safeArea = if (skipSafe) null else AirPlaySafeArea.toInsets(p.loadSafeAreaRect(this, size.width, size.height),
                size.width, size.height, canvas.widthPixels, canvas.heightPixels),
            safeAreaDrawOutside = !masks && safeArea.drawOutside, mainDisplayCornerMasks = true.takeIf { skipSafe },
            useIphoneCornerMask = masks, mainDisplayDisableSafeArea = skipSafe,
            viewAreas = negotiatedAreas?.areas, initialViewArea = negotiatedAreas?.current ?: 0,
        )
        val content = p.loadClusterContent(this)
        val cluster = when {
            EcarxCapabilities.detect(this).identified -> {
                MapMirrors.streamAspect = MapMirrors.PHYSICAL_STREAM_ASPECT
                val rect = p.loadClusterSafeAreaRect(this)
                CarPlayClusterDisplay.config(1920, 720, 100, content = content).copy(safeArea = rect?.let {
                    AirPlaySafeArea.toInsets(it, 1920, 720, 1920, 720)
                } ?: CarPlayClusterDisplay.ECARX_SAFE_AREA)
            }
            p.loadLauncherMapSharing(this) -> {
                MapMirrors.streamAspect = MapMirrors.VIRTUAL_STREAM_ASPECT
                CarPlayClusterDisplay.config(1280, 720, 100, content = content, baseSafeArea = CarPlayClusterDisplay.VIRTUAL_SAFE_AREA_PERCENT)
            }
            else -> null
        }
        val custom = p.loadCustomAirPlayIconFile(this)?.takeIf { it.canRead() }?.let { runCatching { it.readBytes() }.getOrNull() }
        val icon = custom?.let(AirPlayIconSizing::fit) ?: run {
            if (custom != null) p.clearCustomAirPlayIcon(this)
            checkNotNull(resources.openRawResource(R.raw.ic_car_home).use { AirPlayIconSizing.fit(it.readBytes()) })
        }
        val device = CoPlayBootstrap.deviceId(airPlayIdentity)
        if (p.loadCarBluetoothAudio(this)) logCarBluetoothAudio()
        return AirPlayConfig(getString(R.string.app_name), device, CoPlayBluetooth.localAddress(this) ?: device,
            "950.7.1", main, cluster, rightHandDrive = p.loadRightHandDrive(this), hevc = hevc,
            disableAudioOutput = p.loadCarBluetoothAudio(this), microphone = granted(Manifest.permission.RECORD_AUDIO),
            microphoneOpus = OpusEncoderSupport.isAvailable(), manufacturer = p.loadManufacturer(this).trim(),
            model = p.loadModel(this).trim(), oemLabel = p.loadOemLabel(this), icons = listOf(AirPlayIcon(icon.first, icon.first, icon.second)),
            mainBufferedAudio = p.loadMainBufferedAudio(this), speechWithout8And16Khz = p.loadSpeechWithout8And16Khz(this),
            callAtCallRate = p.loadCallAtCallRate(this))
    }

    private val carBluetoothAudioProbe = Runnable {
        if (isDestroyed) return@Runnable
        val app = applicationContext
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return@Runnable
        for (type in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
            runCatching { adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    try { appendLog("Bluetooth audio profile=" + profile + " connected=" + proxy.connectedDevices.size) }
                    finally { adapter.closeProfileProxy(profile, proxy) }
                }
                override fun onServiceDisconnected(profile: Int) {}
            }, type) }
        }
    }
    private fun logCarBluetoothAudio() {
        carBluetoothAudioProbe.run()
        mainHandler.postDelayed(carBluetoothAudioProbe, 30_000)
    }

    private var controller: CarPlayController? = null
    private var sink: AndroidMediaSink? = null
    private var activeAirPlaySession: AirPlaySession? = null
    private var restartGeneration = 0
    private var handshakeResetInProgress = false
    private var startAfterHandshakeReset = false
    private val centerMap = CenterMapLifecycle(this, { !isDestroyed && !shuttingDown.get() && sink != null },
        { 111 in activeScreenStreamTypes }, { key, surface -> sink?.setMirrorSurface(111, key, surface) },
        { controller?.setDashboardMapOutputVisible(false) },
        { OwnScreenStart.start(this, CarPlayScreen.intent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }, ::appendLog)

    private fun createMediaSink(width: Int, height: Int, cluster: AirPlayDisplayConfig?, generation: Int): AndroidMediaSink {
        val target = sessionLog
        val limiter = diagnosticLimiter
        val p = AirPlayPersistence
        NavigationOutputs.attachReport(HudReportSink(target))
        return AndroidMediaSink(context = applicationContext, videoWidth = width, videoHeight = height,
            clusterVideoWidth = cluster?.widthPixels ?: 0, clusterVideoHeight = cluster?.heightPixels ?: 0,
            advancedAudioChannelMapping = advancedMapping, audioFocusEnabled = p.loadAudioFocusEnabled(this),
            audioFocusAutoYield = p.loadAudioFocusAutoYield(this), mediaChannel = p.loadMediaAudioChannel(this),
            navigationChannel = p.loadNavigationAudioChannel(this), navigationAttenuationDb = p.loadNavigationAudioAttenuationDb(this),
            navigationFollowsIphone = p.loadNavigationFollowsIphone(this),
            mediaBufferMillis = p.loadMediaBufferMillis(this, useWirelessTransport), callEchoCancellation = p.loadCallEchoCancellation(this),
            callVoiceFilter = p.loadCallVoiceFilter(this), callSpeakerphone = { p.loadCallSpeakerphone(this) },
            mainVideoFrameRate = fps, vendorLowLatencyDecoder = p.loadLowLatencyDecoder(this),
            navigationPromptAudioFocus = p.loadNavigationPromptAudioFocus(this), debugLogsEnabled = { p.loadDebugLogsEnabled(applicationContext) },
            onScreenStreamActiveChanged = { type, active -> mainHandler.post { onScreenStreamStateChanged(generation, type, active) } },
            onMediaAudioChanged = CarPlayMediaSession::onMediaAudioChanged, onAudioDiagnostic = { line ->
                if (line.startsWith("Media health ") && line.contains("final=true")) ShutdownDiagnosticSnapshot.recordMediaFinal(applicationContext, line)
                if (line.startsWith("Microphone")) AsyncDiagnosticLog.append(target, line)
                else logTo(target, limiter, line)
            })
    }

    private fun maybeStartCarPlay() {
        if (shuttingDown.get()) return
        if (CarPlayBackgroundSession.hasSession() && !CarPlayBackgroundSession.isOwner(this)) {
            if (adoptBackgroundSession()) return
            mainHandler.postDelayed({ if (!isFinishing && !isDestroyed) maybeStartCarPlay() }, 500)
            return
        }
        if (menuOpen || controller != null || pendingSize != null) return
        if (handshakeResetInProgress) { startAfterHandshakeReset = true; return }
        if (adoptBackgroundSession()) return
        val size = activeDisplaySize ?: return
        if (!microphonePermissionResolved || (locationReportingEnabled && !granted(Manifest.permission.ACCESS_FINE_LOCATION)) ||
            (useWirelessTransport && requiredWirelessPermissions().any { !granted(it) }) ||
            (!useWirelessTransport && !vpnReady)) return
        if (directVideoOutput != AirPlayPersistence.loadDirectVideoOutput(this)) {
            if (CarPlayBackgroundSession.isOwner(this)) CarPlayBackgroundSession.clear()
            recreate()
            return
        }
        startCarPlay(size)
    }

    private fun startCarPlay(size: DisplaySize) {
        if (StartupHotspot.isRunning()) startCarPlayWhenHotspotIdle(size)
        else if (!ManualHotspotControl.runIfIdle { startCarPlayWhenHotspotIdle(size) })
            Toast.makeText(this, R.string.settings_manual_hotspot_working, Toast.LENGTH_SHORT).show()
    }
    private fun startCarPlayWhenHotspotIdle(size: DisplaySize) {
        if (controller != null || menuOpen || shuttingDown.get() || handshakeResetInProgress ||
            (CarPlayBackgroundSession.hasSession() && !CarPlayBackgroundSession.isOwner(this))) return
        mfiTarget = AirPlayPersistence.loadMfiTarget(this)
        runCatching { CoPlayBootstrap.ensure(this, mfiTarget) }.onFailure {
            appendLog("Accessory bootstrap was unavailable: " + it.javaClass.simpleName)
        }
        loadManualSettings()
        if (useWirelessTransport && wirelessHotspotMode == WirelessHotspotMode.MANUAL && manualHotspotSsid.isBlank()) {
            setConnectionStage(R.string.hotspot_hint_local)
            return
        }
        val cfg = createRuntimeConfig()
        val air = createAirPlayConfig(size)
        activeAirPlaySession = null
        val mediaSink = createMediaSink(air.main.widthPixels, air.main.heightPixels, air.cluster, restartGeneration)
        sink = mediaSink
        output.current?.let(::attachSurface)
        MapMirrors.reapply()
        val captureDir = File(filesDir, "audio-captures").takeIf { File(filesDir, "audio-capture.enabled").exists() }
        val media = CarPlayMediaEngine(mediaSink, granted(Manifest.permission.RECORD_AUDIO), captureDir)
        val pairs = AirPlayPersistence.loadPairings(this) { id, key -> AirPlayPersistence.savePairing(this, id, key) }
        val gps = if (locationReportingEnabled) AndroidCarPlayLocationProvider(this) else null
        val location = if (gps != null && EcarxVehicleSpeedSource.supported(this))
            VehicleSpeedLocationProvider(gps, EcarxVehicleSpeedSource(this, ::appendLog), ::appendLog) else gps
        // The listener belongs to this controller, even after the Host replaces its field.
        lateinit var next: CarPlayController
        next = CarPlayController(applicationContext, cfg, air, airPlayIdentity, pairs, createSessionListener(restartGeneration) { next },
            media, createStatusReporter(restartGeneration), { AirPlayPersistence.loadLockdownRecord(this) },
            { AirPlayPersistence.saveLockdownRecord(this, it) }, { AirPlayPersistence.clearLockdownRecord(this) }, location)
        controller = next
        next.setDashboardMapOutputVisible(false)
        CarPlayMediaSession.attach(this, next)
        val display = CarPlaySessionDisplay(air.main.widthPixels, air.main.heightPixels, rotation(), hideTopBar, hideBottomBar,
            size.width, size.height, negotiatedAreas, statusBarShown())
        sessionDisplay = display
        layoutVideo(size.width, size.height)
        publishSession(next, mediaSink, size.width, size.height, display)
        try {
            ContextCompat.startForegroundService(this, Intent(this, CoPlaySessionService::class.java))
            next.start()
        } catch (error: RuntimeException) {
            appendLog("Foreground service start failed " + error)
            shutdown(false, "foreground service could not start")
            setConnectionStage(R.string.connection_start_check_permissions)
        }
    }

    private fun publishSession(next: CarPlayController, mediaSink: AndroidMediaSink, width: Int, height: Int, display: CarPlaySessionDisplay) {
        CarPlayBackgroundSession.store(next, mediaSink, width, height, this, display) { done ->
            runOnUiThread { shutdown(false, "CoPlay disconnect", done); finish() }
        }
        CarPlayBackgroundSession.bindClusterOutput(this, next)
    }
    private fun adoptBackgroundSession(): Boolean {
        val saved = CarPlayBackgroundSession.snapshot() ?: return false
        val current = saved.controller
        if (current.isClosed()) { CarPlayBackgroundSession.clear(current); return false }
        controller = current
        sink = saved.sink
        sessionDisplay = saved.display
        displayAttempt = DisplayDiagnosticSnapshot.currentAttempt(this)
        current.setDashboardMapOutputVisible(false)
        MapMirrors.reapply()
        publishSession(current, saved.sink, saved.width, saved.height, saved.display)
        if (saved.width > 0 && saved.height > 0)
            activeDisplaySize = DisplaySize(saved.width, saved.height)
        videoView?.let { view ->
            layoutVideo(view.width, view.height)
            view.post { scheduleDisplaySize(view.width, view.height) }
        }
        current.attachUi(createSessionListener(restartGeneration), createStatusReporter(restartGeneration))
        activeAirPlaySession = current.activeAirPlaySession()
        autoPlaySession = activeAirPlaySession
        activeAirPlaySession?.let { CarPlayMediaSession.onSessionActive(current, it) }
        current.activeIphoneCornerMask()?.let { (session, bytes, width) -> acceptMask(session, bytes, width) }
        saved.sink.setScreenStreamActiveChangedListener { type, active ->
            val generation = restartGeneration
            runOnUiThread { onScreenStreamStateChanged(generation, type, active) }
        }
        output.current?.let(::attachSurface)
        setConnectionStage(if (current.hasActiveAirPlayAttachment()) R.string.carplay_service_already_running else R.string.carplay_session_already_running)
        updateOverlays()
        return true
    }

    private fun retire(next: CarPlayController?, oldSink: AndroidMediaSink?, log: SessionLogFile?): Boolean {
        val start = SystemClock.elapsedRealtime()
        next?.close()
        val completed = next?.awaitClosed(4000) ?: true
        log?.append("Controller teardownWaitCompleted=" + completed + " elapsedMs=" + (SystemClock.elapsedRealtime() - start))
        if (oldSink != null) {
            oldSink.close()
            oldSink.whenVideoReleased { retiringSinks.remove(oldSink) }
            if (oldSink.awaitVideoReleased(sinkReleaseWaitMillis)) retiringSinks.remove(oldSink)
        }
        return completed
    }
    private fun restartCarPlay(reason: String) {
        if (!CarPlayBackgroundSession.isOwner(this) || menuOpen || shuttingDown.get() || handshakeResetInProgress || activeDisplaySize == null) return
        startupRetryBudget.disconnected()
        startupRetryButton?.visibility = View.GONE
        activeScreenStreamTypes.clear()
        noPicture = false
        setConnectionStage(reason)
        // Retire the old owner's shared effects before invalidating its callbacks.
        // During teardown the old session identity remains active and shutdown is false.
        endSessionPlayback()
        val generation = ++restartGeneration
        handshakeResetInProgress = true
        val old = controller
        val previous = sink
        val log = sessionLog
        CarPlayMediaSession.detach(old)
        CarPlayBackgroundSession.clear(old, keepOwner = true)
        controller = null
        sink = null
        sessionDisplay = null
        previous?.let(retiringSinks::add)
        clearMask()
        clearLastPicture()
        teardownExecutor.execute {
            retire(old, previous, log)
            mainHandler.post {
                if (generation == restartGeneration && !shuttingDown.get()) {
                    handshakeResetInProgress = false
                    startAfterHandshakeReset = false
                    maybeStartCarPlay()
                }
            }
        }
    }
    private fun showCoPlayHome(page: String = "home", cancelIfNotConnected: Boolean = true) {
        releaseTouch()
        OwnScreenStart.start(this, Intent(this, CoPlayActivity::class.java).putExtra("page", page).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        if (cancelIfNotConnected && activeAirPlaySession == null) {
            if (page != "wireless-recovery" && controller?.startSessionDispatched() == true) backgroundAttempt.keep()
            else if (CarPlayBackgroundSession.isOwner(this) && !shuttingDown.get()) CarPlayBackgroundSession.stop { mainHandler.post { if (!isDestroyed) finish() } }
        }
    }
    private fun exitApplication() {
        val tasks = getSystemService(ActivityManager::class.java)?.appTasks.orEmpty()
        val (current, others) = tasks.partition { it.taskInfo?.persistentId == taskId }
        others.forEach { it.finishAndRemoveTask() }
        if (current.isEmpty()) finish() else current.forEach { it.finishAndRemoveTask() }
        shutdown(true, "Exit application")
    }
    private fun shutdown(terminateProcess: Boolean, reason: String, completion: () -> Unit = {}) {
        if (!shuttingDown.compareAndSet(false, true)) { completion(); return }
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val old = controller
        val previous = sink
        val log = sessionLog
        startupRetryBudget.disconnected()
        // Restore the owner's shared effect now; pending auto-play diagnoses shutdown at its gate.
        if (old != null && CarPlayBackgroundSession.isOwner(this, old)) restoreCarBluetooth()
        restartGeneration++
        mainHandler.removeCallbacks(applySize)
        CarPlayMediaSession.detach(old)
        CarPlayBackgroundSession.clear(old)
        controller = null
        sink = null
        sessionDisplay = null
        previous?.let(retiringSinks::add)
        clearLastPicture()
        teardownExecutor.execute {
            val closed = retire(old, previous, log)
            airPlayCommandExecutor.shutdown()
            if (terminateProcess) stopService(Intent(this, CarPlayVpnService::class.java))
            val exit = ShutdownDiagnosticSnapshot.record(this, reason, terminateProcess, wall, elapsed, closed,
                previous?.diagnosticReport() ?: "no media sink")
            log?.appendNow(exit)
            stopService(Intent(this, CoPlaySessionService::class.java))
            teardownExecutor.shutdown()
            mainHandler.post(completion)
            if (terminateProcess) android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    private val startupRetryBudget = WirelessStartupRetryBudget()
    private val failureState = HostFailureState()
    private val backgroundAttempt = BackgroundAttemptState()
    private val controlRecovery = ControlRecoveryState()
    private var reconnectScheduled = false
    private var pendingReconnect: Runnable? = null
    private var reconnectWaitsForBluetooth = false
    private var recoveryPendingAfterMenu = false
    private var failurePendingAfterMenu: CarPlayStatus.Failed? = null
    private var latestStage = ""
    private val englishResources get() = createConfigurationContext(Configuration(resources.configuration).apply {
        setLocale(Locale.ENGLISH)
    }).resources

    private fun setConnectionStage(stringId: Int) = setConnectionStage(getString(stringId), englishResources.getString(stringId))

    private fun setConnectionStage(message: String, englishMessage: String = message) {
        latestStage = message
        val unchanged = listOf(R.string.vpn_authorization_unavailable, R.string.vpn_authorization_platform_missing,
            R.string.usb_trust_waiting, R.string.usb_trust_refused, R.string.usb_trust_phone_locked,
            R.string.usb_trust_timed_out, R.string.usb_trust_cancelled, R.string.connection_start_check_permissions,
            R.string.waiting_for_mfi_coprocessor, R.string.requesting_mfi_usb_permission, R.string.hotspot_network_not_ready,
            R.string.first_tcp_timeout, R.string.wifi_direct_refused_beside_hotspot, R.string.car_sees_no_usb_device,
            R.string.car_sees_usb_device_not_iphone) + ConnectionFailureCause.entries.map(ConnectionFailureGuidance::stage)
        val lookup = englishMessage.lowercase(Locale.ROOT)
        val friendly = when {
            message.endsWith(getString(R.string.wireless_startup_retries_exhausted)) || unchanged.any { getString(it) == message } -> null
            message == getString(R.string.status_waiting_reenumeration) -> R.string.getting_carplay_ready
            "carplay configuration request" in lookup -> R.string.iphone_usb_mode_rejected
            "turn on wi-fi" in lookup -> R.string.turn_on_wi_fi_in_the_head_unit_s_settings_to_connect
            lookup.contains(BluetoothRadioCheck.RADIO_OFF_MARK, true) -> R.string.turn_on_bluetooth_in_the_head_unit_s_settings_to_connect
            "allow precise location" in lookup -> R.string.permission_precise_location_hint
            "allow nearby devices" in lookup -> R.string.permission_nearby_devices_hint
            "creategroup failed" in lookup -> R.string.the_head_unit_couldn_t_start_carplay_wi_fi_check_wi_fi_and
            "needs a reset" in lookup -> R.string.a_previous_wi_fi_direct_connection_is_still_running_reset
            lookup.contains(BluetoothLinkCheck.UNREAL_MARK, true) -> R.string.bluetooth_connections_not_real
            lookup.contains(BluetoothLinkCheck.NO_SOCKETS_MARK, true) -> R.string.bluetooth_cannot_open_connections
            "socket" in lookup || "rfcomm" in lookup -> R.string.your_iphone_isn_t_available_unlock_it_and_check_bluetooth
            "unsupported" in lookup || "not supported" in lookup -> R.string.this_head_unit_may_not_support_wireless_carplay_try_a_usb
            "denied" in lookup || "permission" in lookup -> R.string.allow_the_connection_permission_to_continue
            "failed" in lookup || "error" in lookup -> R.string.connection_interrupted_retrying
            "waiting for iphone" in lookup || "discovering iphone" in lookup -> R.string.connect_your_iphone_with_a_usb_cable
            "paired" in lookup -> R.string.looking_for_your_paired_iphone
            "bluetooth" in lookup -> R.string.connecting_to_your_iphone
            "reconnect" in lookup || "ended" in lookup -> R.string.reconnecting_to_your_iphone
            "active" in lookup || "running" in lookup -> R.string.opening_carplay
            else -> R.string.getting_carplay_ready
        }
        stageStatusView?.text = friendly?.let(::getString) ?: message
        updateOverlays()
    }

    private fun describe(status: CarPlayStatus, res: Resources): String {
        val id = when (status) {
            CarPlayStatus.DiscoveringMfi -> R.string.preparing_mfi_authentication
            CarPlayStatus.WaitingForMfi -> R.string.waiting_for_mfi_coprocessor
            CarPlayStatus.RequestingMfiPermission -> R.string.requesting_mfi_usb_permission
            CarPlayStatus.MfiReady -> R.string.mfi_authentication_ready
            CarPlayStatus.StartingHotspot -> if (wirelessHotspotMode == WirelessHotspotMode.EXISTING_WIFI) R.string.existing_wifi_attaching else R.string.starting_wireless_hotspot
            is CarPlayStatus.HotspotReady -> {
                val channel = if (status.channel == 0) res.getString(R.string.auto_value) else status.channel.toString()
                return if (wirelessHotspotMode == WirelessHotspotMode.EXISTING_WIFI)
                    res.getString(R.string.existing_wifi_ready, status.ssid, status.band, status.channel, status.address)
                else res.getString(R.string.status_hotspot_ready, status.backend, status.ssid, status.band, channel)
            }
            CarPlayStatus.WaitingForPairedIphone -> R.string.waiting_for_paired_iphone
            CarPlayStatus.ConnectingBluetooth -> R.string.connecting_bluetooth
            CarPlayStatus.RunningWireless -> R.string.wireless_carplay_control_running
            CarPlayStatus.WirelessActive, CarPlayStatus.WirelessActiveFallback -> R.string.wireless_carplay_active
            CarPlayStatus.DiscoveringIphone -> R.string.discovering_iphone
            CarPlayStatus.WaitingForIphone -> R.string.waiting_for_iphone_over_usb
            is CarPlayStatus.IphoneNotListed -> if (status.nonHubDeviceListed) R.string.car_sees_usb_device_not_iphone else R.string.car_sees_no_usb_device
            CarPlayStatus.RequestingIphonePermission -> R.string.requesting_iphone_usb_permission
            CarPlayStatus.WaitingForReenumeration -> R.string.status_waiting_reenumeration
            CarPlayStatus.SelectingConfiguration -> R.string.selecting_carplay_configuration
            CarPlayStatus.OpeningDataPaths -> R.string.opening_usb_data_paths
            CarPlayStatus.Pairing -> R.string.pairing_with_iphone
            CarPlayStatus.WaitingForIphoneTrust -> R.string.usb_trust_waiting
            CarPlayStatus.ConnectingControl -> R.string.connecting_iap2_control
            CarPlayStatus.AttachingNetwork -> if (useWirelessTransport) R.string.starting_airplay_service else R.string.status_attaching_ncm
            CarPlayStatus.RunningControl -> R.string.carplay_control_running
            CarPlayStatus.ControlEnded -> R.string.carplay_control_window_ended
            is CarPlayStatus.Failed -> status.knownCause?.let(ConnectionFailureGuidance::stage)
                ?: status.usbPairingFailure?.let(ConnectionFailureGuidance::pairingMessage) ?: when (status.startupFailure) {
                    WirelessStartupFailure.HOTSPOT_NOT_READY -> R.string.hotspot_network_not_ready
                    WirelessStartupFailure.WIFI_DIRECT_BESIDE_HOTSPOT -> R.string.wifi_direct_refused_beside_hotspot
                    WirelessStartupFailure.FIRST_TCP_TIMEOUT -> R.string.first_tcp_timeout
                    else -> return res.getString(R.string.status_failed, status.message)
                }
        }
        return res.getString(id)
    }

    private fun showConnectionHelp(failure: CarPlayStatus.Failed?) {
        connectionHelpView?.visibility = if (failure != null) View.VISIBLE else View.GONE
        connectionInstructionsView?.visibility = if (failure == null) View.VISIBLE else View.GONE
        if (failure != null) connectionHelpView?.setText(ConnectionFailureGuidance.message(failure, useWirelessTransport, wirelessHotspotMode))
    }

    private fun createStatusReporter(controllerGeneration: Int): (CarPlayStatus) -> Unit = statusHandler@{ status ->
        if (controllerGeneration != restartGeneration || failureState.usbBlocks(controllerGeneration)) return@statusHandler
        when (status) {
            CarPlayStatus.WaitingForReenumeration -> { usbRecovery.waiting(); scheduleUsbFallback() }
            CarPlayStatus.RunningControl -> { usbRecovery.running(); mainHandler.removeCallbacks(usbWirelessFallback) }
            is CarPlayStatus.Failed -> { usbRecovery.failed(); scheduleUsbFallback() }
            else -> Unit
        }
        when (status) {
            CarPlayStatus.RunningControl, CarPlayStatus.RunningWireless -> controlRecovery.running()
            is CarPlayStatus.Failed, CarPlayStatus.ControlEnded -> { controlRecovery.loss(); CarPlayBackgroundSession.callPopupReady = false }
            else -> Unit
        }
        if (status is CarPlayStatus.Failed && backgroundAttempt.consumeFailure()) {
            if (CarPlayBackgroundSession.isOwner(this) && !shuttingDown.get())
                CarPlayBackgroundSession.stop { mainHandler.post { if (!isDestroyed) finish() } }
            return@statusHandler
        }
        if (menuOpen) {
            if (status is CarPlayStatus.Failed) {
                val decision = ConnectionRecovery.menuFailure(failurePendingAfterMenu?.recovery?.requiresUserAction == true,
                    status.recovery.requiresUserAction)
                if (decision.replace) failurePendingAfterMenu = status
                if (decision.stop) { failureState.stop(); reconnectScheduled = false }
            }
            return@statusHandler
        }
        if (useWirelessTransport) {
            if (status == CarPlayStatus.StartingHotspot) CarPlayBackgroundSession.hotspotReady = null
            if (status is CarPlayStatus.HotspotReady) CarPlayBackgroundSession.hotspotReady = status
        }
        if (status !is CarPlayStatus.Failed || !failureState.stopped || status.recovery.requiresUserAction) {
            setConnectionStage(describe(status, resources), describe(status, englishResources))
            LastConnectionProblem.follow(this, status)
        }
        connectionInstructionsView?.setText(if (status is CarPlayStatus.IphoneNotListed) {
            if (status.nonHubDeviceListed) R.string.connection_help_usb_device_not_iphone else R.string.connection_help_no_usb_device
        } else normalInstructions())
        if (status !is CarPlayStatus.Failed) return@statusHandler
        showConnectionHelp(status)
        val decision = status.recovery
        wifiRecoveryButton?.visibility = if (decision.action == ConnectionRecovery.WIFI_RESET) View.VISIBLE else View.GONE
        when (decision.action) {
            ConnectionRecovery.USB_PAIRING, ConnectionRecovery.USER_ACTION -> {
                if (decision.action == ConnectionRecovery.USB_PAIRING) failureState.stopUsb(controllerGeneration) else failureState.stop()
                reconnectScheduled = false
                startupRetryButton?.visibility = View.VISIBLE
            }
            ConnectionRecovery.WIFI_RESET -> Unit
            else -> if (status.startupFailure == null || !failureState.duplicateStartup(controllerGeneration)) {
                reconnectAfterLoss(getString(R.string.status_failed, status.message), status)
            }
        }
    }

    private fun reconnectAfterLoss(reason: String, failure: CarPlayStatus.Failed = CarPlayStatus.Failed(reason)) {
        fun record(event: ConnectionDiagnostics.Event, delay: Long? = null) {
            ConnectionDiagnostics.record(this, ConnectionDiagnostics.Source.RETRY, event, restartGeneration, delay)
        }
        if (!CarPlayBackgroundSession.isOwner(this)) { record(ConnectionDiagnostics.Event.NOT_OWNER); return }
        controlRecovery.loss()
        if (menuOpen) recoveryPendingAfterMenu = true
        fun gate() = when {
            shuttingDown.get() -> ConnectionDiagnostics.Event.SHUTTING_DOWN
            menuOpen -> ConnectionDiagnostics.Event.MENU_OPEN
            handshakeResetInProgress -> ConnectionDiagnostics.Event.HANDSHAKE_RESET
            failureState.stopped -> ConnectionDiagnostics.Event.RETRY_STOPPED
            else -> null
        }
        val skip = gate() ?: ConnectionDiagnostics.Event.ALREADY_SCHEDULED.takeIf { reconnectScheduled }
        if (skip != null) { record(skip); return }
        val action = failure.recovery.action
        val startup = failure.startupFailure != null
        val eligible = !startup || action == ConnectionRecovery.STARTUP_RETRY
        val delay = if (eligible) startupRetryBudget.schedule(startup, failure.transportFailure == TransportFailureKind.IAP_TUNNEL) else null
        if (delay == null) {
            if (startup) {
                appendLog(reason + "; wireless startup recovery stopped generation=" + restartGeneration +
                    " startupFailure=" + failure.startupFailure)
                failureState.stop()
                startupRetryButton?.visibility = View.VISIBLE
                val label = failure.knownCause?.let(ConnectionFailureGuidance::stage) ?: when (failure.startupFailure) {
                    WirelessStartupFailure.HOTSPOT_CONFIGURATION -> R.string.hotspot_network_not_ready
                    else -> null
                }
                if (label != null || action != ConnectionRecovery.STARTUP_STOP) {
                    val stage = label?.let(::getString) ?: describe(failure, resources)
                    setConnectionStage(stage + "\n" + getString(R.string.wireless_startup_retries_exhausted))
                }
            }
            record(if (eligible) ConnectionDiagnostics.Event.RETRY_BUDGET_STOPPED else ConnectionDiagnostics.Event.RETRY_NOT_RETRYABLE)
            return
        }
        val generation = restartGeneration
        val progress = controlRecovery.snapshot()
        val task = Runnable {
            reconnectScheduled = false
            pendingReconnect = null
            reconnectWaitsForBluetooth = false
            if (generation == restartGeneration && menuOpen) recoveryPendingAfterMenu = true
            val stopped = gate() ?: when {
                generation != restartGeneration -> ConnectionDiagnostics.Event.STALE_GENERATION
                controlRecovery.recoveredSince(progress) -> ConnectionDiagnostics.Event.ALREADY_RECOVERED
                else -> null
            }
            if (stopped != null) record(stopped)
            else {
                record(ConnectionDiagnostics.Event.RETRY_DISPATCHED)
                restartCarPlay(reason)
            }
        }
        reconnectScheduled = true
        reconnectWaitsForBluetooth = failure.transportFailure == TransportFailureKind.BLUETOOTH_OFF
        pendingReconnect = task
        record(ConnectionDiagnostics.Event.RETRY_SCHEDULED, delay)
        appendLog(reason + "; retrying in " + delay + "ms generation=" + generation + " startupFailure=" + failure.startupFailure)
        mainHandler.postDelayed(task, delay)
    }

    private fun finishSettingsMenu(reason: String, reconnect: Boolean) {
        if (!menuOpen) return
        mainHandler.removeCallbacks(menuCheck)
        safeArea.hide()
        settingsMenu?.visibility = View.GONE
        gestureOverlay?.visibility = View.VISIBLE
        menuOpen = false
        gestureHint?.text = gestureInstructions()
        updateOverlays()
        val failure = failurePendingAfterMenu
        val pending = recoveryPendingAfterMenu || failure != null
        failurePendingAfterMenu = null
        recoveryPendingAfterMenu = false
        if (reconnect) {
            startupRetryBudget.manualRetry()
            failureState.resume()
        }
        when (ConnectionRecovery.menuExit(failure != null, failure?.startupFailure != null, failure?.recovery?.requiresUserAction == true,
            failure?.wifiResetRequired == true, reconnect, useWirelessTransport, handshakeResetInProgress, pending, controller != null)) {
            ConnectionRecovery.MenuExit.REPLAY_FAILURE -> failure?.let(createStatusReporter(restartGeneration))
            ConnectionRecovery.MenuExit.HANDSHAKE_IN_PROGRESS -> startAfterHandshakeReset = true
            ConnectionRecovery.MenuExit.RESTART -> restartCarPlay(reason)
            ConnectionRecovery.MenuExit.START_IF_READY -> maybeStartCarPlay()
        }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    private var microphonePermissionResolved = false
    private var awaitingLocation = false
    private var awaitingWireless = false
    private var refusedWireless = false
    private var awaitingWiredPermissions = false
    private var wiredPermissionsResolved = false
    private var awaitingVpnConsent = false
    private var vpnReady = false
    private var platformConsentAttempted = false
    private fun requiredWirelessPermissions() = WirelessPermissions.required(wirelessHotspotMode, Build.VERSION.SDK_INT)

    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        microphonePermissionResolved = true
        requestPrerequisites()
    }
    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        awaitingLocation = false
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            locationReportingEnabled = false
            if (!menuOpen) AirPlayPersistence.saveLocationReportingEnabled(this, false)
        }
        requestPrerequisites()
    }
    private val wirelessPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        awaitingWireless = false
        val missing = requiredWirelessPermissions().filterNot(::granted)
        refusedWireless = missing.isNotEmpty()
        if (refusedWireless) setConnectionStage(WirelessPermissions.refusalMessage(missing)) else maybeStartCarPlay()
    }
    private val wiredPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        awaitingWiredPermissions = false
        wiredPermissionsResolved = true
        requestPrerequisites()
    }
    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { onVpnConsentResult(it.resultCode) }
    private fun onVpnConsentResult(result: Int) {
        if (!awaitingVpnConsent) return
        awaitingVpnConsent = false
        vpnReady = result == RESULT_OK
        if (vpnReady) { showConnectionHelp(null); maybeStartCarPlay() } else setConnectionStage(R.string.vpn_consent_was_denied)
    }
    private fun requestVpnConsent() {
        if (awaitingVpnConsent) return
        vpnReady = false
        var operation = "prepare"
        var component = "none"
        val error = runCatching {
            val intent = VpnService.prepare(this)
            if (intent == null) {
                vpnReady = true
                showConnectionHelp(null)
                maybeStartCarPlay()
            } else {
                operation = "launch"
                component = intent.component?.flattenToString() ?: "none"
                awaitingVpnConsent = true
                vpnConsent.launch(intent)
            }
        }.exceptionOrNull() ?: return
        if (error !is ActivityNotFoundException && error !is SecurityException) throw error
        awaitingVpnConsent = false
        appendLog("VPN authorization operation=" + operation + " failureClass=" + error.javaClass.simpleName + " component=" + component)
        setConnectionStage(R.string.vpn_authorization_unavailable)
        if (platformConsentAttempted) return
        platformConsentAttempted = true
        Thread({
            val authorized = VpnPreConsent.grant(applicationContext)
            mainHandler.post {
                if (isDestroyed || isFinishing || shuttingDown.get()) return@post
                val verified = authorized && runCatching { VpnService.prepare(this) == null }.getOrDefault(false)
                appendLog("VPN platform consent authorized=" + authorized + " granted=" + verified)
                if (!isDestroyed && !isFinishing && !shuttingDown.get() && !awaitingVpnConsent && !vpnReady) {
                    if (verified) { vpnReady = true; showConnectionHelp(null); maybeStartCarPlay() }
                    else if (!useWirelessTransport) {
                        showConnectionHelp(CarPlayStatus.Failed("VPN authorization unavailable"))
                        connectionHelpView?.setText(R.string.vpn_authorization_platform_missing)
                        setConnectionStage(R.string.vpn_authorization_platform_missing)
                    }
                }
            }
        }, "coplay-vpn-platform-consent").start()
    }

    private fun requestPrerequisites() {
        if (isFinishing || shuttingDown.get() || menuOpen) return
        if (locationReportingEnabled && !granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            if (!awaitingLocation) {
                awaitingLocation = true
                locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        } else if (useWirelessTransport) {
            val missing = requiredWirelessPermissions().filterNot(::granted)
            if (missing.isEmpty()) {
                refusedWireless = false
                maybeStartCarPlay()
            } else if (refusedWireless) setConnectionStage(WirelessPermissions.refusalMessage(missing))
            else if (!awaitingWireless) {
                awaitingWireless = true
                wirelessPermission.launch(missing.toTypedArray())
            }
        } else {
            val missing = WiredPermissions.required(Build.VERSION.SDK_INT).filterNot(::granted)
            if (missing.isNotEmpty() && !wiredPermissionsResolved) {
                if (!awaitingWiredPermissions) { awaitingWiredPermissions = true; wiredPermission.launch(missing.toTypedArray()) }
            } else requestVpnConsent()
        }
    }

    private val usbRecovery = HostUsbRecovery()
    private fun shouldTakeOverUsb() = UsbTakeoverPolicy.shouldTakeOver(AirPlayPersistence.loadWirelessEnabled(this),
        !CoPlayPreferences.phoneAddress(this).isNullOrBlank(), AirPlayPersistence.loadUsbAutoTakeover(this),
        CoPlayPreferences.defaultConnectionMode(this) == DefaultConnectionMode.USB)

    private fun apple(intent: Intent?): Boolean = intent != null && IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE,
        UsbDevice::class.java)?.vendorId == CarPlayRuntimeConfig.APPLE_VENDOR_ID
    private val usbWirelessFallback = Runnable {
        if (!CarPlayBackgroundSession.usbTakeover || isDestroyed || shuttingDown.get()) return@Runnable
        if (getSystemService(UsbManager::class.java)?.deviceList?.values?.any { it.vendorId == CarPlayRuntimeConfig.APPLE_VENDOR_ID } == true)
            return@Runnable
        CarPlayBackgroundSession.usbTakeover = false
        usbRecovery.disconnected()
        val saved = AirPlayPersistence.loadWirelessEnabled(this)
        failureState.usbFallback()
        failurePendingAfterMenu = null
        startupRetryBudget.disconnected()
        val action = usbRecovery.fallbackAction(menuOpen, saved, !menuOpen && saved && controller != null)
        if (action == HostUsbRecovery.FallbackAction.DEFER) recoveryPendingAfterMenu = true
        else {
            wirelessEnabled = saved
            if (action == HostUsbRecovery.FallbackAction.RESTART) restartCarPlay("USB disconnected")
            if (action != HostUsbRecovery.FallbackAction.STOP) requestPrerequisites()
        }
    }
    private fun scheduleUsbFallback() {
        mainHandler.removeCallbacks(usbWirelessFallback)
        usbRecovery.delayMillis(CarPlayBackgroundSession.usbTakeover)?.let { mainHandler.postDelayed(usbWirelessFallback, it) }
    }
    private val usbConnectionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!apple(intent)) return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> mainHandler.removeCallbacks(usbWirelessFallback)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> scheduleUsbFallback()
            }
        }
    }
    private val bluetoothOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED && intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON &&
                reconnectScheduled && reconnectWaitsForBluetooth) pendingReconnect?.let {
                mainHandler.removeCallbacks(it)
                mainHandler.post(it)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action != UsbManager.ACTION_USB_DEVICE_ATTACHED || !apple(intent)) return
        mainHandler.removeCallbacks(usbWirelessFallback)
        if (!shouldTakeOverUsb()) return
        val switching = useWirelessTransport
        CarPlayBackgroundSession.usbTakeover = true
        if (switching) {
            if (menuOpen) finishSettingsMenu("USB attached", false)
            if (controller != null) restartCarPlay("USB attached")
        }
        if (switching || controller == null) requestPrerequisites()
    }

    private var autoPlaySession: AirPlaySession? = null
    private val autoPlay = AutoPlayRecovery()
    private var pendingPlay: Runnable? = null
    private var playNumber = 0
    private fun yieldCarBluetooth() {
        val session = activeAirPlaySession
        val peer = session?.deviceBtMac?.takeIf { it.isNotBlank() }
        val log = sessionLog
        appendLog("Bluetooth yield configuredTarget=" + (peer != null && peer.equals(CoPlayPreferences.phoneAddress(this), true)))
        CarBluetoothProfileGuard.yieldForSession(this, peer, !AirPlayPersistence.loadCarBluetoothAudio(this)) { line ->
            val time = System.nanoTime()
            mainHandler.post { AsyncDiagnosticLog.append(log, "Playback recovery session=" + System.identityHashCode(session) + " monotonicNs=" + time + " " + line) }
        }
    }
    private fun restoreCarBluetooth() {
        val session = activeAirPlaySession
        val target = sessionLog
        CarBluetoothProfileGuard.restore(this) { message ->
            val observed = System.nanoTime()
            mainHandler.post { AsyncDiagnosticLog.append(target, "Playback recovery session=" + System.identityHashCode(session) +
                " monotonicNs=" + observed + " " + message) }
        }
    }
    private fun endSessionPlayback() {
        restoreCarBluetooth()
        pendingPlay?.let(mainHandler::removeCallbacks)
        pendingPlay = null
    }
    private fun sendMedia(index: Int, source: String): Boolean {
        val sent = controller?.sendMediaButton(index) == true
        MediaPowerDiagnostics.note("Media button source=" + source + " index=" + index + " accepted=" + sent)
        return sent
    }
    private fun scheduleAutoPlayAfterYield() {
        val session = activeAirPlaySession ?: return
        val log = sessionLog
        fun event(message: String) {
            val playing = controller?.nowPlayingSnapshot()
            AsyncDiagnosticLog.append(log, "Playback recovery session=" + System.identityHashCode(session) + " monotonicNs=" + System.nanoTime() + " " + message + " playing=" + playing?.playing + " elapsedMs=" + playing?.elapsedMillis)
        }
        if (autoPlay.duplicate(autoPlaySession === session)) {
            event("AutoPlay skipped schedule=" + playNumber + " reason=duplicate-session")
            return
        }
        pendingPlay?.let(mainHandler::removeCallbacks)
        pendingPlay = null
        autoPlaySession = session
        autoPlay.reset()
        val n = ++playNumber
        if (!CarBluetoothProfileGuard.adapterEnabled(this)) {
            event("AutoPlay skipped schedule=" + n + " reason=adapter-mode-disabled")
            return
        }
        val check = object : Runnable {
            override fun run() {
                if (session !== activeAirPlaySession || shuttingDown.get()) {
                    AsyncDiagnosticLog.append(log, "AutoPlay skipped schedule=" + n + " reason=session-inactive-or-replaced")
                    return
                }
                val on = runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)
                when (autoPlay.check(on)) {
                    AutoPlayRecovery.Action.WAIT -> {
                        event("AutoPlay waiting schedule=" + n + " check=" + autoPlay.checks + " max=" + autoPlay.maxChecks)
                        mainHandler.postDelayed(this, autoPlay.retryDelayMillis)
                    }
                    AutoPlayRecovery.Action.SEND -> {
                        pendingPlay = null
                        event("AutoPlay enqueue schedule=" + n + " accepted=" + sendMedia(CarPlayMediaButton.PLAY, "auto-play"))
                    }
                    AutoPlayRecovery.Action.GIVE_UP -> {
                        pendingPlay = null
                        event("AutoPlay skipped schedule=" + n + " reason=bluetooth-still-on")
                    }
                }
            }
        }
        event("AutoPlay scheduled schedule=" + n)
        pendingPlay = check
        mainHandler.postDelayed(check, autoPlay.initialDelayMillis)
    }

    private fun createSessionListener(generation: Int): AirPlaySessionListener {
        val expected = controller
        return createSessionListener(generation) { expected }
    }
    private fun createSessionListener(generation: Int, controllerForListener: () -> CarPlayController?): AirPlaySessionListener {
        val target = sessionLog
        return object : AirPlaySessionListener {
            override val wantsTrace = false
            override val debugLogsEnabled get() = debugLogs
            override fun onDebugLog(message: String) {
                if (DiagnosticRedactor.redact(message) == null) return
                if (message.startsWith(CarPlayController.CONNECTION_DIAGNOSTIC_PREFIX) || message.startsWith("Playback recovery")) {
                    AsyncDiagnosticLog.append(target, message)
                    return
                }
                runOnUiThread {
                    if (generation == restartGeneration) {
                        DisplayDiagnosticSnapshot.record(this@CarPlayHostActivity, displayAttempt, message)
                        if (!menuOpen) appendLog(message)
                    }
                }
            }
            override fun onSessionConnecting(session: AirPlaySession) = runOnUiThread {
                if (generation == restartGeneration && !shuttingDown.get() && activeAirPlaySession == null)
                    controller?.let { CarPlayMediaSession.onSessionConnecting(it, session) }
            }
            override fun onSessionActive(session: AirPlaySession) = runOnUiThread {
                AsyncDiagnosticLog.append(target, "Session active generation=" + generation + " duplicate=" + (session === activeAirPlaySession))
                if (generation != restartGeneration) return@runOnUiThread
                val replacement = activeAirPlaySession !== session
                if (replacement) diagnosticLimiter.newSession()?.let(::appendLog)
                activeAirPlaySession = session
                backgroundAttempt.foreground()
                val mask = pendingMask
                if (mask?.first === session) acceptMask(session, mask.second, mask.third)
                else if (replacement) clearMask()
                CarPlayBackgroundSession.active = true
                GeelyWheelKeys.start(this@CarPlayHostActivity)
                controller?.let { CarPlayMediaSession.onSessionActive(it, session) }
                LastConnectionProblem.clear(this@CarPlayHostActivity)
                showConnectionHelp(null)
                CarPlayBackgroundSession.callPopupReady = true
                if (EcarxCapabilities.detect(this@CarPlayHostActivity).identified) registerEcarxSteeringWheel()
                startupRetryBudget.sessionActive()
                recordTheme(ThemeModeDiagnostics.Source.SESSION_ACTIVE)
                sendNight(ThemeModeDiagnostics.Source.SESSION_ACTIVE)
                yieldCarBluetooth()
                scheduleAutoPlayAfterYield()
                if (!menuOpen) appendLog("CarPlay session active")
            }
            override fun onVideoFrameRendered(session: AirPlaySession) = runOnUiThread {
                if (generation != restartGeneration || activeAirPlaySession !== session || shuttingDown.get()) return@runOnUiThread
                if (startupRetryBudget.firstFrame(session, SystemClock.elapsedRealtime())) {
                    appendLog("First CarPlay video frame rendered")
                    if (useWirelessTransport) timeline(CarPlayStartupTimeline.Stage.UI_FIRST_FRAME_CALLBACK)
                    mainHandler.postDelayed({
                        if (generation == restartGeneration && activeAirPlaySession === session && !shuttingDown.get() &&
                            CarPlayBackgroundSession.isOwner(this@CarPlayHostActivity))
                            startupRetryBudget.resetIfStable(session, SystemClock.elapsedRealtime())
                    }, startupRetryBudget.stableSessionMillis)
                }
            }
            override fun onCornerMask(session: AirPlaySession, png: ByteArray, displayWidth: Int) = runOnUiThread {
                if (generation == restartGeneration && !shuttingDown.get()) acceptMask(session, png, displayWidth)
            }
            override fun onSessionEnded(session: AirPlaySession) = runOnUiThread {
                AsyncDiagnosticLog.append(target, "Session ended generation=" + generation)
                val expected = controllerForListener() ?: return@runOnUiThread
                // Recheck on the UI queue: another Host may have adopted this same controller.
                // Session/engine teardown still belongs to the old resource owner, outside this callback.
                if (generation != restartGeneration || controller !== expected ||
                    !CarPlayBackgroundSession.isOwner(this@CarPlayHostActivity, expected)) return@runOnUiThread
                if (activeAirPlaySession != null && activeAirPlaySession !== session) return@runOnUiThread
                if (session === activeAirPlaySession) MediaPowerDiagnostics.note("Session ended " + controller?.nowPlayingSnapshot())
                CarPlayMediaSession.onSessionEnded(session)
                endSessionPlayback()
                if (failureState.stopped) return@runOnUiThread
                startupRetryBudget.disconnected()
                activeAirPlaySession = null
                clearMask()
                CarPlayBackgroundSession.active = false
                CarPlayBackgroundSession.callPopupReady = false
                GeelyWheelKeys.stop()
                if (menuOpen) recoveryPendingAfterMenu = true else {
                    activeScreenStreamTypes.clear()
                    setConnectionStage(R.string.carplay_session_ended_reconnecting)
                    reconnectAfterLoss(getString(R.string.carplay_session_ended_reconnecting))
                }
            }
            override fun onTransportError(message: String, kind: TransportFailureKind) = runOnUiThread {
                if (generation != restartGeneration || failureState.stopped || shuttingDown.get()) return@runOnUiThread
                CarPlayBackgroundSession.callPopupReady = false
                startupRetryBudget.disconnected()
                if (menuOpen) recoveryPendingAfterMenu = true else {
                    activeScreenStreamTypes.clear()
                    setConnectionStage(R.string.transport_error_reconnecting)
                    reconnectAfterLoss(message, CarPlayStatus.Failed(message, transportFailure = kind))
                }
            }
        }
    }

    internal data class DisplaySize(val width: Int, val height: Int)
    private var activeDisplaySize: DisplaySize? = null
    private var sessionDisplay: CarPlaySessionDisplay? = null
    private var pendingSize: DisplaySize? = null
    private var fallbackVideoView: SurfaceView? = null
    private var videoSurfaceProbe: ViewTreeObserver.OnPreDrawListener? = null
    private var wrappedTexture: SurfaceTexture? = null
    private val retiringSinks = CopyOnWriteArraySet<AndroidMediaSink>()
    internal var sinkReleaseWaitMillis = 2000L
    private val output = CarPlayVideoSurfaceOwner<Surface>({ surface ->
        sink?.clearSurface(110, surface)
        sink?.clearSurface(111, surface)
    }, Surface::release)
    private var copyThread: HandlerThread? = null
    private var lastPicture: Bitmap? = null
    private var heldPicture: ImageView? = null
    private var heldAt = 0L
    private var heldCounter = 0L
    private val pictureTick = object : Runnable {
        override fun run() {
            val image = heldPicture ?: return
            if (image.visibility != View.VISIBLE) return
            if (lastPictureDone(sink?.liveVideoCounters()?.rendered ?: 0, heldCounter, SystemClock.uptimeMillis() - heldAt, 30_000)) {
                image.animate().alpha(0f).setDuration(150).withEndAction {
                    image.visibility = View.GONE
                    image.setImageDrawable(null)
                }.start()
            } else mainHandler.postDelayed(this, 50)
        }
    }
    private val requestPicture = Runnable { if (heldPicture?.visibility == View.VISIBLE) sink?.refreshPicture(110) }

    private fun clearLastPicture() {
        mainHandler.removeCallbacks(requestPicture)
        mainHandler.removeCallbacks(pictureTick)
        heldPicture?.apply {
            animate().cancel()
            visibility = View.GONE
            setImageDrawable(null)
        }
        lastPicture = null
    }

    private fun videoLayout(w: Int, h: Int): CarPlayVideoLayout {
        val display = sessionDisplay
        return CarPlayVideoLayout.fit(display?.width ?: w, display?.height ?: h, w, h)
    }

    private fun layoutVideo(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val fit = videoLayout(w, h)
        (videoView as? TextureView)?.setTransform(Matrix().apply {
            setScale(fit.width / w, fit.height / h)
            postTranslate(fit.left, fit.top)
        })
        (videoView as? CarPlaySurfaceViewport)?.updateContent()
        blackCornerOverlay?.setContentBounds(RectF(fit.left, fit.top, fit.left + fit.width, fit.top + fit.height))
    }

    private fun attachSurface(surface: Surface) {
        sink?.setSurface(110, surface)
    }

    private val textureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
            if (wrappedTexture !== texture || output.current?.isValid != true) {
                wrappedTexture = texture
                output.replace(Surface(texture), true)
            }
            output.current?.let(::attachSurface)
            layoutVideo(width, height)
            scheduleDisplaySize(width, height)
        }
        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
            layoutVideo(width, height)
            scheduleDisplaySize(width, height)
        }
        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
            if (texture === wrappedTexture) {
                wrappedTexture = null
                output.clear()
            }
            return true
        }
        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
    }

    private val fallbackSurfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (isDestroyed || fallbackVideoView?.holder !== holder) return
            output.replace(holder.surface, false)
            attachSurface(holder.surface)
            val frame = videoView as? CarPlaySurfaceViewport ?: return
            layoutVideo(frame.width, frame.height)
            lastPicture?.takeIf { sink != null }?.let { bitmap ->
                val image = heldPicture ?: ImageView(this@CarPlayHostActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    frame.addView(this)
                    heldPicture = this
                }
                image.animate().cancel()
                image.setImageBitmap(bitmap)
                image.alpha = 1f
                image.visibility = View.VISIBLE
                heldAt = SystemClock.uptimeMillis()
                heldCounter = sink?.liveVideoCounters()?.rendered ?: 0
                mainHandler.removeCallbacks(pictureTick)
                mainHandler.postDelayed(pictureTick, 50)
            }
            sink?.refreshPicture(110)
            mainHandler.removeCallbacks(requestPicture)
            mainHandler.postDelayed(requestPicture, 1000)
            mainHandler.postDelayed(requestPicture, 2000)
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (holder === fallbackVideoView?.holder) videoView?.let { layoutVideo(it.width, it.height) }
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            val surface = holder.surface
            val view = fallbackVideoView
            if (view?.holder === holder && surface.isValid && view.width > 0 && view.height > 0) {
                val worker = copyThread ?: HandlerThread("CoPlay-frame-copy").also { it.start(); copyThread = it }
                val bitmap = Bitmap.createBitmap(maxOf(1, view.width / 2), maxOf(1, view.height / 2), Bitmap.Config.ARGB_8888)
                val latch = CountDownLatch(1)
                var copied = false
                runCatching {
                    PixelCopy.request(surface, bitmap, { result ->
                        copied = result == PixelCopy.SUCCESS
                        latch.countDown()
                    }, Handler(worker.looper))
                    if (latch.await(150, TimeUnit.MILLISECONDS) && copied) lastPicture = bitmap
                }
            }
            (retiringSinks.toSet() + listOfNotNull(sink)).map { it.beginSurfaceDetach(surface) }.forEach { it.await() }
            output.clear(surface)
        }
    }

    private fun observeVideoWindow(texture: TextureView) {
        val probe = ViewTreeObserver.OnPreDrawListener {
            if (!texture.isAttachedToWindow) return@OnPreDrawListener true
            videoSurfaceProbe?.let(texture.viewTreeObserver::removeOnPreDrawListener)
            videoSurfaceProbe = null
            val unsafe = runCatching {
                val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filterNot { it.isEncoder }
                    .map { VideoDecoderInfo(it.name, it.supportedTypes.toList()) }
                textureUnsafeDecoder(decoders, listOfNotNull(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC.takeIf { hevcEnabled }))
            }.getOrNull()
            if (carPlayVideoSurfaceMode(texture.isHardwareAccelerated, directVideoOutput, unsafe != null) == CarPlayVideoSurfaceMode.TEXTURE)
                return@OnPreDrawListener true
            val parent = texture.parent as? FrameLayout ?: return@OnPreDrawListener true
            val index = parent.indexOfChild(texture)
            pictureBinding?.close()
            pictureBinding = null
            output.clear()
            wrappedTexture = null
            texture.surfaceTextureListener = null
            parent.removeViewAt(index)
            val frame = CarPlaySurfaceViewport(this, ::videoLayout) { w, h ->
                layoutVideo(w, h)
                scheduleDisplaySize(w, h)
            }
            videoView = frame
            fallbackVideoView = SurfaceView(this).also { view ->
                frame.addView(view)
                view.holder.addCallback(fallbackSurfaceCallback)
            }
            parent.addView(frame, index, texture.layoutParams)
            false
        }
        videoSurfaceProbe = probe
        texture.viewTreeObserver.addOnPreDrawListener(probe)
    }

    private var maskRevision = 0
    private var pendingMask: Triple<AirPlaySession, ByteArray, Int>? = null
    private fun clearMask() {
        maskRevision++
        pendingMask = null
        blackCornerOverlay?.setIphoneMask(null)
    }
    private fun acceptMask(session: AirPlaySession, png: ByteArray, width: Int) {
        if (blackCornerRadiusDp != CarPlayBlackCornerOverlay.IPHONE_MASK || shuttingDown.get()) return
        if (activeAirPlaySession == null) {
            pendingMask = Triple(session, png, width)
            return
        }
        if (activeAirPlaySession !== session) return
        pendingMask = null
        val revision = ++maskRevision
        Thread({
            val mask = runCatching { IphoneCornerMask.decode(png, width) }.getOrNull()
            mainHandler.post {
                val target = blackCornerOverlay
                if (target != null && !shuttingDown.get() && maskRevision == revision && activeAirPlaySession === session &&
                    blackCornerRadiusDp == CarPlayBlackCornerOverlay.IPHONE_MASK) target.setIphoneMask(mask)
                else mask?.blackPixels?.recycle()
            }
        }, "coplay-corner-mask").start()
    }

    private val activeScreenStreamTypes = mutableSetOf<Int>()
    private var noPicture = false
    private val noPictureCheck = object : Runnable {
        override fun run() {
            if (!shuttingDown.get() && 110 in activeScreenStreamTypes && sink?.mainVideoReceived == false) {
                if (!noPicture) {
                    noPicture = true
                    appendLog("Screen stream open 10 s with no video frame")
                    stageStatusView?.setText(R.string.iphone_sent_no_picture)
                    updateOverlays()
                }
                mainHandler.postDelayed(this, 250)
            } else if (noPicture) {
                noPicture = false
                updateOverlays()
            }
        }
    }

    private fun onScreenStreamStateChanged(generation: Int, type: Int, active: Boolean) {
        if (generation != restartGeneration || shuttingDown.get()) return
        if (active) activeScreenStreamTypes.add(type) else activeScreenStreamTypes.remove(type)
        when (type) {
            110 -> {
                mainHandler.removeCallbacks(noPictureCheck)
                noPicture = false
                if (active) mainHandler.postDelayed(noPictureCheck, 10_000) else clearMask()
            }
            111 -> centerMap.onStreamChanged(active)
        }
        updateOverlays()
    }

    private fun updateOverlays() {
        val missingFrame = noPicture && 110 in activeScreenStreamTypes
        if (missingFrame) stageStatusView?.setText(R.string.iphone_sent_no_picture)
        connectionPanel?.visibility = if (missingFrame || activeScreenStreamTypes.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun rotation() = videoView?.display?.rotation ?: windowManager.defaultDisplay.rotation
    private fun statusBarShown(): Boolean? = videoView?.let(ViewCompat::getRootWindowInsets)?.isVisible(WindowInsetsCompat.Type.statusBars())

    private val applySize = Runnable {
        val next = pendingSize ?: return@Runnable
        pendingSize = null
        val previous = activeDisplaySize
        activeDisplaySize = next
        layoutVideo(next.width, next.height)
        if (menuOpen || handshakeResetInProgress) return@Runnable
        val session = sessionDisplay
        if (previous == null || (session == null && controller == null)) {
            maybeStartCarPlay()
        } else if (session != null) {
            val bars = listOf("status_bar_height", "navigation_bar_height").sumOf {
                val id = resources.getIdentifier(it, "dimen", "android")
                if (id > 0) resources.getDimensionPixelSize(id) else 0
            }.takeIf { it > 0 } ?: (resources.displayMetrics.heightPixels / 4)
            val compatible = session.rotation == rotation() && session.hideTopBar == hideTopBar && session.hideBottomBar == hideBottomBar &&
                ((session.windowWidth == next.width && abs(next.height - session.windowHeight) in 1..bars) ||
                    statusBarHiddenByAnotherWindow(session, next.width, next.height, statusBarShown()) ||
                    (next.width <= session.windowWidth && next.height <= session.windowHeight))
            if (!compatible) restartCarPlay("Display size changed")
        }
    }

    private fun scheduleDisplaySize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || shuttingDown.get()) return
        val size = DisplaySize(width, height)
        if (size == pendingSize) return
        mainHandler.removeCallbacks(applySize)
        val display = sessionDisplay
        if (activeDisplaySize == size && (display == null ||
                (rotation() == display.rotation && hideTopBar == display.hideTopBar && hideBottomBar == display.hideBottomBar))) {
            pendingSize = null
            maybeStartCarPlay()
        } else {
            pendingSize = size
            mainHandler.postDelayed(applySize, if (activeDisplaySize == null) 0 else 500)
        }
    }

    private var gestureFingerCount = 3
    private var gestureSequenceActive = false
    private var gestureTracking = false
    private var gestureStartX = 0f
    private var gestureStartY = 0f
    private var gestureDirection = 0
    private var downInVideo = false
    private var downX = 0f
    private var downY = 0f
    private var delayedTouch: MotionEvent? = null
    private var delayedLayout: CarPlayVideoLayout? = null
    private val sendHeldTouch = Runnable {
        val event = delayedTouch ?: return@Runnable
        delayedTouch = null
        delayedLayout?.let { controller?.sendTouch(CarPlayTouchMapper.contacts(event, it)) }
        delayedLayout = null
        event.recycle()
    }

    private fun discardTouch() {
        mainHandler.removeCallbacks(sendHeldTouch)
        delayedTouch?.recycle()
        delayedTouch = null
        delayedLayout = null
    }

    private fun releaseTouch() {
        discardTouch()
        controller?.sendTouch(emptyList())
        downInVideo = false
    }

    private fun onHostTouch(view: View, event: MotionEvent): Boolean {
        checkMenu()
        if (menuOpen) return true
        val action = event.actionMasked
        val fit = videoLayout(view.width, view.height)
        if (action == MotionEvent.ACTION_DOWN) {
            gestureSequenceActive = false
            gestureTracking = false
            gestureDirection = 0
            discardTouch()
            downX = event.x
            downY = event.y
            downInVideo = fit.contains(downX, downY)
        }
        if (!gestureSequenceActive && gestureFingerCount > 0 && action == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == gestureFingerCount) {
            releaseTouch()
            gestureTracking = true
            gestureSequenceActive = true
            gestureStartX = (0 until event.pointerCount).sumOf { event.getX(it).toDouble() }.toFloat() / event.pointerCount
            gestureStartY = (0 until event.pointerCount).sumOf { event.getY(it).toDouble() }.toFloat() / event.pointerCount
        }
        if (gestureSequenceActive) {
            when (action) {
                MotionEvent.ACTION_MOVE -> if (gestureDirection == 0 && gestureTracking && gestureFingerCount == event.pointerCount) {
                    val x = (0 until event.pointerCount).sumOf { event.getX(it).toDouble() }.toFloat() / event.pointerCount
                    val y = (0 until event.pointerCount).sumOf { event.getY(it).toDouble() }.toFloat() / event.pointerCount
                    val dy = y - gestureStartY
                    if (abs(dy) >= dp(72) && abs(dy) >= 1.15f * abs(x - gestureStartX)) gestureDirection = if (dy > 0) 1 else -1
                }
                MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount != gestureFingerCount) gestureTracking = false
                MotionEvent.ACTION_POINTER_UP -> gestureTracking = false
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    gestureTracking = false
                    gestureSequenceActive = false
                    if (action == MotionEvent.ACTION_UP) {
                        if (gestureDirection == 1) mainHandler.post { if (!isFinishing && !isDestroyed) openSettingsMenu() }
                        if (gestureDirection == -1 && AirPlayPersistence.loadTemporarySystemBars(this) &&
                            !isInMultiWindowMode && (hideTopBar || hideBottomBar)) {
                            temporaryBars = true
                            applyFullscreenMode()
                            mainHandler.removeCallbacks(restoreBars)
                            mainHandler.postDelayed(restoreBars, 5000)
                        }
                    }
                    gestureDirection = 0
                }
            }
            return true
        }
        if (!downInVideo) return true
        if (gestureFingerCount > 0 && action == MotionEvent.ACTION_DOWN) {
            delayedLayout = fit
            delayedTouch = MotionEvent.obtain(event)
            mainHandler.postDelayed(sendHeldTouch, 80)
            return true
        }
        if (delayedTouch != null) {
            if (action == MotionEvent.ACTION_CANCEL) {
                discardTouch()
                downInVideo = false
                return true
            }
            val slop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
            if ((action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_POINTER_DOWN) &&
                hypot(event.x - downX, event.y - downY) <= slop) {
                delayedTouch?.recycle()
                delayedTouch = MotionEvent.obtain(event)
                return true
            }
            mainHandler.removeCallbacks(sendHeldTouch)
            sendHeldTouch.run()
        }
        controller?.sendTouch(CarPlayTouchMapper.contacts(event, fit))
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) downInVideo = false
        return true
    }

    private var videoView: View? = null
    private var blackCornerOverlay: CarPlayBlackCornerOverlay? = null
    private var gestureOverlay: View? = null
    private var settingsMenu: View? = null
    private var connectionPanel: View? = null
    private var stageStatusView: TextView? = null
    private var connectionInstructionsView: TextView? = null
    private var connectionHelpView: TextView? = null
    private var wifiRecoveryButton: View? = null
    private var startupRetryButton: View? = null
    private var gestureHint: TextView? = null
    private var fpsOverlay: FpsCounterOverlay? = null
    private var pictureBinding: CarPlayPicture.Binding? = null
    private var picturePanel: CarPlayPicturePanel? = null
    private var pictureRequest = 0
    private var menuOpen = false
    private var menuOpenedAt = 0L
    private var temporaryBars = false
    private val restoreBars = Runnable { cancelTemporaryBars() }
    private val menuCheck = Runnable { checkMenu() }

    private val safeArea = CarPlaySafeAreaEditor(this, { CoPlayPalette.of(appNight) },
        { activeDisplaySize }, {}, { visible -> settingsMenu?.visibility = if (visible) View.VISIBLE else View.GONE },
        {}, { appendLog(it) })
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

    private fun buildContentView(): View {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val reserve = !isInMultiWindowMode && (!hideTopBar || !hideBottomBar)
            val space = if (reserve) carPlayHostContentInsets(insets, hideTopBar, hideBottomBar) else Insets.NONE
            view.setPadding(space.left, space.top, space.right, space.bottom)
            if (reserve) {
                connectionPanel?.setPadding(0, 0, 0, 0)
                WindowInsetsCompat.CONSUMED
            } else insets
        }
        val texture = TextureView(this).apply {
            isOpaque = false
            surfaceTextureListener = textureListener
        }
        videoView = texture
        root.addView(texture)
        pictureBinding?.close()
        pictureBinding = CarPlayPicture.Binding(texture)
        observeVideoWindow(texture)
        blackCornerOverlay = CarPlayBlackCornerOverlay(this).also {
            it.radiusDp = if (blackCornerRadiusDp == CarPlayBlackCornerOverlay.IPHONE_MASK) 24 else blackCornerRadiusDp
            root.addView(it)
        }
        gestureOverlay = View(this).also {
            it.isClickable = true
            it.setOnTouchListener(::onHostTouch)
            root.addView(it)
        }
        connectionPanel = buildWaitingPanel().also { root.addView(it) }
        fpsOverlay = FpsCounterOverlay(this, mainHandler) { sink?.liveVideoCounters() }.also {
            root.addView(it.view, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT).apply {
                topMargin = dp(12)
                rightMargin = dp(12)
            })
        }
        settingsMenu = quickSheet().also { it.visibility = View.GONE; root.addView(it) }
        root.addView(safeArea.buildEditor().apply { visibility = View.GONE })
        return root
    }

    private fun buildWaitingPanel(): FrameLayout {
        val palette = CoPlayPalette.of(appNight)
        val colors = WaitingScreenColors.of(appNight)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        fun label(value: String, color: Int): TextView = TextView(this).apply {
            text = value
            gravity = Gravity.CENTER
            setTextColor(color)
            panel.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        fun button(label: Int, kind: CoPlayButtonKind, action: () -> Unit): CoPlayButton =
            CoPlayButton(this).apply {
                setText(label)
                style(kind, palette, overlay = false)
                setOnClickListener { action() }
                panel.addView(this, LinearLayout.LayoutParams(dp(300), dp(64)))
            }

        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_coplay)
            contentDescription = getString(R.string.carplay)
            panel.addView(this, LinearLayout.LayoutParams(dp(88), dp(88)))
        }
        val title = label(getString(R.string.app_name), colors.text)
        title.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val stage = label(getString(R.string.getting_carplay_ready), colors.text)
        stageStatusView = stage
        val instructions = label(getString(normalInstructions()), colors.secondary)
        connectionInstructionsView = instructions
        val help = label("", colors.secondary).apply { visibility = View.GONE }
        connectionHelpView = help
        val wifi = button(R.string.reset_carplay_wi_fi, CoPlayButtonKind.SECONDARY) {
            showCoPlayHome("wireless-recovery")
        }.apply { visibility = View.GONE }
        wifiRecoveryButton = wifi
        val retry = button(R.string.retry_carplay_connection, CoPlayButtonKind.SECONDARY) {
            if (CarPlayBackgroundSession.isOwner(this) && !shuttingDown.get() && !menuOpen && !handshakeResetInProgress) {
                startupRetryBudget.manualRetry()
                startupRetryBudget.resetAttempts()
                failureState.resume()
                startupRetryButton?.visibility = View.GONE
                restartCarPlay(getString(R.string.connecting_to_your_iphone))
            }
        }.apply { visibility = View.GONE }
        startupRetryButton = retry
        val back = button(R.string.back_to_coplay, CoPlayButtonKind.PRIMARY) { showCoPlayHome("home", true) }
        val hint = label(gestureInstructions(), colors.secondary)
        gestureHint = hint

        return object : FrameLayout(this) {
            init {
                isClickable = true
                setBackgroundColor(colors.background)
                addView(panel, LayoutParams(-1, -2, Gravity.CENTER))
                ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                    val space = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    view.setPadding(space.left, space.top, space.right, space.bottom)
                    insets
                }
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
                val h = (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0)
                val scale = ((h / resources.displayMetrics.density - 240f) / 240f).coerceIn(0f, 1f)
                fun interpolate(low: Float, high: Float) = low + (high - low) * scale
                fun distance(low: Int, high: Int) = dp(interpolate(low.toFloat(), high.toFloat()).toInt())
                fun margins(view: View, top: Int, bottom: Int) {
                    (view.layoutParams as LinearLayout.LayoutParams).let {
                        it.topMargin = top
                        it.bottomMargin = bottom
                    }
                }
                panel.setPadding(dp(24), distance(16, 32), dp(24), distance(16, 32))
                logo.layoutParams.apply { width = distance(54, 88); height = width }
                title.textSize = interpolate(26f, 34f)
                margins(title, distance(8, 18), distance(6, 14))
                stage.textSize = interpolate(19f, 22f)
                listOf(instructions, help).forEach {
                    margins(it, distance(8, 14), distance(12, 24))
                    it.textSize = interpolate(15f, 17f)
                }
                listOf(wifi, retry, back).forEach {
                    it.layoutParams.width = minOf(dp(300), maxOf(dp(48), w - dp(48)))
                    it.layoutParams.height = distance(50, 64)
                    it.textSize = interpolate(17f, 18f)
                }
                margins(wifi, 0, dp(12))
                margins(retry, 0, dp(12))
                margins(hint, distance(10, 20), 0)
                hint.textSize = interpolate(12.5f, 13f)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                panel.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                val zoom = if (w > h && panel.measuredHeight > h) h.toFloat() / panel.measuredHeight else 1f
                panel.scaleX = zoom
                panel.scaleY = zoom
            }
        }
    }

    private fun normalInstructions() = if (useWirelessTransport) R.string.keep_your_iphone_nearby_with_bluetooth_and_wi_fi_on_allow
        else R.string.use_a_usb_data_cable_and_unlock_your_iphone_allow_trust_an

    private fun gestureInstructions() = if (gestureFingerCount <= 0) getString(R.string.settings_gesture_disabled_hint)
        else getString(R.string.quick_menu_gesture_hint, gestureFingerCount)

    private fun quickSheet() = QuickControlSheet(this, CoPlayPalette.of(appNight), carPlayNightMode,
        AirPlayPersistence.automaticCarPlayNightMode(this, carPlayNightMode), { mode ->
            AirPlayPersistence.saveCarPlayNightMode(this, mode)
            reloadNightSettings()
        }, { showCoPlayHome("settings", false) }, { showCoPlayHome("home", false) }, {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }, ::exitApplication, { finishSettingsMenu("Settings closed", false) }, darkMode, useWirelessTransport)

    private fun replaceSheet(): FrameLayout? {
        val old = settingsMenu ?: return null
        val parent = old.parent as? FrameLayout ?: return null
        val index = parent.indexOfChild(old)
        val focus = old.findFocus()?.contentDescription
        val sheet = quickSheet().apply { visibility = old.visibility }
        parent.removeViewAt(index)
        parent.addView(sheet, index, old.layoutParams)
        settingsMenu = sheet
        if (focus != null) sheet.post { sheet.descendants.firstOrNull { it.contentDescription == focus }?.requestFocus() }
        return sheet
    }

    private fun openSettingsMenu() {
        if (menuOpen || shuttingDown.get()) return
        cancelTemporaryBars()
        releaseTouch()
        loadPersistedSettings()
        val sheet = replaceSheet() ?: return
        menuOpen = true
        menuOpenedAt = SystemClock.uptimeMillis()
        gestureOverlay?.visibility = View.GONE
        sheet.visibility = View.VISIBLE
        safeArea.hide()
        safeArea.updateSummary()
        mainHandler.removeCallbacks(menuCheck)
        mainHandler.postDelayed(menuCheck, 1500)
    }

    private fun checkMenu() {
        val sheet = settingsMenu
        if (menuOpen && SystemClock.uptimeMillis() - menuOpenedAt >= 1500 &&
            (sheet == null || !sheet.isAttachedToWindow || !sheet.isShown || sheet.width <= 0 || sheet.height <= 0)) {
            finishSettingsMenu("Settings closed", false)
        }
    }

    private fun closePicture() {
        pictureRequest++
        picturePanel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        picturePanel = null
        CarPlayPicture.showOriginal(false)
    }

    private fun openPicturePanel() {
        closePicture()
        releaseTouch()
        val revision = pictureRequest
        val parent = videoView?.parent as? FrameLayout ?: return
        parent.post {
            if (revision == pictureRequest && !isFinishing && !isDestroyed) {
                val width = if (parent.width < dp(800)) maxOf(1, parent.width - dp(32)) else (parent.width * .42f).toInt()
                picturePanel = CarPlayPicturePanel(this, videoView is TextureView, CoPlayPalette.of(appNight), ::closePicture)
                    .also { panel ->
                        parent.addView(panel, FrameLayout.LayoutParams(minOf(dp(460), width),
                            (parent.height - dp(32)).coerceIn(1, dp(606)), Gravity.END or Gravity.TOP).apply {
                            marginEnd = dp(16)
                            topMargin = dp(16)
                        })
                    }
            }
        }
    }

    private fun applyFullscreenMode() {
        val multi = isInMultiWindowMode
        WindowCompat.setDecorFitsSystemWindows(window, multi)
        val bars = WindowInsetsControllerCompat(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        fun apply(type: Int, hide: Boolean) {
            if (!multi && hide && !temporaryBars) bars.hide(type) else bars.show(type)
        }
        apply(WindowInsetsCompat.Type.statusBars(), hideTopBar)
        apply(WindowInsetsCompat.Type.navigationBars(), hideBottomBar)
        (videoView?.parent as? View)?.let(ViewCompat::requestApplyInsets)
    }

    private fun cancelTemporaryBars() {
        mainHandler.removeCallbacks(restoreBars)
        if (temporaryBars) {
            temporaryBars = false
            applyFullscreenMode()
        }
    }

    private val hyKeys = HySiriKeys()
    private val siriPresses = WheelKeyPresses()
    private val mediaPresses = WheelKeyPresses()
    private val siriTiming = WheelSiriKey()
    private val legacyKeys = mutableSetOf<Triple<Int, Int, Int>>()
    private data class SecondPress(val physical: Triple<Int, Int, Int>, val assigned: WheelKey, val session: AirPlaySession,
        val at: Long, val delay: Long)
    private var secondPress: SecondPress? = null
    private var firstInCall = false
    private var doubleSession: AirPlaySession? = null
    private var doubleAssignment: WheelKey? = null
    private var delayedSiri: Runnable? = null
    private fun legacySiri() {
        if (VoiceKeyPair.shared.allowGenericKey(SystemClock.uptimeMillis())) controller?.requestSiri()
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        CarPlayMediaSession.handleHySiriKey(event, hyKeys)?.let { return it || super.dispatchKeyEvent(event) }
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        val first = down && event.repeatCount == 0
        val physical = Triple(event.deviceId, code, event.scanCode)
        val key = WheelKey.of(event)
        val session = activeAirPlaySession
        val custom = WheelZoomSettings.isSiriKey(this, key)
        val generic = CarPlayMediaButton.opensSiri(code)
        val ownsVoice = CarPlayMediaSession.shouldHandleSiriKey(this)
        val broadcast = generic && CarPlayMediaSession.ecarxVoiceKeyActive()
        if ((custom || generic) && !ownsVoice) return super.dispatchKeyEvent(event)
        if (generic && !custom && (session == null || broadcast)) return super.dispatchKeyEvent(event)
        if (physical in legacyKeys) {
            if (up) { legacyKeys.remove(physical); legacySiri() }
            return true
        }
        if (siriPresses.hasConsumedPress(physical)) {
            siriPresses.filter(physical, down, first) { WheelZoomKeys.Action.PASS }
            return true
        }
        val calling = inCall(this)
        if ((down || up) && (WheelZoomSettings.mediaPlayPause(this) || mediaPresses.hasConsumedPress(physical))) {
            val handled = mediaPresses.filter(physical, down, first) {
                if (session == null || calling || !WheelZoomSettings.isMediaPlayPauseKey(this, key)) WheelZoomKeys.Action.PASS
                else {
                    if (CarPlayMediaButton.forKeyCode(code) == null || !CarPlayMediaSession.isMediaCenterActive(controller))
                        sendMedia(CarPlayMediaButton.PLAY_PAUSE, "assigned-wheel-key")
                    WheelZoomKeys.Action.CONSUME
                }
            }
            if (handled != WheelZoomKeys.Action.PASS) return true
        }
        if (!menuOpen && AndroidTvInputMode.shouldUseKnobAsPrimaryInput(this) && CarPlayRemoteKeys.dispatch(event, controller)) return true
        val assignment = WheelZoomSettings.key(this, WheelZoomSettings.Role.SIRI)
        val double = WheelZoomSettings.siriDoublePress(this) && WheelZoomSettings.siriKey(this)
        if (session !== doubleSession || assignment != doubleAssignment || (!double && (secondPress != null || firstInCall))) {
            secondPress = null
            firstInCall = false
            siriTiming.reset()
            doubleSession = session
            doubleAssignment = assignment
        }
        if (custom && double && session != null && !broadcast && (up || down)) {
            if (first && secondPress?.physical == physical) secondPress = null
            if (WheelKeyService.observedDoubleSiri(event)) {
                if (first) siriTiming.reset()
                firstInCall = false
                secondPress = null
            }
            else if (first) {
                when (siriTiming.onDoublePress(event.eventTime, WheelZoomSettings.siriDoublePressIntervalMillis(this).toLong())) {
                    WheelSiriKey.DoublePressAction.FIRST -> firstInCall = calling
                    WheelSiriKey.DoublePressAction.CONFIRMED -> {
                        if (!firstInCall) secondPress = SecondPress(physical, key, session, event.eventTime, WheelZoomSettings.siriTriggerDelayMillis(this).toLong())
                        firstInCall = false
                    }
                    WheelSiriKey.DoublePressAction.REPEAT -> Unit
                }
            } else if (up) secondPress?.takeIf { it.physical == physical }?.let { press ->
                secondPress = null
                if (event.eventTime - press.at in 0..WheelSiriKey.MAX_SECOND_PRESS_MILLIS) {
                    delayedSiri?.let(mainHandler::removeCallbacks)
                    delayedSiri = Runnable {
                        if (CarPlayMediaSession.shouldHandleSiriKey(this) && WheelZoomSettings.siriDoublePress(this) &&
                            WheelZoomSettings.isSiriKey(this, press.assigned) && activeAirPlaySession === press.session && !inCall(this))
                            controller?.requestSiri()
                    }.also { mainHandler.postDelayed(it, press.delay) }
                }
            }
            return !calling || super.dispatchKeyEvent(event)
        }
        if (custom && (up || down)) {
            val result = siriPresses.filter(physical, down, first) {
                if (session == null || calling) WheelZoomKeys.Action.PASS
                else {
                    if (!broadcast && siriTiming.opens(event.eventTime)) controller?.requestSiri()
                    WheelZoomKeys.Action.CONSUME
                }
            }
            return result != WheelZoomKeys.Action.PASS || super.dispatchKeyEvent(event)
        }
        if ((down || up) && session != null && !calling && CarPlayMediaSession.managesVehicleKeys()) {
            val press = EcarxSwKey.resolve(AirPlayPersistence.preferences(this), code)
            if (press != null && (!press.siri || ownsVoice)) {
                if (first && !(press.isMedia && CarPlayMediaSession.isMediaCenterActive(controller))) sendWheel(code, press, "ecarx-key")
                return true
            }
        }
        if (down || up) CarPlayMediaButton.forCarPlayWindow(code, session != null, calling)?.let {
            if (first && !CarPlayMediaSession.isMediaCenterActive(controller)) sendMedia(it, "wheel-key")
            return true
        }
        if (generic && session != null && (up || down)) {
            if (down) legacyKeys.add(physical) else if (up) legacySiri()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
    private fun sendWheel(code: Int, press: EcarxSwKey.Press, source: String): Boolean = when {
        press.siri -> CarPlayMediaSession.onExternalSiriKey(code)
        press.callIndex != null -> controller?.sendTelephonyPress(press.callIndex!!) == true
        press.mediaIndex != null -> sendMedia(press.mediaIndex!!, source)
        else -> false
    }
    private var wheelHandle: EcarxSwKeyIntercept.Handle? = null
    private var callReceiver: BroadcastReceiver? = null
    private fun unregisterEcarxSteeringWheel() {
        wheelHandle?.release()
        wheelHandle = null
        callReceiver?.let { unregisterReceiver(it) }
        callReceiver = null
    }
    private fun registerEcarxSteeringWheel() {
        unregisterEcarxSteeringWheel()
        if (!CarPlayMediaSession.managesVehicleKeys()) return
        val prefs = AirPlayPersistence.preferences(this)
        fun eligible(code: Int): Boolean {
            if (activeAirPlaySession == null || inCall(this)) return false
            val custom = WheelZoomSettings.isSiriKeyCode(this, code)
            val press = EcarxSwKey.resolve(prefs, code)
            val voice = custom || press?.siri == true
            if (voice && (!CarPlayMediaSession.shouldHandleSiriKey(this) ||
                (CarPlayMediaButton.opensSiri(code) && CarPlayMediaSession.ecarxVoiceKeyActive()))) return false
            return true
        }
        fun dispatch(code: Int) {
            if (!eligible(code)) return
            if (WheelZoomSettings.isSiriKeyCode(this, code)) CarPlayMediaSession.onExternalSiriKey(code)
            else EcarxSwKey.resolve(prefs, code)?.let {
                if (!it.isMedia || !CarPlayMediaSession.isMediaCenterActive(controller)) sendWheel(code, it, "ecarx-sw-key")
            }
        }
        if (EcarxCapabilities.detect(this).identified) wheelHandle = EcarxSwKeyIntercept.register(this, object : EcarxSwKeyIntercept.Listener {
            override fun onKeyPressed(keyCode: Int): Boolean {
                if (!eligible(keyCode)) return false
                mainHandler.post { dispatch(keyCode) }
                return true
            }
            override fun onKeyReleased(keyCode: Int): Boolean = eligible(keyCode) &&
                (WheelZoomSettings.isSiriKeyCode(this@CarPlayHostActivity, keyCode) || EcarxSwKey.actionFor(prefs, keyCode) != null)
        }, "carplay")
        callReceiver = EcarxKeyBroadcasts.registerCall(this) { mainHandler.post { dispatch(CarPlayMediaButton.ECARX_ANSWER_8003) } }
        runCatching {
            val matches = packageManager.queryIntentActivities(Intent(Intent.ACTION_ASSIST).addCategory(Intent.CATEGORY_DEFAULT), 0)
            appendLog("Voice assistant=" + Settings.Secure.getString(contentResolver, "assistant") + " handlers=" + matches.size)
        }.onFailure { appendLog("Voice assistant lookup failed " + it.javaClass.simpleName) }
    }
}
