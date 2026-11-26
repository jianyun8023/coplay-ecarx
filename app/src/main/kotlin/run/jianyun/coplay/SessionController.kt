// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.core.content.edit
import run.jianyun.coplay.ConnectionDiagnostics.Event as ConnectionTraceEvent
import run.jianyun.coplay.ConnectionDiagnostics.Source as ConnectionTraceSource
import run.jianyun.coplay.app.AppServices
import run.jianyun.coplay.compat.closeCompat
import run.jianyun.coplay.connection.ConnectionPhase
import run.jianyun.coplay.connection.FailureReason
import run.jianyun.coplay.network.ManualHotspotControl
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline
import run.jianyun.coplay.network.WirelessHotspotMode
import run.jianyun.coplay.storage.PreferenceFiles
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.home.setImageResourceIfChanged
import run.jianyun.coplay.ui.home.setTextIfChanged

internal fun CoPlayActivity.hasPreciseLocation(): Boolean =
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun CoPlayActivity.reconnectIfRunning() {
    if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
}

internal fun CoPlayActivity.markReconnectNeeded() {
    CarPlayBackgroundSession.snapshot()?.controller?.let(PendingReconnect::mark)
    refreshReconnectBar()
}

internal fun CoPlayActivity.refreshReconnectBar() {
    settingsState.reconnectBar?.visibility =
        if (PendingReconnect.isPending(CarPlayBackgroundSession.snapshot()?.controller)) View.VISIBLE else View.GONE
}

internal fun CoPlayActivity.reconnectBar(): View {
    val bar = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(10), dp(12), dp(10))
        background = CoPlaySurfaceViews.surfaceDrawable(context, palette.warningSoft, WARNING, 12)
        addView(label(getString(R.string.settings_reconnect_pending), 15, TEXT, bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(button(getString(R.string.settings_reconnect_now), true, ::reconnectIfRunning).apply {
            textSize = 15f
            setPadding(dp(18), 0, dp(18), 0)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(46)).apply { marginStart = dp(12) })
    }
    settingsState.reconnectBar = bar
    refreshReconnectBar()
    return bar
}

internal fun CoPlayActivity.onLocationReportingChanged(enabled: Boolean) {
    if (enabled && !hasPreciseLocation()) {
        render()
        locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    } else {
        applyLocationReporting(enabled)
    }
}

internal fun CoPlayActivity.applyLocationReporting(enabled: Boolean) {
    if (enabled == AirPlayPersistence.loadLocationReportingEnabled(this)) return
    AirPlayPersistence.saveLocationReportingEnabled(this, enabled)
    render()
    if (CarPlayBackgroundSession.hasSession()) reconnectIfRunning() else toast(getString(R.string.saved_for_your_next_connection))
}

internal fun CoPlayActivity.applyWirelessLink(mode: WirelessHotspotMode) {
    invalidateCarHotspotConfig()
    startupHotspotCancelled = true
    AirPlayPersistence.saveWirelessHotspotMode(this, mode)
    render()
    toast(getString(R.string.saved_for_your_next_connection))
}

internal fun CoPlayActivity.manualHotspotBusy(): Boolean =
    carHotspotConfigBusy || hotspotProbeControls?.isBusy == true || manualHotspotControls?.isBusy == true ||
        ManualHotspotControl.isBusy()

internal fun CoPlayActivity.connect(wireless: Boolean) =
    connectWithSource(wireless, ConnectionTraceSource.UI_OR_CONTINUATION)

internal fun CoPlayActivity.connectWithSource(wireless: Boolean, source: ConnectionTraceSource) {
    if (wireless && !CarPlayBackgroundSession.hasSession() && autoHotspotWanted()) {
        connectionMachine.begin()
        startCarHotspotOnLaunch(source)
    } else {
        connectPreparedWithSource(wireless, source)
    }
}

internal fun CoPlayActivity.leaveCarPlayStartingPage() {
    if (page == "carplay-starting") {
        page = "home"
        render()
    }
}

internal fun CoPlayActivity.connectPreparedWithSource(wireless: Boolean, source: ConnectionTraceSource) {
    fun record(event: ConnectionTraceEvent) = ConnectionDiagnostics.record(this, source, event)
    if (manualHotspotBusy()) {
        leaveCarPlayStartingPage()
        toast(getString(R.string.settings_manual_hotspot_working))
        return
    }
    record(ConnectionTraceEvent.CONNECT_ENTERED)
    connectionMachine.begin()
    startupHotspotCancelled = true
    if (wireless && pendingCarHotspotSetup) {
        record(ConnectionTraceEvent.HOTSPOT_SETUP_REQUIRED)
        toast(getString(R.string.save_your_hotspot_details_in_connection_setup_first))
        page = "connection"
        hotspotEntryChecked = true
        render()
        return
    }
    setupError?.let { message ->
        connectionMachine.fail(FailureReason.SETUP_ERROR)
        leaveCarPlayStartingPage()
        record(ConnectionTraceEvent.SETUP_BLOCKED)
        toast(message)
        return
    }
    if (wireless) {
        if (AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            hotspotError(storedSsid(), storedPassword()) != null) {
            record(ConnectionTraceEvent.HOTSPOT_SETUP_REQUIRED)
            pendingCarHotspotSetup = true
            page = "connection"
            hotspotEntryChecked = true
            render()
            toast(getString(R.string.save_the_name_and_password_from_the_car_s_hotspot_settings))
            return
        }
        if (carHotspotOff()) {
            leaveCarPlayStartingPage()
            record(ConnectionTraceEvent.HOTSPOT_OFF)
            carHotspotOffDialog()
            return
        }
        if (CoPlayPreferences.phoneAddress(this) == null) {
            leaveCarPlayStartingPage()
            record(ConnectionTraceEvent.PHONE_SELECTION_REQUIRED)
            sessionState.pendingWireless = true
            choosePhone()
            return
        }
    }
    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
        val prefs = getSharedPreferences(PreferenceFiles.SETTINGS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("notification_asked", false)) {
            prefs.edit { putBoolean("notification_asked", true) }
            sessionState.notificationTransport = wireless
            record(ConnectionTraceEvent.NOTIFICATION_PERMISSION)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
    }
    fun project() {
        record(ConnectionTraceEvent.PROJECTION_REQUESTED)
        if (wireless) CarPlayStartupTimeline.record(this, CarPlayStartupTimeline.Stage.PROJECTION_REQUEST,
            AirPlayPersistence.loadWirelessHotspotMode(this))
        AirPlayPersistence.saveWirelessEnabled(this, wireless)
        openProjection()
    }
    if (CarPlayBackgroundSession.hasSession()) CarPlayBackgroundSession.stop { runOnUiThread { project() } }
    else project()
}

internal fun CoPlayActivity.openProjection() {
    if (manualHotspotBusy()) {
        leaveCarPlayStartingPage()
        toast(getString(R.string.settings_manual_hotspot_working))
        return
    }
    val wasStarting = page == "carplay-starting"
    if (wasStarting) {
        page = "home"
        render()
    }
    projectionRequested = true
    if (OwnScreenStart.start(this, CarPlayScreen.intent(this, waitForFirstFrame = true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))) {
        connectionMachine.waiting()
        refreshStatus()
    } else {
        projectionRequested = false
        if (wasStarting) render()
    }
}

@SuppressLint("MissingPermission")
internal fun CoPlayActivity.choosePhone() {
    if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
        bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        return
    }
    val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: BluetoothAdapter.getDefaultAdapter()
    val dialog = appDialogBuilder()
    if (adapter == null) {
        sessionState.pendingWireless = false
        dialog.setTitle(R.string.wireless_carplay_2).setMessage(R.string.bluetooth_cannot_open_connections)
            .setPositiveButton(R.string.got_it, null).show()
        return
    }
    if (!adapter.isEnabled) {
        val instructions = getString(R.string.enable_the_car_s_bluetooth_and_pair_your_iphone_first)
        val message = if (sessionState.bluetoothSettingsVisited)
            instructions + "\n\n" + getString(R.string.bluetooth_will_not_stay_on_hint) else instructions
        dialog.setTitle(R.string.turn_on_bluetooth).setMessage(message).setPositiveButton(R.string.open_bluetooth) { _, _ ->
            sessionState.bluetoothSettingsVisited = true
            openBluetoothSettings()
        }.setNegativeButton(R.string.later, null).show()
        return
    }
    val devices = runCatching { adapter.bondedDevices.sortedBy { it.name.orEmpty() } }.getOrDefault(emptyList())
    val nameCounts = devices.groupingBy { it.name }.eachCount()
    val labels = devices.map { device ->
        val name = device.name ?: getString(R.string.paired_device)
        if (nameCounts[device.name] == 1) name else name + VALUE_SEPARATOR + device.address.takeLast(5)
    }
    showDevicePicker(labels, devices.indexOfFirst { it.address == CoPlayPreferences.phoneAddress(this) },
        connecting = sessionState.pendingWireless,
        onPair = ::openBluetoothSettings,
        onCancel = { sessionState.pendingWireless = false },
    ) { index ->
        val device = devices[index]
        CoPlayPreferences.savePhone(this, device.address, device.name ?: "iPhone")
        val continueWireless = sessionState.pendingWireless
        sessionState.pendingWireless = false
        render()
        if (continueWireless) connect(true)
    }
}

internal fun CoPlayActivity.wirelessHelp() {
    appDialogBuilder().setTitle(R.string.wireless_connection_help)
        .setMessage(R.string.pair_your_iphone_with_the_car_s_bluetooth_keep_wi_fi_on_an)
        .setPositiveButton(R.string.got_it, null)
        .setNeutralButton(R.string.reset_carplay_wi_fi) { _, _ -> confirmWirelessReset() }.show()
}

internal fun CoPlayActivity.handleWirelessRecovery() {
    if (page != "wireless-recovery") return
    page = "home"
    render()
    confirmWirelessReset()
}

internal fun CoPlayActivity.confirmWirelessReset() {
    appDialogBuilder().setTitle(R.string.reset_carplay_wi_fi_2)
        .setMessage(R.string.this_ends_the_existing_wi_fi_direct_connection_including_o)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.reset_and_connect) { _, _ ->
            CarPlayBackgroundSession.stop { runOnUiThread { resetWirelessGroup() } }
        }.show()
}

@SuppressLint("MissingPermission")
internal fun CoPlayActivity.resetWirelessGroup() {
    val manager = getSystemService(WifiP2pManager::class.java)
    if (manager == null) {
        toast(getString(R.string.this_head_unit_does_not_support_wi_fi_direct))
        return
    }
    val channel = manager.initialize(this, mainLooper, null)
    val removal = object : WifiP2pManager.ActionListener {
        override fun onFailure(reason: Int) {
            channel.closeCompat()
            toast(getString(R.string.could_not_reset_wi_fi_direct_close_the_other_projection_ap))
        }

        override fun onSuccess() {
            val deadline = SystemClock.elapsedRealtime() + 4000L
            fun checkGroup() {
                manager.requestGroupInfo(channel) { group ->
                    when {
                        group == null -> {
                            channel.closeCompat()
                            if (!isFinishing && !isDestroyed) connect(true)
                        }
                        SystemClock.elapsedRealtime() < deadline -> handler.postDelayed({ checkGroup() }, 200L)
                        else -> {
                            channel.closeCompat()
                            toast(getString(R.string.wi_fi_direct_is_still_busy_close_the_other_projection_app))
                        }
                    }
                }
            }
            checkGroup()
        }
    }
    try {
        manager.requestGroupInfo(channel) { group ->
            if (group == null) {
                channel.closeCompat()
                connect(true)
            } else manager.removeGroup(channel, removal)
        }
    } catch (_: SecurityException) {
        channel.closeCompat()
        permissionHelp(getString(R.string.wireless_permissions), getString(R.string.allow_nearby_devices_and_on_older_android_versions_locatio))
    }
}

internal fun CoPlayActivity.refreshStatus() {
    val running = CarPlayBackgroundSession.hasSession()
    val pendingHost = CarPlayScreen.current()?.takeIf { it.waitingForFirstFrame }
    val active = CarPlayBackgroundSession.active && pendingHost == null
    val phase = connectionMachine.phase
    val preparing = phase == ConnectionPhase.Preparing
    val connecting = running || phase == ConnectionPhase.Waiting

    renderHomeTransport()
    pendingHost?.pendingConnectionStage?.let { stage ->
        homeState.homeConnectionHint?.apply {
            setTextIfChanged(stage.toString())
            visibility = View.VISIBLE
        }
    }
    homeState.homeConnectedHint?.visibility = if (active) View.VISIBLE else View.GONE
    val phone = CoPlayPreferences.phoneAddress(this)?.let { CoPlayPreferences.phoneName(this) }
    val deviceName = phone ?: getString(R.string.home_device_unselected)
    homeState.homeDeviceValue?.setTextIfChanged(deviceName)
    homeState.homeDeviceSummary?.setTextIfChanged(deviceName)
    val connectionBrand = if (palette.systemBarIconsAreDark) R.drawable.art_home_connection_brand else R.drawable.art_home_connection_brand_matte
    val failureColor = if (palette.systemBarIconsAreDark) WARNING else palette.danger
    val (caption, icon, color) = when {
        setupError != null -> Triple(R.string.home_badge_attention, R.drawable.art_home_connection_mfi_required, failureColor)
        active -> Triple(R.string.home_badge_connected, connectionBrand, READY)
        phase is ConnectionPhase.Failed -> Triple(R.string.home_badge_attention, connectionBrand, failureColor)
        preparing -> Triple(R.string.home_badge_preparing, R.drawable.art_home_connection_connecting, ACCENT)
        connecting -> Triple(R.string.home_badge_connecting, R.drawable.art_home_connection_connecting, ACCENT)
        else -> Triple(R.string.home_badge_ready, R.drawable.art_home_connection_waiting, ACCENT)
    }
    homeState.homeStatusIcon?.setImageResourceIfChanged(icon)
    (homeState.homeStatusDot?.background as? GradientDrawable)?.let {
        if (it.color?.defaultColor != color) it.setColor(color)
    }
    homeState.homeStatusBadgeText?.apply {
        setTextIfChanged(getString(caption))
        setTextColor(if (active && !palette.systemBarIconsAreDark) palette.primaryText else color)
    }
    val railColor = when {
        active -> READY
        running -> ACCENT
        else -> MUTED
    }
    (settingsState.railStatusDot?.background as? GradientDrawable)?.setColor(railColor)
    settingsState.railStatusText?.apply {
        setText(when {
            active -> R.string.open_carplay
            preparing -> R.string.settings_rail_status_preparing
            connecting -> R.string.settings_rail_status_connecting
            else -> R.string.settings_rail_status_standby
        })
        setTextColor(railColor)
    }
    settingsState.railStatusSubText?.apply {
        visibility = if (active) View.VISIBLE else View.GONE
        text = if (active) phone?.takeIf { it.isNotBlank() } ?: getString(R.string.settings_rail_status_connected) else ""
    }
    settingsState.railStatusChevron?.visibility = if (running) View.VISIBLE else View.GONE
    settingsState.railFooterCard?.apply {
        isClickable = running
        isFocusable = running
        background = if (running) CoPlaySurfaceViews.automotiveRipple(context, palette,
            if (active) palette.successSoft else palette.accentSoft, if (active) READY else ACCENT, 12)
            else null
    }
    homeState.homeLastProblem?.apply {
        val problem = if (active) null else LastConnectionProblem.homeLine(this@refreshStatus)
        visibility = if (problem != null) View.VISIBLE else View.GONE
        homeState.homeLastProblemContainer?.visibility = visibility
        if (problem != null) setTextIfChanged(problem)
    }
    syncHomeBannersVisibility()
    if (sessionState.lastRunning != running) {
        sessionState.disconnectButton?.apply {
            visibility = if (running) View.VISIBLE else View.GONE
            isEnabled = true
        }
        sessionState.lastRunning = running
    }
    sessionState.connectButton?.apply {
        setTextIfChanged(getString(when {
            pendingHost?.canRetryPendingConnection == true -> R.string.retry_carplay_connection
            pendingHost != null -> R.string.getting_carplay_ready
            running -> R.string.open_carplay
            else -> R.string.connect_phone
        }))
        isEnabled = setupError == null && (pendingHost == null || pendingHost.canRetryPendingConnection)
    }
    homeState.refreshLiveCards(AppServices.carPlaySession)
    homeVehicle.refresh()
    refreshReconnectBar()
    refreshReadiness()
}
