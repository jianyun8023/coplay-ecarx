// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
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
import run.jianyun.coplay.ui.components.CockpitHeroMedallionView
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.home.HomeMusicCard
import run.jianyun.coplay.ui.home.HomeNavigationCard
import run.jianyun.coplay.ui.home.HomePane
import run.jianyun.coplay.ui.home.HomeVehicleBasicsCard
import run.jianyun.coplay.ui.home.HomeVehicleMetric
import run.jianyun.coplay.ui.home.HomeVehicleMetricPickerDialog
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry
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

/** DiAuto's visual language, with a connection flow for an independent CarPlay receiver. */
class CoPlayActivity : ComponentActivity(), AppAppearanceOwner {
    internal val updates = CoPlayUpdates(this) { aboutOnly ->
        if (!aboutOnly || (page == "settings" && settingsCategory == SettingsCategory.ABOUT)) render()
    }
    private val hySiriKeys = HySiriKeys()
    private var hySiriBackgroundExpanded = false
    private val handler = Handler(Looper.getMainLooper())
    private var appNight = true
    override val currentAppNight: Boolean get() = appNight
    private var palette = CoPlayPalette.DARK
    private var appearanceObserverRemoval: (() -> Unit)? = null
    private var appearanceUpdatesResumed = false
    private var appearanceRenderPending = false
    private var appearanceButtonFocusPending = false
    private var windowLearning: WindowKeyLearning? = null
    private val windowLearningPresses = WheelKeyPresses()
    private val endWindowLearning = Runnable { cancelKeyLearning() }
    // ECARX steering-wheel key learning (the reference app's SWKeyActivity): an action pending a key press.
    private var ecarxSwLearning: run.jianyun.coplay.airplay.EcarxSwKey.Action? = null
    private var ecarxSwLearningDone: ((Int) -> Unit)? = null
    private var ecarxSwLearningCancelled: (() -> Unit)? = null
    private val endEcarxSwLearning = Runnable { cancelEcarxSwLearning() }
    private var ecarxSwKeyHandle: run.jianyun.coplay.hud.EcarxSwKeyIntercept.Handle? = null
    private var page = "home"
    private var settingsCategory = SettingsCategory.CONNECTION
    private var connectionSettingsReturnCategory: SettingsCategory? = null
    private var setupStep = SetupGuide.STEP_CONNECTION
    private var setupFromSettings = false
    private var customWheelKeysExpanded = false
    private var audioTuningExpanded = false
    private var settingsSectionFilter: Set<SettingsSection>? = null
    private var clusterSafeAreaDialog: Dialog? = null
    private var clusterContentRequestVersion = 0L
    private var pendingCarHotspotSetup = false
    private var manualHotspotControls: ManualHotspotControls? = null
    private var hotspotProbeControls: HotspotProbeControls? = null
    private var hotspotProbeDialog: Dialog? = null
    @Volatile private var hotspotStartupRunning = false
    @Volatile private var projectionRequested = false
    private var setupError: String? = null
    private var status: TextView? = null
    private var homeCardTitle: TextView? = null
    private var homeConnectionHint: TextView? = null
    private var homeConnectedHint: TextView? = null
    private var homeLastProblem: TextView? = null
    private var homeStatusDot: View? = null
    private var homeStatusBadgeText: TextView? = null
    private var homeStatusBadge: LinearLayout? = null
    private var homeHeroMedallion: CockpitHeroMedallionView? = null
    private var homeDeviceValue: TextView? = null
    private var homeLinkValue: TextView? = null
    private var homeNavigationCard: HomeNavigationCard? = null
    private var homeMusicCard: HomeMusicCard? = null
    private var homeVehicleCard: HomeVehicleBasicsCard? = null
    private var railStatusDot: View? = null
    private var railStatusText: TextView? = null
    private var railStatusSubText: TextView? = null
    private var railStatusChevron: ImageView? = null
    private var railFooterCard: LinearLayout? = null
    private var homeVehicleTelemetry: HomeVehicleTelemetry? = null
    private var homeVehicleSnapshot = HomeVehicleTelemetry.Snapshot()
    private var homeVehiclePickerDialog: AlertDialog? = null
    private val homeGlanceListener: (CarPlayGlance.Snapshot) -> Unit = { snapshot ->
        handler.post {
            if (!isFinishing && !isDestroyed) {
                homeNavigationCard?.bind(snapshot)
                homeMusicCard?.bind(CarPlayMediaSession.uiSnapshot(), snapshot)
            }
        }
    }
    private val homeMediaListener: (CarPlayMediaSession.NowPlayingUiSnapshot) -> Unit = { media ->
        handler.post {
            if (!isFinishing && !isDestroyed) {
                homeMusicCard?.bind(media, CarPlayGlance.snapshot())
            }
        }
    }
    private var connectButton: Button? = null
    private var disconnectButton: Button? = null
    private var lastRunning: Boolean? = null
    private var pendingWireless = false
    private var bluetoothSettingsVisited = false
    private var initialLaunch = true
    private var notificationTransport = true
    private var exportInProgress = false
    private var usbPermissionOperation: UsbPermissionSetup.Operation? = null
    private var usbPermissionDialog: AlertDialog? = null
    internal var usbPermissionOperationFactory: (Context) -> UsbPermissionSetup.Operation = {
        UsbPermissionSetup.Operation(it.applicationContext)
    }
    private var navigationStreamType = 14
    private var testToneTrack: AudioTrack? = null
    private var toneStop: Runnable? = null
    private var exportButton: Button? = null
    private var rootScroll: ScrollView? = null
    private var settingsRailScroll: ScrollView? = null
    // Kept across renders so a rebuilt rail starts at the spacing that last fitted.
    private var settingsRailSpacing = SettingsLayoutPolicy.RailSpacing(SettingsLayoutPolicy.RAIL_ITEM_DP, SettingsLayoutPolicy.RAIL_GAP_DP)
    private var reconnectBar: View? = null
    private var readinessCard: LinearLayout? = null
    private var searchIndexSink: MutableList<String>? = null
    private var settingsSearchBox: EditText? = null
    private var settingsSearchPopup: PopupWindow? = null
    private var settingsSearchIndex: List<SettingsSearchResult>? = null
    private var settingsSearchQuery = ""
    private var settingsSearchExpanded = false
    private var settingsSearchJob: Job? = null
    private var searchIndexJobs: MutableList<Job>? = null
    private val settingsQueryJobs = mutableListOf<Job>()
    private var settingsSearchRestoreFocus = false
    private var renderedReadiness: SettingsReadiness? = null
    private var renderedPage: String? = null
    private var renderedSettingsCategory: SettingsCategory? = null
    private var pendingScrollY: Int? = null
    private var pendingRailScrollY: Int? = null
    private var pendingRailFocus = false
    @Volatile private var backupServer: SettingsBackupServer? = null
    @Volatile private var backupEndpoint: SettingsBackupEndpoint? = null
    /** The Settings category that opened the phone page, and the one to go back to. */
    private var backupOpenedFrom = SettingsCategory.ABOUT
    @Volatile private var backupSummary: String? = null
    private var carButtonCard: LinearLayout? = null
    private var hotspotStartupResult: CarHotspotTethering.Result? = null
    private var hotspotStartupPhase: CarHotspotSetup.Phase? = null
    private var hotspotConnectSource: ConnectionTraceSource? = null
    private var hotspotEntryChecked = false
    private var lastMobileNetworkReady: Boolean? = null
    internal var prepareHotspot: (() -> Boolean, (CarHotspotSetup.Phase) -> Unit) -> CarHotspotTethering.Result = { cancelled, progress ->
        CarHotspotSetup.prepare(applicationContext, cancelled, progress) {
            SettingsActionDiagnostics.record(applicationContext, SettingsActionDiagnostics.Action.MANUAL_HOTSPOT, it)
        }
    }
    @Volatile private var startupHotspotCancelled = false
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        connect(notificationTransport)
    }
    private val tick = object : Runnable {
        override fun run() {
            refreshStatus()
            if (CarHotspotSettings.enabled(this@CoPlayActivity) &&
                (page == "home" || page == "connection" || page == "setup")) {
                val ready = CarHotspotSetup.networkReady(this@CoPlayActivity)
                if (ready != lastMobileNetworkReady) {
                    lastMobileNetworkReady = ready
                    render()
                }
            }
            handler.postDelayed(this, 1000)
        }
    }
    private val appearancePoll = object : Runnable {
        override fun run() {
            checkForAppearanceChange()
            if (appearanceUpdatesResumed) handler.postDelayed(this, APPEARANCE_POLL_MILLIS)
        }
    }
    private val bluetoothPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) choosePhone() else permissionHelp(getString(R.string.nearby_devices), getString(R.string.allow_nearby_devices_so_diplay_can_connect_to_your_paired))
    }
    private val bluetoothAutoConnectPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (CoPlayPreferences.phoneAddress(this) == null) choosePhone()
        } else {
            CoPlayPreferences.saveConnectOnPhoneBluetooth(this, false)
            render()
            permissionHelp(getString(R.string.nearby_devices), getString(R.string.allow_nearby_devices_so_diplay_can_connect_to_your_paired))
        }
    }
    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasPreciseLocation()) {
            applyLocationReporting(true)
        } else {
            render()
            permissionHelp(getString(R.string.location), getString(R.string.allow_precise_location_for_diplay_in_the_head_unit_s_app_p))
        }
    }
    private val iconPicker = registerForActivityResult(ActivityResultContracts.GetContent(), ::cropIcon)
    private val iconDocumentPicker = registerForActivityResult(ActivityResultContracts.OpenDocument(), ::cropIcon)
    private fun cropIcon(uri: Uri?) {
        if (uri != null) iconCrop.launch(Intent(this, ImageCropActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    private val iconCrop = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        refreshCarButton()
        carButtonSaved()
    }
    private val mfiIdentityDocumentPicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::importMfiIdentity)
    private val mfiIdentityContentPicker =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents(), ::importMfiIdentity)
    // Pickers that ignore multiple selection return one file; the next pick completes the pair.
    private var pendingMfiIdentityFile: Uri? = null
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportDiagnostics(uri)
    }
    // Android 9: storage access puts the report in the visible Downloads/CoPlay folder.
    // A denial still saves the report, only in CoPlay's own storage.
    private val reportStoragePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        exportDiagnostics()
    }

    private var languagePreferenceAtCreate = AppLocale.SYSTEM

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.LAUNCHER_CREATE,
            AirPlayPersistence.loadWirelessHotspotMode(this))
        // Back on the home page finishes this activity while the session runs on, so the icon lands here.
        if (savedInstanceState == null && isLauncherIntent(intent) && CarPlayBackgroundSession.hasSession()) {
            openProjection(); finish(); return
        }
        scheduleBackgroundUpdateChecks()
        updates.availableUpdate = UpdateAvailability.available(this, appBuildNumber())
        AppLocale.enforce(this)
        refreshAppearance()
        rememberLaunchAppearance()
        languagePreferenceAtCreate = AppLocale.preference(this)
        PhoneAudioRoute.attach(applicationContext)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyWindowAppearance()
        setupError = authenticationSetupError(AirPlayPersistence.loadMfiTarget(this))
        // A previous process may have died while the Bluetooth profiles were yielded. Recover on
        // every launch, not only after a boot or an authentication failure.
        CarBluetoothProfileGuard.recoverIfStale(this)
        val app = applicationContext
        Thread({ NavigationOutputs.onAppOpened(app) }, "coplay-ecarx-startup").start()
        pendingCarHotspotSetup = savedInstanceState?.getBoolean("pending_car_hotspot") ?: false
        settingsCategory = savedInstanceState?.getString("settings_category")
            ?.let { runCatching { SettingsCategory.valueOf(it) }.getOrNull() }
            ?: SettingsCategory.CONNECTION
        connectionSettingsReturnCategory = savedInstanceState?.getString("connection_settings_return_category")
            ?.let { runCatching { SettingsCategory.valueOf(it) }.getOrNull() }
        setupStep = savedInstanceState?.getInt("setup_step") ?: SetupGuide.STEP_CONNECTION
        setupFromSettings = savedInstanceState?.getBoolean("setup_from_settings") ?: false
        page = savedInstanceState?.getString("page") ?: requestedPage(intent)
            ?: when {
                setupError == null && SetupGuide.shouldOpenOnLaunch(SetupGuide.seen(this),
                    CoPlayPreferences.phoneAddress(this) != null) -> "setup"
                setupError == null && !CarPlayBackgroundSession.hasSession() &&
                    CoPlayPreferences.autoConnect(this) &&
                    (!CoPlayPreferences.autoConnectWireless(this) || CoPlayPreferences.phoneAddress(this) != null) ->
                    "carplay-starting"
                else -> "home"
            }
        render()
        handleWirelessRecovery()
        if (consumeBluetoothAutoConnectIntent(intent)) {
            if (initialLaunch) {
                initialLaunch = false
                startCarHotspotOnLaunch()
            }
            handler.post { connectWithSource(true, ConnectionTraceSource.PHONE_ACL) }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page != "home") navigateBack()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        connectionSettingsReturnCategory = null
        // CarPlay runs in its own task, so the launcher icon resumes this one. Settings opened from
        // CarPlay carry a "page" extra, which isLauncherIntent rejects.
        if (isLauncherIntent(intent) && CarPlayBackgroundSession.hasSession()) {
            page = "home"; render(); openProjection(); return
        }
        page = requestedPage(intent) ?: "home"; render()
        handleWirelessRecovery()
        if (consumeBluetoothAutoConnectIntent(intent)) {
            if (initialLaunch) {
                initialLaunch = false
                startCarHotspotOnLaunch()
            }
            handler.post { connectWithSource(true, ConnectionTraceSource.PHONE_ACL) }
        }
    }
    private fun consumeBluetoothAutoConnectIntent(intent: Intent): Boolean {
        val requested = intent.getStringExtra(PhoneBluetoothReceiver.EXTRA_AUTO_CONNECT) == PhoneBluetoothReceiver.launchToken
        intent.removeExtra(PhoneBluetoothReceiver.EXTRA_AUTO_CONNECT)
        if (!requested) return false
        val event = when {
            !CoPlayPreferences.connectOnPhoneBluetooth(this) -> ConnectionTraceEvent.OPT_OUT
            CoPlayPreferences.phoneAddress(this) == null -> ConnectionTraceEvent.NO_SELECTION
            setupError != null -> ConnectionTraceEvent.SETUP_BLOCKED
            CarPlayBackgroundSession.hasSession() || CarPlayScreen.current() != null -> ConnectionTraceEvent.OWNER_PRESENT
            else -> ConnectionTraceEvent.INTENT_ACCEPTED
        }
        ConnectionDiagnostics.record(this, ConnectionTraceSource.PHONE_ACL, event)
        return event == ConnectionTraceEvent.INTENT_ACCEPTED
    }
    override fun onSaveInstanceState(outState: Bundle) {
        // The launch screen only stands for an automatic connection of this instance; a recreated one
        // may find nothing left to start, and would show its spinner with no way out.
        outState.putString("page", if (page == "carplay-starting") "home" else page)
        outState.putString("settings_category", settingsCategory.name)
        connectionSettingsReturnCategory?.let { outState.putString("connection_settings_return_category", it.name) }
        outState.putBoolean("pending_car_hotspot", pendingCarHotspotSetup)
        outState.putInt("setup_step", setupStep)
        outState.putBoolean("setup_from_settings", setupFromSettings)
        super.onSaveInstanceState(outState)
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance()
        render()
    }

    private fun openOverlayPermission() {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        if (runCatching { startActivity(intent) }.isFailure) {
            android.widget.Toast.makeText(this, R.string.center_map_no_permission_screen, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        // Results from the image picker and crop screens arrive before onResume.
        AppLocale.enforce(this)
        CenterMapOverlay.onCoPlayScreenShown()
        LauncherBubble.attach(this)
        LauncherBubble.onAppScreenShown()
        CarPlayGlance.addListener(homeGlanceListener)
        CarPlayMediaSession.addUiListener(homeMediaListener)
        val currentGlance = CarPlayGlance.snapshot()
        homeNavigationCard?.bind(currentGlance)
        homeMusicCard?.bind(CarPlayMediaSession.uiSnapshot(), currentGlance)
        ensureHomeVehicleTelemetry().start()
        refreshHomeVehicleCard()
    }

    override fun onStop() {
        CarPlayGlance.removeListener(homeGlanceListener)
        CarPlayMediaSession.removeUiListener(homeMediaListener)
        homeVehicleTelemetry?.stop()
        homeVehiclePickerDialog?.dismiss()
        homeVehiclePickerDialog = null
        cancelUsbPermissionSetup()
        clusterSafeAreaDialog?.dismiss()
        startupHotspotCancelled = true
        hotspotConnectSource = null
        manualHotspotControls?.cancelPending()
        hotspotProbeControls?.cancelPending()
        projectionRequested = false
        super.onStop()
        if (!isFinishing && !isChangingConfigurations) {
            CenterMapOverlay.scheduleShow()
            LauncherBubble.scheduleShow()
        }
    }

    override fun onResume() {
        super.onResume()
        CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.LAUNCHER_RESUME,
            AirPlayPersistence.loadWirelessHotspotMode(this))
        WheelKeyService.restoreIfNeeded(this)
        applyFullscreenMode()
        // Returning from another activity can bring the head unit's own density back.
        if (AppLocale.enforce(this)) render()
        if (Build.VERSION.SDK_INT < 33 && AppLocale.preference(this) != languagePreferenceAtCreate) {
            recreate()
            return
        }
        handler.removeCallbacks(tick); handler.post(tick)
        // Back with the hotspot access now allowed: the start-up attempt that lacked it runs again.
        if (hotspotStartupResult == CarHotspotTethering.Result.PERMISSION_REQUIRED && CarHotspotTethering.permitted(this)) {
            hotspotStartupResult = null
            startupHotspotCancelled = false
            startCarHotspotOnLaunch()
        }
        // The background check runs two minutes after opening, usually while CarPlay is in front: what it
        // found shows when CoPlay comes back, not only after the activity is created again.
        updates.availableUpdate = UpdateAvailability.available(this, appBuildNumber())
        // Back from the car settings: refresh the car hotspot reminder on the home page.
        if (!initialLaunch &&
            (page == "home" || page == "settings" || page == "connection" || page == "setup")) render()
        startAppearanceUpdates()
        if (initialLaunch) {
            initialLaunch = false
            startCarHotspotOnLaunch()
            val shouldAutoConnect = setupError == null && !CarPlayBackgroundSession.hasSession() &&
                CoPlayPreferences.autoConnect(this) && requestedPage(intent) == null && page != "setup"
            if (shouldAutoConnect) {
                // The same-LAN backend already waits for the interface/IP, so a blind 5s
                // launch delay only hides useful work. A manually managed car hotspot can be
                // started by the OEM after our Activity: wait for its ON state, but preserve
                // the original bounded fallback for unknown/off framework states.
                val wireless = CoPlayPreferences.autoConnectWireless(this)
                if (page == "home" &&
                    (!wireless || CoPlayPreferences.phoneAddress(this) != null)) {
                    page = "carplay-starting"
                    render()
                }
                val mode = AirPlayPersistence.loadWirelessHotspotMode(this)
                val plan = LaunchAutoConnectPolicy.plan(wireless, mode, autoHotspotWanted())
                val scheduledAt = SystemClock.elapsedRealtime()
                fun dispatch() {
                    if (isFinishing || isDestroyed || CarPlayBackgroundSession.hasSession()) return
                    if (plan == LaunchAutoConnectPolicy.Plan.WAIT_FOR_CAR_HOTSPOT) {
                        val hotspotOn = runCatching {
                            run.jianyun.coplay.network.CarHotspotStatus.isEnabled(this)
                        }.getOrNull()
                        val delay = LaunchAutoConnectPolicy.carHotspotDelayMillis(
                            hotspotOn, SystemClock.elapsedRealtime() - scheduledAt)
                        if (delay > 0) {
                            handler.postDelayed({ dispatch() }, delay)
                            return
                        }
                    }
                    CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.AUTO_CONNECT_DISPATCH, mode)
                    connectWithSource(wireless, ConnectionTraceSource.APP_LAUNCH)
                }
                handler.postDelayed({ dispatch() },
                    if (plan == LaunchAutoConnectPolicy.Plan.LEGACY_DELAY)
                        LaunchAutoConnectPolicy.LEGACY_DELAY_MILLIS else 0L)
            }
        }
    }
    override fun onPause() {
        appearanceUpdatesResumed = false
        appearanceObserverRemoval?.invoke()
        appearanceObserverRemoval = null
        handler.removeCallbacks(appearancePoll)
        cancelKeyLearning()
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        CarPlayGlance.removeListener(homeGlanceListener)
        CarPlayMediaSession.removeUiListener(homeMediaListener)
        homeVehicleTelemetry?.stop()
        homeVehicleTelemetry = null
        homeVehiclePickerDialog?.dismiss()
        homeVehiclePickerDialog = null
        invalidateCarHotspotConfig()
        settingsSearchPopup?.dismiss()
        appearanceObserverRemoval?.invoke()
        appearanceObserverRemoval = null
        handler.removeCallbacks(appearancePoll)
        manualHotspotControls?.close()
        hotspotProbeDialog?.dismiss()
        hotspotProbeControls?.close()
        cancelUsbPermissionSetup()
        cancelKeyLearning()
        cancelEcarxSwLearning()
        stopBackupServer()
        super.onDestroy()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        applyFullscreenMode()
        render()
    }

    private val isCompactLayout: Boolean
        // Window size only: a multi-window task can fill the whole screen, and in multi-window the
        // configuration already reports the window's own size.
        get() = resources.configuration.screenWidthDp < 550 ||
            resources.configuration.screenHeightDp < 450

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreenMode()
        // Some head units put their own density back without any other callback.
        if (hasFocus && AppLocale.enforce(this)) render()
    }

    private fun applyFullscreenMode() {
        val multiWindow = Build.VERSION.SDK_INT >= 24 && isInMultiWindowMode
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = palette.systemBarIconsAreDark
            isAppearanceLightNavigationBars = palette.systemBarIconsAreDark
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (AirPlayPersistence.loadHideTopBar(this@CoPlayActivity) && !multiWindow) {
                hide(WindowInsetsCompat.Type.statusBars())
            } else {
                show(WindowInsetsCompat.Type.statusBars())
            }
            if (AirPlayPersistence.loadHideBottomBar(this@CoPlayActivity) && !multiWindow) {
                hide(WindowInsetsCompat.Type.navigationBars())
            } else {
                show(WindowInsetsCompat.Type.navigationBars())
            }
        }
        ViewCompat.requestApplyInsets(window.decorView)
    }

    private val isExpandedSettingsLayout: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private data class FocusSnapshot(
        val tag: Any?,
        val contentDescription: String?,
        val label: String?,
    )

    private fun focusLabel(view: View): String? = when (view) {
        is TextView -> view.text?.toString()
        is ViewGroup -> descendants(view).filterIsInstance<TextView>()
            .firstOrNull { it.text.isNotEmpty() }?.text?.toString()
        else -> null
    }

    private fun render() = render(appearanceOnly = false)

    private fun render(appearanceOnly: Boolean, preferredFocusTag: Any? = null) {
        settingsQueryJobs.forEach { it.cancel() }
        settingsQueryJobs.clear()
        if (page != "connection" && page != "setup" && (page != "settings" || settingsCategory != SettingsCategory.CONNECTION)) hotspotEntryChecked = false
        AppLocale.enforce(this)
        refreshAppearance()
        applyWindowAppearance()
        // A pending assignment belongs to the widgets being replaced, never to another page.
        if (!appearanceOnly) cancelKeyLearning()
        // The backup server lives only while its page is shown, however the driver left it.
        if (page != "backup" && backupServer != null) stopBackupServer()
        val focusSnapshot = if (appearanceOnly) {
            currentFocus?.let { focused ->
                FocusSnapshot(
                    tag = preferredFocusTag ?: focused.tag,
                    contentDescription = focused.contentDescription?.toString(),
                    label = focusLabel(focused),
                )
            } ?: preferredFocusTag?.let { FocusSnapshot(it, null, null) }
        } else null
        // A restore still waiting for layout keeps its target: the old page was never laid out.
        val sameDestination = renderedPage == page &&
            (page != "settings" || renderedSettingsCategory == settingsCategory)
        val previousScrollY = (pendingScrollY ?: rootScroll?.scrollY)?.takeIf { sameDestination }
        // The rail is one destination even when its selected category changes.
        val keepRailPosition = renderedPage == "settings" && page == "settings"
        val previousRailScrollY = (pendingRailScrollY ?: settingsRailScroll?.scrollY)
            ?.takeIf { keepRailPosition }
        val restoreRailFocus = keepRailPosition &&
            (pendingRailFocus || settingsRailScroll?.hasFocus() == true)
        settingsRailScroll = null
        // The results hang off the old header; the new header reopens them if the search continues.
        settingsSearchPopup?.dismiss()
        settingsSearchPopup = null
        settingsSearchRestoreFocus = settingsSearchRestoreFocus ||
            (settingsSearchExpanded && settingsSearchBox?.hasFocus() == true)
        settingsSearchBox = null
        if (page != "settings") clearSettingsSearchState()
        status = null; homeConnectionHint = null; homeConnectedHint = null; homeLastProblem = null; connectButton = null; disconnectButton = null; lastRunning = null; carButtonCard = null
        homeStatusDot = null; homeStatusBadgeText = null; homeStatusBadge = null; homeHeroMedallion = null
        homeDeviceValue = null; homeLinkValue = null; homeNavigationCard = null; homeMusicCard = null; homeVehicleCard = null
        railStatusDot = null; railStatusText = null; railStatusSubText = null; railStatusChevron = null; railFooterCard = null
        reconnectBar = null
        readinessCard = null
        exportButton = null
        val compact = isCompactLayout
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; clipToPadding = false }
        rootScroll = scroll
        val content = column()
        val header = if (page == "settings") settingsHeader(compact) else standardHeader(compact)
        val root: View = if (page == "settings" && isExpandedSettingsLayout) {
            content.setPadding(dp(28), dp(22), dp(28), dp(36))
            scroll.addView(
                MaxWidthSettingsContainer(this).apply {
                    addView(
                        content,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                },
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL,
                ),
            )
            settingsCategoryContent(content)
            expandedSettingsShell(header, scroll)
        } else if (page == "home" && !compact) {
            scroll.addView(content)
            content.setPadding(dp(32), dp(24), dp(32), dp(28))
            home(content)
            column().apply {
                setBackgroundColor(BG)
                addView(
                    column().apply {
                        setBackgroundColor(palette.railSurface)
                        setPadding(dp(28), dp(14), dp(28), dp(14))
                        addView(header)
                    },
                    LinearLayout.LayoutParams(-1, -2),
                )
                addView(CoPlaySurfaceViews.dividerView(this@CoPlayActivity, palette))
                addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            }
        } else {
            scroll.addView(content)
            if (compact) content.setPadding(dp(12), dp(10), dp(12), dp(12))
            else content.setPadding(dp(32), dp(24), dp(32), dp(32))
            content.addView(header)
            content.addView(space(when {
                compact && (page == "settings" || page == "home") -> SETTINGS_BLOCK_GAP_DP
                compact -> 8
                else -> 24
            }))
            if (page == "settings") content.addView(reconnectBar(), LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(SETTINGS_BLOCK_GAP_DP)
            })
            when (page) {
                "connection" -> connectionSetup(content)
                "setup" -> setupGuide(content)
                "settings" -> {
                    content.addView(settingsRail())
                    content.addView(space(SETTINGS_BLOCK_GAP_DP))
                    settingsCategoryContent(content)
                }
                "backup" -> backup(content)
                "carplay-starting" -> {
                    val panel = column().apply { gravity = Gravity.CENTER }
                    panel.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_coplay)
                        contentDescription = getString(R.string.carplay_icon)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }, LinearLayout.LayoutParams(dp(112), dp(112)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                    panel.addView(label(getString(R.string.connecting_to_your_iphone), 26, TEXT, true).apply {
                        gravity = Gravity.CENTER
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
                    panel.addView(ProgressBar(this), LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = dp(24)
                    })
                    content.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))
                }
                else -> home(content)
            }
            scroll
        }
        // Keep the background full screen, but all controls inside the camera and
        // visible system/keyboard bounds. Insets are physical pixels, not scaled dp.
        val baseLeft = root.paddingLeft
        val baseTop = root.paddingTop
        val baseRight = root.paddingRight
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(baseLeft + safe.left, baseTop + safe.top,
                baseRight + safe.right, baseBottom + safe.bottom)
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
        renderedPage = page
        renderedSettingsCategory = settingsCategory.takeIf { page == "settings" }
        refreshStatus()
        focusSnapshot?.let { snapshot ->
            root.doOnLayout {
                descendants(root).firstOrNull { candidate ->
                    candidate.isFocusable && when {
                        snapshot.tag != null -> candidate.tag == snapshot.tag
                        snapshot.contentDescription != null ->
                            candidate.contentDescription?.toString() == snapshot.contentDescription
                        snapshot.label != null -> focusLabel(candidate) == snapshot.label
                        else -> false
                    }
                }?.requestFocus()
            }
        }
        pendingScrollY = previousScrollY
        // A stopped window still dispatches pre-draw but skips layout, so wait for a real layout;
        // the listener stays on this view and goes away with it.
        previousScrollY?.let { y ->
            scroll.doOnLayout {
                if (rootScroll === scroll) {
                    scroll.scrollTo(0, y)
                    pendingScrollY = null
                }
            }
        }
        val rail = settingsRailScroll
        pendingRailScrollY = previousRailScrollY.takeIf { rail != null }
        pendingRailFocus = restoreRailFocus && rail != null
        rail?.doOnLayout {
            if (settingsRailScroll !== rail) return@doOnLayout
            previousRailScrollY?.let { rail.scrollTo(0, it) }
            val destinations = settingsRailDestinations() ?: return@doOnLayout
            val selected = (0 until destinations.childCount)
                .map(destinations::getChildAt).firstOrNull { it.isSelected }
            if (selected != null) {
                if (restoreRailFocus) selected.requestFocus()
                selected.requestRectangleOnScreen(android.graphics.Rect(0, 0, selected.width, selected.height), true)
            }
            pendingRailScrollY = null
            pendingRailFocus = false
        }
    }

    private fun standardHeader(compact: Boolean): LinearLayout = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        val controlHeight = dp(if (compact) 44 else 50)
        val logoSize = dp(if (compact) 30 else 36)
        addView(ImageView(this@CoPlayActivity).apply {
            setImageResource(R.drawable.ic_coplay)
            contentDescription = getString(R.string.carplay)
        }, LinearLayout.LayoutParams(logoSize, logoSize))
        val titleRow = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(if (compact) dp(8) else dp(12), 0, 0, 0)
            addView(
                label(getString(R.string.diplay), if (compact) 20 else 25, TEXT, true,
                    centreGlyphs = resources.configuration.locales[0].language != "zh"),
                LinearLayout.LayoutParams(-2, controlHeight),
            )
        }
        addView(titleRow, LinearLayout.LayoutParams(0, controlHeight, 1f))
        addView(appearanceButton(), LinearLayout.LayoutParams(controlHeight, controlHeight).apply {
            marginEnd = dp(if (compact) 8 else 10)
        })
        if (page == "home") {
            addView(
                headerButton(getString(R.string.settings), R.drawable.ic_dp_controls, compact) {
                    page = "settings"
                    render()
                },
                LinearLayout.LayoutParams(-2, controlHeight).apply {
                    marginEnd = dp(if (compact) 8 else 10)
                },
            )
        }
        addView(headerButton(if (page == "home") getString(R.string.car_home) else getString(R.string.back),
            if (page == "home") R.drawable.ic_dp_car else R.drawable.ic_dp_back, compact) {
            if (page == "home") startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            else navigateBack()
        }, LinearLayout.LayoutParams(-2, controlHeight))
    }

    private fun navigateBack() {
        // Back closes an open search first, like a system search bar.
        if (page == "settings" && settingsSearchExpanded) {
            closeSettingsSearch()
            return
        }
        val returnCategory = connectionSettingsReturnCategory
        when {
            page == "backup" -> {
                stopBackupServer()
                page = "settings"
                settingsCategory = backupOpenedFrom
            }
            page == "setup" && setupStep > SetupGuide.STEP_CONNECTION -> setupStep--
            page == "setup" -> {
                closeSetupGuide()
                return
            }
            page == "connection" && returnCategory != null -> {
                page = "settings"
                settingsCategory = returnCategory
                connectionSettingsReturnCategory = null
            }
            else -> {
                page = "home"
                connectionSettingsReturnCategory = null
            }
        }
        render()
    }

    private fun settingsHeader(compact: Boolean): LinearLayout = row().apply {
        val controlHeight = dp(if (compact) 44 else 52)
        val iconOnlySearch = compact || resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        gravity = Gravity.CENTER_VERTICAL
        addView(headerButton(getString(R.string.back), R.drawable.ic_dp_back, compact, ::navigateBack),
            LinearLayout.LayoutParams(-2, if (compact) dp(44) else dp(52)))
        val settingsTitle = label(getString(R.string.settings), if (compact) 20 else 26, TEXT, true,
            centreGlyphs = true).apply {
            setPadding(dp(12), 0, dp(12), 0)
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        // Reserve the action buttons first; only the title may shrink in a narrow header.
        addView(settingsTitle, LinearLayout.LayoutParams(
            if (settingsSearchExpanded) -2 else 0, controlHeight,
            if (settingsSearchExpanded) 0f else 1f,
        ))
        val searchGap = dp(if (compact) SETTINGS_HEADER_COMPACT_GAP_DP else SETTINGS_HEADER_GAP_DP)
        if (settingsSearchExpanded) {
            val searchField = settingsSearchField(compact)
            addView(searchField, LinearLayout.LayoutParams(0, controlHeight, 1f).apply {
                marginEnd = searchGap
            })
            searchField.doOnLayout {
                // Give a squeezed editor the title's space, using the current locale and font scale.
                val hintWidth = searchField.paint.measureText(searchField.hint.toString())
                val requiredWidth = hintWidth + searchField.compoundPaddingLeft + searchField.compoundPaddingRight
                if (searchField.width < requiredWidth) {
                    settingsTitle.visibility = View.GONE
                    searchField.layoutParams = (searchField.layoutParams as LinearLayout.LayoutParams).apply {
                        marginStart = searchGap
                    }
                }
            }
        } else {
            val openSearch = {
                settingsSearchExpanded = true
                settingsSearchRestoreFocus = true
                render()
                startSettingsSearchIndex()
            }
            val searchButton = if (iconOnlySearch) {
                iconButton(R.drawable.ic_dp_search, getString(R.string.settings_search), openSearch).apply {
                    imageTintList = ColorStateList.valueOf(TEXT)
                }
            } else {
                headerButton(getString(R.string.settings_search_hint), R.drawable.ic_dp_search, compact, openSearch)
            }.apply {
                tag = SETTINGS_SEARCH_BUTTON_TAG
                contentDescription = getString(R.string.settings_search)
            }
            addView(searchButton, LinearLayout.LayoutParams(if (iconOnlySearch) controlHeight else -2, controlHeight).apply {
                marginEnd = searchGap
            })
        }
        addView(appearanceButton(), LinearLayout.LayoutParams(controlHeight, controlHeight))
    }

    private fun appearanceButton(): ImageButton = iconButton(
        icon = if (appNight) R.drawable.ic_dp_night else R.drawable.ic_dp_day,
        description = getString(if (appNight) R.string.settings_switch_to_light_appearance
            else R.string.settings_switch_to_dark_appearance),
    ) {
        AirPlayPersistence.saveAppAppearance(
            this,
            if (appNight) AppAppearance.LIGHT else AppAppearance.DARK,
        )
        rememberLaunchAppearance()
        requestAppearanceRender(focusAppearanceButton = true)
    }.apply {
        tag = APPEARANCE_BUTTON_TAG
    }

    private fun ensureHomeVehicleTelemetry(): HomeVehicleTelemetry =
        homeVehicleTelemetry ?: HomeVehicleTelemetry(this) { snapshot ->
            homeVehicleSnapshot = snapshot
            refreshHomeVehicleCard()
        }.also { homeVehicleTelemetry = it }

    private fun refreshHomeVehicleCard() {
        homeVehicleCard?.bind(
            selectedMetrics = HomeVehicleMetric.loadSelected(this),
            snapshot = homeVehicleSnapshot,
            nightNow = appNight,
        )
    }

    private fun openVehicleMetricsPicker() {
        homeVehiclePickerDialog?.dismiss()
        homeVehiclePickerDialog = HomeVehicleMetricPickerDialog.show(
            context = appDialogContext(),
            dialogBuilder = appDialogBuilder(),
            palette = palette,
            currentSelection = HomeVehicleMetric.loadSelected(this),
        ) { chosen ->
            HomeVehicleMetric.saveSelected(this, chosen)
            refreshHomeVehicleCard()
        }
    }

    private fun homeLinkSummary(wired: Boolean): String = if (wired) {
        getString(R.string.home_link_usb)
    } else when (AirPlayPersistence.loadWirelessHotspotMode(this)) {
        WirelessHotspotMode.MANUAL -> {
            val ssid = AirPlayPersistence.loadManualHotspotSsid(this).trim()
            if (ssid.isNotEmpty()) "${getString(R.string.home_link_hotspot)} · $ssid"
            else getString(R.string.home_link_hotspot)
        }
        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> getString(R.string.home_link_local_hotspot)
        WirelessHotspotMode.EXISTING_WIFI -> getString(R.string.home_link_existing_wifi)
        WirelessHotspotMode.WIFI_P2P -> getString(R.string.home_link_p2p)
    }

    private fun home(content: LinearLayout) {
        val compact = isCompactLayout
        val landscape = !compact && resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            resources.configuration.screenWidthDp >= 720
        fun homeButton(title: String, primary: Boolean, click: () -> Unit) = button(title, primary, click)

        // Left column: Pure CarPlay-First Hero Stage (no quick settings/config clutter)
        val connectionCard = card().apply {
            if (!compact) setPadding(dp(28), dp(24), dp(28), dp(24))
        }
        val identityInstalled = MfiIdentityStore.installed(noBackupFilesDir)
        val startupProblem = hotspotStartupResult?.takeIf {
            it != CarHotspotTethering.Result.READY && it != CarHotspotTethering.Result.CANCELLED &&
                CarHotspotSettings.shouldEnable(this, true, AirPlayPersistence.loadWirelessHotspotMode(this)) &&
                CarHotspotStatus.isEnabled(this) != true
        }
        val hasInlineWarningBanner = startupProblem != null || carHotspotOff() || !identityInstalled

        // 1. Top Status Bar: Status pill left, MFi readiness & transport capsules right
        val statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ACCENT)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }.also { homeStatusDot = it }
        val badgeText = label(getString(R.string.home_badge_ready), 13, ACCENT, true).apply {
            maxLines = 1
        }.also { homeStatusBadgeText = it }
        val statusBadge = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = CoPlaySurfaceViews.surfaceDrawable(
                this@CoPlayActivity, palette.accentSoft, null, CoPlayUiTokens.PILL_RADIUS_DP,
            )
            addView(statusDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(7) })
            addView(badgeText, LinearLayout.LayoutParams(-2, -2))
        }.also { homeStatusBadge = it }
        homeCardTitle = CoPlaySurfaceViews.createTagChip(
            context = this,
            palette = palette,
            label = getString(R.string.wireless_carplay),
            textColor = MUTED,
            fillColor = palette.button,
            strokeColor = null,
        )

        val badgeRow = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(statusBadge, LinearLayout.LayoutParams(-2, -2))
            addView(View(this@CoPlayActivity), LinearLayout.LayoutParams(0, 1, 1f))
            if (identityInstalled && !compact) {
                val readyBadge = row().apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(11), dp(6), dp(11), dp(6))
                    background = CoPlaySurfaceViews.surfaceDrawable(
                        this@CoPlayActivity, palette.successSoft, null, CoPlayUiTokens.PILL_RADIUS_DP,
                    )
                    addView(
                        View(this@CoPlayActivity).apply {
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(READY)
                            }
                        },
                        LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(6) },
                    )
                    addView(label(getString(R.string.home_identity_ready), 12, READY, true))
                }
                addView(readyBadge, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            }
            addView(homeCardTitle, LinearLayout.LayoutParams(-2, -2))
        }
        connectionCard.addView(badgeRow, LinearLayout.LayoutParams(-1, -2))

        // 2. Centered Iconic CarPlay Hero Stage (commanding visual focal point)
        status = label(
            getString(R.string.ready_when_you_are),
            when {
                compact -> 21
                hasInlineWarningBanner -> 24
                else -> 32
            },
            TEXT,
            true,
        ).apply {
            gravity = if (landscape) Gravity.CENTER_HORIZONTAL else Gravity.START
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val connectionHint = when (AirPlayPersistence.loadWirelessHotspotMode(this)) {
            WirelessHotspotMode.EXISTING_WIFI -> getString(R.string.existing_wifi_hint)
            WirelessHotspotMode.MANUAL -> getString(R.string.hotspot_hint_manual)
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> getString(R.string.hotspot_hint_local)
            else -> getString(R.string.hotspot_hint_p2p)
        }
        homeConnectionHint = if (compact) null else label(connectionHint, if (hasInlineWarningBanner) 13 else 15, MUTED).apply {
            gravity = if (landscape) Gravity.CENTER_HORIZONTAL else Gravity.START
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        homeConnectedHint = if (compact) null else label(getString(R.string.home_connected_subtitle), if (hasInlineWarningBanner) 13 else 15, MUTED).apply {
            gravity = if (landscape) Gravity.CENTER_HORIZONTAL else Gravity.START
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(dp(3).toFloat(), 1f)
            visibility = View.GONE
        }

        if (landscape && !compact) {
            val medallionSize = dp(if (hasInlineWarningBanner) 104 else 212)
            val medallion = CockpitHeroMedallionView(this, palette).also { homeHeroMedallion = it }
            val heroStage = column().apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
                addView(medallion, LinearLayout.LayoutParams(medallionSize, medallionSize))
                addView(status, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(if (hasInlineWarningBanner) 10 else 14)
                })
                homeConnectionHint?.let {
                    addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                }
                homeConnectedHint?.let {
                    addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                }
            }
            connectionCard.addView(heroStage, LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            connectionCard.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            homeConnectionHint?.let {
                connectionCard.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
            homeConnectedHint?.let {
                connectionCard.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
        }

        if (hotspotStartupRunning) {
            connectionCard.addView(label(getString(when (hotspotStartupPhase) {
                CarHotspotSetup.Phase.STARTING -> R.string.settings_hotspot_starting
                CarHotspotSetup.Phase.WAITING_FOR_NETWORK -> R.string.settings_hotspot_waiting_network
                else -> R.string.settings_hotspot_checking
            }), 14, MUTED).apply {
                gravity = if (landscape) Gravity.CENTER_HORIZONTAL else Gravity.START
                setPadding(0, dp(6), 0, 0)
            })
        }
        if (startupProblem != null) {
            val allowOnSystemScreen = startupProblem == CarHotspotTethering.Result.PERMISSION_REQUIRED &&
                CarHotspotTethering.appStartSupported()
            connectionCard.addView(label(if (allowOnSystemScreen) getString(R.string.settings_write_settings_missing)
                else hotspotResultText(startupProblem), 14, WARNING).apply { setPadding(0, dp(6), 0, 0) })
            if (!compact) connectionCard.addView(
                if (allowOnSystemScreen) homeButton(getString(R.string.settings_write_settings_allow), false) { openWriteSettingsAccess() }
                else homeButton(getString(R.string.open_car_hotspot_settings), false) { openCarWifiSettings() },
                matchButton(CONTROL_GAP_DP, 46),
            )
        } else if (carHotspotOff()) {
            val name = AirPlayPersistence.loadManualHotspotSsid(this)
            val off = if (name.isBlank()) getString(R.string.hotspot_details_off) else getString(R.string.msg_car_hotspot_off, name)
            connectionCard.addView(label(off, 14, WARNING).apply { setPadding(0, dp(6), 0, 0) })
            if (!compact) connectionCard.addView(
                homeButton(getString(R.string.open_car_hotspot_settings), false) { openCarWifiSettings() },
                matchButton(CONTROL_GAP_DP, 46),
            )
        } else {
            homeLastProblem = label("", 14, WARNING).apply {
                gravity = if (landscape) Gravity.CENTER_HORIZONTAL else Gravity.START
                setPadding(0, dp(6), 0, 0)
                visibility = View.GONE
            }.also(connectionCard::addView)
        }

        var setupErrorShownInCard = false
        if (!identityInstalled) {
            val alertRow = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(12), dp(10))
                background = CoPlaySurfaceViews.surfaceDrawable(this@CoPlayActivity, palette.warningSoft, WARNING, 14)
                val textCol = column().apply {
                    addView(label(getString(R.string.home_identity_missing), 14, WARNING, true))
                    setupError?.let { errorLine ->
                        setupErrorShownInCard = true
                        addView(label(errorLine, 12, MUTED).apply { setPadding(0, dp(2), 0, 0) })
                    }
                }
                addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
                addView(
                    CoPlaySurfaceViews.createTagChip(
                        context = this@CoPlayActivity,
                        palette = palette,
                        label = getString(R.string.settings_mfi_identity_import),
                        textColor = WARNING,
                        fillColor = palette.surface,
                        strokeColor = WARNING,
                    ) {
                        pendingMfiIdentityFile = null
                        chooseMfiIdentityFiles()
                    },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) },
                )
            }
            connectionCard.addView(alertRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(CONTROL_GAP_DP) })
        }

        updates.availableUpdate?.let { release ->
            val message = getString(R.string.update_available_home)
            val tint = { alpha: Int -> (WARNING and 0x00FFFFFF) or (alpha shl 24) }
            val chip = GradientDrawable().apply {
                setColor(tint(0x26))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), tint(0x80))
            }
            connectionCard.addView(label(message, 14, WARNING, true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(44)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isClickable = true
                isFocusable = true
                contentDescription = message
                background = RippleDrawable(
                    ColorStateList.valueOf(RIPPLE),
                    chip,
                    GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(12).toFloat() },
                )
                foreground = focusRing(radiusDp = 12)
                setOnClickListener { openAvailableUpdate(release) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(CONTROL_GAP_DP) })
        }

        // 3. Pure CarPlay Connection Info Strip (Device + Link Mode — zero settings clutter)
        val phoneName = CoPlayPreferences.phoneAddress(this)?.let {
            CoPlayPreferences.phoneName(this)
        } ?: getString(R.string.home_device_unselected)
        val initialWired = HomeCardTransport.wired(
            CarPlayBackgroundSession.hasSession(),
            AirPlayPersistence.loadWirelessEnabled(this),
        )

        fun stripCell(iconRes: Int, caption: String, initialValue: String, onClick: () -> Unit): Pair<LinearLayout, TextView> {
            val valueView = label(initialValue, if (compact) 14 else 15, TEXT, true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val cell = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(if (compact) 54 else 66)
                setPadding(dp(16), dp(10), dp(14), dp(10))
                isClickable = true
                isFocusable = true
                background = RippleDrawable(
                    ColorStateList.valueOf(RIPPLE),
                    null,
                    GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(16).toFloat() },
                )
                foreground = focusRing(16)
                setOnClickListener { onClick() }
                addView(
                    ImageView(this@CoPlayActivity).apply {
                        setImageResource(iconRes)
                        imageTintList = ColorStateList.valueOf(ACCENT)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) },
                )
                val col = column().apply {
                    addView(label(caption, 12, MUTED).apply { maxLines = 1 })
                    addView(valueView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
                }
                addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                addView(
                    ImageView(this@CoPlayActivity).apply {
                        setImageResource(R.drawable.ic_dp_chevron)
                        imageTintList = ColorStateList.valueOf(MUTED)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(6) },
                )
            }
            return cell to valueView
        }

        val (deviceCell, deviceValueView) = stripCell(R.drawable.ic_dp_car, getString(R.string.home_detail_device), phoneName) {
            choosePhone()
        }
        homeDeviceValue = deviceValueView
        val (linkCell, linkValueView) = stripCell(R.drawable.ic_dp_connection, getString(R.string.home_detail_link), homeLinkSummary(initialWired)) {
            page = "settings"
            settingsCategory = SettingsCategory.CONNECTION
            render()
        }
        homeLinkValue = linkValueView
        val infoStrip = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = CoPlaySurfaceViews.glassTileDrawable(this@CoPlayActivity, palette, active = false, radiusDp = 16)
            addView(deviceCell, LinearLayout.LayoutParams(0, -2, 1f))
            addView(
                View(this@CoPlayActivity).apply {
                    setBackgroundColor(palette.divider)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(34)),
            )
            addView(linkCell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        connectionCard.addView(infoStrip, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(SETTINGS_BLOCK_GAP_DP)
        })

        // 4. Commanding Bottom CarPlay Action Deck
        connectButton = homeButton(getString(R.string.connect_phone), true) {
            if (CarPlayBackgroundSession.hasSession()) openProjection()
            else connect(true)
        }.apply { textSize = if (compact) 17f else 20f }
        connectionCard.addView(
            connectButton,
            matchButton(SETTINGS_BLOCK_GAP_DP, if (compact) 52 else 64),
        )

        val usbButton = homeButton(getString(R.string.connect_with_usb), false) { connect(false) }.apply {
            action = true
            text = getString(R.string.connect_with_usb)
            textSize = 15f
        }
        disconnectButton = CoPlayButton(this).apply {
            text = getString(R.string.disconnect)
            textSize = 15f
            style(CoPlayButtonKind.TONAL_DANGER, palette, overlay = false)
            visibility = View.GONE
            setOnClickListener {
                disconnectButton?.isEnabled = false
                CarPlayBackgroundSession.stop { runOnUiThread { refreshStatus() } }
            }
        }
        val actionRow = row()
        actionRow.addView(usbButton, LinearLayout.LayoutParams(0, dp(if (compact) 46 else 52), 1f))
        actionRow.addView(
            disconnectButton,
            LinearLayout.LayoutParams(0, dp(if (compact) 46 else 52), 1f).apply { marginStart = dp(12) },
        )
        connectionCard.addView(actionRow, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(CONTROL_GAP_DP)
        })

        // Right column: Top split row [Live Navigation | Rich Now Playing Music] (45%) + 2x2 Vehicle Telemetry (55%)
        val rightStack = column()
        val navCard = HomeNavigationCard(
            context = this,
            palette = palette,
            compact = compact,
            onReturnToCarPlay = { if (CarPlayBackgroundSession.hasSession()) openProjection() },
        ).also { homeNavigationCard = it }
        val musicCard = HomeMusicCard(
            context = this,
            palette = palette,
            compact = compact,
            onReturnToCarPlay = { if (CarPlayBackgroundSession.hasSession()) openProjection() },
            onMediaCommand = { command -> CarPlayMediaSession.dispatchUiMediaCommand(command) },
        ).also { homeMusicCard = it }
        val vehicleCard = HomeVehicleBasicsCard(
            context = this,
            palette = palette,
            compact = compact,
            onCustomize = ::openVehicleMetricsPicker,
            onMetricClick = { metric ->
                when (metric) {
                    HomeVehicleMetric.DAY_NIGHT -> {
                        AirPlayPersistence.saveAppAppearance(
                            this,
                            if (appNight) AppAppearance.LIGHT else AppAppearance.DARK,
                        )
                        rememberLaunchAppearance()
                        requestAppearanceRender()
                    }
                    HomeVehicleMetric.LOCATION_SOURCE -> {
                        page = "settings"
                        settingsCategory = SettingsCategory.NAVIGATION
                        render()
                    }
                    else -> openVehicleMetricsPicker()
                }
            },
        ).also { homeVehicleCard = it }
        if (landscape) {
            val topMediaNavRow = row().apply {
                addView(navCard, LinearLayout.LayoutParams(0, -1, 1f))
                addView(musicCard, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(16) })
            }
            rightStack.addView(topMediaNavRow, LinearLayout.LayoutParams(-1, 0, 0.45f))
            rightStack.addView(vehicleCard, LinearLayout.LayoutParams(-1, 0, 0.55f).apply {
                topMargin = dp(GROUP_GAP_DP)
            })
        } else {
            rightStack.addView(navCard, LinearLayout.LayoutParams(-1, -2))
            rightStack.addView(musicCard, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(SETTINGS_BLOCK_GAP_DP)
            })
            rightStack.addView(vehicleCard, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(SETTINGS_BLOCK_GAP_DP)
            })
        }
        refreshHomeVehicleCard()

        val pane = HomePane(this, connectionCard, rightStack)
        content.addView(
            pane,
            if (landscape) LinearLayout.LayoutParams(-1, 0, 1f)
            else LinearLayout.LayoutParams(-1, -2),
        )
        if (!setupErrorShownInCard) {
            setupError?.let { content.addView(label(it, 15, WARNING).apply { setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, 0) }) }
        }
    }

    private fun expandedSettingsShell(header: View, categoryScroll: ScrollView) = SettingsShell(
        context = this,
        palette = palette,
        header = header,
        reconnect = reconnectBar(),
        destinations = settingsRail(),
        pane = categoryScroll,
        railHeightChanged = ::fitSettingsRail,
        railFooter = settingsRailFooter(),
    ).also { settingsRailScroll = it.rail }

    private fun settingsRailFooter(): View = column().apply {
        setPadding(dp(12), dp(10), dp(12), dp(12))
        val pill = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            setPadding(dp(14), dp(10), dp(12), dp(10))
            foreground = focusRing(12)
            val dot = View(this@CoPlayActivity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(MUTED)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { railStatusDot = it }
            val textCol = column().apply {
                val primary = label(getString(R.string.settings_rail_status_standby), 14, MUTED, true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }.also { railStatusText = it }
                val sub = label("", 12, MUTED).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    visibility = View.GONE
                }.also { railStatusSubText = it }
                addView(primary)
                addView(sub)
            }
            val chevron = ImageView(this@CoPlayActivity).apply {
                setImageResource(R.drawable.ic_dp_chevron)
                imageTintList = ColorStateList.valueOf(READY)
                visibility = View.GONE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { railStatusChevron = it }
            addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(10) })
            addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chevron, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(6) })
            setOnClickListener {
                if (CarPlayBackgroundSession.hasSession()) openProjection()
            }
        }.also { railFooterCard = it }
        addView(pill, LinearLayout.LayoutParams(-1, -2))
    }

    private fun settingsRail(): LinearLayout = column().apply {
        if (!isExpandedSettingsLayout) {
            background = rounded(SURFACE, BORDER)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        SettingsInformationArchitecture.primaryCategories.forEach { category ->
            addView(settingsRailDestination(category), matchButton(0, settingsRailSpacing.itemDp).apply {
                bottomMargin = if (category == SettingsInformationArchitecture.primaryCategories.last()) 0 else dp(settingsRailSpacing.gapDp)
            })
        }
    }

    private fun settingsRailDestinations(): ViewGroup? =
        ((settingsRailScroll?.getChildAt(0) as? ViewGroup)?.getChildAt(0)) as? ViewGroup

    /** Fits every destination into the [heightPx] the rail now gets, so none sits behind the dock. */
    private fun fitSettingsRail(heightPx: Int) {
        val destinations = settingsRailDestinations() ?: return
        val spacing = SettingsLayoutPolicy.railSpacing(heightPx / resources.displayMetrics.density, destinations.childCount)
        if (spacing == settingsRailSpacing && destinations.getChildAt(0)?.layoutParams?.height == dp(spacing.itemDp)) return
        settingsRailSpacing = spacing
        for (index in 0 until destinations.childCount) {
            (destinations.getChildAt(index).layoutParams as LinearLayout.LayoutParams).apply {
                height = dp(spacing.itemDp)
                bottomMargin = if (index == destinations.childCount - 1) 0 else dp(spacing.gapDp)
            }
        }
        destinations.requestLayout()
    }

    private fun settingsRailDestination(category: SettingsCategory): View {
        val selected = settingsCategory == category || category == SettingsCategory.ABOUT &&
            settingsCategory in setOf(SettingsCategory.ADVANCED, SettingsCategory.DIAGNOSTICS, SettingsCategory.LANGUAGE)
        val title = settingsCategoryTitle(category)
        return row().apply {
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            isSelected = selected
            foreground = focusRing(12)
            contentDescription = getString(R.string.settings_open_category, title)
            background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(RIPPLE),
                GradientDrawable().apply {
                    setColor(if (selected) RAIL_SELECTED else Color.TRANSPARENT)
                    cornerRadius = dp(12).toFloat()
                    if (selected) setStroke(dp(1), RAIL_SELECTED_BORDER)
                },
                null,
            )
            setPadding(dp(8), 0, dp(12), 0)
            addView(View(this@CoPlayActivity).apply {
                background = GradientDrawable().apply {
                    setColor(if (selected) ACCENT else Color.TRANSPARENT)
                    cornerRadius = dp(2).toFloat()
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(4), dp(34)).apply { marginEnd = dp(10) })
            addView(ImageView(this@CoPlayActivity).apply {
                setImageResource(settingsCategoryIcon(category))
                imageTintList = ColorStateList.valueOf(if (selected) ACCENT else TEXT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(12) })
            addView(label(title, 16, if (selected) ACCENT else TEXT, true,
                centreGlyphs = usesChineseGlyphAlignment(resources.configuration.locales[0].language, title)),
                LinearLayout.LayoutParams(0, -1, 1f))
            setOnClickListener {
                openSettingsCategory(category)
            }
        }
    }

    private fun settingsCategoryIcon(category: SettingsCategory): Int = when (category) {
        SettingsCategory.OVERVIEW -> R.drawable.ic_dp_overview
        SettingsCategory.CONNECTION -> R.drawable.ic_dp_connection
        SettingsCategory.DISPLAY -> R.drawable.ic_dp_display
        SettingsCategory.AUDIO -> R.drawable.ic_dp_audio
        SettingsCategory.NAVIGATION -> R.drawable.ic_dp_navigation
        SettingsCategory.VEHICLE -> R.drawable.ic_dp_car
        SettingsCategory.DIAGNOSTICS -> R.drawable.ic_dp_diagnostics
        SettingsCategory.ADVANCED -> R.drawable.ic_dp_advanced
        SettingsCategory.LANGUAGE -> R.drawable.ic_dp_language
        SettingsCategory.ABOUT -> R.drawable.ic_dp_about
    }

    private fun settingsCategoryTitle(category: SettingsCategory): String = getString(when (category) {
        SettingsCategory.OVERVIEW -> R.string.settings_overview
        SettingsCategory.CONNECTION -> R.string.connection
        SettingsCategory.DISPLAY -> R.string.settings_display
        SettingsCategory.AUDIO -> R.string.audio
        SettingsCategory.NAVIGATION -> R.string.settings_navigation_cluster
        SettingsCategory.VEHICLE -> R.string.settings_vehicle_controls
        SettingsCategory.DIAGNOSTICS -> R.string.diagnostics
        SettingsCategory.ADVANCED -> R.string.settings_advanced
        SettingsCategory.LANGUAGE -> R.string.language_section_title
        SettingsCategory.ABOUT -> R.string.settings_system_about
    })

    private fun settingsCategoryContent(content: LinearLayout) {
        when (settingsCategory) {
            SettingsCategory.OVERVIEW -> connectionSettings(content)
            SettingsCategory.CONNECTION -> connectionSettings(content)
            SettingsCategory.DISPLAY -> displaySettings(content)
            SettingsCategory.AUDIO -> audioSettings(content)
            SettingsCategory.NAVIGATION -> navigationSettings(content)
            SettingsCategory.VEHICLE -> vehicleSettings(content)
            SettingsCategory.DIAGNOSTICS -> diagnosticsSettings(content)
            SettingsCategory.ADVANCED -> advancedSettings(content)
            SettingsCategory.LANGUAGE -> {
                settingsPageTitle(content, getString(R.string.language_section_title))
                renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.LANGUAGE))
            }
            SettingsCategory.ABOUT -> about(content)
        }
    }

    private fun currentReadiness() = SettingsReadiness.of(
        setupError = setupError != null,
        active = CarPlayBackgroundSession.active,
        running = CarPlayBackgroundSession.hasSession(),
        wireless = AirPlayPersistence.loadWirelessEnabled(this),
        phoneChosen = CoPlayPreferences.phoneAddress(this) != null,
        hotspotSetupNeeded = AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            carHotspotDetailsMissing(),
    )

    private fun refreshReadiness() {
        val card = readinessCard ?: return
        val state = currentReadiness()
        if (state == renderedReadiness) return
        renderedReadiness = state
        card.removeAllViews()
        val title = getString(when (state) {
            SettingsReadiness.SETUP_ERROR, SettingsReadiness.HOTSPOT_SETUP -> R.string.setup_needs_attention
            SettingsReadiness.CONNECTED -> R.string.carplay_connected
            SettingsReadiness.CONNECTING -> R.string.connecting_to_your_iphone
            SettingsReadiness.CHOOSE_IPHONE -> R.string.settings_choose_iphone_title
            SettingsReadiness.READY_WIRELESS, SettingsReadiness.READY_USB -> R.string.ready
        })
        val detail = when (state) {
            SettingsReadiness.SETUP_ERROR -> setupError.orEmpty()
            SettingsReadiness.HOTSPOT_SETUP -> getString(R.string.save_the_name_and_password_from_the_car_s_hotspot_settings)
            SettingsReadiness.CONNECTED -> getString(R.string.settings_ready_connected)
            SettingsReadiness.CONNECTING -> getString(R.string.settings_connecting_description)
            SettingsReadiness.CHOOSE_IPHONE -> getString(R.string.settings_choose_iphone_description)
            SettingsReadiness.READY_WIRELESS -> getString(R.string.settings_ready_wireless, CoPlayPreferences.phoneName(this))
            SettingsReadiness.READY_USB -> getString(R.string.settings_ready_usb)
        }
        val tint = when {
            state.needsAction -> WARNING
            state == SettingsReadiness.CONNECTED -> READY
            else -> TEXT
        }
        val bannerRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val textCol = column()
        textCol.addView(label(title, 20, tint, true))
        textCol.addView(label(detail, 14, MUTED).apply { setPadding(0, dp(4), 0, 0) })
        bannerRow.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
        val action: Button? = when (state) {
            SettingsReadiness.CHOOSE_IPHONE -> button(getString(R.string.settings_choose_iphone_action), true) {
                choosePhone()
            }
            SettingsReadiness.SETUP_ERROR -> button(getString(R.string.settings_mfi_identity_import), true) {
                pendingMfiIdentityFile = null
                chooseMfiIdentityFiles()
            }
            else -> null
        }
        action?.let { btn ->
            btn.textSize = 15f
            btn.setPadding(dp(20), 0, dp(20), 0)
            bannerRow.addView(
                btn,
                LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(16) },
            )
        }
        card.addView(bannerRow)
    }

    private fun openSettingsCategory(category: SettingsCategory) {
        setSearchKeyboard(settingsSearchBox, false)
        clearSettingsSearchState()
        settingsCategory = category
        render()
    }

    private fun settingsPageTitle(content: LinearLayout, title: String) {
        content.addView(label(title, if (isExpandedSettingsLayout) 28 else 24, TEXT, true))
        content.addView(space(SETTINGS_BLOCK_GAP_DP))
    }

    private fun connectionSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.connection))
        val readiness = card()
        readinessCard = readiness
        renderedReadiness = null
        refreshReadiness()
        content.addView(readiness, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SETTINGS_BLOCK_GAP_DP) })
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.CONNECTION))
    }

    private fun displaySettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_display))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.DISPLAY))
    }

    private fun nightModeChoices() = carPlayNightModeChoices(AirPlayPersistence.isEcarxHeadUnit(this))

    private fun nightModeLabels(modes: List<CarPlayNightMode>) = modes.map { mode ->
        getString(when (mode) {
            CarPlayNightMode.SYSTEM -> R.string.carplay_night_system
            CarPlayNightMode.AMBIENT -> R.string.carplay_night_ambient
            CarPlayNightMode.VEHICLE -> R.string.carplay_night_vehicle
            CarPlayNightMode.DAY -> R.string.carplay_night_day
            CarPlayNightMode.NIGHT -> R.string.carplay_night_night
            CarPlayNightMode.SCHEDULE -> R.string.carplay_night_schedule
        })
    }

    private fun audioSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.audio))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.AUDIO))
    }

    private fun navigationSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_navigation_cluster))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.NAVIGATION))
    }

    private fun vehicleSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_vehicle_controls))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.VEHICLE))
    }

    private fun diagnosticsSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.diagnostics))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.DIAGNOSTICS))
    }

    private fun showPermissionCheck() {
        val body = column().apply { setPadding(dp(GROUP_GAP_DP), dp(CONTROL_GAP_DP), dp(GROUP_GAP_DP), dp(CONTROL_GAP_DP)) }
        fun refresh() {
            body.removeAllViews()
            fun row(title: String, value: String, color: Int) {
                body.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(NOTE_LINE_GAP_DP), 0, dp(NOTE_LINE_GAP_DP))
                    addView(label(title, 16, TEXT), LinearLayout.LayoutParams(0, -2, 1f))
                    addView(label(value, 16, color), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(SETTINGS_CONTROL_INSET_DP) })
                })
            }
            fun access(title: Int, granted: Boolean) = row(getString(title),
                getString(if (granted) R.string.settings_permission_granted else R.string.settings_permission_denied),
                if (granted) READY else WARNING)
            val snapshot = PermissionDiagnosticSnapshot.read(this)
            body.addView(label(getString(R.string.settings_permission_uid, snapshot.uid), 14, MUTED))
            val signature = when (snapshot.signature) {
                PackageManager.SIGNATURE_MATCH -> R.string.settings_permission_signature_match
                PackageManager.SIGNATURE_UNKNOWN_PACKAGE -> R.string.settings_permission_unknown
                else -> R.string.settings_permission_signature_mismatch
            }
            row(getString(R.string.settings_permission_signature), getString(signature),
                if (snapshot.signature == PackageManager.SIGNATURE_MATCH) READY else WARNING)
            body.addView(label(getString(R.string.settings_permission_access), 18, TEXT).apply { setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, dp(NOTE_ATTACH_GAP_DP)) })
            snapshot.access.forEach { (permission, granted) ->
                access(when (permission) {
                    UsbPermissionSetup.Permission.ACCESSIBILITY -> R.string.settings_permission_usb_service
                    UsbPermissionSetup.Permission.USAGE -> R.string.settings_permission_usage
                    UsbPermissionSetup.Permission.OVERLAY -> R.string.settings_permission_overlay
                }, granted)
            }
            access(R.string.settings_permission_wheel_service, snapshot.wheelAllowed)
            row(getString(R.string.settings_permission_wheel_connection),
                getString(if (snapshot.wheelConnected) R.string.settings_permission_connected else R.string.settings_permission_disconnected),
                if (snapshot.wheelConnected) READY else MUTED)
            body.addView(label(getString(R.string.settings_permission_manifest), 18, TEXT).apply { setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, dp(NOTE_ATTACH_GAP_DP)) })
            snapshot.permissions.forEach { permission ->
                val status = when (permission.state) {
                    PermissionDiagnosticSnapshot.State.GRANTED -> R.string.settings_permission_granted
                    PermissionDiagnosticSnapshot.State.DENIED -> R.string.settings_permission_denied
                    PermissionDiagnosticSnapshot.State.UNAVAILABLE -> R.string.settings_permission_unavailable
                    PermissionDiagnosticSnapshot.State.UNKNOWN -> R.string.settings_permission_unknown
                }
                val color = when (permission.state) {
                    PermissionDiagnosticSnapshot.State.GRANTED -> READY
                    PermissionDiagnosticSnapshot.State.DENIED, PermissionDiagnosticSnapshot.State.UNKNOWN -> WARNING
                    PermissionDiagnosticSnapshot.State.UNAVAILABLE -> MUTED
                }
                row(permission.name.removePrefix("android.permission."), getString(status), color)
            }
        }
        refresh()
        val dialog = appDialogBuilder().setTitle(R.string.settings_permission_check)
            .setView(ScrollView(appDialogContext()).apply { addView(body) })
            .setNeutralButton(R.string.settings_permission_refresh, null)
            .setPositiveButton(R.string.close, null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener { refresh() }
        }
        dialog.show()
    }

    internal data class SettingsSearchResult(val title: String, val category: SettingsCategory)

    // Views stay on main; yield between categories and await their background capability queries.
    internal suspend fun buildSettingsSearchIndex(): List<SettingsSearchResult> {
        // Category names first, so a card that only links to a category cannot claim its name.
        val categories = SettingsInformationArchitecture.primaryCategories
        val index = categories.associateByTo(linkedMapOf(), ::settingsCategoryTitle)
        for (category in categories) {
            val selected = settingsCategory
            val liveReadiness = readinessCard
            val liveRenderedReadiness = renderedReadiness
            val liveExport = exportButton
            val liveCarButton = carButtonCard
            val titles = mutableListOf(settingsCategoryTitle(category))
            val jobs = mutableListOf<Job>()
            try {
                settingsCategory = category
                searchIndexSink = titles
                searchIndexJobs = jobs
                settingsCategoryContent(column())
            } finally {
                searchIndexSink = null
                searchIndexJobs = null
                settingsCategory = selected
                readinessCard = liveReadiness
                renderedReadiness = liveRenderedReadiness
                exportButton = liveExport
                carButtonCard = liveCarButton
            }
            jobs.joinAll()
            titles.forEach { index.putIfAbsent(it, category) }
            delay(16)
        }
        return index.map { SettingsSearchResult(it.key, it.value) }
    }

    private fun startSettingsSearchIndex() {
        if (settingsSearchIndex != null || settingsSearchJob?.isActive == true) return
        settingsSearchJob = lifecycleScope.launch {
            settingsSearchIndex = buildSettingsSearchIndex()
            showSettingsSearchResults()
        }
    }

    private fun <T> settingsQuery(parent: LinearLayout, read: () -> T, build: (LinearLayout, T) -> Unit) {
        val target = column()
        parent.addView(target)
        val titles = searchIndexSink
        val job = lifecycleScope.launch {
            val value = withContext(Dispatchers.IO) { runCatching(read) }.getOrElse {
                Log.w("CoPlay", "Settings query failed", it)
                return@launch
            }
            val previous = searchIndexSink
            try {
                searchIndexSink = titles
                build(target, value)
                // The card was normalized before this group existed; give its rows the same gaps.
                normalizeSpacing(target, isCard = false)
            } finally {
                searchIndexSink = previous
            }
        }
        (searchIndexJobs ?: settingsQueryJobs).add(job)
    }

    private fun searchSettings(index: List<SettingsSearchResult>, query: String): List<SettingsSearchResult> {
        val words = query.trim().lowercase(Locale.getDefault()).split(Regex("\\s+")).filter(String::isNotEmpty)
        if (words.isEmpty()) return emptyList()
        return index.filter { result ->
            val haystack = "${result.title} ${settingsCategoryTitle(result.category)}".lowercase(Locale.getDefault())
            words.all(haystack::contains)
        }
    }

    private fun openSearchResult(result: SettingsSearchResult) {
        setSearchKeyboard(settingsSearchBox, false)
        clearSettingsSearchState()
        if (result.category == SettingsCategory.AUDIO) audioTuningExpanded = true
        openSettingsCategory(result.category)
        val scroll = rootScroll ?: return
        lifecycleScope.launch {
            settingsQueryJobs.toList().joinAll()
            if (rootScroll !== scroll) return@launch
            val match = descendants(scroll).filterIsInstance<TextView>().firstOrNull {
                it.text.toString() == result.title || it.text.startsWith(result.title + VALUE_SEPARATOR)
            } ?: return@launch
            val target = generateSequence<View>(match) { it.parent as? View }.firstOrNull { it.isClickable } ?: match
            scroll.doOnLayout {
                var top = 0
                var view: View? = target
                while (view != null && view !== scroll) { top += view.top; view = view.parent as? View }
                scroll.smoothScrollTo(0, (top - dp(24)).coerceAtLeast(0))
                target.requestFocus()
                target.isPressed = true
                handler.postDelayed({ target.isPressed = false }, SEARCH_HIGHLIGHT_MILLIS)
            }
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    /**
     * The settings header search box; matches drop down under it as the driver types.
     * Indexing leaves this editor and its keyboard input connection in place.
     */
    private fun settingsSearchField(compact: Boolean): EditText = SettingsSearchEditText(this).apply {
        settingsSearchBox = this
        setSingleLine()
        hint = getString(R.string.settings_search_hint)
        contentDescription = getString(R.string.settings_search)
        textSize = if (compact) 16f else 18f
        setTextColor(TEXT)
        setHintTextColor(MUTED)
        // The editor scrolls long text sideways and its drawing canvas scrolls with it, but Android
        // draws the background unscrolled. The icon and focus ring live there, so they stay put
        // without compensating for scroll or for the text's vertical centring.
        val iconSize = headerIconSize(compact)
        val icon = getDrawable(R.drawable.ic_dp_search)?.mutate()?.apply { setTint(MUTED) }
        background = android.graphics.drawable.LayerDrawable(
            listOfNotNull(buttonShape(BUTTON, BORDER), icon, buttonFocusRing()).toTypedArray(),
        ).apply {
            if (icon != null) {
                setLayerGravity(1, Gravity.START or Gravity.CENTER_VERTICAL)
                setLayerSize(1, iconSize, iconSize)
                setLayerInsetRelative(1, dp(16), 0, 0, 0)
            }
        }
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        includeFontPadding = false
        setPaddingRelative(dp(16) + if (icon != null) iconSize + dp(10) else 0, 0, dp(16), 0)
        inputType = android.text.InputType.TYPE_CLASS_TEXT
        // Landscape head units would otherwise cover the results with a full-screen editor.
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        // Touch focus waits for a tap, so opening settings never focuses the box or raises the keyboard.
        isFocusableInTouchMode = settingsSearchRestoreFocus
        setText(settingsSearchQuery)
        setSelection(text.length)
        setOnClickListener {
            if (!isFocusableInTouchMode) {
                isFocusableInTouchMode = true
                requestFocus()
                setSearchKeyboard(this, true)
            }
            showSettingsSearchResults()
        }
        setOnFocusChangeListener { _, focused -> if (focused) showSettingsSearchResults() }
        setOnEditorActionListener { _, actionId, event ->
            val search = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (!search) return@setOnEditorActionListener false
            if (event == null || event.action == KeyEvent.ACTION_DOWN) settingsSearchResults().firstOrNull()?.let(::openSearchResult)
            true
        }
        doAfterTextChanged { onSettingsSearchChanged(this) }
        // The keyboard resizes the window, not this field, so follow window layouts. A listener added
        // here would join the window's observer and outlive every rebuilt field; register it only
        // while this field is attached.
        val followWindow = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            if (settingsSearchBox === this && settingsSearchPopup?.isShowing == true) {
                positionSettingsSearchResults(this, settingsSearchPopup!!)
            }
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = view.viewTreeObserver.addOnGlobalLayoutListener(followWindow)
            override fun onViewDetachedFromWindow(view: View) = view.viewTreeObserver.removeOnGlobalLayoutListener(followWindow)
        })
        if (settingsSearchRestoreFocus) {
            settingsSearchRestoreFocus = false
            post {
                if (settingsSearchBox !== this) return@post
                requestFocus()
                setSearchKeyboard(this, true)
                showSettingsSearchResults()
            }
        }
    }

    private fun onSettingsSearchChanged(box: EditText) {
        if (box !== settingsSearchBox) return
        settingsSearchQuery = box.text.toString()
        if (settingsSearchQuery.isEmpty()) {
            // Keep this search's index when the query is cleared. Closing search invalidates it.
            settingsSearchPopup?.dismiss()
            return
        }
        if (settingsSearchIndex != null) {
            showSettingsSearchResults()
            return
        }
        startSettingsSearchIndex()
    }

    private fun settingsSearchResults(): List<SettingsSearchResult> =
        settingsSearchIndex?.let { searchSettings(it, settingsSearchQuery) }.orEmpty()

    private fun showSettingsSearchResults() {
        val box = settingsSearchBox ?: return
        if (settingsSearchIndex == null || settingsSearchQuery.isBlank() || !box.isAttachedToWindow) {
            settingsSearchPopup?.dismiss()
            return
        }
        val results = settingsSearchResults()
        val list = column().apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        if (results.isEmpty()) {
            list.addView(label(getString(R.string.settings_search_empty), 15, MUTED).apply {
                setPadding(dp(12), dp(12), dp(12), dp(12))
            })
        }
        results.forEach { list.addView(settingsSearchRow(it)) }
        val existing = settingsSearchPopup?.takeIf { it.isShowing }
        val scroll = (existing?.contentView as? ScrollView) ?: ScrollView(this)
        scroll.removeAllViews()
        scroll.addView(list)
        if (existing != null) {
            positionSettingsSearchResults(box, existing)
            return
        }
        settingsSearchPopup = PopupWindow(scroll, box.width, 0, false).apply {
            setBackgroundDrawable(rounded(SURFACE, BORDER))
            elevation = dp(8).toFloat()
            // Tapping elsewhere closes the list and keeps the query; tapping the box reopens it.
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
            // The list is placed in screen coordinates. Android 10 made this call public; before it the
            // same switch is setLayoutInScreenEnabled, and calling the new name stops the app.
            if (Build.VERSION.SDK_INT >= 29) setIsLaidOutInScreen(true)
            else runCatching {
                PopupWindow::class.java.getMethod("setLayoutInScreenEnabled", Boolean::class.javaPrimitiveType)
                    .invoke(this, true)
            }
            positionSettingsSearchResults(box, this)
        }
    }

    private fun positionSettingsSearchResults(box: EditText, popup: PopupWindow) {
        val visible = android.graphics.Rect()
        box.getWindowVisibleDisplayFrame(visible)
        val location = IntArray(2)
        box.getLocationOnScreen(location)
        val top = location[1] + box.height + dp(SETTINGS_SEARCH_RESULTS_GAP_DP)
        val width = minOf(box.width, visible.width())
        val maxHeight = minOf(
            visible.bottom - top,
            dp(if (resources.configuration.screenHeightDp < 600)
                SETTINGS_SEARCH_RESULTS_SHORT_HEIGHT_DP else SETTINGS_SEARCH_RESULTS_HEIGHT_DP),
        )
        // Never let Android flip the list above its anchor and cover the field.
        if (width <= 0 || maxHeight <= 0) {
            popup.dismiss()
            return
        }
        val left = location[0].coerceIn(visible.left, visible.right - width)
        val content = popup.contentView
        content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
        val height = content.measuredHeight.coerceIn(1, maxHeight)
        if (popup.isShowing) {
            popup.update(left, top, width, height)
        } else {
            popup.width = width
            popup.height = height
            popup.showAtLocation(box.rootView, Gravity.TOP or Gravity.LEFT, left, top)
        }
    }

    private fun settingsSearchRow(result: SettingsSearchResult): View = column().apply {
        val category = settingsCategoryTitle(result.category)
        isClickable = true
        isFocusable = true
        contentDescription = "${result.title}, $category"
        foreground = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), null, null), focusRing(12)))
        minimumHeight = dp(56)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
        addView(label(result.title, 17, TEXT, true))
        addView(label(category, 13, MUTED))
        setOnClickListener { openSearchResult(result) }
    }

    private fun closeSettingsSearch() {
        val box = settingsSearchBox
        setSearchKeyboard(box, false)
        clearSettingsSearchState()
        box?.clearFocus()
        render()
        descendants(window.decorView).firstOrNull { it.tag == SETTINGS_SEARCH_BUTTON_TAG }?.requestFocus()
    }

    private fun clearSettingsSearchState() {
        settingsSearchJob?.cancel()
        settingsSearchJob = null
        settingsSearchQuery = ""
        settingsSearchExpanded = false
        settingsSearchIndex = null
        settingsSearchRestoreFocus = false
        settingsSearchPopup?.dismiss()
    }

    private fun setSearchKeyboard(view: View?, show: Boolean) {
        view ?: return
        val keyboard = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        if (show) keyboard.showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        else keyboard.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun advancedSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_engineering_lab))
        val caution = card().apply {
            addView(label(getString(R.string.settings_advanced_caution_title), 18, WARNING, true))
            addView(label(getString(R.string.settings_advanced_caution_description), 14, MUTED).apply {
                setPadding(0, dp(6), 0, 0)
            })
        }
        content.addView(caution, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SETTINGS_BLOCK_GAP_DP) })
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.ADVANCED))
    }

    private fun renderSections(
        content: LinearLayout,
        sections: Set<SettingsSection>,
    ) {
        val previous = settingsSectionFilter
        settingsSectionFilter = sections
        try {
            allSettingsSections(content)
        } finally {
            settingsSectionFilter = previous
        }
    }

    private fun allSettingsSections(content: LinearLayout) {
        filteredSection(content, SettingsSection.CARPLAY_CONTROLS,
            getString(R.string.carplay_controls), R.drawable.ic_dp_controls) { card ->
            val gestureFingers = listOf(0, 2, 3, 4)
            choice(card, getString(R.string.settings_gesture_fingers_label),
                gestureFingers.map { if (it == 0) getString(R.string.settings_gesture_disabled) else getString(R.string.settings_gesture_fingers_option, it) },
                gestureFingers.indexOf(AirPlayPersistence.loadSettingsGestureFingers(this)).coerceAtLeast(0),
                reconnects = false) {
                AirPlayPersistence.saveSettingsGestureFingers(this, gestureFingers[it])
            }
            card.addView(label(getString(R.string.settings_gesture_fingers_hint), 14, MUTED).apply {
                setPadding(0, dp(10), 0, 0)
            })

        }
        filteredSection(content, SettingsSection.WHEEL_KEYS,
            getString(R.string.settings_wheel_keys), R.drawable.ic_dp_controls, ::wheelKeysSettings)
        filteredSection(content, SettingsSection.CONNECTION_SETUP,
            getString(R.string.connection_setup), R.drawable.ic_dp_connection) { card ->
            if (searchIndexSink == null) checkHotspotOnEntry()
            wirelessLinkControls(card)
        }
        filteredSection(content, SettingsSection.AUTHENTICATION,
            getString(R.string.mfi_certificate_signing_target), R.drawable.ic_dp_connection) { card ->
            val mfiTargets = listOf(MfiTarget.LOCAL, MfiTarget.USB_CH341)
            val storedMfiTarget = AirPlayPersistence.loadMfiTarget(this)
            if (storedMfiTarget in mfiTargets) {
                choice(card, getString(R.string.mfi_certificate_signing_target), listOf(
                    getString(R.string.local_offline),
                    getString(R.string.usb_ch341),
                ), mfiTargets.indexOf(storedMfiTarget)) { index ->
                    val target = mfiTargets[index]
                    AirPlayPersistence.saveMfiTarget(this, target)
                    setupError = authenticationSetupError(target)
                    render()
                }
                card.addView(label(getString(R.string.settings_mfi_target_description), 14, MUTED))
            }
        }
        filteredSection(content, SettingsSection.MFI_IDENTITY,
            getString(R.string.settings_mfi_identity_title), R.drawable.ic_dp_connection) { card ->
            val installed = MfiIdentityStore.installed(noBackupFilesDir)
            val statusRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            statusRow.addView(
                CoPlaySurfaceViews.createStatusBadge(
                    context = this,
                    label = getString(if (installed) R.string.home_identity_ready else R.string.home_identity_missing),
                    dotColor = if (installed) READY else WARNING,
                    textColor = if (installed) READY else WARNING,
                    fillColor = if (installed) palette.successSoft else palette.warningSoft,
                ),
                LinearLayout.LayoutParams(-2, -2),
            )
            statusRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            statusRow.addView(
                compactActionButton(getString(R.string.settings_mfi_identity_import), primary = !installed) {
                    pendingMfiIdentityFile = null
                    chooseMfiIdentityFiles()
                },
                LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(12) },
            )
            card.addView(statusRow)
        }
        filteredSection(content, SettingsSection.DIAGNOSTICS,
            getString(R.string.diagnostics), R.drawable.ic_dp_diagnostics) { card ->
            val row1 = row()
            row1.addView(
                button(getString(R.string.settings_permission_check), false) { showPermissionCheck() }.apply { textSize = 16f },
                LinearLayout.LayoutParams(0, dp(52), 1f),
            )
            exportButton = button(if (exportInProgress) getString(R.string.saving_report) else getString(R.string.save_diagnostic_report), false) {
                saveReportToDownloads()
            }.apply { isEnabled = !exportInProgress; textSize = 16f }
            row1.addView(exportButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(12) })
            card.addView(row1)

            val row2 = row()
            row2.addView(
                button(getString(R.string.choose_save_location), false) { chooseReportDestination() }.apply { textSize = 16f },
                LinearLayout.LayoutParams(0, dp(52), 1f),
            )
            row2.addView(
                button(getString(R.string.settings_report_on_phone), false) { openBackup() }.apply { textSize = 16f },
                LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(12) },
            )
            card.addView(row2)

            val destination = getString(R.string.reports_save_to_downloads_diplay)
            card.addView(label(destination + getString(R.string.nothing_is_sent_automatically_protocol_payloads_and_creden), 14, MUTED).apply { setPadding(0, dp(12), 0, 0) })

        }
        filteredSection(content, SettingsSection.AUTOMATIC_CONNECTION,
            getString(R.string.automatic_connection), R.drawable.ic_dp_automation) { card ->
            toggle(card, getString(R.string.connect_when_diplay_opens), getString(R.string.default_connection_description), CoPlayPreferences.autoConnect(this)) { CoPlayPreferences.saveAutoConnect(this, it) }
            toggle(card, getString(R.string.connect_when_iphone_bluetooth_connects),
                getString(R.string.connect_when_iphone_bluetooth_connects_description),
                CoPlayPreferences.connectOnPhoneBluetooth(this)) { enabled ->
                CoPlayPreferences.saveConnectOnPhoneBluetooth(this, enabled)
                if (enabled && Build.VERSION.SDK_INT >= 31 &&
                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    bluetoothAutoConnectPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else if (enabled && CoPlayPreferences.phoneAddress(this) == null) choosePhone()
            }
            val connectionModes = DefaultConnectionMode.entries
            choice(card, getString(R.string.default_connection_mode), listOf(
                getString(R.string.default_connection_last_used),
                getString(R.string.default_connection_wireless),
                getString(R.string.default_connection_usb)
            ), connectionModes.indexOf(CoPlayPreferences.defaultConnectionMode(this)), reconnects = false) {
                CoPlayPreferences.saveDefaultConnectionMode(this, connectionModes[it])
            }
            toggle(card,
                getString(R.string.settings_usb_auto_takeover),
                getString(R.string.settings_usb_auto_takeover_description),
                AirPlayPersistence.loadUsbAutoTakeover(this)) { enabled ->
                AirPlayPersistence.saveUsbAutoTakeover(this, enabled)
            }
            toggle(card, getString(R.string.open_after_the_car_starts),
                getString(R.string.availability_depends_on_your_head_unit_s_startup_settings),
                AirPlayPersistence.loadAutoStartOnBoot(this)) {
                AirPlayPersistence.saveAutoStartOnBoot(this, it)
            }
            val autoConfirmActive = UsbPermissionSetup.Permission.ACCESSIBILITY.granted(this)
            toggle(
                card,
                getString(R.string.usb_auto_confirm_title),
                getString(R.string.usb_auto_confirm_subtitle),
                autoConfirmActive,
            ) { enabled ->
                if (enabled) promptEnableUsbAutoConfirm()
                else {
                    if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
                    render()
                }
            }
            if (!autoConfirmActive) {
                card.addView(
                    button(
                        getString(R.string.btn_auto_apply_permissions),
                        true,
                    ) {
                        autoApplyPermissions()
                    },
                    matchButton(8, 54),
                )
            } else {
                card.addView(label(getString(R.string.usb_auto_confirm_active_hint), 14, READY).apply {
                    setPadding(0, dp(4), 0, dp(8))
                })
            }
            card.addView(button(chooseIphoneTitle(), false) { choosePhone() }, matchButton(12, 60))
        }
        filteredSection(content, SettingsSection.DISPLAY_AND_PERFORMANCE,
            getString(R.string.display_and_performance), R.drawable.ic_dp_display) { card ->
            val nightModes = nightModeChoices()
            val nightMode = AirPlayPersistence.loadCarPlayNightMode(this)
            // Outside light prefers the car's body twilight sensor; the lux threshold only applies
            // to Android's own light sensor, which this head unit does not have.
            val outsideUsesTwilight = run.jianyun.coplay.hud.EcarxTwilightSensor.supported(this)
            val ambientControls = column().apply {
                visibility = if (nightMode == CarPlayNightMode.AMBIENT) View.VISIBLE else View.GONE
            }
            val vehicleControls = column().apply {
                visibility = if (nightMode == CarPlayNightMode.VEHICLE) View.VISIBLE else View.GONE
            }
            val scheduleControls = column().apply {
                visibility = if (nightMode == CarPlayNightMode.SCHEDULE) View.VISIBLE else View.GONE
            }
            choice(
                card,
                getString(R.string.carplay_night_mode),
                nightModeLabels(nightModes),
                nightModes.indexOf(nightMode),
                reconnects = false,
            ) { index ->
                AirPlayPersistence.saveCarPlayNightMode(this, nightModes[index])
                ambientControls.visibility = if (nightModes[index] == CarPlayNightMode.AMBIENT) View.VISIBLE else View.GONE
                vehicleControls.visibility = if (nightModes[index] == CarPlayNightMode.VEHICLE) View.VISIBLE else View.GONE
                scheduleControls.visibility = if (nightModes[index] == CarPlayNightMode.SCHEDULE) View.VISIBLE else View.GONE
                handler.post(::checkForAppearanceChange)
            }
            card.addView(label(getString(R.string.carplay_night_time_note), 14, MUTED).apply {
                setPadding(0, 0, 0, dp(18))
            })
            val outsideHint = if (outsideUsesTwilight) R.string.settings_carplay_night_outside_twilight_hint
            else R.string.carplay_night_ambient_hint
            ambientControls.addView(label(getString(outsideHint), 14, MUTED).apply {
                setPadding(0, 0, 0, dp(18))
            })
            if (!outsideUsesTwilight) ambientLightThresholdControl(ambientControls)
            nightDelaySettingControl(ambientControls, R.string.ambient_delay_title, R.string.ambient_delay_hint,
                0..60, 0, R.string.ambient_delay_summary, { AirPlayPersistence.loadAmbientDelaySeconds(this) },
                save = { AirPlayPersistence.saveAmbientDelaySeconds(this, it) })
            card.addView(ambientControls)
            vehicleControls.addView(label(getString(R.string.carplay_night_vehicle_hint), 14, MUTED).apply {
                setPadding(0, 0, 0, dp(18))
            })
            card.addView(vehicleControls)
            scheduleControls.addView(label(getString(R.string.carplay_night_schedule_hint), 14, MUTED).apply {
                setPadding(0, 0, 0, dp(18))
            })
            scheduleTimeControl(scheduleControls, start = true)
            scheduleTimeControl(scheduleControls, start = false)
            card.addView(scheduleControls)
            val pictureRow = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60)
                setPadding(dp(18), dp(12), dp(14), dp(12))
                isClickable = true
                isFocusable = true
                background = RippleDrawable(
                    ColorStateList.valueOf(RIPPLE),
                    CoPlaySurfaceViews.surfaceDrawable(this@CoPlayActivity, palette.surfaceElevated, palette.divider, 12),
                    GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(12).toFloat() },
                )
                foreground = focusRing(12)
                setOnClickListener {
                    OwnScreenStart.start(this@CoPlayActivity, CarPlayScreen.intent(this@CoPlayActivity)
                        .putExtra("picture_controls", true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
                val infoCol = column().apply {
                    addView(label(getString(R.string.picture_adjustments), 17, TEXT, true))
                    addView(label(getString(R.string.quick_control_subtitle_picture), 14, MUTED).apply {
                        setPadding(0, dp(2), 0, 0)
                    })
                }
                addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))
                addView(
                    ImageView(this@CoPlayActivity).apply {
                        setImageResource(R.drawable.ic_dp_chevron)
                        imageTintList = ColorStateList.valueOf(ACCENT)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(12) },
                )
            }
            searchIndexSink?.add(getString(R.string.picture_adjustments))
            card.addView(pictureRow)
            carPlaySizeControl(card)
            resolutionSettingControl(
                card, R.string.resolution, R.string.custom_resolution_hint,
                CarPlayDisplayScale.MIN_PERCENT..CarPlayDisplayScale.MAX_PERCENT, 100,
                R.string.custom_resolution_summary,
                { AirPlayPersistence.loadDisplayScalePercent(this) }, reconnects = true,
                save = { AirPlayPersistence.saveDisplayScalePercent(this, it) },
            )
            frameRateControl(card)
            carPlayDockControl(card)
            addSystemBarControls(
                hideTopBar = AirPlayPersistence.loadHideTopBar(this),
                hideBottomBar = AirPlayPersistence.loadHideBottomBar(this),
                onHideTopBarChanged = { enabled ->
                    AirPlayPersistence.saveHideTopBar(this, enabled)
                    applyFullscreenMode()
                },
                onHideBottomBarChanged = { enabled ->
                    AirPlayPersistence.saveHideBottomBar(this, enabled)
                    applyFullscreenMode()
                },
            ) { labelRes, checked, onChanged ->
                val descriptionRes = if (labelRes == R.string.hide_the_status_bar) {
                    R.string.settings_hide_status_bar_description
                } else {
                    R.string.settings_hide_navigation_bar_description
                }
                toggle(card, getString(labelRes), getString(descriptionRes), checked, save = onChanged)
            }
        }
        if (settingsSectionFilter?.contains(SettingsSection.ECARX_CLUSTER_DISPLAY) != false &&
            run.jianyun.coplay.hud.EcarxCapabilities.detect(this).identified) filteredSection(content,
            SettingsSection.ECARX_CLUSTER_DISPLAY, getString(R.string.settings_ecarx_cluster_display),
            R.drawable.ic_dp_display) { card ->
            lateinit var safeAreaButton: Button
            safeAreaButton = button(getString(R.string.settings_ecarx_cluster_safe_area) + VALUE_SEPARATOR +
                getString(if (AirPlayPersistence.loadClusterSafeAreaRect(this) == null)
                    R.string.settings_ecarx_cluster_safe_area_default else R.string.settings_ecarx_cluster_safe_area_custom),
                false) { openClusterSafeAreaEditor(safeAreaButton) }
            safeAreaButton.tag = R.string.settings_ecarx_cluster_safe_area
            safeAreaButton.minHeight = dp(CONTROL_HEIGHT_DP)
            card.addView(safeAreaButton, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(SETTINGS_BLOCK_GAP_DP)
            })
        }
        filteredSection(content, SettingsSection.EXPERIMENTAL_DISPLAY,
            getString(R.string.settings_experimental_display), R.drawable.ic_dp_display) { card ->
            toggle(card, getString(R.string.settings_fps_counter), getString(R.string.settings_fps_counter_description),
                AirPlayPersistence.loadFpsCounter(this)) { AirPlayPersistence.saveFpsCounter(this, it) }
            toggle(card, getString(R.string.right_hand_drive), getString(R.string.place_carplay_s_controls_closer_to_the_driver), AirPlayPersistence.loadRightHandDrive(this)) { AirPlayPersistence.saveRightHandDrive(this, it); markReconnectNeeded() }
            if (AirPlayPersistence.isEcarxHeadUnit(this)) {
                toggle(card, getString(R.string.settings_ecarx_cluster_mirror_main),
                    getString(R.string.settings_ecarx_cluster_mirror_main_description),
                    EcarxOutputSettings.mirrorMainScreen(this)) { enabled ->
                    EcarxOutputSettings.setMirrorMainScreen(this, enabled)
                    markReconnectNeeded()
                }
            }
            card.addView(button(getString(R.string.settings_hotspot_probe_title), false, ::openHotspotProbe),
                matchButton(SETTINGS_BLOCK_GAP_DP, CONTROL_HEIGHT_DP))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                toggle(card, getString(R.string.launcher_map_sharing),
                    getString(R.string.launcher_map_sharing_description),
                    AirPlayPersistence.loadLauncherMapSharing(this)) {
                    AirPlayPersistence.saveLauncherMapSharing(this, it)
                    if (!AirPlayPersistence.isEcarxHeadUnit(this) && !AirPlayPersistence.loadLauncherMapSharing(this)) {
                        markReconnectNeeded()
                    }
                }
            }
        }
        // Opt-in controls that can cost sound or video on some head units.
        filteredSection(content, SettingsSection.MEDIA_OUTPUT,
            getString(R.string.settings_media_output_mode), R.drawable.ic_dp_audio) { card ->
            val modes = listOf(MediaSessionMode.ECARX, MediaSessionMode.ANDROID)
            segments(card, getString(R.string.settings_media_output_mode), listOf(
                getString(R.string.settings_media_output_ecarx),
                getString(R.string.settings_media_output_android),
            ), modes.indexOf(MediaSessionSettings.mode(this))) {
                MediaSessionSettings.setMode(this, modes[it])
                render()
                markReconnectNeeded()
            }
            card.addView(label(getString(R.string.settings_media_output_description), 14, MUTED))
            if (MediaSessionSettings.mode(this) == MediaSessionMode.ANDROID) {
                toggle(card, getString(R.string.settings_hy_artwork_broadcast),
                    getString(R.string.settings_hy_artwork_broadcast_description),
                    MediaSessionSettings.hyArtworkBroadcast(this)) {
                    MediaSessionSettings.setHyArtworkBroadcast(this, it)
                }
            }
            // The door and engine triggers need the car's signals, so only ECARX head units offer them.
            if (run.jianyun.coplay.hud.EcarxVehicleSignalProbe.supported(this)) {
                for ((trigger, title, description) in listOf(
                    Triple(MusicPauseTrigger.DOOR, R.string.settings_music_pause_door, R.string.settings_music_pause_door_description),
                    Triple(MusicPauseTrigger.ENGINE_OFF, R.string.settings_music_pause_engine_off, R.string.settings_music_pause_engine_off_description),
                )) {
                    toggle(card, getString(title), getString(description), MusicPauseSettings.enabled(this, trigger)) {
                        MusicPauseSettings.setEnabled(this, trigger, it)
                    }
                }
            }
        }
        filteredSection(content, SettingsSection.ADVANCED_MEDIA,
            getString(R.string.settings_advanced_media), R.drawable.ic_dp_advanced) { card ->
            toggle(card, getString(R.string.efficient_video), getString(R.string.use_hevc_leave_off_for_the_widest_head_unit_compatibility), AirPlayPersistence.loadHevcEnabled(this)) {
                AirPlayPersistence.saveHevcEnabled(this, it)
                markReconnectNeeded()
                render()
            }
            val hevc = AirPlayPersistence.loadHevcEnabled(this)
            toggle(card, getString(R.string.settings_direct_video_output),
                getString(R.string.settings_direct_video_output_description),
                AirPlayPersistence.loadDirectVideoOutput(this)) {
                AirPlayPersistence.saveDirectVideoOutput(this, it)
                reconnectIfRunning()
            }
            toggle(card, getString(R.string.settings_native_wired_data_path),
                getString(R.string.settings_native_wired_data_path_description),
                AirPlayPersistence.loadNativeWiredDataPath(this)) {
                AirPlayPersistence.saveNativeWiredDataPath(this, it)
                markReconnectNeeded()
            }
            toggle(card, getString(R.string.settings_low_latency_decoder),
                getString(R.string.settings_low_latency_decoder_description),
                AirPlayPersistence.loadLowLatencyDecoder(this)) {
                AirPlayPersistence.saveLowLatencyDecoder(this, it)
                markReconnectNeeded()
            }
            toggle(card, getString(R.string.call_echo_cancellation), getString(R.string.call_echo_cancellation_description),
                AirPlayPersistence.loadCallEchoCancellation(this)) {
                AirPlayPersistence.saveCallEchoCancellation(this, it)
                markReconnectNeeded()
            }
            toggle(card, getString(R.string.call_voice_filter), getString(R.string.call_voice_filter_description),
                AirPlayPersistence.loadCallVoiceFilter(this)) {
                AirPlayPersistence.saveCallVoiceFilter(this, it)
                markReconnectNeeded()
            }
            toggle(card, getString(R.string.phone_audio_route), getString(R.string.phone_audio_route_description),
                PhoneAudioRouteSettings.carPlayCalls(this)) {
                PhoneAudioRouteSettings.setCarPlayCalls(this, it)
                PhoneAudioRoute.settingsChanged(this)
            }
            toggle(card, getString(R.string.phone_audio_route_apps), getString(R.string.phone_audio_route_apps_description),
                PhoneAudioRouteSettings.voipApps(this)) {
                PhoneAudioRouteSettings.setVoipApps(this, it)
                PhoneAudioRoute.settingsChanged(this)
                // The watcher for other apps' calls needs CoPlay running outside a CarPlay session too, which
                // the accessibility service provides.
                if (it && !WheelKeyService.connected()) {
                    Thread({ WheelKeyService.enable(this) }, "coplay-phone-audio-enable").start()
                }
            }
            audioFocusControls(card)
            if (resources.getBoolean(R.bool.config_advanced_audio_channel_mapping)) {
                toggle(card, getString(R.string.advanced_audio_channel_mapping),
                    getString(R.string.use_usage_content_type_routing_instead_of_stream_type),
                    AirPlayPersistence.loadAdvancedAudioChannelMapping(this)) {
                    AirPlayPersistence.saveAdvancedAudioChannelMapping(this, it)
                    markReconnectNeeded()
                }
            }
            toggle(card, getString(R.string.main_buffered_audio), getString(R.string.main_buffered_audio_description),
                AirPlayPersistence.loadMainBufferedAudio(this)) {
                AirPlayPersistence.saveMainBufferedAudio(this, it)
                reconnectIfRunning()
            }
            toggle(card, getString(R.string.settings_speech_without_low_rates), getString(R.string.settings_speech_without_low_rates_description),
                AirPlayPersistence.loadSpeechWithout8And16Khz(this)) {
                AirPlayPersistence.saveSpeechWithout8And16Khz(this, it)
                reconnectIfRunning()
            }
            toggle(card, getString(R.string.settings_call_at_call_rate), getString(R.string.settings_call_at_call_rate_description),
                AirPlayPersistence.loadCallAtCallRate(this)) {
                AirPlayPersistence.saveCallAtCallRate(this, it)
                markReconnectNeeded()
            }
        }
        filteredSection(content, SettingsSection.CAR_BUTTON,
            getString(R.string.car_button_in_carplay), R.drawable.ic_dp_car) { card -> carButtonCard = card; carButtonControls(card) }
        filteredSection(content, SettingsSection.AUDIO_ROUTING,
            getString(R.string.audio_routing), R.drawable.ic_dp_audio) { card ->
            val followsIphone = AirPlayPersistence.loadNavigationFollowsIphone(this)
            if (run.jianyun.coplay.hud.EcarxCapabilities.detect(this).identified) {
                toggle(card, getString(R.string.settings_navigation_follows_iphone),
                    getString(R.string.settings_navigation_follows_iphone_description), followsIphone) {
                    AirPlayPersistence.saveNavigationFollowsIphone(this, it)
                    markReconnectNeeded()
                    render()
                }
            }
            // The car's own navigation volume sets the prompts then.
            if (!followsIphone) {
                val gainSlider = overlaySliderRow(
                    getString(R.string.settings_navigation_attenuation),
                    (run.jianyun.coplay.media.NavigationAudioGain.MIN_DB..
                        run.jianyun.coplay.media.NavigationAudioGain.MAX_DB).toList(),
                    AirPlayPersistence.loadNavigationAudioAttenuationDb(this),
                ) { db -> getString(R.string.settings_navigation_attenuation_value, db) }
                val gainTitle = getString(R.string.settings_navigation_attenuation)
                gainSlider.slider.contentDescription = gainTitle + ": " +
                    getString(R.string.settings_navigation_attenuation_value,
                        AirPlayPersistence.loadNavigationAudioAttenuationDb(this))
                gainSlider.onSave = { db ->
                    AirPlayPersistence.saveNavigationAudioAttenuationDb(this, db)
                    CarPlayBackgroundSession.snapshot()?.sink?.setNavigationAttenuationDb(db)
                    gainSlider.slider.contentDescription = gainTitle + ": " +
                        getString(R.string.settings_navigation_attenuation_value, db)
                }
                card.addView(gainSlider)
                card.addView(label(getString(R.string.settings_navigation_attenuation_description), 14, MUTED).apply {
                    setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, 0)
                })
            }
            settingsDetails(card, R.string.settings_audio_tuning, audioTuningExpanded, { audioTuningExpanded = it }) { details ->
                mediaChannelControl(details)
                if (!followsIphone) navigationChannelControl(details)
                musicBufferChoice(details, wireless = true)
                musicBufferChoice(details, wireless = false)
                val mediaYieldToggle = toggle(details, getString(R.string.settings_bluetooth_media_yield),
                    getString(R.string.settings_bluetooth_media_yield_description),
                    CarBluetoothProfileGuard.mediaOnlyEnabled(this),
                    enabled = !AirPlayPersistence.loadCarBluetoothAudio(this)) {
                    CarBluetoothProfileGuard.saveMediaOnlyEnabled(this, it)
                    markReconnectNeeded()
                }
                toggle(details, getString(R.string.settings_car_bluetooth_audio), getString(R.string.settings_car_bluetooth_audio_description),
                    AirPlayPersistence.loadCarBluetoothAudio(this)) {
                    AirPlayPersistence.saveCarBluetoothAudio(this, it)
                    mediaYieldToggle.isEnabled = !it
                    reconnectIfRunning()
                }
            }
        }
        filteredSection(content, SettingsSection.NAVIGATION_WHEEL,
            getString(R.string.settings_navigation_wheel_volume), R.drawable.ic_dp_audio) { card ->
            navigationWheelControls(card)
        }
        filteredSection(content, SettingsSection.LOCATION,
            getString(R.string.location), R.drawable.ic_dp_navigation) { card ->
            toggle(card, getString(R.string.report_location_to_iphone),
                getString(R.string.sends_precise_android_location_as_carplay_gps_data_when_th),
                AirPlayPersistence.loadLocationReportingEnabled(this), save = ::onLocationReportingChanged)
            card.addView(label(getString(R.string.location_reporting_reconnects), 14, MUTED))
        }
        // The ECARX (亿咖通) instrument-cluster output. It serves the turn-by-turn guidance goal, so it
        // shares the Navigation category with the location card.
        if (settingsSectionFilter?.contains(SettingsSection.LOCATION) != false &&
            run.jianyun.coplay.hud.EcarxCapabilities.detect(this).identified) filteredSection(content, SettingsSection.LOCATION,
            getString(R.string.ecarx_navigation), R.drawable.ic_dp_navigation) { card ->
            ecarxNavigationOutputs(card)
        }
        // A launcher shortcut. Some head units' launchers list only their own cards, so a normally
        // installed app never appears on the home screen; this app draws its own way back instead (#650).
        filteredSection(content, SettingsSection.LAUNCHER_BUBBLE,
            getString(R.string.settings_launcher_bubble), R.drawable.ic_dp_bubble) { card ->
            toggle(card, getString(R.string.settings_launcher_bubble),
                getString(R.string.settings_launcher_bubble_description),
                AirPlayPersistence.loadLauncherBubble(this)) { enabled ->
                AirPlayPersistence.saveLauncherBubble(this, enabled)
                if (enabled && !LauncherBubble.permitted(this)) openOverlayPermission()
                if (!enabled) LauncherBubble.hide()
            }
            if (AirPlayPersistence.loadLauncherBubble(this)) {
                val sizes = LauncherBubbleLayout.sizePercents
                choice(card, getString(R.string.settings_launcher_bubble_size),
                    sizes.map { getString(R.string.percent_value, it) },
                    sizes.indexOf(AirPlayPersistence.loadLauncherBubbleSize(this)), reconnects = false) {
                    AirPlayPersistence.saveLauncherBubbleSize(this, sizes[it])
                }
                val overlay = LauncherBubble.permitted(this)
                card.addView(label(if (overlay) getString(R.string.center_map_overlay_allowed)
                    else getString(R.string.center_map_overlay_missing), 14, if (overlay) MUTED else WARNING))
            }
        }
        filteredSection(content, SettingsSection.PERMISSIONS_AND_HELP,
            getString(R.string.permissions_and_connection_help), R.drawable.ic_dp_permissions) { card ->
            card.addView(label(getString(R.string.nearby_devices_connects_your_iphone_microphone_enables_sir), 15, MUTED))
            val actions = row()
            actions.addView(
                button(getString(R.string.app_permissions), false) { openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }.apply { textSize = 15f },
                LinearLayout.LayoutParams(0, dp(52), 1f),
            )
            actions.addView(
                button(getString(R.string.bluetooth_settings), false) { openBluetoothSettings() }.apply { textSize = 15f },
                LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(10) },
            )
            actions.addView(
                button(getString(R.string.wireless_connection_help), false) { wirelessHelp() }.apply { textSize = 15f },
                LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(10) },
            )
            card.addView(actions)
        }
        languageSettings(content)
    }

    private fun about(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_system_about))
        section(content, getString(R.string.about_ecarx_edition_version, displayVersion()), R.drawable.ic_dp_about) { card ->
            card.addView(label(getString(R.string.an_independent_carplay_receiver_for_android_head_units_wir), 15, MUTED))
            if (UpdateAvailability.enabled(this)) {
                val build = appBuildNumber()
                val installedNotes = UpdateAvailability.installedNotes(this, build)
                val notesCollapsed = !updates.installedNotesShown || (installedNotes == null && !updates.installedNotesLoading)
                val canPairButtons = (updates.updateStage == CoPlayUpdates.Stage.IDLE || updates.updateStage == CoPlayUpdates.Stage.FAILED) &&
                    notesCollapsed && updates.updateMessage == null && !updates.installedNotesShown
                if (canPairButtons) {
                    val actionPair = row()
                    actionPair.addView(
                        button(getString(R.string.update_check), false) { updates.checkForUpdates() }.apply { textSize = 16f },
                        LinearLayout.LayoutParams(0, dp(52), 1f),
                    )
                    actionPair.addView(
                        button(getString(R.string.settings_installed_notes), false) { updates.showInstalledNotes() }.apply { textSize = 16f },
                        LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(12) },
                    )
                    card.addView(actionPair)
                } else {
                    card.addView(updateRow())
                    installedNotesRow(card)
                }
                updateSourceChoice(card)
                toggle(card, getString(R.string.settings_background_update_checks),
                    getString(R.string.settings_background_update_checks_description),
                    UpdateAvailability.backgroundChecksEnabled(this)) { UpdateAvailability.saveBackgroundChecksEnabled(this, it) }
            }
        }
        section(content, getString(R.string.settings_app_appearance), R.drawable.ic_dp_display) { card ->
            val appearances = listOf(AppAppearance.AUTO, AppAppearance.DARK, AppAppearance.LIGHT)
            segments(card, getString(R.string.settings_app_appearance), listOf(
                getString(R.string.settings_app_appearance_auto), getString(R.string.settings_app_appearance_dark),
                getString(R.string.settings_app_appearance_light),
            ), appearances.indexOf(AirPlayPersistence.loadAppAppearance(this))) { index ->
                AirPlayPersistence.saveAppAppearance(this, appearances[index])
                rememberLaunchAppearance()
                handler.post { checkForAppearanceChange() }
            }
        }
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.ABOUT))
        section(content, getString(R.string.backup_title), R.drawable.ic_dp_advanced) { card ->
            val backupRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            backupRow.addView(
                label(getString(R.string.backup_open_description), 15, MUTED),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            backupRow.addView(
                compactActionButton(getString(R.string.backup_open), primary = false) { openBackup() },
                LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(16) },
            )
            card.addView(backupRow)
        }
        section(content, getString(R.string.made_possible_by_open_source), R.drawable.ic_dp_about) { card ->
            val licenseRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            licenseRow.addView(
                label(getString(R.string.receiver_based_on_xcertplay_licensed_under_gpl_3_0_diplay), 15, MUTED),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            licenseRow.addView(
                compactActionButton(getString(R.string.settings_open_source_licenses), primary = false) {
                    val files = assets.list("licenses").orEmpty().sorted().toTypedArray()
                    appDialogBuilder().setTitle(R.string.settings_open_source_licenses)
                        .setItems(files) { _, index ->
                            val text = assets.open("licenses/${files[index]}").bufferedReader().use { it.readText() }
                            val body = label(text, 14, TEXT).apply {
                                setPadding(dp(SETTINGS_BLOCK_GAP_DP), dp(SETTINGS_BLOCK_GAP_DP),
                                    dp(SETTINGS_BLOCK_GAP_DP), dp(SETTINGS_BLOCK_GAP_DP))
                                setTextIsSelectable(true)
                                Linkify.addLinks(this, Linkify.WEB_URLS)
                            }
                            appDialogBuilder().setTitle(files[index])
                                .setView(ScrollView(appDialogContext()).apply { addView(body) })
                                .setPositiveButton(R.string.close, null).show()
                        }
                        .setPositiveButton(R.string.close, null).show()
                },
                LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(16) },
            )
            card.addView(licenseRow)
        }
        val labBar = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(14))
            background = rounded(SURFACE, BORDER)
            addView(ImageView(this@CoPlayActivity).apply {
                setImageResource(R.drawable.ic_dp_advanced)
                imageTintList = ColorStateList.valueOf(MUTED)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12) })
            addView(
                label(getString(R.string.settings_advanced_caution_title), 15, MUTED),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            addView(
                compactActionButton(getString(R.string.settings_engineering_lab), primary = false) {
                    openSettingsCategory(SettingsCategory.ADVANCED)
                },
                LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(12) },
            )
        }
        content.addView(labBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(CONTROL_GAP_DP) })
    }

    private fun openBackup(from: SettingsCategory = SettingsCategory.ABOUT) {
        backupOpenedFrom = from
        page = "backup"
        render()
    }

    private fun backup(content: LinearLayout) {
        val preferredPrefix = when (AirPlayPersistence.loadWirelessHotspotMode(this)) {
            WirelessHotspotMode.WIFI_P2P -> "p2p"
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> "ap"
            WirelessHotspotMode.MANUAL, WirelessHotspotMode.EXISTING_WIFI -> "wlan"
        }
        val addresses = SettingsBackupServer.addressCandidates(preferredPrefix)
        // The same page serves both; opened from Diagnostics, it says what the driver came for.
        val forReport = backupOpenedFrom == SettingsCategory.DIAGNOSTICS
        content.addView(label(getString(if (forReport) R.string.settings_report_on_phone else R.string.backup_title), 40, TEXT, true))
        var endpoint = backupEndpoint
        if ((backupServer == null || endpoint == null) && addresses.isEmpty()) {
            content.addView(space(SETTINGS_BLOCK_GAP_DP))
            content.addView(label(getString(R.string.backup_no_network), 16, MUTED))
            return
        }
        if (backupServer == null || endpoint == null) {
            val created = SettingsBackupServer(
                page = backupPageHtml(),
                export = { SettingsBackupCodec.export(this, appVersionName()) },
                import = { SettingsBackupCodec.import(this, it) },
                report = { diagnosticReportText(applicationContext, setupReady = setupError == null).toByteArray(Charsets.UTF_8) },
                codePage = assets.open("settings-code.html").use { it.readBytes() },
            )
            created.onCodeEntryClosed = {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && backupServer === created) render()
                }
            }
            created.onIdle = {
                runOnUiThread {
                    if (isFinishing || isDestroyed || backupServer !== created) return@runOnUiThread
                    stopBackupServer()
                    page = "settings"
                    settingsCategory = backupOpenedFrom
                    render()
                }
            }
            created.onImported = { outcome ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    backupSummary = if (outcome.invalid) getString(R.string.backup_import_invalid)
                    else getString(R.string.backup_summary, outcome.applied, outcome.skipped)
                    if (!outcome.invalid && outcome.applied > 0) markReconnectNeeded()
                    render()
                }
            }
            endpoint = created.start()
            if (endpoint == null) {
                created.stop()
                content.addView(space(SETTINGS_BLOCK_GAP_DP))
                content.addView(label(getString(R.string.backup_no_network), 16, MUTED))
                return
            }
            backupServer = created
            backupEndpoint = endpoint
            backupSummary = null
        }
        val active = endpoint
        backupServer?.landing = if (forReport) "#report" else ""
        val qr = ImageView(this).apply {
            val side = dp(240)
            setImageBitmap(SettingsQrCode.encode(active.url(addresses.first()) + if (forReport) "#report" else "", side))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        content.addView(space(SETTINGS_BLOCK_GAP_DP))
        content.addView(card().apply {
            addView(label(getString(if (forReport) R.string.settings_report_on_phone_hint else R.string.backup_page_hint), 16, MUTED))
            addView(qr, LinearLayout.LayoutParams(dp(240) + dp(24), dp(240) + dp(24)).apply {
                topMargin = dp(SETTINGS_BLOCK_GAP_DP); gravity = Gravity.CENTER_HORIZONTAL
            })
            backupSummary?.let {
                addView(label(it, 15, TEXT).apply { setPadding(0, dp(16), 0, 0) })
            }
            // For a computer, or a phone whose camera will not read the code.
            addView(label(
                if (backupServer?.codeEntryOpen == true) {
                    getString(R.string.backup_type_address, active.typedAddress(addresses.first()),
                        active.code.chunked(3).joinToString(" "))
                } else getString(R.string.backup_code_entry_closed),
                16,
                TEXT,
            ).apply { setPadding(0, dp(16), 0, 0) })
            if (addresses.size > 1) {
                addView(label(
                    addresses.drop(1).joinToString("\n") { getString(R.string.backup_other_addresses, it) },
                    14,
                    MUTED,
                ).apply { setPadding(0, dp(16), 0, 0) })
            }
        })
    }

    private fun authenticationSetupError(target: MfiTarget): String? =
        runCatching { CoPlayBootstrap.ensure(this, target) }.exceptionOrNull()?.let {
            android.util.Log.e("CoPlaySetup", "CarPlay authentication could not be loaded", it)
            getString(if (it is MfiIdentityStore.Missing) R.string.setup_error_auth_missing else R.string.setup_error_auth)
        }

    private fun chooseMfiIdentityFiles() {
        launchCarButtonImagePicker(
            openDocument = { mfiIdentityDocumentPicker.launch(arrayOf("*/*")) },
            getContent = { mfiIdentityContentPicker.launch("*/*") },
            documentPickerIsSystem = documentPickerIsSystem(),
        ).onFailure { toast(getString(R.string.settings_mfi_identity_no_picker)) }
    }

    private fun importMfiIdentity(picked: List<Uri>) {
        val uris = (listOfNotNull(pendingMfiIdentityFile) + picked).distinct()
        pendingMfiIdentityFile = null
        when {
            picked.isEmpty() -> return
            uris.size == 1 -> {
                pendingMfiIdentityFile = uris.single()
                toast(getString(R.string.settings_mfi_identity_pick_other))
                chooseMfiIdentityFiles()
                return
            }
            uris.size != 2 -> {
                toast(getString(R.string.settings_mfi_identity_pick_two))
                return
            }
        }
        Thread({
            val outcome = runCatching {
                val (first, second) = uris.map { uri ->
                    MfiIdentityStore.readBounded(contentResolver.openInputStream(uri) ?: error("Could not open the identity file"))
                }
                MfiIdentityStore.import(noBackupFilesDir, first, second)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                outcome.fold(
                    {
                        CoPlayBootstrap.invalidate()
                        setupError = authenticationSetupError(AirPlayPersistence.loadMfiTarget(this))
                        toast(getString(R.string.settings_mfi_identity_imported))
                        markReconnectNeeded()
                        render()
                    },
                    { failure ->
                        android.util.Log.w("CoPlaySetup", "CarPlay identity import failed", failure)
                        toast(getString(R.string.settings_mfi_identity_import_failed))
                    },
                )
            }
        }, "coplay-mfi-import").start()
    }

    private fun stopBackupServer() {
        backupServer?.stop()
        backupServer = null
        backupEndpoint = null
        backupSummary = null
    }

    private fun backupPageHtml(): ByteArray = assets.open("settings-backup.html").use { it.readBytes() }

    private fun updateRow(): View {
        val container = column().apply { setPadding(0, dp(12), 0, 0) }
        updates.updateMessage?.let { container.addView(label(it, 14, MUTED)) }
        updates.updateRelease?.takeIf { updates.updateStage != CoPlayUpdates.Stage.IDLE && updates.updateStage != CoPlayUpdates.Stage.CHECKING }?.let { release ->
            container.addView(label(getString(R.string.settings_update_notes_title, release.tagName), 16, TEXT, true))
            container.addView(label(release.notes.ifBlank { getString(R.string.settings_update_notes_empty) }, 14, MUTED)
                .apply { setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, 0) })
        }
        when (updates.updateStage) {
            CoPlayUpdates.Stage.IDLE, CoPlayUpdates.Stage.FAILED ->
                container.addView(button(getString(R.string.update_check), false) { updates.checkForUpdates() },
                    matchButton(if (updates.updateMessage == null) 0 else 10, 60))
            CoPlayUpdates.Stage.CHECKING -> container.addView(label(getString(R.string.update_checking), 14, MUTED))
            CoPlayUpdates.Stage.AVAILABLE -> container.addView(
                button(getString(R.string.update_download), true) { updates.downloadUpdate() },
                matchButton(10, 60))
            CoPlayUpdates.Stage.DOWNLOADING -> container.addView(label(getString(R.string.update_downloading, updates.updateProgress ?: 0), 14, MUTED))
            CoPlayUpdates.Stage.VERIFYING -> container.addView(label(getString(R.string.update_verifying), 14, MUTED))
            CoPlayUpdates.Stage.READY -> {
                container.addView(
                    button(getString(R.string.update_install, updates.updateRelease?.tagName.orEmpty()), true) { updates.installUpdate() },
                    matchButton(10, 60))
                updates.updateSavedPath?.let { container.addView(label(getString(R.string.update_saved_to, it), 13, MUTED).apply { setPadding(0, dp(10), 0, 0) }) }
            }
        }
        return container
    }

    private fun installedNotesRow(card: LinearLayout) {
        val build = appBuildNumber()
        val notes = UpdateAvailability.installedNotes(this, build)
        if (!updates.installedNotesShown || (notes == null && !updates.installedNotesLoading)) {
            if (updates.installedNotesShown) {
                card.addView(label(getString(R.string.settings_installed_notes_failed), 14, WARNING)
                    .apply { setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, 0) })
            }
            card.addView(button(getString(R.string.settings_installed_notes), false) { updates.showInstalledNotes() },
                matchButton(SETTINGS_BLOCK_GAP_DP, 60))
            return
        }
        card.addView(label(getString(R.string.settings_update_notes_title, "v$build"), 16, TEXT, true)
            .apply { setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, 0) })
        val text = notes?.ifBlank { getString(R.string.settings_update_notes_empty) }
            ?: getString(R.string.settings_installed_notes_loading)
        card.addView(label(text, 14, MUTED).apply { setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, 0) })
    }

    private fun updateSourceChoice(card: LinearLayout) {
        val custom = UpdateAvailability.customMirror(this)
        val routes = listOf(UpdateMirror.AUTO, UpdateMirror.DIRECT) + UpdateMirror.BUILT_IN + listOfNotNull(custom)
        val labels = listOf(getString(R.string.settings_update_source_auto), getString(R.string.settings_update_source_direct)) +
            UpdateMirror.BUILT_IN.map { java.net.URI(it).host } + listOfNotNull(custom?.let { java.net.URI(it).host }) +
            getString(R.string.settings_update_source_custom)
        val current = routes.indexOf(UpdateAvailability.mirror(this)).coerceAtLeast(0)
        choice(card, getString(R.string.settings_update_source), labels, current, reconnects = false) { index ->
            val route = routes.getOrNull(index)
            if (route != null) {
                UpdateAvailability.saveMirror(this, route)
                updates.updateRoute = null
                return@choice
            }
            textInput(getString(R.string.settings_update_source_custom), custom ?: "https://", secret = false) { value ->
                val prefix = UpdateMirror.normalize(value)
                if (prefix == null) toast(getString(R.string.settings_update_source_invalid))
                else {
                    UpdateAvailability.saveMirror(this, prefix)
                    updates.updateRoute = null
                }
                render()
            }
        }
        card.addView(label(getString(R.string.settings_update_source_description), 14, MUTED)
            .apply { setPadding(0, dp(SETTINGS_BLOCK_GAP_DP), 0, 0) })
    }

    private fun openAvailableUpdate(release: UpdateRelease) {
        updates.updateRelease = release
        updates.updateMessage = null
        updates.updateStage = CoPlayUpdates.Stage.AVAILABLE
        page = "settings"
        settingsCategory = SettingsCategory.ABOUT
        render()
    }

    private fun scheduleBackgroundUpdateChecks() {
        runCatching { BackgroundUpdateScheduler.schedule(applicationContext) }
            .onFailure { Log.i("CoPlay-Update", "background update scheduling unavailable", it) }
    }

    // An opted-in connection prepares the hotspot in the controller instead of stopping at this reminder.
    private fun carHotspotOff(): Boolean =
        AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            CarHotspotSettings.reportedOff(this, run.jianyun.coplay.network.CarHotspotStatus.isEnabled(this)) &&
            !(CarHotspotSettings.enabled(this) && CarHotspotTethering.permitted(this))

    private fun openWriteSettingsAccess() =
        openSystem(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))

    private fun openHotspotProbe() {
        if (hotspotProbeDialog?.isShowing == true) return
        val controls = hotspotProbeControls ?: HotspotProbeControls(this,
            connectionBusy = { CarPlayBackgroundSession.hasSession() || projectionRequested || hotspotStartupRunning ||
                manualHotspotControls?.isBusy == true },
            labelFactory = { label(it, 15, MUTED) },
            buttonFactory = { title, click -> button(title, false, click) })
            .also { hotspotProbeControls = it }
        val content = column().apply {
            setPadding(dp(SETTINGS_BLOCK_GAP_DP), dp(SETTINGS_BLOCK_GAP_DP),
                dp(SETTINGS_BLOCK_GAP_DP), dp(SETTINGS_BLOCK_GAP_DP))
            setBackgroundColor(SURFACE)
            addView(label(getString(R.string.settings_hotspot_probe_title), 22, TEXT, true))
            addView(ScrollView(this@CoPlayActivity).apply { addView(controls.build()) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(button(getString(R.string.close), false) { hotspotProbeDialog?.dismiss() }, matchButton(CONTROL_GAP_DP, CONTROL_HEIGHT_DP))
        }
        val dialog = appDialog().apply { setContentView(content) }
        hotspotProbeDialog = dialog
        dialog.setOnDismissListener { controls.cancelPending(); hotspotProbeDialog = null }
        dialog.show()
        val metrics = resources.displayMetrics
        dialog.window?.setLayout((metrics.widthPixels * 0.9f).toInt(), (metrics.heightPixels * 0.9f).toInt())
    }

    private fun startCarHotspotOnLaunch(connectSource: ConnectionTraceSource? = null) {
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

    private fun autoHotspotWanted(): Boolean = CarHotspotSettings.enabled(this) &&
        (pendingCarHotspotSetup || AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL)

    private fun checkHotspotOnEntry() {
        if (hotspotEntryChecked) return
        hotspotEntryChecked = true
        handler.post {
            if (!isFinishing && !isDestroyed && (page == "connection" || page == "setup" || page == "settings" && settingsCategory == SettingsCategory.CONNECTION) && autoHotspotWanted()) {
                startCarHotspotOnLaunch()
            }
        }
    }

    private var carHotspotConfigStatus: Int? = null
    @Volatile private var carHotspotConfigBusy = false
    // Main-thread ownership of preference/UI commits, separate from a worker still using the API.
    private var carHotspotConfigGeneration = 0L
    private var hotspotDetailsExpanded = false

    private fun invalidateCarHotspotConfig() {
        carHotspotConfigGeneration++
        carHotspotConfigStatus = null
    }

    private fun importCarHotspotConfig(edit: Boolean = false) {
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

    private fun writeCarHotspotConfigNow(credentials: HotspotCredentials) {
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

    private fun startupHotspotEligible(): Boolean =
        CarHotspotSetup.shouldStartOnLaunch(applicationContext, CarPlayBackgroundSession.hasSession()) ||
            pendingCarHotspotSetup && autoHotspotWanted() && !CarPlayBackgroundSession.hasSession()

    private fun hotspotResultText(result: CarHotspotTethering.Result): String = getString(when (result) {
        CarHotspotTethering.Result.READY -> R.string.hotspot_control_on
        CarHotspotTethering.Result.PERMISSION_REQUIRED -> R.string.hotspot_control_missing
        CarHotspotTethering.Result.UNSUPPORTED -> R.string.hotspot_control_unsupported
        CarHotspotTethering.Result.TIMED_OUT -> R.string.hotspot_control_timeout
        else -> R.string.hotspot_control_failed
    })

    private fun carHotspotOffDialog() {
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
    private fun openBluetoothSettings() = openSystem(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    private fun openCarWifiSettings() {
        val tether = "com.android.settings.WIFI_TETHER_SETTINGS"
        if (runCatching { startActivity(Intent(tether)) }.isSuccess) return
        openSystem(Intent(Settings.ACTION_WIRELESS_SETTINGS))
    }

    private fun openCarClientWifiSettings() {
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
    private fun settingsLiveInLauncher(packageName: String?): Boolean {
        if (packageName == null) return false
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(home, 0)?.activityInfo?.packageName == packageName
    }

    private fun goHomeFirst() {
        runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
    }

    private fun openSetupGuide(fromSettings: Boolean) {
        setupFromSettings = fromSettings
        setupStep = SetupGuide.STEP_CONNECTION
        page = "setup"
        render()
    }

    private fun closeSetupGuide(connectNow: Boolean = false) {
        SetupGuide.markSeen(this)
        page = if (setupFromSettings) "settings" else "home"
        setupFromSettings = false
        setupStep = SetupGuide.STEP_CONNECTION
        render()
        if (connectNow) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    private fun setupGuide(content: LinearLayout) {
        val step = setupStep.coerceIn(SetupGuide.STEP_CONNECTION, SetupGuide.STEP_DONE)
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
            setupStep = step + 1; render()
        },
            LinearLayout.LayoutParams(0, dp(60), 1f))
        content.addView(footer)
    }

    private fun setupTitle(content: LinearLayout, title: Int, description: String) {
        content.addView(label(getString(title), 34, TEXT, true))
        content.addView(label(description, 17, MUTED).apply { setPadding(0, dp(8), 0, dp(24)) })
    }

    private fun setupConnectionStep(content: LinearLayout) {
        checkHotspotOnEntry()
        setupTitle(content, R.string.setup_connection_title, getString(R.string.setup_connection_description))
        val card = card()
        wirelessLinkControls(card)
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SETTINGS_BLOCK_GAP_DP) })
    }

    /** "Choose iPhone · <name>" once an iPhone is chosen. Before that there is no name to show, only "Choose iPhone". */
    private fun chooseIphoneTitle(): String =
        if (CoPlayPreferences.phoneAddress(this) == null) getString(R.string.choose_iphone)
        else "${getString(R.string.choose_iphone_prefix)}${CoPlayPreferences.phoneName(this)}"

    private fun setupIphoneStep(content: LinearLayout) {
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
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SETTINGS_BLOCK_GAP_DP) })
    }

    /** The optional features, with how well each one is proven on this head unit. */
    private fun setupFeaturesStep(content: LinearLayout) {
        setupTitle(content, R.string.setup_features_title, getString(R.string.setup_features_description))
        val card = card()
        SetupGuide.features().forEach { entry ->
            val before = card.childCount
            when (entry.feature) {
                SetupGuide.Feature.AUTO_CONNECT -> toggle(card, getString(R.string.connect_when_diplay_opens),
                    getString(R.string.default_connection_description), CoPlayPreferences.autoConnect(this)) {
                    CoPlayPreferences.saveAutoConnect(this, it)
                }
                SetupGuide.Feature.LOCATION -> toggle(card, getString(R.string.report_location_to_iphone),
                    getString(R.string.sends_precise_android_location_as_carplay_gps_data_when_th),
                    AirPlayPersistence.loadLocationReportingEnabled(this), save = ::onLocationReportingChanged)
            }
            if (card.childCount > before) card.addView(setupBadges(entry))
        }
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SETTINGS_BLOCK_GAP_DP) })
    }

    private fun setupBadges(entry: SetupGuide.Entry): LinearLayout = row().apply {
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

    private fun setupDoneStep(content: LinearLayout) {
        setupTitle(content, R.string.setup_done_title, getString(R.string.setup_done_description))
        val card = card()
        card.addView(button(getString(R.string.connect_phone), true) { closeSetupGuide(connectNow = true) }, matchButton(0, 60))
        card.addView(button(getString(R.string.settings), false) {
            SetupGuide.markSeen(this)
            setupFromSettings = false
            setupStep = SetupGuide.STEP_CONNECTION
            page = "settings"
            render()
        }, matchButton(12, 60))
        card.addView(button(getString(R.string.done), false) { closeSetupGuide() }, matchButton(12, 60))
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SETTINGS_BLOCK_GAP_DP) })
    }

    private fun connectionSetup(content: LinearLayout) {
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
            card.addView(label(getString(R.string.return_from_car_settings_to_diplay_then_connect_accept_the), 16, MUTED))
            card.addView(button(getString(R.string.connect_phone), true) { connect(true) }, matchButton(12, 60))
        }
        section(content, getString(R.string.prefer_a_cable)) { card ->
            card.addView(label(getString(R.string.use_a_usb_data_cable_and_the_car_s_usb_data_port_unlock_yo), 16, MUTED))
            card.addView(button(getString(R.string.connect_with_usb), false) { connect(false) }, matchButton(12, 60))
        }
    }

    private fun wirelessLinkControls(parent: LinearLayout) {
        val mode = if (pendingCarHotspotSetup) WirelessHotspotMode.MANUAL else AirPlayPersistence.loadWirelessHotspotMode(this)
        val modes = listOf(WirelessHotspotMode.MANUAL, WirelessHotspotMode.WIFI_P2P, WirelessHotspotMode.EXISTING_WIFI)
        val titles = listOf(getString(R.string.settings_built_in_car_hotspot_recommended), getString(R.string.wifi_direct), getString(R.string.existing_wifi_title))
        val wide = resources.configuration.screenWidthDp >= 850
        val choices = if (wide) row().apply {
            gravity = Gravity.CENTER_VERTICAL
            val pad = dp(CoPlayUiTokens.SEGMENT_TRACK_PAD_DP)
            setPadding(pad, pad, pad, pad)
            background = CoPlaySurfaceViews.surfaceDrawable(
                this@CoPlayActivity, palette.track, BORDER, CoPlayUiTokens.SEGMENT_TRACK_RADIUS_DP,
            )
        } else column()
        parent.addView(choices)
        modes.forEachIndexed { index, candidate ->
            val selected = mode == candidate
            val labelText = "${if (selected) "✓  " else ""}${titles[index]}"
            val onClick = {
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
                option.addView(button(labelText, selected, onClick), matchButton(CONTROL_GAP_DP, 56))
            }
        }
        if (mode == WirelessHotspotMode.MANUAL) {
            val detailsMissing = carHotspotDetailsMissing()
            val hotspotHeader = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(14), dp(12))
                background = CoPlaySurfaceViews.surfaceDrawable(this@CoPlayActivity, palette.surfaceElevated, palette.divider, 12)
                val infoCol = column().apply {
                    addView(label(getString(R.string.hotspot_setup), 16, TEXT, true))
                    if (!detailsMissing) {
                        addView(label(storedSsid(), 15, ACCENT, true).apply { setPadding(0, dp(2), 0, 0) })
                    } else if (!CarHotspotConfigWrite.supported()) {
                        addView(label(getString(R.string.settings_car_hotspot_config_unsupported), 14, MUTED).apply {
                            setPadding(0, dp(2), 0, 0)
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
            }, matchButton(CONTROL_GAP_DP, CONTROL_HEIGHT_DP))
            settingsDetails(parent, R.string.settings_hotspot_more,
                hotspotDetailsExpanded || settingsSearchQuery.isNotBlank(), { hotspotDetailsExpanded = it }) { more ->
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
                }.apply { isEnabled = !carHotspotConfigBusy }, matchButton(CONTROL_GAP_DP, CONTROL_HEIGHT_DP))
                if (!detailsMissing) more.addView(button("${getString(R.string.edit_saved_hotspot_prefix)}${storedSsid()}", false) {
                    askHotspotCredentials { ssid, password, security, interfaceName ->
                        saveHotspotCredentials(ssid, password, security, interfaceName)
                        pendingCarHotspotSetup = false
                        applyWirelessLink(WirelessHotspotMode.MANUAL)
                    }
                }, matchButton(CONTROL_GAP_DP, CONTROL_HEIGHT_DP))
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

    private fun wifiDirectChannelLabel(channel: Int): String = if (channel == WifiP2pChannels.AUTO) {
        getString(R.string.auto)
    } else if (channel == WifiP2pChannels.AUTO_5_GHZ || channel == WifiP2pChannels.AUTO_2_4_GHZ) {
        getString(R.string.settings_wifi_direct_auto_band,
            getString(if (channel == WifiP2pChannels.AUTO_5_GHZ) R.string.s_5_ghz else R.string.s_2_4_ghz))
    } else {
        getString(R.string.wifi_direct_channel_choice, channel,
            getString(if (channel < 36) R.string.s_2_4_ghz else R.string.s_5_ghz))
    }

    private fun wifiDirectChannelControl(parent: LinearLayout) {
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

    private fun mediaChannelControl(parent: LinearLayout) {
        val summary: (Int) -> String = {
            getString(R.string.contrib_audio_home_choice_summary, getString(R.string.contrib_audio_home_media_channel_label), channelLabel(it))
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

    private fun navigationChannelControl(parent: LinearLayout) {
        val summary: (Int) -> String = {
            getString(R.string.contrib_audio_home_choice_summary, getString(R.string.contrib_audio_home_nav_channel_label), channelLabel(it))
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

    private fun showChannelDialog(title: String, current: Int, onApply: (Int) -> Unit) {
        val channels = AirPlayPersistence.AUDIO_CHANNELS
        val labels = channels.map(Int::toString).toTypedArray()
        var selection = current.coerceIn(channels.first, channels.last)
        appDialogBuilder().setTitle(title)
            .setSingleChoiceItems(labels, selection) { _, which -> selection = which }
            .setPositiveButton(if (CarPlayBackgroundSession.hasSession()) getString(R.string.apply_and_reconnect) else getString(R.string.save)) { _, _ ->
                onApply(selection)
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun applyMediaChannel(value: Int, previous: Int, control: Button, summary: (Int) -> String) {
        if (value == previous) return
        AirPlayPersistence.saveMediaAudioChannel(this, value)
        control.text = summary(value)
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    private fun applyNavigationChannel(value: Int, previous: Int, control: Button, summary: (Int) -> String) {
        if (value == previous) return
        AirPlayPersistence.saveNavigationAudioChannel(this, value)
        control.text = summary(value)
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    private fun channelLabel(value: Int): String = value.toString()

    private fun storedSsid() = AirPlayPersistence.loadManualHotspotSsid(this)
    private fun storedInterface() = AirPlayPersistence.loadManualHotspotInterface(this)
    private fun storedPassword() = AirPlayPersistence.loadManualHotspotPassphrase(this)
    private fun hotspotError(ssid: String, password: String) =
        run.jianyun.coplay.orchestration.ManualHotspotValidation.error(ssid, password)?.let { getString(it.messageResource()) }

    /** True until a usable car hotspot name and password are saved, as on a first run. */
    private fun carHotspotDetailsMissing() = pendingCarHotspotSetup || hotspotError(storedSsid(), storedPassword()) != null

    private fun saveHotspotCredentials(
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

    private fun askHotspotCredentials(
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
            setText(carCredentials?.ssid ?: if (existingWifi) AirPlayPersistence.loadExistingWifiSsid(this@CoPlayActivity) else storedSsid())
            setSingleLine()
        }
        val password = EditText(dialogContext).apply {
            hint = getString(if (existingWifi) R.string.existing_wifi_password else R.string.hotspot_password)
            setText(carCredentials?.passphrase ?: if (existingWifi) AirPlayPersistence.loadExistingWifiPassphrase(this@CoPlayActivity) else storedPassword())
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
                AirPlayPersistence.loadExistingWifiInterface(this@CoPlayActivity)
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

    // "Left 20 %", "Centre · default", "Down 10 %": a signed step reads as a direction and a distance.
    private fun overlaySliderRow(title: String, values: List<Int>, current: Int, describe: (Int) -> String): OverlaySliderRow =
        OverlaySliderRow(this, title, values, current, describe)

    private inner class OverlaySliderRow(
        context: android.content.Context,
        title: String,
        private val steps: List<Int>,
        current: Int,
        private val describe: (Int) -> String,
    ) : LinearLayout(context) {
        var onSave: (Int) -> Unit = {}
        /** Fired once when the finger leaves the slider, for saves that need a reconnect. */
        var onCommit: () -> Unit = {}
        val slider: SeekBar

        init {
            searchIndexSink?.add(title)
            orientation = VERTICAL
            val valueView = label(describe(current), 16, ACCENT, true)
            val head = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
            head.addView(label(title, 16, TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(valueView)
            addView(head)
            slider = SeekBar(context).apply {
                max = steps.lastIndex
                progress = steps.indexOf(current).coerceIn(steps.indices)
                // ProgressBar.setMinHeight needs API 29; the view minimum keeps the touch target before that.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) minHeight = dp(44) else minimumHeight = dp(44)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val value = steps[progress.coerceIn(steps.indices)]
                        valueView.text = describe(value)
                        if (fromUser) onSave(value)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) { onCommit() }
                })
            }
            addView(slider, LinearLayout.LayoutParams(-1, dp(44)))
        }
    }

    private fun overlayOffsetLabel(percent: Int, negative: String, positive: String, centre: Int): String {
        val delta = percent - centre
        return when {
            delta == 0 -> getString(R.string.marker_centre_default)
            delta < 0 -> "$negative ${-delta} %"
            else -> "$positive $delta %"
        }
    }

    private fun promptEnableUsbAutoConfirm() {
        if (UsbPermissionSetup.Permission.ACCESSIBILITY.granted(this)) {
            toast(getString(R.string.usb_auto_confirm_status_on))
            return
        }
        appDialogBuilder()
            .setTitle(getString(R.string.usb_auto_confirm_title))
            .setMessage(getString(R.string.usb_auto_confirm_dialog_msg))
            .setPositiveButton(getString(R.string.btn_auto_apply_permissions)) { _, _ ->
                autoApplyPermissions()
            }
            .setNeutralButton(getString(R.string.btn_open_accessibility_setting)) { _, _ ->
                if (!UsbAutoConfirmService.openSettings(this)) {
                    toast(getString(R.string.wheel_keys_no_settings))
                }
            }
            .setNegativeButton(getString(R.string.cancel)) { _, _ ->
                render()
            }
            .setOnCancelListener {
                render()
            }
            .show()
    }

    private fun cancelUsbPermissionSetup() {
        val operation = usbPermissionOperation
        usbPermissionOperation = null
        operation?.cancel()
        val dialog = usbPermissionDialog
        usbPermissionDialog = null
        dialog?.dismiss()
    }

    private fun autoApplyPermissions() {
        if (usbPermissionOperation != null || isFinishing || isDestroyed) return
        SettingsActionDiagnostics.record(applicationContext, SettingsActionDiagnostics.Action.USB_PERMISSIONS,
            "phase=begin before=${UsbPermissionSetup.snapshot(this)}")
        val operation = usbPermissionOperationFactory(applicationContext)
        usbPermissionOperation = operation
        val progress = appDialogBuilder()
            .setTitle(R.string.auto_grant_title)
            .setMessage(R.string.auto_grant_msg)
            .setNegativeButton(R.string.cancel) { _, _ -> cancelUsbPermissionSetup() }
            .create()
        usbPermissionDialog = progress
        progress.setOnCancelListener { cancelUsbPermissionSetup() }
        progress.setOnDismissListener {
            if (usbPermissionDialog === progress) cancelUsbPermissionSetup()
        }
        progress.show()
        Thread({
            val result = operation.run()
            SettingsActionDiagnostics.record(applicationContext, SettingsActionDiagnostics.Action.USB_PERMISSIONS,
                "phase=finished cancelled=${operation.isCancelled} " +
                    "verified=${result.verified} failed=${result.failed}")
            handler.post {
                if (usbPermissionOperation !== operation || operation.isCancelled || isFinishing || isDestroyed) {
                    return@post
                }
                usbPermissionOperation = null
                usbPermissionDialog = null
                progress.dismiss()
                render()
                if (result.complete) {
                    appDialogBuilder()
                        .setTitle(R.string.auto_grant_success_title)
                        .setMessage(R.string.auto_grant_success_msg)
                        .setPositiveButton(R.string.close, null)
                        .show()
                } else {
                    showManualPermissionDialog(getString(R.string.auto_grant_incomplete))
                }
            }
        }, "coplay-auto-permission").start()
    }

    private fun showManualPermissionDialog(reason: String) {
        val body = column().apply { setPadding(dp(20), dp(10), dp(20), dp(10)) }
        body.addView(label(reason, 15, MUTED).apply { setPadding(0, 0, 0, dp(12)) })

        val autoConfirmOn = UsbPermissionSetup.Permission.ACCESSIBILITY.granted(this)
        body.addView(button(if (autoConfirmOn) getString(R.string.usb_auto_confirm_status_on) else getString(R.string.btn_open_accessibility_setting), false) {
            if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
        }, matchButton(0, 56))

        val overlayOn = CenterMapOverlay.permitted(this)
        body.addView(button(if (overlayOn) getString(R.string.center_map_overlay_allowed) else getString(R.string.btn_open_overlay_setting), false) {
            openOverlayPermission()
        }, matchButton(10, 56))

        UsbPermissionSetup.snapshot(this).forEach { (permission, granted) ->
            val title = getString(when (permission) {
                UsbPermissionSetup.Permission.ACCESSIBILITY -> R.string.usb_auto_confirm_title
                UsbPermissionSetup.Permission.USAGE -> R.string.center_map_auto_hide
                UsbPermissionSetup.Permission.OVERLAY -> R.string.btn_open_overlay_setting
            })
            body.addView(label("$title: ${getString(if (granted) R.string.permission_enabled_ready else R.string.permission_not_enabled)}", 14, if (granted) MUTED else WARNING))
        }
        appDialogBuilder()
            .setTitle(getString(R.string.permissions_and_connection_help))
            .setView(ScrollView(appDialogContext()).apply { addView(body) })
            .setPositiveButton(getString(R.string.close)) { _, _ -> render() }
            .show()
    }

    /** Optional guidance-volume routing through the existing wheel service. */
    private fun navigationWheelControls(card: LinearLayout) {
        toggle(card, getString(R.string.settings_navigation_wheel_volume), getString(R.string.settings_navigation_wheel_volume_description),
            NavigationWheelSettings.enabled(this)) {
            NavigationWheelSettings.setEnabled(this, it)
            render()
        }
        if (!NavigationWheelSettings.enabled(this) || WheelKeyService.connected()) return
        card.addView(label(getString(R.string.settings_navigation_wheel_service_required), 14, WARNING))
        card.addView(button(getString(R.string.wheel_keys_open_settings), false) {
            if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
        }, matchButton(10, 56))
        card.addView(button(getString(R.string.wheel_keys_enable), false) {
            Thread({
                val access = WheelKeyService.enable(this)
                runOnUiThread {
                    if (!access) {
                        toast(getString(R.string.wheel_keys_enable_failed))
                    }
                    render()
                }
            }, "coplay-navigation-wheel-enable").start()
        }, matchButton(10, 56))
    }

    private fun wheelKeysSettings(card: LinearLayout) {
        val app = applicationContext
        settingsQuery(card, { EcarxHicarControl.state(app) }) { target, hicar ->
            if (hicar == null) return@settingsQuery
            lateinit var control: Switch
            control = toggle(target, getString(R.string.settings_disable_factory_hicar),
                getString(if (hicar.canChange) R.string.settings_disable_factory_hicar_description
                    else R.string.settings_factory_hicar_permission_required),
                hicar.disabled, enabled = hicar.canChange) { disabled ->
                SettingsActionDiagnostics.record(applicationContext, SettingsActionDiagnostics.Action.FACTORY_HICAR,
                    "phase=begin targetDisabled=$disabled before=${hicar.disabled} canChange=${hicar.canChange}")
                control.isEnabled = false
                lifecycleScope.launch {
                    val applied = withContext(Dispatchers.IO) {
                        val applied = EcarxHicarControl.setDisabled(app, disabled) { failure ->
                            SettingsActionDiagnostics.record(app, SettingsActionDiagnostics.Action.FACTORY_HICAR,
                                "phase=failure targetDisabled=$disabled error=$failure")
                        }
                        SettingsActionDiagnostics.record(app, SettingsActionDiagnostics.Action.FACTORY_HICAR,
                            "phase=finished targetDisabled=$disabled applied=$applied " +
                                "after=${runCatching { EcarxHicarControl.state(app)?.disabled }.getOrNull()}")
                        applied
                    }
                    toast(getString(when {
                        !applied -> R.string.settings_factory_hicar_failed
                        disabled -> R.string.settings_factory_hicar_disabled
                        else -> R.string.settings_factory_hicar_restored
                    }))
                    render()
                }
            }
        }
        toggle(card, getString(R.string.wheel_siri_key), getString(R.string.wheel_siri_key_description),
            MediaSessionSettings.wheelSiriEnabled(this)) {
            MediaSessionSettings.setWheelSiriEnabled(this, it)
            render()
        }
        if (!MediaSessionSettings.wheelSiriEnabled(this)) return
        if (MediaSessionSettings.mode(this) == MediaSessionMode.ECARX) {
            val presses = VoiceKeyPress.entries
            choice(card, getString(R.string.settings_voice_key_press),
                listOf(getString(R.string.settings_voice_key_press_short), getString(R.string.settings_voice_key_press_long)),
                presses.indexOf(MediaSessionSettings.voiceKeyPress(this)), reconnects = false) {
                MediaSessionSettings.setVoiceKeyPress(this, presses[it])
            }
        } else {
            val keys = HySiriKey.entries
            choice(card, getString(R.string.settings_hy_siri_key), keys.map { it.label },
                keys.indexOf(MediaSessionSettings.hySiriKey(this)), reconnects = false) {
                MediaSessionSettings.setHySiriKey(this, keys[it])
            }
            card.addView(label(getString(R.string.settings_hy_siri_key_description), 14, MUTED))
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P &&
                checkSelfPermission(Manifest.permission.READ_LOGS) != PackageManager.PERMISSION_GRANTED) {
                card.addView(label(getString(R.string.settings_hy_siri_grant_failed), 14, WARNING))
            }
            settingsDetails(card, R.string.settings_hy_siri_background, hySiriBackgroundExpanded,
                { hySiriBackgroundExpanded = it }) { wheelKeyServiceControls(it) }
        }
    }

    // Map zoom only works where the dashboard map card used to show these controls.
    /** The ECARX (亿咖通) steering-wheel key learning, mirroring the reference app's SWKeyActivity. */
    private fun ecarxSwKeyControls(card: LinearLayout) {
        val ecarx = run.jianyun.coplay.hud.EcarxCapabilities.detect(this).identified
        if (!ecarx) return
        val swKey = run.jianyun.coplay.airplay.EcarxSwKey
        val prefs = swKey.prefs(this)
        card.addView(label(getString(R.string.ecarx_sw_key_title), 16, MUTED))
        card.addView(label(getString(R.string.ecarx_sw_key_description), 12, MUTED))
        toggle(card, getString(R.string.ecarx_sw_key_media_button), "",
            swKey.mediaButtonEnabled(prefs)) {
            swKey.setMediaButtonEnabled(prefs, it)
        }
        toggle(card, getString(R.string.ecarx_sw_key_call_convert), "",
            swKey.callKeyConvert(prefs)) {
            swKey.setCallKeyConvert(prefs, it)
        }
        for (action in run.jianyun.coplay.airplay.EcarxSwKey.Action.entries) {
            ecarxSwKeyAssignButton(card, action)
        }
    }

    private fun ecarxSwKeyAssignButton(card: LinearLayout, action: run.jianyun.coplay.airplay.EcarxSwKey.Action) {
        val swKey = run.jianyun.coplay.airplay.EcarxSwKey
        val prefs = swKey.prefs(this)
        val name = getString(ecarxSwKeyActionName(action))
        fun current(keyCode: Int = swKey.learntKeyCode(prefs, action)) =
            getString(R.string.ecarx_sw_key_assign, name,
                if (keyCode >= 0) getString(R.string.ecarx_sw_key_learnt, keyCode)
                else getString(R.string.wheel_key_none))
        lateinit var assign: android.widget.Button
        assign = button(current(), false) {
            val cancelled = { runOnUiThread {
                assign.text = current()
                applyPendingAppearanceRender()
            } }
            val started = startEcarxSwLearning(action, cancelled) { keyCode -> runOnUiThread {
                assign.text = current(keyCode)
                applyPendingAppearanceRender()
            } }
            if (started) assign.text = getString(R.string.ecarx_sw_key_press, name)
        }
        card.addView(assign, matchButton(10, 56))
    }

    private fun ecarxSwKeyActionName(action: run.jianyun.coplay.airplay.EcarxSwKey.Action): Int = when (action) {
        run.jianyun.coplay.airplay.EcarxSwKey.Action.VOICE -> R.string.ecarx_sw_key_action_voice
        run.jianyun.coplay.airplay.EcarxSwKey.Action.PREV -> R.string.ecarx_sw_key_action_prev
        run.jianyun.coplay.airplay.EcarxSwKey.Action.NEXT -> R.string.ecarx_sw_key_action_next
        run.jianyun.coplay.airplay.EcarxSwKey.Action.PLAY_PAUSE -> R.string.ecarx_sw_key_action_playpause
        run.jianyun.coplay.airplay.EcarxSwKey.Action.PAUSE -> R.string.ecarx_sw_key_action_pause
        run.jianyun.coplay.airplay.EcarxSwKey.Action.PLAY -> R.string.ecarx_sw_key_action_play
        run.jianyun.coplay.airplay.EcarxSwKey.Action.ANSWER -> R.string.ecarx_sw_key_action_answer
        run.jianyun.coplay.airplay.EcarxSwKey.Action.HANGUP -> R.string.ecarx_sw_key_action_hangup
    }

    /** Starts the ECARX key-learning state; the next wheel key is assigned to [action]. */
    private fun startEcarxSwLearning(action: run.jianyun.coplay.airplay.EcarxSwKey.Action,
        cancelled: () -> Unit, done: (Int) -> Unit): Boolean {
        cancelEcarxSwLearning()
        ecarxSwLearning = action
        ecarxSwLearningDone = done
        ecarxSwLearningCancelled = cancelled
        armEcarxSwKeyIntercept()
        handler.postDelayed(endEcarxSwLearning, WheelKeyService.LEARNING_TIMEOUT_MILLIS)
        return true
    }

    private fun wheelMapZoomAvailable(): Boolean = AirPlayPersistence.loadLauncherMapSharing(this) || AirPlayPersistence.isEcarxHeadUnit(this)

    private fun wheelKeyControls(card: LinearLayout) {
        val zoomAvailable = wheelMapZoomAvailable()
        if (zoomAvailable) {
            toggle(card, getString(R.string.wheel_map_zoom), getString(R.string.wheel_map_zoom_description),
                WheelZoomSettings.enabled(this)) {
                WheelZoomSettings.setEnabled(this, it)
                render()
            }
        }
        toggle(card, getString(R.string.wheel_joystick), getString(R.string.wheel_joystick_description),
            WheelZoomSettings.joystick(this)) {
            WheelZoomSettings.setJoystick(this, it)
            render()
        }
        val zoom = zoomAvailable && WheelZoomSettings.enabled(this)
        val joystick = WheelZoomSettings.joystick(this)
        if (!zoom && !joystick) return
        if (zoom) {
            val behaviours = WheelZoomSettings.Behaviour.entries
            choice(card, getString(R.string.wheel_zoom_behaviour),
                listOf(getString(R.string.wheel_zoom_behaviour_toggle), getString(R.string.wheel_zoom_behaviour_timed)),
                behaviours.indexOf(WheelZoomSettings.behaviour(this)), reconnects = false) {
                WheelZoomSettings.setBehaviour(this, behaviours[it])
            }
        }
        if (joystick) {
            toggle(card, getString(R.string.wheel_joystick_auto_off), getString(R.string.wheel_joystick_auto_off_description),
                WheelZoomSettings.joystickAutoOff(this)) { WheelZoomSettings.setJoystickAutoOff(this, it) }
        }
        for (role in WheelZoomSettings.Role.entries) {
            // A key can serve both: the mode key goes back in the joystick, the zoom keys move it.
            val zoomName = when (role) {
                WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_mode
                WheelZoomSettings.Role.ZOOM_IN -> R.string.wheel_key_role_zoom_in
                WheelZoomSettings.Role.ZOOM_OUT -> R.string.wheel_key_role_zoom_out
                else -> null
            }.takeIf { zoom }
            val joystickName = when (role) {
                WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_back
                WheelZoomSettings.Role.ZOOM_IN, WheelZoomSettings.Role.PREVIOUS -> R.string.wheel_key_role_previous
                WheelZoomSettings.Role.ZOOM_OUT, WheelZoomSettings.Role.NEXT -> R.string.wheel_key_role_next
                WheelZoomSettings.Role.JOYSTICK -> R.string.wheel_key_role_joystick
                WheelZoomSettings.Role.SELECT -> R.string.wheel_key_role_select
                WheelZoomSettings.Role.SIRI -> null
                WheelZoomSettings.Role.MEDIA_PLAY_PAUSE -> null
            }.takeIf { joystick }
            val names = listOfNotNull(zoomName, joystickName)
            if (names.isEmpty()) continue
            wheelKeyAssignButton(card, role, names.joinToString(" · ") { getString(it) })
        }
    }

    private fun wheelKeyServiceControls(card: LinearLayout) {
        val connected = WheelKeyService.connected()
        card.addView(label(getString(when {
            connected -> R.string.wheel_keys_service_on
            WheelKeyService.enabledInSettings(this) -> R.string.wheel_keys_service_starting
            else -> R.string.wheel_keys_service_off
        }), 14, if (connected) MUTED else WARNING))
        if (!connected) {
            card.addView(actionButton(getString(R.string.wheel_keys_enable), false) {
                Thread({
                    val access = WheelKeyService.enable(this)
                    runOnUiThread {
                        if (!access) {
                            toast(getString(R.string.wheel_keys_enable_failed))
                        }
                        render()
                    }
                }, "coplay-wheel-keys-enable").start()
            }, matchButton(10, 56))
            card.addView(button(getString(R.string.wheel_keys_open_settings), false) {
                if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
            }, matchButton(10, 56))
        }
    }

    private fun wheelKeyAssignButton(card: LinearLayout, role: WheelZoomSettings.Role, name: String) {
        fun current(key: WheelKey? = WheelZoomSettings.key(this, role)) =
            getString(R.string.wheel_key_assign, name, key?.toString() ?: getString(R.string.wheel_key_none))
        lateinit var assign: android.widget.Button
        assign = button(current(), false) {
            // The first answer ends both listeners, so a later key cannot assign again or toast twice.
            var listening = true
            fun answer(show: () -> Unit) = runOnUiThread {
                if (!listening) return@runOnUiThread
                listening = false
                cancelKeyLearning()
                show()
                applyPendingAppearanceRender()
            }
            val cancelled = { answer { assign.text = current() } }
            val refused = { taken: WheelZoomSettings.Role ->
                answer {
                    assign.text = current()
                    toast(getString(R.string.wheel_key_in_use, getString(wheelKeyRoleName(taken))))
                }
            }
            val done = { key: WheelKey -> answer { assign.text = current(key) } }
            // Some cars send a key to this window but never to the service, so both listen. The window
            // goes first because arming it ends any earlier learning, the service's included.
            val inWindow = (role == WheelZoomSettings.Role.SIRI ||
                role == WheelZoomSettings.Role.MEDIA_PLAY_PAUSE) && learnInWindow(role, cancelled, refused, done)
            val started = WheelKeyService.learn(role, cancelled, refused) { _, key -> done(key) } || inWindow
            if (started) assign.text = getString(R.string.wheel_key_press, name)
            else toast(getString(R.string.wheel_keys_service_off))
        }
        card.addView(assign, matchButton(10, 56))
    }

    private fun wheelKeyRoleName(role: WheelZoomSettings.Role): Int = when (role) {
        WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_mode
        WheelZoomSettings.Role.ZOOM_IN -> R.string.wheel_key_role_zoom_in
        WheelZoomSettings.Role.ZOOM_OUT -> R.string.wheel_key_role_zoom_out
        WheelZoomSettings.Role.JOYSTICK -> R.string.wheel_key_role_joystick
        WheelZoomSettings.Role.PREVIOUS -> R.string.wheel_key_role_previous
        WheelZoomSettings.Role.NEXT -> R.string.wheel_key_role_next
        WheelZoomSettings.Role.SELECT -> R.string.wheel_key_role_select
        WheelZoomSettings.Role.SIRI -> R.string.wheel_key_role_siri
        WheelZoomSettings.Role.MEDIA_PLAY_PAUSE -> R.string.wheel_key_role_media_play_pause
    }

    private class WindowKeyLearning(
        val role: WheelZoomSettings.Role,
        val cancelled: () -> Unit,
        val refused: (WheelZoomSettings.Role) -> Unit,
        val done: (WheelKey) -> Unit,
    )

    private fun learnInWindow(role: WheelZoomSettings.Role, cancelled: () -> Unit,
        refused: (WheelZoomSettings.Role) -> Unit, done: (WheelKey) -> Unit): Boolean {
        cancelKeyLearning()
        windowLearning = WindowKeyLearning(role, cancelled, refused, done)
        handler.postDelayed(endWindowLearning, WheelKeyService.LEARNING_TIMEOUT_MILLIS)
        // On an ECARX head unit a wheel press never reaches this window as a KeyEvent (the accessibility
        // service sees none either), so the same ROM interception the CarPlay screen runs on is armed for
        // the learning. The media role does not use it: that action has its own entry in the ECARX learning.
        if (role == WheelZoomSettings.Role.SIRI) armEcarxSwKeyIntercept()
        return true
    }

    /**
     * Assigns [key] to the pending window learning; false leaves the press to the head unit.
     *
     * Both the settings window's own key events and the ECARX interception land here: on an ECARX head
     * unit the interception carries a bare key code, with no scan code or input device to compare.
     */
    private fun completeWindowLearning(learning: WindowKeyLearning, key: WheelKey, source: String): Boolean {
        if (windowLearning !== learning) return false
        if (key.code == KeyEvent.KEYCODE_BACK) {
            cancelKeyLearning()
            return false
        }
        val enabled = when (learning.role) {
            WheelZoomSettings.Role.SIRI -> WheelZoomSettings.siriKey(this)
            WheelZoomSettings.Role.MEDIA_PLAY_PAUSE -> WheelZoomSettings.mediaPlayPause(this)
            else -> false
        }
        if (inCall(this) || !enabled) {
            cancelKeyLearning()
            return false
        }
        if (learning.role == WheelZoomSettings.Role.MEDIA_PLAY_PAUSE &&
            CarPlayRemoteKeys.isProtectedNavigationKey(key.code)) {
            toast(getString(R.string.wheel_media_navigation_reserved))
            return true
        }
        handler.removeCallbacks(endWindowLearning)
        windowLearning = null
        disarmEcarxSwKeyIntercept()
        val taken = WheelZoomSettings.conflict(this, learning.role, key)
        if (taken != null) {
            Log.i(WheelKeyService.TAG, "${learning.role} key $key refused: it is the $taken key (learnt in $source)")
            learning.refused(taken)
        } else {
            WheelZoomSettings.assign(this, learning.role, key)
            Log.i(WheelKeyService.TAG, "${learning.role} key is now $key (learnt in $source)")
            learning.done(key)
        }
        return true
    }

    private fun cancelKeyLearning() {
        WheelKeyService.cancelLearning()
        handler.removeCallbacks(endWindowLearning)
        val pending = windowLearning
        windowLearning = null
        // Armed only for the length of this learning; the ECARX action learning arms the same handle,
        // so it is left alone while that one is waiting.
        if (pending != null && ecarxSwLearning == null) disarmEcarxSwKeyIntercept()
        pending?.cancelled?.invoke()
        applyPendingAppearanceRender()
    }

    private fun cancelEcarxSwLearning() {
        handler.removeCallbacks(endEcarxSwLearning)
        val cancelled = ecarxSwLearningCancelled
        ecarxSwLearning = null
        ecarxSwLearningDone = null
        ecarxSwLearningCancelled = null
        disarmEcarxSwKeyIntercept()
        cancelled?.invoke()
        applyPendingAppearanceRender()
    }

    /** Assigns [keyCode] to the pending learning action, if one is waiting. */
    private fun learnEcarxSwKey(keyCode: Int) {
        val action = ecarxSwLearning ?: return
        val done = ecarxSwLearningDone
        handler.removeCallbacks(endEcarxSwLearning)
        ecarxSwLearning = null
        ecarxSwLearningDone = null
        ecarxSwLearningCancelled = null
        disarmEcarxSwKeyIntercept()
        run.jianyun.coplay.airplay.EcarxSwKey.assign(
            run.jianyun.coplay.airplay.EcarxSwKey.prefs(this), action, keyCode)
        Log.i(WheelKeyService.TAG, "ECARX swKey ${action.prefKey} = $keyCode")
        done?.invoke(keyCode)
    }

    /**
     * Registers the ECARX wheel-key interception so the learning UI can capture the 200000-offset
     * wheel codes, which a normal `dispatchKeyEvent` never receives. Without this the "方控学习后
     * 按键无反应" symptom occurs: the wheel reports private codes the standard key path ignores.
     *
     * Held only while a key is being learnt — either one of the eight ECARX actions or a custom Siri key.
     * The ROM's interception API is per-process and every live registration answers the same press, so a
     * permanent one here would sit next to the CarPlay screen's own registration; a press this screen does
     * not consume can then fall through to the factory voice assistant — the double answer reported from
     * the car.
     */
    private fun armEcarxSwKeyIntercept() {
        if (ecarxSwKeyHandle != null) return
        if (!run.jianyun.coplay.hud.EcarxCapabilities.detect(this).identified) return
        ecarxSwKeyHandle = run.jianyun.coplay.hud.EcarxSwKeyIntercept.register(applicationContext, object :
            run.jianyun.coplay.hud.EcarxSwKeyIntercept.Listener {
            override fun onKeyPressed(keyCode: Int): Boolean {
                if (ecarxSwLearning != null) {
                    runOnUiThread { learnEcarxSwKey(keyCode) }
                    return true
                }
                val learning = windowLearning ?: return false
                // A custom Siri key: this callback is the only place its press is ever seen on an ECARX
                // head unit, and the wheel reports no scan code or input device with it.
                val key = WheelKey(keyCode, 0, "ECARX interception")
                runOnUiThread { completeWindowLearning(learning, key, "the ECARX interception") }
                return true
            }
            override fun onKeyReleased(keyCode: Int): Boolean = false
        }, "settings")
    }

    /** Hands the wheel keys back once nothing is being learnt; see [armEcarxSwKeyIntercept]. */
    private fun disarmEcarxSwKeyIntercept() {
        ecarxSwKeyHandle?.release()
        ecarxSwKeyHandle = null
    }

    /** Guidance output and initial instrument-map visibility are independent choices. */
    private fun ecarxNavigationOutputs(card: LinearLayout) {
        toggle(card, getString(R.string.ecarx_navigation_on_instrument_cluster),
            getString(R.string.ecarx_navigation_on_instrument_cluster_description),
            EcarxOutputSettings.enabled(this)) {
            EcarxOutputSettings.setEnabled(this, it)
            NavigationOutputs.ecarxChanged()
        }
        val modes = EcarxOutputSettings.MapMode.entries
        segments(card, getString(R.string.settings_cluster_map_mode), listOf(
            getString(R.string.settings_cluster_map_off), getString(R.string.settings_cluster_map_guidance),
            getString(R.string.settings_cluster_map_always),
        ), EcarxOutputSettings.mapMode(this).ordinal) { index ->
            EcarxOutputSettings.setMapMode(this, modes[index])
            NavigationOutputs.mapModeChanged()
        }
        toggle(card, getString(R.string.settings_ecarx_arrival_strip),
            getString(R.string.settings_ecarx_arrival_strip_description),
            EcarxOutputSettings.arrivalStrip(this)) {
            EcarxOutputSettings.setArrivalStrip(this, it)
        }
        toggle(card, getString(R.string.center_map_follows_dashboard),
            getString(R.string.center_map_follows_dashboard_description),
            AirPlayPersistence.loadCenterMapOverlay(this) && AirPlayPersistence.loadCenterMapFollowsDashboard(this)) { on ->
            AirPlayPersistence.saveCenterMapOverlay(this, on)
            AirPlayPersistence.saveCenterMapFollowsDashboard(this, on)
            if (on) {
                if (!CenterMapOverlay.permitted(this)) openOverlayPermission()
                CenterMapOverlay.scheduleShow()
            } else CenterMapOverlay.hide()
        }

    }

    private fun openClusterSafeAreaEditor(setting: Button) {
        clusterSafeAreaDialog?.dismiss()
        val saved = AirPlayPersistence.loadClusterSafeAreaRect(this)
        val insets = CarPlayClusterDisplay.ECARX_SAFE_AREA
        val defaultRect = SafeAreaRect(insets.left, insets.top, 1920 - insets.right, 720 - insets.bottom)
        var useDefault = saved == null
        val editor = SafeAreaEditorView(this, palette).apply {
            setBackgroundColor(SURFACE)
            setRect(saved ?: defaultRect, 1920, 720)
            onRectChanged = { useDefault = false }
        }
        val dialog = appDialog().apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val panel = column().apply {
            setPadding(dp(SETTINGS_BLOCK_GAP_DP), dp(SETTINGS_BLOCK_GAP_DP),
                dp(SETTINGS_BLOCK_GAP_DP), dp(SETTINGS_BLOCK_GAP_DP))
            setBackgroundColor(SURFACE)
        }
        panel.addView(label(getString(R.string.settings_ecarx_cluster_safe_area), 20, TEXT, true))
        panel.addView(label(getString(R.string.settings_ecarx_cluster_safe_area_description), 14, MUTED),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(NOTE_ATTACH_GAP_DP) })
        // Letterbox the editor inside the available space so resizing never stretches the 8:3 panel.
        val preview = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                val width = minOf(measuredWidth, measuredHeight * 1920 / 720)
                editor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(width * 720 / 1920, View.MeasureSpec.EXACTLY))
            }
        }.apply {
            addView(editor, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        }
        panel.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = dp(SETTINGS_BLOCK_GAP_DP)
            bottomMargin = dp(SETTINGS_BLOCK_GAP_DP)
        })
        panel.addView(button(getString(R.string.reset), false) {
            useDefault = true
            editor.setRect(defaultRect, 1920, 720)
        }, LinearLayout.LayoutParams(-1, -2))
        val actions = row()
        actions.addView(button(getString(R.string.cancel), false) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, -1, 1f))
        actions.addView(button(getString(R.string.save), true) {
            val rect = editor.currentRectForSource() ?: return@button
            if (useDefault) AirPlayPersistence.clearClusterSafeAreaRect(this)
            else AirPlayPersistence.saveClusterSafeAreaRect(this, rect)
            setting.text = getString(R.string.settings_ecarx_cluster_safe_area) + VALUE_SEPARATOR +
                getString(if (useDefault) R.string.settings_ecarx_cluster_safe_area_default
                    else R.string.settings_ecarx_cluster_safe_area_custom)
            dialog.dismiss()
            markReconnectNeeded()
        }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(CONTROL_GAP_DP) })
        panel.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(CONTROL_GAP_DP) })
        dialog.setContentView(panel, ViewGroup.LayoutParams(-1, -1))
        clusterSafeAreaDialog = dialog
        dialog.setOnDismissListener {
            editor.onRectChanged = null
            if (clusterSafeAreaDialog === dialog) clusterSafeAreaDialog = null
        }
        dialog.show()
        // Compact windows need the full area for large translated text, the editor and its actions.
        val metrics = resources.displayMetrics
        dialog.window?.setLayout(
            if (isCompactLayout) metrics.widthPixels else (metrics.widthPixels * 0.9f).toInt(),
            if (isCompactLayout) metrics.heightPixels else (metrics.heightPixels * 0.85f).toInt())
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        CarPlayMediaSession.handleHySiriKey(event, hySiriKeys)?.let {
            return it || super.dispatchKeyEvent(event)
        }
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return super.dispatchKeyEvent(event)
        // ECARX steering-wheel learning (the reference app's SWKeyActivity): capture the next key for the
        // pending action. BACK cancels; a call never learns.
        val ecarxLearning = ecarxSwLearning
        if (ecarxLearning != null && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                cancelEcarxSwLearning()
                return true
            }
            if (inCall(this)) {
                cancelEcarxSwLearning()
                return super.dispatchKeyEvent(event)
            }
            learnEcarxSwKey(event.keyCode)
            return true
        }
        val action = windowLearningPresses.filter(
            Triple(event.deviceId, event.keyCode, event.scanCode),
            event.action == KeyEvent.ACTION_DOWN, event.repeatCount == 0,
        ) {
            val learning = windowLearning
            if (learning == null || event.keyCode == KeyEvent.KEYCODE_BACK) return@filter WheelZoomKeys.Action.PASS
            if (completeWindowLearning(learning, WheelKey.of(event), "the settings window")) {
                WheelZoomKeys.Action.CONSUME
            } else WheelZoomKeys.Action.PASS
        }
        return action != WheelZoomKeys.Action.PASS || super.dispatchKeyEvent(event)
    }

    /** Whether [status] has every reading an enabled switch needs; null [capabilities] is default mode. */

    private fun gearLetter(value: Int): String = when (value) {
        1 -> "P"
        2 -> "R"
        3 -> "N"
        else -> "D"
    }

    private fun reconnectForVehicleSetting() {
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    private fun hasPreciseLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    // The cluster screen is described at connection time, so a running session reconnects over
    // its current link. The position choices need no call: getString(R.string.apply_and_reconnect) already does it.
    private fun reconnectIfRunning() {
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    // Saved without dropping CarPlay; the reconnect bar lets the driver choose when.
    private fun markReconnectNeeded() {
        CarPlayBackgroundSession.snapshot()?.controller?.let(PendingReconnect::mark)
        refreshReconnectBar()
    }

    private fun refreshReconnectBar() {
        reconnectBar?.visibility =
            if (PendingReconnect.isPending(CarPlayBackgroundSession.snapshot()?.controller)) View.VISIBLE else View.GONE
    }

    private fun reconnectBar(): View = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = CoPlaySurfaceViews.surfaceDrawable(this@CoPlayActivity, palette.warningSoft, WARNING, 12)
        setPadding(dp(18), dp(10), dp(12), dp(10))
        addView(label(getString(R.string.settings_reconnect_pending), 15, TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
        addView(button(getString(R.string.settings_reconnect_now), true) {
            // No clear(): if connect() stops early (hotspot off, a permission prompt), the change is still pending.
            reconnectIfRunning()
        }.apply { textSize = 15f; setPadding(dp(18), 0, dp(18), 0) }, LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(12) })
        reconnectBar = this
        refreshReconnectBar()
    }

    private fun onLocationReportingChanged(enabled: Boolean) {
        if (enabled && !hasPreciseLocation()) {
            // Keep the switch off until precise location is actually granted.
            render()
            locationPermission.launch(arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ))
            return
        }
        applyLocationReporting(enabled)
    }

    private fun applyLocationReporting(enabled: Boolean) {
        if (AirPlayPersistence.loadLocationReportingEnabled(this) == enabled) return
        AirPlayPersistence.saveLocationReportingEnabled(this, enabled)
        render()
        // Location support is advertised during iAP2 identification, so both enabling and
        // disabling it require a new session. The host also refreshes its location service type.
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
        else toast(getString(R.string.saved_for_your_next_connection))
    }

    private fun applyWirelessLink(mode: WirelessHotspotMode) {
        invalidateCarHotspotConfig()
        startupHotspotCancelled = true
        AirPlayPersistence.saveWirelessHotspotMode(this, mode)
        render()
        toast(getString(R.string.saved_for_your_next_connection))
    }

    private fun textInput(title: String, current: String, secret: Boolean, save: (String) -> Unit) {
        val input = EditText(appDialogContext()).apply {
            setText(current)
            setSingleLine()
            inputType = if (secret) {
                android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                android.text.InputType.TYPE_CLASS_TEXT
            }
        }
        appDialogBuilder().setTitle(title).setView(input)
            .setPositiveButton(getString(R.string.save)) { _, _ -> save(input.text.toString().let { if (secret) it else it.trim() }) }
            .setNegativeButton(getString(R.string.cancel), null).show()
    }

    private fun resolutionSettingControl(
        parent: LinearLayout,
        titleId: Int,
        hintId: Int,
        range: IntRange,
        default: Int,
        summaryId: Int,
        load: () -> Int,
        reconnects: Boolean = false,
        save: (Int) -> Unit,
    ) {
        val title = getString(titleId)
        fun summary() = getString(R.string.contrib_audio_home_choice_summary, title, getString(summaryId, load()))
        val control = button(summary(), false) {}
        control.setOnClickListener {
            val fields = column().apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
            val input = EditText(appDialogContext()).apply {
                setSingleLine()
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(load().toString())
            }
            fields.addView(input)
            fields.addView(label(getString(hintId), 14, MUTED))
            val dialog = appDialogBuilder().setTitle(title).setView(fields)
                .setPositiveButton(getString(if (reconnects && CarPlayBackgroundSession.hasSession()) R.string.apply_and_reconnect else R.string.save), null)
                .setNegativeButton(getString(R.string.cancel), null)
                .setNeutralButton(getString(R.string.resolution_reset_defaults), null).create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val value = input.text.toString().trim().toIntOrNull()
                    if (value == null || value !in range) {
                        input.error = getString(R.string.resolution_number_error, range.first, range.last)
                    } else {
                        val changed = value != load()
                        save(value)
                        control.text = summary()
                        dialog.dismiss()
                        if (changed && reconnects && CarPlayBackgroundSession.hasSession()) {
                            connect(AirPlayPersistence.loadWirelessEnabled(this))
                        }
                    }
                }
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    input.setText(default.toString())
                    input.error = null
                }
            }
            showResolutionSettingsDialog(dialog, fields)
        }
        parent.addView(control, matchButton(0, 60))
        parent.addView(space(12))
    }

    private fun showResolutionSettingsDialog(dialog: AlertDialog, fields: LinearLayout) {
        dialog.show()
        // AlertDialog replaces the custom view's parameters with MATCH_PARENT. Keep numeric
        // content at its natural height, including on vendor dialog layouts with weighted panels.
        fields.layoutParams = fields.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        val decor = dialog.window?.decorView ?: return
        var panel = fields.parent as? ViewGroup
        while (panel != null && panel !== decor) {
            val params = panel.layoutParams
            if (params is LinearLayout.LayoutParams && params.weight > 0f) {
                panel.layoutParams = params.apply {
                    weight = 0f
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                }
                break
            }
            panel = panel.parent as? ViewGroup
        }
        dialog.window?.let { window ->
            window.setLayout(window.attributes.width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // Run another traversal after the platform has finished its initial button measurement.
        decor.post { if (dialog.isShowing) decor.requestLayout() }
    }

    private fun nightDelaySettingControl(
        parent: LinearLayout,
        titleId: Int,
        hintId: Int,
        range: IntRange,
        default: Int,
        summaryId: Int,
        load: () -> Int,
        reconnects: Boolean = false,
        save: (Int) -> Unit,
    ) {
        val title = getString(titleId)
        fun summary() = getString(R.string.contrib_audio_home_choice_summary, title, getString(summaryId, load()))
        val control = button(summary(), false) {}
        control.setOnClickListener {
            val fields = column().apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
            val input = EditText(appDialogContext()).apply {
                setSingleLine()
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(load().toString())
            }
            fields.addView(input)
            fields.addView(label(getString(hintId), 14, MUTED))
            val dialog = appDialogBuilder().setTitle(title).setView(fields)
                .setPositiveButton(getString(if (reconnects && CarPlayBackgroundSession.hasSession()) R.string.apply_and_reconnect else R.string.save), null)
                .setNegativeButton(getString(R.string.cancel), null)
                .setNeutralButton(getString(R.string.ambient_light_reset_defaults), null).create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val value = input.text.toString().trim().toIntOrNull()
                    if (value == null || value !in range) {
                        input.error = getString(R.string.custom_number_error, range.first, range.last)
                    } else {
                        val changed = value != load()
                        save(value)
                        control.text = summary()
                        dialog.dismiss()
                        if (changed && reconnects && CarPlayBackgroundSession.hasSession()) {
                            connect(AirPlayPersistence.loadWirelessEnabled(this))
                        }
                    }
                }
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    input.setText(default.toString())
                    input.error = null
                }
            }
            showNightModeSettingsDialog(dialog, fields)
        }
        parent.addView(control, matchButton(0, 60))
        parent.addView(space(12))
    }

    private fun ambientLightThresholdControl(parent: LinearLayout) {
        val title = getString(R.string.ambient_light_threshold_title)
        fun summary(): String = getString(
            R.string.contrib_audio_home_choice_summary,
            title,
            getString(R.string.ambient_light_threshold_summary, AirPlayPersistence.loadAmbientLightThreshold(this).lux),
        )

        val control = button(summary(), false) {}
        control.setOnClickListener {
            val fields = column().apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
            val input = EditText(appDialogContext()).apply {
                setSingleLine()
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(AirPlayPersistence.loadAmbientLightThreshold(this@CoPlayActivity).lux.toString())
            }
            fields.addView(input)
            fields.addView(label(getString(R.string.ambient_light_threshold_hint), 14, MUTED))
            val dialog = appDialogBuilder()
                .setTitle(title)
                .setView(fields)
                .setPositiveButton(getString(R.string.save), null)
                .setNegativeButton(getString(R.string.cancel), null)
                .setNeutralButton(getString(R.string.ambient_light_reset_defaults), null)
                .create()

            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener saveThreshold@{
                    val lux = input.text.toString().trim().toIntOrNull()
                    if (lux == null || !AmbientLightThreshold.isValid(lux)) {
                        input.error = getString(R.string.ambient_light_threshold_error)
                        return@saveThreshold
                    }
                    AirPlayPersistence.saveAmbientLightThreshold(this, AmbientLightThreshold(lux))
                    control.text = summary()
                    dialog.dismiss()
                }
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    input.setText(AmbientLightThreshold.DEFAULT_LUX.toString())
                    input.error = null
                }
            }
            showNightModeSettingsDialog(dialog, fields)
        }
        parent.addView(control, matchButton(0, 60))
        parent.addView(space(12))
    }

    private fun showNightModeSettingsDialog(dialog: AlertDialog, fields: LinearLayout) {
        dialog.show()
        // AlertDialog replaces the custom view's parameters with MATCH_PARENT. Keep numeric
        // content at its natural height, including on vendor dialog layouts with weighted panels.
        fields.layoutParams = fields.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        val decor = dialog.window?.decorView ?: return
        var panel = fields.parent as? ViewGroup
        while (panel != null && panel !== decor) {
            val params = panel.layoutParams
            if (params is LinearLayout.LayoutParams && params.weight > 0f) {
                panel.layoutParams = params.apply {
                    weight = 0f
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                }
                break
            }
            panel = panel.parent as? ViewGroup
        }
        dialog.window?.let { window ->
            window.setLayout(window.attributes.width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // Run another traversal after the platform has finished its initial button measurement.
        decor.post { if (dialog.isShowing) decor.requestLayout() }
    }

    /** Where CarPlay puts its dock; between the two fixed edges it moves at once, otherwise on reconnect. */
    private fun carPlayDockControl(card: LinearLayout) {
        val docks = CarPlayDock.entries
        segments(card, getString(R.string.carplay_dock), listOf(
            getString(R.string.carplay_dock_automatic),
            getString(R.string.carplay_dock_driver_side),
            getString(R.string.carplay_dock_bottom),
        ), docks.indexOf(CarPlayDock.load(this))) {
            val from = CarPlayDock.load(this)
            val to = docks[it]
            CarPlayDock.save(this, to)
            val session = CarPlayBackgroundSession.snapshot()
            val areas = session?.display?.viewAreas
            val target = to.edge?.let { areas?.withDock(it) }
            if (CarPlayDock.movesLive(from, to) && areas != null && target != null) {
                if (session.controller.showViewArea(target)) areas.use(target)
            } else {
                markReconnectNeeded()
            }
        }
        card.addView(label(getString(R.string.carplay_dock_hint), 14, MUTED).apply { setPadding(0, 0, 0, dp(18)) })
    }

    private fun carButtonControls(parent: LinearLayout) {
        val custom = AirPlayPersistence.loadCustomAirPlayIconFile(this)?.let { BitmapFactory.decodeFile(it.absolutePath) }
        val preview = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = CoPlaySurfaceViews.surfaceDrawable(this@CoPlayActivity, palette.surfaceElevated, palette.divider, 12)
        }
        preview.addView(ImageView(this).apply {
            setImageBitmap(custom ?: BitmapFactory.decodeResource(resources, R.raw.ic_car_home))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(SURFACE, BORDER)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(16) })
        val text = column()
        text.addView(label(getString(R.string.car_button_icon), 17, TEXT, true))
        text.addView(label(getString(if (custom != null) R.string.car_button_icon_custom else R.string.default_icon), 14, MUTED).apply { setPadding(0, dp(4), 0, 0) })
        preview.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        if (custom != null) {
            preview.addView(
                compactActionButton(getString(R.string.default_icon), primary = false) {
                    AirPlayPersistence.clearCustomAirPlayIcon(this)
                    refreshCarButton()
                    carButtonSaved()
                },
                LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(10) },
            )
        }
        preview.addView(
            compactActionButton(getString(R.string.choose_image), primary = false) {
                launchCarButtonImagePicker(
                    openDocument = { iconDocumentPicker.launch(arrayOf("image/*")) },
                    getContent = { iconPicker.launch("image/*") },
                    documentPickerIsSystem = documentPickerIsSystem(),
                ).onFailure { toast(getString(R.string.this_head_unit_has_no_image_picker)) }
            },
            LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(10) },
        )
        parent.addView(preview)
        val name = AirPlayPersistence.loadOemLabel(this)
        parent.addView(button("${getString(R.string.car_button_name)} · $name", false) {
            textInput(getString(R.string.car_button_name), name, secret = false) {
                AirPlayPersistence.saveOemLabel(this, it)
                refreshCarButton()
                carButtonSaved()
            }
        }, matchButton(10, 60))
        parent.addView(label(getString(R.string.car_button_description), 14, MUTED).apply { setPadding(0, dp(12), 0, 0) })
    }

    private fun carButtonSaved() {
        markReconnectNeeded()
        if (CarPlayBackgroundSession.hasSession()) toast(getString(R.string.car_button_saved_next_connection))
    }

    // Rebuilds only this card: render() would scroll the page back to the top.
    private fun refreshCarButton() {
        val card = carButtonCard ?: return
        card.removeViews(1, card.childCount - 1)
        carButtonControls(card)
        normalizeSpacing(card)
    }

    private fun carPlaySizeControl(parent: LinearLayout) {
        val title = getString(R.string.carplay_size)
        fun summary(): String {
            val saved = AirPlayPersistence.loadWidthPhysicalMm(this)
            return "$title · ${carPlaySizeChoices(this, saved).first { it.widthMillimeters == saved }.label}"
        }
        // Built with its title so Settings search indexes the row.
        val button = button(summary(), false) {}
        fun refresh() { button.text = summary() }
        fun apply(millimeters: Int) {
            AirPlayPersistence.saveWidthPhysicalMm(this, millimeters)
            refresh()
            if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
        }
        button.setOnClickListener {
            val saved = AirPlayPersistence.loadWidthPhysicalMm(this)
            val choices = carPlaySizeChoices(this, saved)
            var pending = choices.indexOfFirst { it.widthMillimeters == saved }
            appDialogBuilder().setTitle(title)
                .setSingleChoiceItems(choices.map { it.label }.toTypedArray(), pending) { _, index -> pending = index }
                .setPositiveButton(getString(if (CarPlayBackgroundSession.hasSession()) R.string.apply_and_reconnect else R.string.save)) { _, _ ->
                    val pick = choices[pending]
                    if (pick.custom) askCarPlayLength(pick.widthMillimeters, ::apply)
                    else if (pick.widthMillimeters != saved) apply(pick.widthMillimeters)
                }.setNegativeButton(getString(R.string.cancel), null).show()
        }
        parent.addView(button, matchButton(0, 60)); parent.addView(space(12))
        parent.addView(label(getString(R.string.changes_the_size_of_carplay_icons_and_text_applying_a_size), 14, MUTED).apply {
            setPadding(0, 0, 0, dp(18))
        })
    }

    private fun frameRateControl(parent: LinearLayout) {
        val rates = listOf(30, 60)
        segments(parent, getString(R.string.frame_rate), rates.map { "$it fps" }, rates.indexOf(AirPlayPersistence.loadFps(this))) {
            AirPlayPersistence.saveFps(this, rates[it])
            markReconnectNeeded()
        }
    }

    private fun askCarPlayLength(start: Int, onApply: (Int) -> Unit) {
        val steps = (AirPlayDisplaySettings.MIN_WIDTH_PHYSICAL_MM..AirPlayDisplaySettings.MAX_WIDTH_PHYSICAL_MM
            step AirPlayDisplaySettings.WIDTH_PHYSICAL_MM_STEP).toList()
        var length = start
        val title = getString(R.string.physical_length)
        val row = overlaySliderRow(title, steps, start) { "$it mm" }
        row.slider.contentDescription = title
        row.onSave = { length = it }
        appDialogBuilder().setTitle(getString(R.string.carplay_size))
            .setView(row.apply { setPadding(dp(24), 0, dp(24), 0) })
            .setPositiveButton(getString(if (CarPlayBackgroundSession.hasSession()) R.string.apply_and_reconnect else R.string.save)) { _, _ ->
                if (length != start) onApply(length)
            }
            .setNegativeButton(getString(R.string.cancel), null).show()
    }

    private fun scheduleTimeControl(parent: LinearLayout, start: Boolean) {
        val title = getString(if (start) R.string.carplay_night_start else R.string.carplay_night_end)
        fun labelFor(minute: Int) = "$title · ${String.format(Locale.getDefault(), "%02d:%02d", minute / 60, minute % 60)}"
        val initial = AirPlayPersistence.loadCarPlayNightSchedule(this)
        val control = button(labelFor(if (start) initial.startMinute else initial.endMinute), false) {}
        control.setOnClickListener {
            val current = AirPlayPersistence.loadCarPlayNightSchedule(this)
            val selected = if (start) current.startMinute else current.endMinute
            TimePickerDialog(this, appDialogTheme(), { _, hour, minute ->
                val updatedMinute = hour * 60 + minute
                val other = if (start) current.endMinute else current.startMinute
                if (updatedMinute == other) {
                    toast(getString(R.string.carplay_night_schedule_same_time))
                } else {
                    val updated = if (start) current.copy(startMinute = updatedMinute)
                        else current.copy(endMinute = updatedMinute)
                    AirPlayPersistence.saveCarPlayNightSchedule(this, updated)
                    control.text = labelFor(updatedMinute)
                    handler.post(::checkForAppearanceChange)
                }
            }, selected / 60, selected % 60, true).show()
        }
        parent.addView(control, matchButton(0, 60))
        parent.addView(space(12))
    }

    private fun manualHotspotBusy(): Boolean = carHotspotConfigBusy || hotspotProbeControls?.isBusy == true || manualHotspotControls?.isBusy == true ||
        run.jianyun.coplay.network.ManualHotspotControl.isBusy()

    private fun connect(wireless: Boolean) = connectWithSource(wireless, ConnectionTraceSource.UI_OR_CONTINUATION)

    private fun connectWithSource(wireless: Boolean, source: ConnectionTraceSource) {
        if (wireless && !CarPlayBackgroundSession.hasSession() && autoHotspotWanted()) {
            startCarHotspotOnLaunch(source)
            return
        }
        connectPreparedWithSource(wireless, source)
    }

    private fun leaveCarPlayStartingPage() {
        if (page != "carplay-starting") return
        page = "home"
        render()
    }

    private fun connectPreparedWithSource(wireless: Boolean, source: ConnectionTraceSource) {
        if (manualHotspotBusy()) { leaveCarPlayStartingPage(); toast(getString(R.string.settings_manual_hotspot_working)); return }
        ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.CONNECT_ENTERED)
        startupHotspotCancelled = true
        if (wireless && pendingCarHotspotSetup) { ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.HOTSPOT_SETUP_REQUIRED); toast(getString(R.string.save_your_hotspot_details_in_connection_setup_first)); page = "connection"; hotspotEntryChecked = true; render(); return }
        if (setupError != null) { leaveCarPlayStartingPage(); ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.SETUP_BLOCKED); toast(setupError!!); return }
        if (wireless && AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            hotspotError(storedSsid(), storedPassword()) != null) {
            ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.HOTSPOT_SETUP_REQUIRED)
            pendingCarHotspotSetup = true
            page = "connection"
            hotspotEntryChecked = true
            render()
            toast(getString(R.string.save_the_name_and_password_from_the_car_s_hotspot_settings))
            return
        }
        if (wireless && carHotspotOff()) { leaveCarPlayStartingPage(); ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.HOTSPOT_OFF); carHotspotOffDialog(); return }
        if (wireless && CoPlayPreferences.phoneAddress(this) == null) {
            leaveCarPlayStartingPage()
            ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.PHONE_SELECTION_REQUIRED)
            pendingWireless = true; choosePhone(); return
        }
        val preferences = getSharedPreferences(PreferenceFiles.SETTINGS, MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !preferences.getBoolean("notification_asked", false)) {
            preferences.edit().putBoolean("notification_asked", true).apply()
            notificationTransport = wireless
            ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.NOTIFICATION_PERMISSION)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        val open = {
            ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.PROJECTION_REQUESTED)
            if (wireless) CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.PROJECTION_REQUEST,
                AirPlayPersistence.loadWirelessHotspotMode(this))
            AirPlayPersistence.saveWirelessEnabled(this, wireless)
            openProjection()
        }
        if (CarPlayBackgroundSession.hasSession()) CarPlayBackgroundSession.stop { runOnUiThread { open() } }
        else open()
    }
    private fun openProjection() {
        if (manualHotspotBusy()) { leaveCarPlayStartingPage(); toast(getString(R.string.settings_manual_hotspot_working)); return }
        val startingCarPlay = page == "carplay-starting"
        if (startingCarPlay) page = "home"
        projectionRequested = true
        if (!OwnScreenStart.start(this, CarPlayScreen.intent(this).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))) {
            projectionRequested = false
            if (startingCarPlay) render()
        }
    }
    private fun choosePhone() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT); return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            // Android here has no Bluetooth for apps at all, so there is no switch to send the driver to.
            pendingWireless = false
            appDialogBuilder().setTitle(getString(R.string.wireless_carplay_2))
                .setMessage(getString(R.string.bluetooth_cannot_open_connections))
                .setPositiveButton(getString(R.string.got_it), null).show(); return
        }
        if (!adapter.isEnabled) {
            // Back from Bluetooth settings and still off: on some head units the switch will not stay on.
            val message = getString(R.string.enable_the_car_s_bluetooth_and_pair_your_iphone_first) +
                if (bluetoothSettingsVisited) "\n\n" + getString(R.string.bluetooth_will_not_stay_on_hint) else ""
            appDialogBuilder().setTitle(getString(R.string.turn_on_bluetooth))
                .setMessage(message)
                .setPositiveButton(getString(R.string.open_bluetooth)) { _, _ ->
                    bluetoothSettingsVisited = true
                    openBluetoothSettings()
                }
                .setNegativeButton(getString(R.string.later), null).show(); return
        }
        val devices = runCatching { adapter.bondedDevices.sortedBy { it.name ?: "" } }.getOrDefault(emptyList())
        if (devices.isEmpty()) {
            appDialogBuilder().setTitle(getString(R.string.pair_your_iphone))
                .setMessage(getString(R.string.on_your_iphone_open_settings_bluetooth_and_pair_with_the_c))
                .setPositiveButton(getString(R.string.open_bluetooth)) { _, _ -> openBluetoothSettings() }
                .setNegativeButton(getString(R.string.got_it), null).show(); return
        }
        appDialogBuilder().setTitle(getString(R.string.choose_your_iphone))
            .setItems(devices.map { device ->
                val name = device.name ?: getString(R.string.paired_device)
                if (devices.count { it.name == device.name } > 1) "$name · ${device.address.takeLast(5)}" else name
            }.toTypedArray()) { _, index ->
                val device = devices[index]
                CoPlayPreferences.savePhone(this, device.address, device.name ?: "iPhone")
                val start = pendingWireless; pendingWireless = false
                render()
                if (start) connect(true)
            }.setNeutralButton(getString(R.string.pair_another)) { _, _ -> openBluetoothSettings() }
            .setNegativeButton(getString(R.string.cancel)) { _, _ -> pendingWireless = false }.show()
    }

    private fun wirelessHelp() {
        appDialogBuilder().setTitle(getString(R.string.wireless_connection_help))
            .setMessage(getString(R.string.pair_your_iphone_with_the_car_s_bluetooth_keep_wi_fi_on_an))
            .setPositiveButton(getString(R.string.got_it), null)
            .setNeutralButton(getString(R.string.reset_carplay_wi_fi)) { _, _ ->
                confirmWirelessReset()
            }.show()
    }

    private fun handleWirelessRecovery() {
        if (page != "wireless-recovery") return
        page = "home"; render()
        confirmWirelessReset()
    }

    private fun confirmWirelessReset() {
        appDialogBuilder().setTitle(getString(R.string.reset_carplay_wi_fi_2))
            .setMessage(getString(R.string.this_ends_the_existing_wi_fi_direct_connection_including_o))
            .setPositiveButton(getString(R.string.reset_and_connect)) { _, _ ->
                CarPlayBackgroundSession.stop { runOnUiThread { resetWirelessGroup() } }
            }.setNegativeButton(getString(R.string.cancel), null).show()
    }

    private fun resetWirelessGroup() {
        val manager = getSystemService(android.net.wifi.p2p.WifiP2pManager::class.java)
        if (manager == null) { toast(getString(R.string.this_head_unit_does_not_support_wi_fi_direct)); return }
        val channel = manager.initialize(this, mainLooper, null)
        try {
            manager.requestGroupInfo(channel) { group ->
                if (group == null) { channel.closeCompat(); connect(true); return@requestGroupInfo }
                manager.removeGroup(channel, object : android.net.wifi.p2p.WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        val deadline = android.os.SystemClock.elapsedRealtime() + 4000
                        fun waitUntilRemoved() {
                            manager.requestGroupInfo(channel) { remaining ->
                                when {
                                    remaining == null -> { channel.closeCompat(); if (!isFinishing && !isDestroyed) connect(true) }
                                    android.os.SystemClock.elapsedRealtime() >= deadline -> {
                                        channel.closeCompat(); toast(getString(R.string.wi_fi_direct_is_still_busy_close_the_other_projection_app))
                                    }
                                    else -> handler.postDelayed({ waitUntilRemoved() }, 200)
                                }
                            }
                        }
                        waitUntilRemoved()
                    }
                    override fun onFailure(reason: Int) { channel.closeCompat(); toast(getString(R.string.could_not_reset_wi_fi_direct_close_the_other_projection_ap)) }
                })
            }
        } catch (_: SecurityException) {
            channel.closeCompat(); permissionHelp(getString(R.string.wireless_permissions), getString(R.string.allow_nearby_devices_and_on_older_android_versions_locatio))
        }
    }

    private fun refreshStatus() {
        val running = CarPlayBackgroundSession.hasSession()
        // A USB session shares this card's status and Disconnect, but not its wireless title or Wi-Fi hint (#742).
        val wired = HomeCardTransport.wired(running, AirPlayPersistence.loadWirelessEnabled(this))
        homeCardTitle?.text = getString(if (wired) R.string.home_usb_carplay else R.string.wireless_carplay)
        homeConnectionHint?.visibility = if (wired || CarPlayBackgroundSession.active) View.GONE else View.VISIBLE
        homeConnectedHint?.visibility = if (CarPlayBackgroundSession.active) View.VISIBLE else View.GONE
        homeLinkValue?.text = homeLinkSummary(wired)
        val phoneLabel = CoPlayPreferences.phoneAddress(this)?.let { CoPlayPreferences.phoneName(this) }
        homeDeviceValue?.text = phoneLabel ?: getString(R.string.home_device_unselected)
        val badgeDotColor: Int
        val badgeBgColor: Int
        val badgeLabel: String
        when {
            setupError != null -> {
                badgeDotColor = WARNING; badgeBgColor = palette.warningSoft
                badgeLabel = getString(R.string.home_badge_attention)
            }
            CarPlayBackgroundSession.active -> {
                badgeDotColor = READY; badgeBgColor = palette.successSoft
                badgeLabel = getString(R.string.home_badge_connected)
            }
            running -> {
                badgeDotColor = ACCENT; badgeBgColor = palette.accentSoft
                badgeLabel = getString(R.string.home_badge_connecting)
            }
            else -> {
                badgeDotColor = ACCENT; badgeBgColor = palette.accentSoft
                badgeLabel = getString(R.string.home_badge_ready)
            }
        }
        (homeStatusDot?.background as? GradientDrawable)?.setColor(badgeDotColor)
        homeStatusBadgeText?.apply {
            text = badgeLabel
            setTextColor(badgeDotColor)
        }
        homeStatusBadge?.background = CoPlaySurfaceViews.surfaceDrawable(
            this, badgeBgColor, null, CoPlayUiTokens.PILL_RADIUS_DP,
        )
        homeHeroMedallion?.updateState(badgeDotColor, CarPlayBackgroundSession.active)
        val railDotColor = when {
            CarPlayBackgroundSession.active -> READY
            running -> ACCENT
            else -> MUTED
        }
        (railStatusDot?.background as? GradientDrawable)?.setColor(railDotColor)
        railStatusText?.apply {
            text = when {
                CarPlayBackgroundSession.active -> getString(R.string.open_carplay)
                running -> getString(R.string.settings_rail_status_connecting)
                else -> getString(R.string.settings_rail_status_standby)
            }
            setTextColor(
                when {
                    CarPlayBackgroundSession.active -> READY
                    running -> ACCENT
                    else -> MUTED
                },
            )
        }
        railStatusSubText?.apply {
            val detail = when {
                CarPlayBackgroundSession.active && !phoneLabel.isNullOrBlank() -> phoneLabel
                CarPlayBackgroundSession.active -> getString(R.string.settings_rail_status_connected)
                else -> ""
            }
            text = detail
            visibility = if (detail.isNotEmpty()) View.VISIBLE else View.GONE
        }
        railStatusChevron?.visibility = if (running) View.VISIBLE else View.GONE
        railFooterCard?.apply {
            isClickable = running
            isFocusable = running
            background = if (running) {
                RippleDrawable(
                    ColorStateList.valueOf(RIPPLE),
                    CoPlaySurfaceViews.surfaceDrawable(
                        this@CoPlayActivity,
                        if (CarPlayBackgroundSession.active) palette.successSoft else palette.accentSoft,
                        if (CarPlayBackgroundSession.active) READY else ACCENT,
                        12,
                    ),
                    GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(12).toFloat() },
                )
            } else null
        }
        status?.text = when {
            setupError != null -> getString(R.string.setup_needs_attention)
            CarPlayBackgroundSession.active -> getString(R.string.carplay_connected)
            running -> getString(R.string.connecting_to_your_iphone)
            CoPlayPreferences.phoneAddress(this) != null -> "${getString(R.string.status_ready_for_prefix)}${CoPlayPreferences.phoneName(this)}"
            else -> getString(R.string.ready_when_you_are)
        }
        homeLastProblem?.apply {
            val line = if (CarPlayBackgroundSession.active) null else LastConnectionProblem.homeLine(this@CoPlayActivity)
            visibility = if (line == null) View.GONE else View.VISIBLE
            if (line != null) text = line
        }
        if (lastRunning != running) {
            connectButton?.text = if (running) getString(R.string.open_carplay) else getString(R.string.connect_phone)
            disconnectButton?.visibility = if (running) View.VISIBLE else View.GONE
            disconnectButton?.isEnabled = true
            lastRunning = running
        }
        connectButton?.isEnabled = setupError == null
        val glance = CarPlayGlance.snapshot()
        homeNavigationCard?.bind(glance)
        homeMusicCard?.bind(CarPlayMediaSession.uiSnapshot(), glance)
        refreshHomeVehicleCard()
        refreshReconnectBar()
        refreshReadiness()
    }
    private fun reportFileName() = "CoPlay-${SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())}.txt"

    private fun saveReportToDownloads() {
        if (exportInProgress) return
        if (DiagnosticExportStore.needsStoragePermission(this)) {
            runCatching { reportStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
                .onFailure { exportDiagnostics() }
        } else exportDiagnostics()
    }

    private fun chooseReportDestination() {
        // Some head units omit or disable DocumentsUI. Launch itself can throw, before
        // the result callback and the background writer's exception handler ever run.
        if (exportInProgress) return
        runCatching { export.launch(reportFileName()) }.onFailure { exportDiagnostics() }
    }

    private fun exportDiagnostics(uri: Uri? = null) {
        if (exportInProgress) return
        exportInProgress = true
        exportButton?.apply { isEnabled = false; text = getString(R.string.saving_report) }
        val appContext = applicationContext
        val fileName = reportFileName()
        val setupReady = setupError == null
        Thread({
            val result = runCatching {
                val report = diagnosticReportText(appContext, setupReady)
                val savedReport = if (uri != null) {
                    DiagnosticExportStore.write(appContext.contentResolver, uri, report)
                    DiagnosticExportStore.SavedReport(uri)
                } else DiagnosticExportStore.saveWithoutPicker(appContext, fileName, report)
                savedReport to report
            }
            runOnUiThread {
                exportInProgress = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                exportButton?.apply { isEnabled = true; text = getString(R.string.save_diagnostic_report) }
                if (result.isSuccess) {
                    val (savedReport, report) = result.getOrThrow()
                    appDialogBuilder().setTitle(getString(R.string.diagnostic_report_saved))
                        .setMessage(when {
                            savedReport.savedInApp -> getString(R.string.diagnostic_report_saved_in_app)
                            savedReport.savedPath != null -> getString(R.string.diagnostic_report_saved_to_path, savedReport.savedPath)
                            uri == null -> "Downloads/CoPlay/$fileName"
                            else -> getString(R.string.your_report_was_saved_to_the_selected_location)
                        })
                        .setPositiveButton(getString(R.string.view_diagnostic_report)) { _, _ -> showDiagnosticReport(report) }
                        .setNegativeButton(getString(R.string.done), null)
                        .setNeutralButton(getString(R.string.share)) { _, _ ->
                            runCatching {
                                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"; putExtra(Intent.EXTRA_STREAM, savedReport.uri)
                                    clipData = android.content.ClipData.newRawUri(getString(R.string.report_clip_label), savedReport.uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }, getString(R.string.share_diagnostic_report)))
                            }.onFailure { showDiagnosticReport(report) }
                        }.show()
                } else {
                    appDialogBuilder().setTitle(getString(R.string.could_not_save_the_report))
                        .setMessage(getString(R.string.check_that_storage_is_available_or_choose_another_save_loc))
                        .setPositiveButton(getString(R.string.choose_location)) { _, _ -> chooseReportDestination() }
                        .setNegativeButton(getString(R.string.close), null).show()
                }
            }
        }, "coplay-export").start()
    }

    /**
     * A selectable TextView cannot lay out a multi-megabyte report; the saved file keeps the full text.
     * The view keeps the head (version, head unit, settings, snapshots and log identity)
     * and the current log's newest part, with a "…" line between them.
     */
    private fun reportTail(report: String): String {
        val history = SessionLogFile.REPORT_NAMES.drop(1)
            .mapNotNull { report.indexOf("\n--- $it ---").takeIf { index -> index >= 0 } }.minOrNull() ?: -1
        val current = report.indexOf("--- coplay.log ---")
        if (report.length > REPORT_VIEW_MAX_CHARS && current >= 0 && history > current) {
            // The dialog prioritizes the current run; copy/export still retains all history.
            return reportTail(report.substring(0, history)) + "\n…\nHistory retained in the full exported report."
        }
        if (report.length <= REPORT_VIEW_MAX_CHARS) return report
        val cut = report.length - REPORT_VIEW_MAX_CHARS
        val lineStart = report.indexOf('\n', cut - 1) + 1
        // A line start that leaves little text (a long final line) is worse than a mid-line cut.
        val start = if (lineStart > 0 && report.length - lineStart >= REPORT_VIEW_MAX_CHARS / 2) lineStart
        else if (Character.isLowSurrogate(report[cut])) cut + 1 else cut
        val head = reportHead(report)
        if (head.length >= start) return report
        return head + "…\n" + report.substring(start)
    }

    private fun reportHead(report: String): String {
        val firstLog = SessionLogFile.REPORT_NAMES
            .map { name -> "--- $name ---" }
            .mapNotNull { marker ->
                if (report.startsWith(marker)) 0 else report.indexOf("\n$marker").takeIf { it >= 0 }?.plus(1)
            }
            .minOrNull() ?: return ""
        var headEnd = firstLog
        var lineStart = report.indexOf('\n', firstLog) + 1
        while (lineStart > 0 && lineStart < report.length && lineStart < REPORT_HEAD_MAX_CHARS) {
            val lineEnd = report.indexOf('\n', lineStart).takeIf { it >= 0 } ?: report.length
            val line = report.substring(lineStart, lineEnd)
            if (!line.startsWith("Log file ") && !line.startsWith("Log identity:") &&
                !line.startsWith("CoPlay log started ")) break
            headEnd = minOf(lineEnd + 1, report.length)
            lineStart = headEnd
        }
        if (headEnd <= REPORT_HEAD_MAX_CHARS) return report.substring(0, headEnd)
        val lineEnd = report.lastIndexOf('\n', REPORT_HEAD_MAX_CHARS - 1) + 1
        val end = when {
            lineEnd > 0 -> lineEnd
            Character.isHighSurrogate(report[REPORT_HEAD_MAX_CHARS - 1]) -> REPORT_HEAD_MAX_CHARS - 1
            else -> REPORT_HEAD_MAX_CHARS
        }
        return report.substring(0, end)
    }

    private fun showDiagnosticReport(report: String) {
        lifecycleScope.launch {
            val visibleReport = withContext(Dispatchers.Default) { reportTail(report) }
            if (isFinishing || isDestroyed) return@launch
            val body = column().apply { setPadding(dp(24), dp(12), dp(24), dp(12)) }
            body.addView(label(getString(R.string.diagnostic_report_copy_hint), 14, MUTED))
            body.addView(label(visibleReport, 13, TEXT).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
            appDialogBuilder().setTitle(getString(R.string.view_diagnostic_report))
                .setView(ScrollView(appDialogContext()).apply { addView(body) })
                .setPositiveButton(getString(R.string.close), null).show()
        }
    }
    private fun permissionHelp(title: String, body: String) {
        appDialogBuilder().setTitle(title).setMessage(body).setPositiveButton(getString(R.string.app_settings)) { _, _ ->
            openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }.setNegativeButton(getString(R.string.later), null).show()
    }
    private fun openSystem(intent: Intent) { runCatching { startActivity(intent) }.onFailure { toast(getString(R.string.open_this_setting_from_your_car_s_settings_app)) } }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }

    private fun playTestTone(streamType: Int) {
        toneStop?.let { handler.removeCallbacks(it) }
        toneStop = null
        testToneTrack?.let { runCatching { it.stop(); it.release() } }
        testToneTrack = null
        var candidate: AudioTrack? = null
        val track = try {
            val pcm = assets.open("navigation_test.pcm").use { it.readBytes() }
            AudioTrack(streamType, 44100, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT, pcm.size, AudioTrack.MODE_STREAM).also {
                candidate = it
                check(it.state == AudioTrack.STATE_INITIALIZED)
                check(it.write(pcm, 0, pcm.size) == pcm.size)
                it.play()
            }
        } catch (error: Exception) {
            val state = candidate?.state ?: AudioTrack.STATE_UNINITIALIZED
            candidate?.let { runCatching { it.release() } }
            Log.w("CoPlay", "playTestTone streamType=$streamType unavailable", error)
            toast(getString(R.string.audio_stream_unavailable, streamType, state))
            return
        }
        Log.i("CoPlay", "playTestTone streamType=$streamType state=${track.state} playState=${track.playState}")
        testToneTrack = track
        val stop = Runnable {
            track.stop()
            track.release()
            if (testToneTrack === track) testToneTrack = null
            toneStop = null
        }
        toneStop = stop
        handler.postDelayed(stop, 4500)
    }

    private val channelButtons = mutableListOf<Button>()

    private fun paintChannel(index: Int, selected: Boolean) {
        val target = channelButtons.getOrNull(index) ?: return
        target.isSelected = selected
        target.setTextColor(if (selected) ON_ACCENT else TEXT)
        target.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(RIPPLE),
            buttonShape(if (selected) ACCENT else SURFACE, if (selected) ACCENT else BORDER, target.height),
            null
        )
    }

    private fun channelSelector(): ViewGroup {
        channelButtons.clear()
        val grid = GridLayout(this).apply {
            columnCount = 7
            rowCount = 3
            setPadding(0, dp(8), 0, dp(8))
        }
        for (i in 0..20) {
            val btn = Button(this).apply {
                text = i.toString()
                isAllCaps = false
                textSize = 16f
                minHeight = dp(48)
                stateListAnimator = null
                setOnClickListener {
                    val previous = navigationStreamType
                    navigationStreamType = i
                    if (previous != i) {
                        paintChannel(previous, false)
                        paintChannel(i, true)
                    }
                    playTestTone(i)
                }
            }
            val params = GridLayout.LayoutParams().apply {
                width = 0
                height = dp(48)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(4), dp(4), dp(4), dp(4))
            }
            grid.addView(btn, params)
            channelButtons.add(btn)
            paintChannel(i, i == navigationStreamType)
        }
        return grid
    }
    private fun displayVersion() = "${appVersionName()} (v${appBuildNumber()})"
    private fun languageSettings(content: LinearLayout) {
        filteredSection(content, SettingsSection.LANGUAGE,
            getString(R.string.language_section_title), R.drawable.ic_dp_language) { card ->
            card.addView(label(getString(R.string.language_hint), 14, MUTED))
            val current = AppLocale.preference(this)
            val languageButton = button("${getString(R.string.language_app_language)} · ${AppLocale.displayName(this, current)}", false) { }
            languageButton.setOnClickListener { AppLocale.showPicker(this) }
            card.addView(languageButton, matchButton(12, 60))
        }
    }

    private fun section(parent: LinearLayout, title: String, icon: Int? = null, build: (LinearLayout) -> Unit) {
        searchIndexSink?.add(title)
        val card = card().apply { tag = title }
        val headingGroup = column().apply { setPadding(0, 0, 0, dp(14)) }
        val heading = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(12)) }
        if (icon != null) heading.addView(ImageView(this).apply {
            setImageResource(icon); imageTintList = ColorStateList.valueOf(ACCENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })
        heading.addView(label(title, 18, TEXT, true,
            centreGlyphs = icon != null && usesChineseGlyphAlignment(resources.configuration.locales[0].language, title)),
            LinearLayout.LayoutParams(0, -2, 1f))
        headingGroup.addView(heading)
        headingGroup.addView(CoPlaySurfaceViews.dividerView(this, palette))
        card.addView(headingGroup)
        build(card)
        if (page == "settings") normalizeSpacing(card)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SETTINGS_BLOCK_GAP_DP) })
    }
    private fun audioFocusControls(parent: LinearLayout) {
        toggle(parent, getString(R.string.settings_disable_media_key_audio_focus),
            getString(R.string.settings_disable_media_key_audio_focus_description),
            AirPlayPersistence.loadDisableMediaKeyAudioFocus(this)) {
            AirPlayPersistence.saveDisableMediaKeyAudioFocus(this, it)
            markReconnectNeeded()
        }
        val enabled = AirPlayPersistence.loadAudioFocusEnabled(this)
        // Following the iPhone takes focus as each prompt needs; these two would only conflict with it.
        val followsIphone = AirPlayPersistence.loadNavigationFollowsIphone(this)
        val dependent = column().apply { visibility = if (enabled) View.VISIBLE else View.GONE }
        if (!followsIphone) toggle(parent, getString(R.string.contrib_audio_home_toggle_audio_focus),
            getString(R.string.contrib_audio_home_toggle_audio_focus_desc), enabled) {
            AirPlayPersistence.saveAudioFocusEnabled(this, it)
            markReconnectNeeded()
            dependent.visibility = if (it) View.VISIBLE else View.GONE
        }
        toggle(dependent, getString(R.string.audio_focus_auto_yield), getString(R.string.audio_focus_auto_yield_desc),
            AirPlayPersistence.loadAudioFocusAutoYield(this)) {
            AirPlayPersistence.saveAudioFocusAutoYield(this, it)
            markReconnectNeeded()
        }
        if (!followsIphone) toggle(dependent, getString(R.string.settings_navigation_prompt_audio_focus),
            getString(R.string.settings_navigation_prompt_audio_focus_description),
            AirPlayPersistence.loadNavigationPromptAudioFocus(this)) {
            AirPlayPersistence.saveNavigationPromptAudioFocus(this, it)
            markReconnectNeeded()
        }
        parent.addView(dependent)
    }

    private fun settingsDetails(parent: LinearLayout, title: Int, expanded: Boolean,
        saveExpanded: (Boolean) -> Unit, build: (LinearLayout) -> Unit) {
        val details = column().apply {
            build(this)
            visibility = if (expanded) View.VISIBLE else View.GONE
        }
        var open = expanded
        val control = button(getString(title) + VALUE_SEPARATOR +
            getString(if (open) R.string.settings_collapse else R.string.settings_expand), false) {}
        control.setOnClickListener {
            open = !open
            saveExpanded(open)
            details.visibility = if (open) View.VISIBLE else View.GONE
            control.text = getString(title) + VALUE_SEPARATOR +
                getString(if (open) R.string.settings_collapse else R.string.settings_expand)
        }
        parent.addView(control, matchButton(SETTINGS_BLOCK_GAP_DP, CONTROL_HEIGHT_DP))
        parent.addView(details)
    }

    private fun filteredSection(
        parent: LinearLayout,
        key: SettingsSection,
        title: String,
        icon: Int? = null,
        build: (LinearLayout) -> Unit,
    ) {
        if (settingsSectionFilter?.contains(key) == false) return
        section(parent, title, icon, build)
    }
    // Routing changes affect the live cluster surface as soon as the host resumes.
    // Ask before saving them instead of promising to defer only part of the change.
    private fun reconnectingToggle(parent: LinearLayout, title: String, description: String,
        value: Boolean, save: (Boolean) -> Unit) {
        toggle(parent, title, description, value) { selected ->
            if (!CarPlayBackgroundSession.hasSession()) {
                save(selected)
            } else {
                appDialogBuilder().setTitle(title).setMessage(description)
                    .setPositiveButton(R.string.apply_and_reconnect) { _, _ ->
                        save(selected)
                        reconnectIfRunning()
                    }
                    .setNegativeButton(R.string.cancel) { _, _ -> render() }
                    .setOnCancelListener { render() }
                    .show()
            }
        }
    }

    private fun segments(parent: LinearLayout, title: String, options: List<String>, value: Int, save: (Int) -> Unit) {
        searchIndexSink?.add(title)
        val redundantHeading = parent.tag == title
        if (!redundantHeading) {
            parent.addView(label(title, 15, TEXT, true).apply { tag = SEGMENT_LABEL }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(CONTROL_GAP_DP)
            })
        }
        val track = CoPlaySurfaceViews.createSegmentedTrack(
            context = this,
            palette = palette,
            options = options,
            selectedIndex = value,
            compact = isCompactLayout,
            onSelected = save,
        )
        parent.addView(track, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(if (redundantHeading) 0 else NOTE_ATTACH_GAP_DP)
        })
    }

    private fun toggle(parent: LinearLayout, title: String, description: String, value: Boolean, enabled: Boolean = true, save: (Boolean) -> Unit): Switch {
        searchIndexSink?.add(title)
        val result = SettingsWidgets.createSwitchRow(
            context = this,
            label = title,
            description = description,
            checked = value,
            theme = SettingsTheme.card(palette),
            contentDescription = title,
            enabled = enabled,
            onChanged = save,
        )
        parent.addView(result.rowView)
        return result.switch
    }
    // Save music rhythm only after the vehicle audio interface is reachable.
    private fun ambientBrightnessText(level: Int): String =
        if (level <= 0) getString(R.string.settings_ambient_minimum) else getString(R.string.settings_ambient_brightness_value, level)

    private fun musicBufferChoice(card: LinearLayout, wireless: Boolean) {
        val buffer = run.jianyun.coplay.media.MediaAudioBuffer
        val presets = if (wireless) buffer.wirelessPresets else buffer.wiredPresets
        val labels = presets.map { millis ->
            when (millis) {
                buffer.DEFAULT_MILLIS -> getString(R.string.s_300_ms_default)
                buffer.MOST_STABLE_MILLIS -> getString(R.string.s_1000_ms_most_stable)
                else -> getString(R.string.settings_music_buffer_ms, millis)
            }
        }
        val title = getString(if (wireless) R.string.settings_music_buffer_wireless else R.string.settings_music_buffer_wired)
        val sessionTransport = AirPlayPersistence.loadWirelessEnabled(this) == wireless
        choice(card, title, labels,
            presets.indexOf(AirPlayPersistence.loadMediaBufferMillis(this, wireless)).coerceAtLeast(0),
            reconnects = sessionTransport) {
            AirPlayPersistence.saveMediaBufferMillis(this, wireless, presets[it])
        }
    }

    // [announcesReconnect] labels a choice whose [save] reconnects by itself.
    private fun choice(parent: LinearLayout, title: String, options: List<String>, current: Int, reconnects: Boolean = true,
        announcesReconnect: Boolean = reconnects, enabled: Boolean = true, save: (Int) -> Unit) {
        var selection = current
        val button = button("$title · ${options[selection]}", false) {}.apply { isEnabled = enabled }
        button.setOnClickListener {
            var pendingSelection = selection
            appDialogBuilder().setTitle(title)
                .setSingleChoiceItems(options.toTypedArray(), selection) { _, index -> pendingSelection = index }
                .setPositiveButton(getString(if (announcesReconnect && CarPlayBackgroundSession.hasSession()) R.string.apply_and_reconnect else R.string.save)) { _, _ ->
                    if (pendingSelection != selection) {
                        selection = pendingSelection
                        save(selection)
                        button.text = "$title · ${options[selection]}"
                        if (reconnects && CarPlayBackgroundSession.hasSession()) {
                            connect(AirPlayPersistence.loadWirelessEnabled(this))
                        }
                    }
                }.setNegativeButton(getString(R.string.cancel), null).show()
        }
        parent.addView(button, matchButton(0, 60)); parent.addView(space(12))
    }
    private fun card() = column().apply {
        background = CoPlaySurfaceViews.cockpitCardDrawable(this@CoPlayActivity, palette)
        setPadding(dp(CoPlayUiTokens.CARD_PADDING_H_DP), dp(CoPlayUiTokens.CARD_PADDING_V_DP),
            dp(CoPlayUiTokens.CARD_PADDING_H_DP), dp(CoPlayUiTokens.CARD_PADDING_V_DP))
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(-1, -2) }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2) }
    private fun label(value: String, size: Int, color: Int, bold: Boolean = false, centreGlyphs: Boolean = false) =
        (if (centreGlyphs) HeaderTitleView(this) else TextView(this)).apply {
        text = value; textSize = size.toFloat(); setTextColor(color); gravity = Gravity.CENTER_VERTICAL
        typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    private fun headerIconSize(compact: Boolean) = dp(if (compact) 20 else 24)

    private fun headerButton(title: String, icon: Int, compact: Boolean, click: () -> Unit) = button(title, false, click).apply {
        alignVisibleGlyphs = false
        if (compact) textSize = 16f
        includeFontPadding = false
        setTextColor(TEXT)
        setSingleLine(true)
        gravity = Gravity.CENTER
        val iconSize = headerIconSize(compact)
        val drawable = getDrawable(icon)?.mutate()?.apply {
            setTint(TEXT)
            setBounds(0, 0, iconSize, iconSize)
        }
        setCompoundDrawablesRelative(drawable, null, null, null)
        compoundDrawablePadding = dp(8)
        setPadding(dp(if (compact) 14 else 18), 0, dp(if (compact) 14 else 18), 0)
        doOnLayout {
            val pill = CoPlaySurfaceViews.glassTileDrawable(this@CoPlayActivity, palette, active = false, radiusDp = CoPlayUiTokens.PILL_RADIUS_DP)
            background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), pill, null)
            foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
            // Use the same text alignment reference as other buttons in this locale.
            if (baseline >= 0 && text.isNotEmpty()) {
                val glyphCentre = textAlignmentCentreY()
                val drawableCentre = paddingTop + (height - paddingTop - paddingBottom) / 2f
                val offset = (glyphCentre - drawableCentre).roundToInt()
                drawable?.setBounds(0, offset, iconSize, iconSize + offset)
                // Move the aligned icon/text group to the button's visual centre.
                contentOffsetY = drawableCentre - glyphCentre
                invalidate()
            }
        }
    }

    private fun layoutCornerRadius(): Float = dp(CoPlayUiTokens.CONTROL_RADIUS_DP).toFloat()

    private fun buttonShape(color: Int, stroke: Int, heightPx: Int = 0) = rounded(color, stroke).apply {
        cornerRadius = if (heightPx > 0) minOf(dp(15).toFloat(), heightPx * 0.28f) else layoutCornerRadius()
    }

    private fun buttonFocusRing() = focusRing(
        (layoutCornerRadius() / resources.displayMetrics.density).roundToInt(),
    )

    private fun button(title: String, primary: Boolean, click: () -> Unit) = SettingButton(this, MUTED, ACCENT).apply {
        val choiceRow = !primary && title.contains(VALUE_SEPARATOR)
        val fill = when {
            primary -> ACCENT
            choiceRow -> palette.surfaceElevated
            else -> BUTTON
        }
        val stroke = when {
            primary -> ACCENT
            choiceRow -> palette.divider
            else -> BORDER
        }
        fun shapeFor(h: Int) = if (primary) {
            val radius = if (h > 0) minOf(dp(16).toFloat(), h * 0.28f) else layoutCornerRadius()
            CoPlaySurfaceViews.primaryGradientDrawable(this@CoPlayActivity, palette, radius)
        } else {
            buttonShape(fill, stroke, h)
        }
        isAllCaps = false; textSize = 17f; setTextColor(if (primary) ON_ACCENT else TEXT)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), shapeFor(0), null)
        setPadding(dp(18), 0, dp(18), 0); minHeight = dp(54); stateListAnimator = null
        compoundDrawablePadding = dp(12)
        foreground = buttonFocusRing()
        text = title
        searchIndexSink?.add(title.substringBefore(VALUE_SEPARATOR))
        setOnClickListener { click() }
        doOnLayout {
            val shape = shapeFor(height)
            background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), shape, null)
            foreground = focusRing((shape.cornerRadius / resources.displayMetrics.density).roundToInt())
        }
    }

    private fun compactActionButton(title: String, primary: Boolean, click: () -> Unit) =
        button(title, primary, click).apply {
            action = true
            text = title
            textSize = 15f
            minHeight = dp(46)
            setPadding(dp(20), 0, dp(20), 0)
        }

    private fun iconButton(icon: Int, description: String, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(ACCENT)
        contentDescription = description
        scaleType = ImageView.ScaleType.CENTER
        setPadding(dp(12), dp(12), dp(12), dp(12))
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        stateListAnimator = null
        background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(RIPPLE),
            CoPlaySurfaceViews.glassTileDrawable(this@CoPlayActivity, palette, active = false, radiusDp = CoPlayUiTokens.PILL_RADIUS_DP),
            null,
        )
        foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
        setOnClickListener { click() }
    }

    // For an action whose label happens to contain the separator, such as "Turn on … · ADB".
    private fun actionButton(title: String, primary: Boolean, click: () -> Unit) =
        button(title, primary, click).apply { action = true; text = title }

    // Remote and D-pad users need to see where they are; touch mode never shows it.
    private fun focusRing(radiusDp: Int = 20) = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            setColor(Color.TRANSPARENT); cornerRadius = dp(radiusDp).toFloat(); setStroke(dp(3), FOCUS_RING)
        })
    }

    private fun rounded(color: Int, stroke: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(CoPlayUiTokens.CARD_RADIUS_DP).toFloat()
        setStroke(dp(1).coerceAtLeast(1), stroke)
    }
    private fun matchButton(top: Int = 0, height: Int = 68) = LinearLayout.LayoutParams(-1, dp(height)).apply { topMargin = dp(top) }
    private fun space(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)); tag = SPACER }

    /**
     * The one-line explanation under a choice row: same 16 dp inset as the control's text so the two
     * line up, and a bottom gap so the note does not touch the control below it.
     */
    private fun choiceNote(value: String) = label(value, 13, MUTED).apply {
        setPadding(
            dp(SETTINGS_CONTROL_INSET_DP), 0,
            dp(SETTINGS_CONTROL_INSET_DP), dp(SETTINGS_NOTE_GAP_DP),
        )
    }

    /**
     * One vertical rhythm for every card, whatever margins each control builder chose:
     * buttons are one height with one gap, a note under a button closes its group with a larger gap,
     * and the last item adds nothing to the card's own padding.
     */
    private fun normalizeSpacing(container: LinearLayout, isCard: Boolean = true) {
        if (container.orientation != LinearLayout.VERTICAL) return
        for (i in container.childCount - 1 downTo 0) {
            if (container.getChildAt(i).tag == SPACER) container.removeViewAt(i)
        }
        fun isNote(view: View?) = view is TextView && view !is Button && view.tag != SEGMENT_LABEL
        fun isToggleRow(view: View?) = view is LinearLayout && view.orientation == LinearLayout.HORIZONTAL &&
            (0 until view.childCount).any { view.getChildAt(it) is Switch }
        fun isControl(view: View?) = view is Button || isToggleRow(view)
        var previous: View? = null
        var last: View? = null
        var noteFollowsButton = false
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            val next = container.getChildAt(i + 1)
            val lp = child.layoutParams as? LinearLayout.LayoutParams ?: continue
            when {
                child is Button -> {
                    // The safe-area entry can wrap at large font sizes in the compact card.
                    lp.height = if (child.tag == R.string.settings_ecarx_cluster_safe_area)
                        ViewGroup.LayoutParams.WRAP_CONTENT else dp(CONTROL_HEIGHT_DP)
                    lp.topMargin = 0
                    lp.bottomMargin = dp(if (isNote(next)) NOTE_ATTACH_GAP_DP else CONTROL_GAP_DP)
                }
                // Toggle rows carried their own vertical padding, which doubled the gap after a button.
                isToggleRow(child) -> {
                    child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                    lp.topMargin = 0
                    lp.bottomMargin = dp(if (isNote(next)) NOTE_ATTACH_GAP_DP else CONTROL_GAP_DP)
                }
                child is TextView -> {
                    if (child.tag == SEGMENT_LABEL) {
                        child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                        lp.topMargin = if (i > 1) dp(NOTE_ATTACH_GAP_DP) else 0
                        lp.bottomMargin = dp(NOTE_ATTACH_GAP_DP)
                    } else {
                        if (!isNote(previous)) noteFollowsButton = isControl(previous)
                        child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                        lp.topMargin = 0
                        // Lines of one note stay together; the gap after the last line closes the group.
                        lp.bottomMargin = dp(when {
                            isNote(next) -> NOTE_LINE_GAP_DP
                            noteFollowsButton -> GROUP_GAP_DP
                            else -> CONTROL_GAP_DP
                        })
                    }
                }
                child is LinearLayout && child.orientation == LinearLayout.VERTICAL -> {
                    if (i > 0 || !isCard) {
                        normalizeSpacing(child, isCard = false)
                        lp.topMargin = 0; lp.bottomMargin = 0
                    }
                }
                // Any other row (an icon preview, a status line) gets the same gap; the card heading keeps its padding.
                i > 0 || !isCard -> { lp.topMargin = 0; lp.bottomMargin = dp(CONTROL_GAP_DP) }
            }
            child.layoutParams = lp
            if (child.visibility != View.GONE) last = child
            previous = child
        }
        // A nested group keeps its trailing gap so it does not touch the control after it.
        if (isCard && !(last is LinearLayout && last.orientation == LinearLayout.VERTICAL)) {
            (last?.layoutParams as? LinearLayout.LayoutParams)?.let { it.bottomMargin = 0; last.layoutParams = it }
        }
    }
    // Rounded, not truncated: below 160 dpi dp(1) became 0 and every border vanished.
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun startAppearanceUpdates() {
        appearanceUpdatesResumed = true
        appearanceObserverRemoval?.invoke()
        appearanceObserverRemoval = AppAppearanceRuntime.observeHost {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                checkForAppearanceChange()
            } else {
                handler.post { if (appearanceUpdatesResumed) checkForAppearanceChange() }
            }
        }
        handler.removeCallbacks(appearancePoll)
        handler.post(appearancePoll)
        applyPendingAppearanceRender()
    }

    private fun checkForAppearanceChange() {
        if (refreshAppearance()) {
            requestAppearanceRender()
        }
    }

    private fun requestAppearanceRender(focusAppearanceButton: Boolean = false) {
        appearanceRenderPending = true
        appearanceButtonFocusPending = appearanceButtonFocusPending || focusAppearanceButton
        if (!appearanceUpdatesResumed || shouldDeferAppearanceRender(
                windowKeyLearning = windowLearning != null,
                serviceKeyLearning = WheelKeyService.isLearning(),
            )
        ) return
        appearanceRenderPending = false
        val restoreAppearanceButton = appearanceButtonFocusPending
        appearanceButtonFocusPending = false
        render(
            appearanceOnly = true,
            preferredFocusTag = APPEARANCE_BUTTON_TAG.takeIf { restoreAppearanceButton },
        )
    }

    private fun applyPendingAppearanceRender() {
        if (!appearanceRenderPending) return
        handler.post {
            if (appearanceRenderPending && appearanceUpdatesResumed &&
                !shouldDeferAppearanceRender(
                    windowKeyLearning = windowLearning != null,
                    serviceKeyLearning = WheelKeyService.isLearning(),
                )
            ) {
                requestAppearanceRender()
            }
        }
    }

    private fun refreshAppearance(): Boolean {
        val resolved = resolveAppNightNow()
        if (resolved == appNight && palette === CoPlayPalette.of(resolved)) return false
        appNight = resolved
        palette = CoPlayPalette.of(resolved)
        return true
    }

    // The system draws the next launch's starting window before any app code runs. API 33 is the first
    // release that lets the app choose it; older head units keep the dark frame. Auto stays dark: the time
    // of the next launch is unknown, and a dark frame in daylight is safer than a bright frame at night.
    private fun rememberLaunchAppearance() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val light = AirPlayPersistence.loadAppAppearance(this) == AppAppearance.LIGHT
        splashScreen.setSplashScreenTheme(if (light) R.style.Theme_CoPlay_Light else R.style.Theme_CoPlay)
    }

    private fun applyWindowAppearance() {
        window.setBackgroundDrawable(ColorDrawable(palette.background))
        window.statusBarColor = palette.systemBar
        window.navigationBarColor = palette.systemBar
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = palette.systemBarIconsAreDark
            isAppearanceLightNavigationBars = palette.systemBarIconsAreDark
        }
        applyFullscreenMode()
    }

    private val BG get() = palette.background
    private val SURFACE get() = palette.surface
    private val BUTTON get() = palette.button
    private val BORDER get() = palette.outline
    private val ACCENT get() = palette.accent
    private val ON_ACCENT get() = palette.onAccent
    private val RAIL_SELECTED get() = palette.railSelected
    private val RAIL_SELECTED_BORDER get() = palette.railSelectedOutline
    private val TEXT get() = palette.primaryText
    private val MUTED get() = palette.secondaryText
    private val WARNING get() = palette.warning
    private val READY get() = palette.success
    private val RIPPLE get() = palette.ripple
    private val FOCUS_RING get() = palette.focusRing

    companion object {
        // Any app can start this exported activity, so an intent may only open pages that do nothing on their own.
        // "backup" is absent: it starts a network server and only a driver tap may open it.
        private val INTENT_PAGES = setOf("home", "settings", "connection", "setup", "wireless-recovery")

        private fun requestedPage(intent: Intent): String? = intent.getStringExtra("page")?.takeIf { it in INTENT_PAGES }

        internal fun isLauncherIntent(intent: Intent): Boolean =
            intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
                !intent.hasExtra("page")

        // Automatic launch timing lives in LaunchAutoConnectPolicy (no global fixed hotspot wait).
        private const val REPORT_VIEW_MAX_CHARS = 200_000
        private const val REPORT_HEAD_MAX_CHARS = 20_000
        private const val APPEARANCE_POLL_MILLIS = 2_000L
        private const val APPEARANCE_BUTTON_TAG = "app_appearance_button"
        private const val SETTINGS_SEARCH_BUTTON_TAG = "settings_search_button"
        private const val SETTINGS_HEADER_COMPACT_GAP_DP = 8
        private const val SETTINGS_HEADER_GAP_DP = 12
        private const val SETTINGS_SEARCH_RESULTS_GAP_DP = 6
        private const val SETTINGS_SEARCH_RESULTS_SHORT_HEIGHT_DP = 200
        private const val SETTINGS_SEARCH_RESULTS_HEIGHT_DP = 380
        private const val SEARCH_HIGHLIGHT_MILLIS = 900L
        private const val SPACER = "spacer"
        private const val SEGMENT_LABEL = "segment_label"
        private const val CONTROL_HEIGHT_DP = 60
        private const val CONTROL_GAP_DP = 12
        private const val GROUP_GAP_DP = 20
        private const val NOTE_LINE_GAP_DP = 4
        private const val NOTE_ATTACH_GAP_DP = 6
        private const val SETTINGS_BLOCK_GAP_DP = 16
        /** The inset a control uses for its text, so a note below it lines up instead of starting at 0. */
        private const val SETTINGS_CONTROL_INSET_DP = 16
        /** Gap under an explanatory note, so it never touches the next control. */
        private const val SETTINGS_NOTE_GAP_DP = 12
    }
}
