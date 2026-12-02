// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import run.jianyun.coplay.update.CoPlayUpdates
import run.jianyun.coplay.update.appBuildNumber
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import run.jianyun.coplay.airplay.EcarxSwKey
import run.jianyun.coplay.app.AppServices
import run.jianyun.coplay.backup.SettingsBackupEndpoint
import run.jianyun.coplay.backup.SettingsBackupServer
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.connection.ConnectionStateMachine
import run.jianyun.coplay.hud.EcarxSwKeyIntercept
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.navigation.AppCoordinator
import run.jianyun.coplay.navigation.Screen
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline
import run.jianyun.coplay.port.CarPlaySessionGateway
import run.jianyun.coplay.setup.SetupGuide
import run.jianyun.coplay.telecom.PhoneAudioRoute
import run.jianyun.coplay.ui.home.HomeVehicleController
import run.jianyun.coplay.ui.home.HomeViewState
import run.jianyun.coplay.update.UpdateAvailability

internal class CoPlayActivity : CoPlayViewBuilders(), AppAppearanceOwner {
    internal val handler = Handler(Looper.getMainLooper())
    internal val coordinator = AppCoordinator()
    internal var page: String
        get() = coordinator.pageId
        set(value) = coordinator.navigate(Screen.fromRoute(value, settingsCategory))
    internal var settingsCategory: SettingsCategory
        get() = coordinator.settingsCategory
        set(value) = coordinator.updateSettingsCategory(value)

    internal val appearanceState = AppearanceState()
    internal val sessionState = SessionViewState()
    internal val settingsState = SettingsViewState()
    internal val setupState = SetupState()
    internal val overlayState = OverlayState()
    internal val diagnosticsState = DiagnosticsViewState()
    internal var homeState = HomeViewState()
    internal var appNight = true
    override val currentAppNight get() = appNight
    override var palette = CoPlayPalette.DARK
    internal val homeVehicle = HomeVehicleController(
        this, { AppServices.settings }, { palette }, { appNight }, { appDialogContext() }, { appDialogBuilder() },
        canRender = { homeHostStarted && homeState.isVisible },
    )
    internal val updates = CoPlayUpdates(this) { aboutOnly ->
        if (!aboutOnly || coordinator.screen == Screen.Settings(SettingsCategory.ABOUT)) render()
    }
    internal val connectionMachine by lazy {
        ConnectionStateMachine(scheduler = object : ConnectionStateMachine.Scheduler {
            override fun postDelayed(delayMillis: Long, action: () -> Unit): Runnable =
                Runnable(action).also { handler.postDelayed(it, delayMillis) }

            override fun cancel(token: Any?) {
                if (token is Runnable) handler.removeCallbacks(token)
            }
        })
    }

    internal val hySiriKeys = HySiriKeys()
    internal var hySiriBackgroundExpanded = false
    internal var usbOptionsExpanded = false
    internal var audioTuningExpanded = false
    internal var settingsSectionFilter: Set<SettingsSection>? = null
    internal var clusterSafeAreaDialog: Dialog? = null
    internal var carButtonCard: LinearLayout? = null
    internal var setupError: String? = null

    internal var windowLearning: WindowKeyLearning? = null
    internal val windowLearningPresses = WheelKeyPresses()
    internal val endWindowLearning = Runnable { cancelKeyLearning() }
    internal var ecarxSwLearning: EcarxSwKey.Action? = null
    internal var ecarxSwLearningDone: ((Int) -> Unit)? = null
    internal var ecarxSwLearningCancelled: (() -> Unit)? = null
    internal var ecarxSwKeyHandle: EcarxSwKeyIntercept.Handle? = null
    internal val endEcarxSwLearning = Runnable { cancelEcarxSwLearning() }

    internal var pendingCarHotspotSetup = false
    internal var manualHotspotControls: ManualHotspotControls? = null
    internal var hotspotProbeControls: HotspotProbeControls? = null
    internal var hotspotProbeDialog: Dialog? = null
    internal var carHotspotConfigStatus: Int? = null
    internal var carHotspotConfigGeneration = 0L
    internal var hotspotDetailsExpanded = false
    internal var hotspotStartupResult: CarHotspotTethering.Result? = null
    internal var hotspotStartupPhase: CarHotspotSetup.Phase? = null
    internal var hotspotConnectSource: ConnectionDiagnostics.Source? = null
    internal var hotspotEntryChecked = false
    @Volatile internal var hotspotStartupRunning = false
    @Volatile internal var projectionRequested = false
    @Volatile internal var carHotspotConfigBusy = false
    @Volatile internal var startupHotspotCancelled = false
    internal var prepareHotspot: (() -> Boolean, (CarHotspotSetup.Phase) -> Unit) -> CarHotspotTethering.Result =
        { cancelled, progress ->
            CarHotspotSetup.prepare(applicationContext, cancelled, progress) { detail ->
                SettingsActionDiagnostics.record(applicationContext, SettingsActionDiagnostics.Action.MANUAL_HOTSPOT, detail)
            }
        }
    @Volatile internal var backupServer: SettingsBackupServer? = null
    @Volatile internal var backupEndpoint: SettingsBackupEndpoint? = null
    @Volatile internal var backupSummary: String? = null
    internal var backupOpenedFrom = SettingsCategory.ABOUT
    internal var pendingMfiIdentityFile: Uri? = null

    private var initialResume = true
    private var languageAtCreation = AppLocale.SYSTEM
    private var lastNetworkReady: Boolean? = null
    private var homeHostStarted = false
    private var subscribedSession: CarPlaySessionGateway? = null
    private val refreshHome = Runnable {
        subscribedSession?.let(homeState::refreshLiveCards)
    }
    private val sessionChanged: (Any) -> Unit = {
        handler.removeCallbacks(refreshHome)
        handler.post(refreshHome)
    }
    internal val appearancePoll: Runnable = object : Runnable {
        override fun run() {
            if (appearanceState.resumed) {
                checkForAppearanceChange()
                handler.postDelayed(this, 2_000L)
            }
        }
    }
    private val statusPoll: Runnable = object : Runnable {
        override fun run() {
            if (!appearanceState.resumed && CarPlayScreen.current()?.waitingForFirstFrame != true) {
                stopHomeUpdates()
                return
            }
            refreshStatus()
            val screen = coordinator.screen
            if ((screen == Screen.Home || screen == Screen.Connection || screen == Screen.Setup) && CarHotspotSettings.enabled(this@CoPlayActivity)) {
                val ready = CarHotspotSetup.networkReady(this@CoPlayActivity)
                if (ready != lastNetworkReady) {
                    lastNetworkReady = ready
                    render()
                }
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    internal val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        connect(sessionState.notificationTransport)
    }
    internal val bluetoothPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) choosePhone() else showPairingPermissionHelp()
    }
    internal val bluetoothAutoConnectPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            CoPlayPreferences.saveConnectOnPhoneBluetooth(this, false)
            render()
            showPairingPermissionHelp()
        } else if (CoPlayPreferences.phoneAddress(this) == null) {
            choosePhone()
        }
    }
    internal val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasPreciseLocation()) {
            applyLocationReporting(true)
        } else {
            render()
            permissionHelp(getString(R.string.location), getString(R.string.permission_precise_location_hint))
        }
    }
    internal val iconPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { cropIcon(it) }
    internal val iconDocumentPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { cropIcon(it) }
    private val iconCrop = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            refreshCarButton()
            carButtonSaved()
        }
    }
    internal val mfiIdentityDocumentPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { importMfiIdentity(it) }
    internal val mfiIdentityContentPicker = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { importMfiIdentity(it) }
    internal val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportDiagnostics(uri)
    }
    internal val reportStoragePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { exportDiagnostics() }

    private fun showPairingPermissionHelp() =
        permissionHelp(getString(R.string.nearby_devices), getString(R.string.permission_nearby_devices_pairing_hint))

    private fun cropIcon(uri: Uri?) {
        if (uri != null) iconCrop.launch(Intent(this, ImageCropActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    internal val usesSettingsLayout: Boolean get() = when (coordinator.screen) {
        is Screen.Settings, Screen.Backup, Screen.Connection, Screen.Setup -> true
        else -> false
    }
    internal val isCompactLayout get() = resources.configuration.run { screenWidthDp < 550 || screenHeightDp < 600 }
    internal val isExpandedSettingsLayout get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    internal data class FocusSnapshot(val tag: Any?, val contentDescription: String?, val label: String?)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    internal fun applyFullscreenMode(target: Window = window) {
        val bars = WindowInsetsControllerCompat(target, target.decorView)
        bars.isAppearanceLightStatusBars = palette.systemBarIconsAreDark
        bars.isAppearanceLightNavigationBars = palette.systemBarIconsAreDark
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val status = WindowInsetsCompat.Type.statusBars()
        val navigation = WindowInsetsCompat.Type.navigationBars()
        if (!isInMultiWindowMode && AirPlayPersistence.loadHideTopBar(this)) bars.hide(status) else bars.show(status)
        if (!isInMultiWindowMode && AirPlayPersistence.loadHideBottomBar(this)) bars.hide(navigation) else bars.show(navigation)
        ViewCompat.requestApplyInsets(target.decorView)
    }

    internal fun openOverlayPermission() {
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", packageName, null)))
        }.onFailure { Toast.makeText(this, R.string.center_map_no_permission_screen, Toast.LENGTH_LONG).show() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = handleKeyEvent(event) { super.dispatchKeyEvent(it) }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance()
        render()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        applyFullscreenMode()
        render()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullscreenMode()
            if (AppLocale.enforce(this)) render()
        }
    }

    private fun requestedPage(launch: Intent): String? =
        launch.getStringExtra("page")?.takeIf { it in Screen.intentIds }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            AirPlayPersistence.saveAutoStartOnBoot(this, AirPlayPersistence.loadAutoStartOnBoot(this))
        }.onFailure { Log.w("CoPlayStartup", "Could not synchronize boot settings", it) }
        CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.LAUNCHER_CREATE, AirPlayPersistence.loadWirelessHotspotMode(this))
        if (savedInstanceState == null && isLauncherIntent(intent) && CarPlayBackgroundSession.hasSession()) {
            openProjection()
            finish()
            return
        }

        scheduleBackgroundUpdateChecks()
        updates.availableUpdate = UpdateAvailability.available(this, appBuildNumber())
        AppLocale.enforce(this)
        refreshAppearance()
        rememberLaunchAppearance()
        languageAtCreation = AppLocale.preference(this)
        PhoneAudioRoute.attach(applicationContext)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        applyWindowAppearance()
        setupError = authenticationSetupError(AirPlayPersistence.loadMfiTarget(this))
        val app = applicationContext
        CarBluetoothProfileGuard.recoverIfStale(app)
        Thread({ NavigationOutputs.onAppOpened(app) }, "coplay-navigation-open").start()

        val savedPage = savedInstanceState?.getString("page")
        val savedCategory = savedInstanceState?.getString("settings_category")
        coordinator.restoreFrom(savedPage, SettingsCategory.entries.firstOrNull { it.name == savedCategory })
        if (savedInstanceState != null) {
            pendingCarHotspotSetup = savedInstanceState.getBoolean("pending_car_hotspot")
            val origin = savedInstanceState.getString("connection_settings_return_category")
            setupState.connectionSettingsReturnCategory = SettingsCategory.entries.firstOrNull { it.name == origin }
            setupState.setupStep = savedInstanceState.getInt("setup_step", SetupGuide.STEP_CONNECTION)
            setupState.setupFromSettings = savedInstanceState.getBoolean("setup_from_settings")
        }
        if (savedPage == null) {
            val route = requestedPage(intent)
            if (route != null) {
                coordinator.screenForIntent(route)
            } else {
                val hasPhone = CoPlayPreferences.phoneAddress(this) != null
                coordinator.navigate(when {
                    setupError != null -> Screen.Home
                    SetupGuide.shouldOpenOnLaunch(SetupGuide.seen(this), hasPhone) -> Screen.Setup
                    !CarPlayBackgroundSession.hasSession() && CoPlayPreferences.autoConnect(this) &&
                        (!CoPlayPreferences.autoConnectWireless(this) || hasPhone) -> Screen.CarPlayStarting
                    else -> Screen.Home
                })
            }
        }
        render()
        handleWirelessRecovery()
        consumeBluetoothLaunch(intent)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (coordinator.screen == Screen.Home) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                } else {
                    navigateBack()
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        setupState.connectionSettingsReturnCategory = null
        if (isLauncherIntent(intent) && CarPlayBackgroundSession.hasSession()) {
            coordinator.toHome()
            render()
            openProjection()
            return
        }
        coordinator.screenForIntent(requestedPage(intent))
        render()
        handleWirelessRecovery()
        consumeBluetoothLaunch(intent)
    }

    private var launchDispatch: Runnable? = null

    private fun consumeBluetoothLaunch(launch: Intent) {
        val key = PhoneBluetoothReceiver.EXTRA_AUTO_CONNECT
        val token = launch.getStringExtra(key)
        launch.removeExtra(key)
        if (token != PhoneBluetoothReceiver.launchToken) return
        val source = ConnectionDiagnostics.Source.PHONE_ACL
        val outcome = when {
            !CoPlayPreferences.connectOnPhoneBluetooth(this) -> ConnectionDiagnostics.Event.OPT_OUT
            CoPlayPreferences.phoneAddress(this) == null -> ConnectionDiagnostics.Event.NO_SELECTION
            setupError != null -> ConnectionDiagnostics.Event.SETUP_BLOCKED
            CarPlayBackgroundSession.hasSession() || CarPlayScreen.current() != null -> ConnectionDiagnostics.Event.OWNER_PRESENT
            else -> ConnectionDiagnostics.Event.INTENT_ACCEPTED
        }
        ConnectionDiagnostics.record(this, source, outcome)
        if (outcome == ConnectionDiagnostics.Event.INTENT_ACCEPTED) {
            launchDispatch?.let(handler::removeCallbacks)
            launchDispatch = null
            if (initialResume) {
                initialResume = false
                startCarHotspotOnLaunch()
            }
            handler.post { connectWithSource(true, source) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", if (coordinator.screen == Screen.CarPlayStarting) Screen.Home.id else page)
        outState.putString("settings_category", settingsCategory.name)
        outState.putString("connection_settings_return_category", setupState.connectionSettingsReturnCategory?.name)
        outState.putBoolean("pending_car_hotspot", pendingCarHotspotSetup)
        outState.putInt("setup_step", setupState.setupStep)
        outState.putBoolean("setup_from_settings", setupState.setupFromSettings)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        AppLocale.enforce(this)
        CenterMapOverlay.onCoPlayScreenShown()
        LauncherBubble.attach(applicationContext)
        LauncherBubble.onAppScreenShown()
        homeHostStarted = true
        homeVehicle.setHostStarted(true)
        syncHomeSessionSubscription()
    }

    override fun onResume() {
        super.onResume()
        homeHostStarted = true
        homeVehicle.setHostStarted(true)
        syncHomeSessionSubscription()
        val mode = AirPlayPersistence.loadWirelessHotspotMode(this)
        CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.LAUNCHER_RESUME, mode)
        WheelKeyService.restoreIfNeeded(this)
        applyFullscreenMode()
        if (AppLocale.enforce(this)) render()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && languageAtCreation != AppLocale.preference(this)) {
            recreate()
            return
        }
        handler.removeCallbacks(statusPoll)
        handler.post(statusPoll)
        if (hotspotStartupResult == CarHotspotTethering.Result.PERMISSION_REQUIRED && CarHotspotTethering.permitted(this)) {
            hotspotStartupResult = null
            startupHotspotCancelled = false
            startCarHotspotOnLaunch()
        }
        updates.availableUpdate = UpdateAvailability.available(this, appBuildNumber())
        if (!initialResume) {
            when (coordinator.screen) {
                Screen.Home, is Screen.Settings, Screen.Connection, Screen.Setup -> render()
                else -> Unit
            }
        }
        startAppearanceUpdates()
        if (!initialResume) return
        initialResume = false
        startCarHotspotOnLaunch()
        if (setupError != null || CarPlayBackgroundSession.hasSession() || !CoPlayPreferences.autoConnect(this) ||
            requestedPage(intent) != null || coordinator.screen == Screen.Setup
        ) return

        val wireless = CoPlayPreferences.autoConnectWireless(this)
        if (coordinator.screen == Screen.Home && (!wireless || CoPlayPreferences.phoneAddress(this) != null)) {
            coordinator.navigate(Screen.CarPlayStarting)
            render()
        }
        val plan = LaunchAutoConnectPolicy.plan(wireless, mode, autoHotspotWanted())
        val started = SystemClock.elapsedRealtime()
        val dispatch = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed || CarPlayBackgroundSession.hasSession()) return
                if (plan == LaunchAutoConnectPolicy.Plan.WAIT_FOR_CAR_HOTSPOT) {
                    val enabled = runCatching { CarHotspotStatus.isEnabled(this@CoPlayActivity) }.getOrNull()
                    val wait = LaunchAutoConnectPolicy.carHotspotDelayMillis(enabled, SystemClock.elapsedRealtime() - started)
                    if (wait > 0) {
                        handler.postDelayed(this, wait)
                        return
                    }
                }
                launchDispatch = null
                CarPlayStartupTimeline.record(this@CoPlayActivity, CarPlayStartupTimeline.Stage.AUTO_CONNECT_DISPATCH, mode)
                connectWithSource(wireless, ConnectionDiagnostics.Source.APP_LAUNCH)
            }
        }
        launchDispatch = dispatch
        if (plan == LaunchAutoConnectPolicy.Plan.LEGACY_DELAY) {
            handler.postDelayed(dispatch, LaunchAutoConnectPolicy.LEGACY_DELAY_MILLIS)
        } else {
            dispatch.run()
        }
    }

    private fun stopAppearanceUpdates() {
        appearanceState.resumed = false
        appearanceState.appearanceObserverRemoval?.invoke()
        appearanceState.appearanceObserverRemoval = null
        handler.removeCallbacks(appearancePoll)
    }

    internal fun syncHomeSessionSubscription() {
        val session = if (homeHostStarted && homeState.isVisible) AppServices.carPlaySession else null
        if (subscribedSession === session) return
        subscribedSession?.let {
            it.removeGlanceListener(sessionChanged)
            it.removeLaneListener(sessionChanged)
            it.removeMediaListener(sessionChanged)
        }
        subscribedSession = session
        handler.removeCallbacks(refreshHome)
        if (session == null) return
        session.addGlanceListener(sessionChanged)
        session.addLaneListener(sessionChanged)
        session.addMediaListener(sessionChanged)
        refreshHome.run()
        homeVehicle.refresh()
    }

    private fun stopHomeUpdates() {
        homeHostStarted = false
        syncHomeSessionSubscription()
        homeVehicle.setHostStarted(false)
        homeVehicle.dismissPicker()
    }

    override fun onPause() {
        stopAppearanceUpdates()
        cancelKeyLearning()
        if (!projectionRequested && CarPlayScreen.current()?.waitingForFirstFrame != true) {
            handler.removeCallbacks(statusPoll)
            stopHomeUpdates()
        }
        super.onPause()
    }

    override fun onStop() {
        handler.removeCallbacks(statusPoll)
        stopHomeUpdates()
        cancelUsbPermissionSetup()
        clusterSafeAreaDialog?.dismiss()
        clusterSafeAreaDialog = null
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

    override fun onDestroy() {
        connectionMachine.cleanup()
        stopHomeUpdates()
        launchDispatch?.let(handler::removeCallbacks)
        launchDispatch = null
        invalidateCarHotspotConfig()
        settingsState.settingsSearchPopup?.dismiss()
        stopAppearanceUpdates()
        manualHotspotControls?.close()
        hotspotProbeDialog?.dismiss()
        hotspotProbeControls?.close()
        cancelUsbPermissionSetup()
        cancelKeyLearning()
        cancelEcarxSwLearning()
        stopBackupServer()
        super.onDestroy()
    }

    internal companion object {
        fun isLauncherIntent(intent: Intent): Boolean = intent.action == Intent.ACTION_MAIN &&
            intent.hasCategory(Intent.CATEGORY_LAUNCHER) && !intent.hasExtra("page")

        const val APPEARANCE_BUTTON_TAG = "app_appearance_button"
        const val SETTINGS_SEARCH_BUTTON_TAG = "settings_search_button"
        const val SETTINGS_HEADER_COMPACT_GAP_DP = 8
        const val SETTINGS_HEADER_GAP_DP = 12
        const val SETTINGS_SEARCH_RESULTS_GAP_DP = 6
        const val SETTINGS_SEARCH_RESULTS_SHORT_HEIGHT_DP = 200
        const val SETTINGS_SEARCH_RESULTS_HEIGHT_DP = 380
        const val SEARCH_HIGHLIGHT_MILLIS = 900L
        const val SPACER = "spacer"
        const val SEGMENT_LABEL = "segment_label"
        const val CONTROL_HEIGHT_DP = 60
        const val CONTROL_GAP_DP = 12
        const val GROUP_GAP_DP = 20
        const val NOTE_LINE_GAP_DP = 4
        const val NOTE_ATTACH_GAP_DP = 6
        const val SETTINGS_BLOCK_GAP_DP = 16
        const val SETTINGS_CONTROL_INSET_DP = 16
    }
}
