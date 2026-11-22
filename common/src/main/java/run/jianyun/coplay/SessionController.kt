package run.jianyun.coplay

import run.jianyun.coplay.connection.FailureReason
import run.jianyun.coplay.connection.ConnectionPhase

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
import run.jianyun.coplay.host.databinding.HomeCarplayHeroCardBinding
import run.jianyun.coplay.host.databinding.HomeCockpitScreenBinding
import run.jianyun.coplay.host.databinding.HomeCockpitScreenCompactBinding
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.ui.components.CockpitAmbientGlowView
import run.jianyun.coplay.ui.components.CockpitHeroMedallionView
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.home.HomeMusicCard
import run.jianyun.coplay.ui.home.HomeNavigationCard
import run.jianyun.coplay.ui.home.HomeVehicleBasicsCard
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

    internal fun CoPlayActivity.reconnectForVehicleSetting() {
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    internal fun CoPlayActivity.hasPreciseLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    // The cluster screen is described at connection time, so a running session reconnects over
    // its current link. The position choices need no call: getString(R.string.apply_and_reconnect) already does it.
    internal fun CoPlayActivity.reconnectIfRunning() {
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    // Saved without dropping CarPlay; the reconnect bar lets the driver choose when.
    internal fun CoPlayActivity.markReconnectNeeded() {
        CarPlayBackgroundSession.snapshot()?.controller?.let(PendingReconnect::mark)
        refreshReconnectBar()
    }

    internal fun CoPlayActivity.refreshReconnectBar() {
        settingsState.reconnectBar?.visibility =
            if (PendingReconnect.isPending(CarPlayBackgroundSession.snapshot()?.controller)) View.VISIBLE else View.GONE
    }

    internal fun CoPlayActivity.reconnectBar(): View = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = CoPlaySurfaceViews.surfaceDrawable(this@reconnectBar, palette.warningSoft, WARNING, 12)
        setPadding(dp(18), dp(10), dp(12), dp(10))
        addView(label(getString(R.string.settings_reconnect_pending), 15, TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
        addView(button(getString(R.string.settings_reconnect_now), true) {
            // No clear(): if connect() stops early (hotspot off, a permission prompt), the change is still pending.
            reconnectIfRunning()
        }.apply { textSize = 15f; setPadding(dp(18), 0, dp(18), 0) }, LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(12) })
        settingsState.reconnectBar = this
        refreshReconnectBar()
    }

    internal fun CoPlayActivity.onLocationReportingChanged(enabled: Boolean) {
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

    internal fun CoPlayActivity.applyLocationReporting(enabled: Boolean) {
        if (AirPlayPersistence.loadLocationReportingEnabled(this) == enabled) return
        AirPlayPersistence.saveLocationReportingEnabled(this, enabled)
        render()
        // Location support is advertised during iAP2 identification, so both enabling and
        // disabling it require a new session. The host also refreshes its location service type.
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
        else toast(getString(R.string.saved_for_your_next_connection))
    }

    internal fun CoPlayActivity.applyWirelessLink(mode: WirelessHotspotMode) {
        invalidateCarHotspotConfig()
        startupHotspotCancelled = true
        AirPlayPersistence.saveWirelessHotspotMode(this, mode)
        render()
        toast(getString(R.string.saved_for_your_next_connection))
    }


    internal fun CoPlayActivity.manualHotspotBusy(): Boolean = carHotspotConfigBusy || hotspotProbeControls?.isBusy == true || manualHotspotControls?.isBusy == true ||
        run.jianyun.coplay.network.ManualHotspotControl.isBusy()

    internal fun CoPlayActivity.connect(wireless: Boolean) = connectWithSource(wireless, ConnectionTraceSource.UI_OR_CONTINUATION)

    internal fun CoPlayActivity.connectWithSource(wireless: Boolean, source: ConnectionTraceSource) {
        if (wireless && !CarPlayBackgroundSession.hasSession() && autoHotspotWanted()) {
            connectionMachine.begin() // hotspot bring-up = 准备中
            startCarHotspotOnLaunch(source)
            return
        }
        connectPreparedWithSource(wireless, source)
    }

    internal fun CoPlayActivity.leaveCarPlayStartingPage() {
        if (page != "carplay-starting") return
        page = "home"
        render()
    }

    internal fun CoPlayActivity.connectPreparedWithSource(wireless: Boolean, source: ConnectionTraceSource) {
        if (manualHotspotBusy()) { leaveCarPlayStartingPage(); toast(getString(R.string.settings_manual_hotspot_working)); return }
        ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.CONNECT_ENTERED)
        connectionMachine.begin()
        startupHotspotCancelled = true
        if (wireless && pendingCarHotspotSetup) { ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.HOTSPOT_SETUP_REQUIRED); toast(getString(R.string.save_your_hotspot_details_in_connection_setup_first)); page = "connection"; hotspotEntryChecked = true; render(); return }
        if (setupError != null) { connectionMachine.fail(FailureReason.SETUP_ERROR); leaveCarPlayStartingPage(); ConnectionDiagnostics.record(this, source, ConnectionTraceEvent.SETUP_BLOCKED); toast(setupError!!); return }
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
            sessionState.pendingWireless = true; choosePhone(); return
        }
        val preferences = getSharedPreferences(PreferenceFiles.SETTINGS, Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !preferences.getBoolean("notification_asked", false)) {
            preferences.edit().putBoolean("notification_asked", true).apply()
            sessionState.notificationTransport = wireless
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
    internal fun CoPlayActivity.openProjection() {
        if (manualHotspotBusy()) { leaveCarPlayStartingPage(); toast(getString(R.string.settings_manual_hotspot_working)); return }
        val startingCarPlay = page == "carplay-starting"
        if (startingCarPlay) page = "home"
        projectionRequested = true
        if (!OwnScreenStart.start(this, CarPlayScreen.intent(this).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))) {
            projectionRequested = false
            if (startingCarPlay) render()
        } else {
            connectionMachine.waiting()
        }
    }
    internal fun CoPlayActivity.choosePhone() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT); return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            // Android here has no Bluetooth for apps at all, so there is no switch to send the driver to.
            sessionState.pendingWireless = false
            appDialogBuilder().setTitle(getString(R.string.wireless_carplay_2))
                .setMessage(getString(R.string.bluetooth_cannot_open_connections))
                .setPositiveButton(getString(R.string.got_it), null).show(); return
        }
        if (!adapter.isEnabled) {
            // Back from Bluetooth settings and still off: on some head units the switch will not stay on.
            val message = getString(R.string.enable_the_car_s_bluetooth_and_pair_your_iphone_first) +
                if (sessionState.bluetoothSettingsVisited) "\n\n" + getString(R.string.bluetooth_will_not_stay_on_hint) else ""
            appDialogBuilder().setTitle(getString(R.string.turn_on_bluetooth))
                .setMessage(message)
                .setPositiveButton(getString(R.string.open_bluetooth)) { _, _ ->
                    sessionState.bluetoothSettingsVisited = true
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
                val start = sessionState.pendingWireless; sessionState.pendingWireless = false
                render()
                if (start) connect(true)
            }.setNeutralButton(getString(R.string.pair_another)) { _, _ -> openBluetoothSettings() }
            .setNegativeButton(getString(R.string.cancel)) { _, _ -> sessionState.pendingWireless = false }.show()
    }

    internal fun CoPlayActivity.wirelessHelp() {
        appDialogBuilder().setTitle(getString(R.string.wireless_connection_help))
            .setMessage(getString(R.string.pair_your_iphone_with_the_car_s_bluetooth_keep_wi_fi_on_an))
            .setPositiveButton(getString(R.string.got_it), null)
            .setNeutralButton(getString(R.string.reset_carplay_wi_fi)) { _, _ ->
                confirmWirelessReset()
            }.show()
    }

    internal fun CoPlayActivity.handleWirelessRecovery() {
        if (page != "wireless-recovery") return
        page = "home"; render()
        confirmWirelessReset()
    }

    internal fun CoPlayActivity.confirmWirelessReset() {
        appDialogBuilder().setTitle(getString(R.string.reset_carplay_wi_fi_2))
            .setMessage(getString(R.string.this_ends_the_existing_wi_fi_direct_connection_including_o))
            .setPositiveButton(getString(R.string.reset_and_connect)) { _, _ ->
                CarPlayBackgroundSession.stop { runOnUiThread { resetWirelessGroup() } }
            }.setNegativeButton(getString(R.string.cancel), null).show()
    }

    internal fun CoPlayActivity.resetWirelessGroup() {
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

    internal fun CoPlayActivity.refreshStatus() {
        val running = CarPlayBackgroundSession.hasSession()
        // A USB session shares this card's status and Disconnect, but not its wireless title or Wi-Fi hint (#742).
        val wired = HomeCardTransport.wired(running, AirPlayPersistence.loadWirelessEnabled(this))
        homeState.homeCardTitle?.text = getString(if (wired) R.string.home_usb_carplay else R.string.wireless_carplay)
        homeState.homeConnectionHint?.visibility = if (wired || CarPlayBackgroundSession.active) View.GONE else View.VISIBLE
        homeState.homeConnectedHint?.visibility = if (CarPlayBackgroundSession.active) View.VISIBLE else View.GONE
        homeState.homeLinkValue?.text = homeVehicle.linkSummary(wired)
        val phoneLabel = CoPlayPreferences.phoneAddress(this)?.let { CoPlayPreferences.phoneName(this) }
        homeState.homeDeviceValue?.text = phoneLabel ?: getString(R.string.home_device_unselected)
        val connectionPhase = connectionMachine.phase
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
            connectionPhase is ConnectionPhase.Failed -> {
                badgeDotColor = WARNING; badgeBgColor = palette.warningSoft
                badgeLabel = getString(R.string.home_badge_attention)
            }
            connectionPhase is ConnectionPhase.Preparing -> {
                badgeDotColor = ACCENT; badgeBgColor = palette.accentSoft
                badgeLabel = getString(R.string.home_badge_preparing)
            }
            running || connectionPhase is ConnectionPhase.Waiting -> {
                badgeDotColor = ACCENT; badgeBgColor = palette.accentSoft
                badgeLabel = getString(R.string.home_badge_connecting)
            }
            else -> {
                badgeDotColor = ACCENT; badgeBgColor = palette.accentSoft
                badgeLabel = getString(R.string.home_badge_ready)
            }
        }
        (homeState.homeStatusDot?.background as? GradientDrawable)?.setColor(badgeDotColor)
        homeState.homeStatusBadgeText?.apply {
            text = badgeLabel
            setTextColor(badgeDotColor)
        }
        homeState.homeStatusBadge?.background = CoPlaySurfaceViews.surfaceDrawable(
            this, badgeBgColor, null, CoPlayUiTokens.PILL_RADIUS_DP,
        )
        homeState.homeHeroMedallion?.updateState(badgeDotColor, CarPlayBackgroundSession.active)
        homeState.homeHeroAmbientGlow?.configure(
            palette = palette,
            color = badgeDotColor,
            anchorX = 0.5f,
            anchorY = 0.34f,
            radiusFraction = 0.80f,
            peakAlphaDark = if (CarPlayBackgroundSession.active) 76 else 52,
            peakAlphaLight = if (CarPlayBackgroundSession.active) 36 else 22,
            active = true,
        )
        (homeState.homeHeaderLiveDot?.background as? GradientDrawable)?.setColor(badgeDotColor)
        homeState.homeHeaderLiveSummary?.text = when {
            CarPlayBackgroundSession.active && !phoneLabel.isNullOrBlank() ->
                "${getString(R.string.carplay_connected)} · $phoneLabel"
            CarPlayBackgroundSession.active -> getString(R.string.carplay_connected)
            connectionPhase is ConnectionPhase.Preparing -> getString(R.string.home_badge_preparing)
            running || connectionPhase is ConnectionPhase.Waiting -> getString(R.string.home_badge_connecting)
            !phoneLabel.isNullOrBlank() -> "${getString(if (wired) R.string.home_usb_carplay else R.string.wireless_carplay)} · $phoneLabel"
            else -> getString(if (wired) R.string.home_usb_carplay else R.string.wireless_carplay)
        }
        val railDotColor = when {
            CarPlayBackgroundSession.active -> READY
            running -> ACCENT
            else -> MUTED
        }
        (settingsState.railStatusDot?.background as? GradientDrawable)?.setColor(railDotColor)
        settingsState.railStatusText?.apply {
            text = when {
                CarPlayBackgroundSession.active -> getString(R.string.open_carplay)
                connectionPhase is ConnectionPhase.Preparing -> getString(R.string.settings_rail_status_preparing)
                running || connectionPhase is ConnectionPhase.Waiting -> getString(R.string.settings_rail_status_connecting)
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
        settingsState.railStatusSubText?.apply {
            val detail = when {
                CarPlayBackgroundSession.active && !phoneLabel.isNullOrBlank() -> phoneLabel
                CarPlayBackgroundSession.active -> getString(R.string.settings_rail_status_connected)
                else -> ""
            }
            text = detail
            visibility = if (detail.isNotEmpty()) View.VISIBLE else View.GONE
        }
        settingsState.railStatusChevron?.visibility = if (running) View.VISIBLE else View.GONE
        settingsState.railFooterCard?.apply {
            isClickable = running
            isFocusable = running
            background = if (running) {
                RippleDrawable(
                    ColorStateList.valueOf(RIPPLE),
                    CoPlaySurfaceViews.surfaceDrawable(
                        this@refreshStatus,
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
        homeState.homeLastProblem?.apply {
            val line = if (CarPlayBackgroundSession.active) null else LastConnectionProblem.homeLine(this@refreshStatus)
            visibility = if (line == null) View.GONE else View.VISIBLE
            if (line != null) text = line
        }
        if (sessionState.lastRunning != running) {
            sessionState.connectButton?.text = if (running) getString(R.string.open_carplay) else getString(R.string.connect_phone)
            sessionState.disconnectButton?.visibility = if (running) View.VISIBLE else View.GONE
            sessionState.disconnectButton?.isEnabled = true
            sessionState.lastRunning = running
        }
        sessionState.connectButton?.isEnabled = setupError == null
        val glance = AppServices.carPlaySession.glanceSnapshot()
        // Change-detected: only rebind the cards when the glance/media/vehicle data actually moved.
        val media = AppServices.carPlaySession.mediaSnapshot()
        if (glance != homeState.lastHomeGlance || media != homeState.lastHomeMedia) {
            homeState.lastHomeGlance = glance
            homeState.lastHomeMedia = media
            homeState.homeNavigationCard?.bind(glance)
            homeState.homeMusicCard?.bind(media, glance)
        }
        homeVehicle.refresh()
        refreshReconnectBar()
        refreshReadiness()
    }
