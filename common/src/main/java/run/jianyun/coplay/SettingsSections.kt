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
import run.jianyun.coplay.host.databinding.HomeCarplayHeroCardBinding
import run.jianyun.coplay.host.databinding.HomeCockpitScreenBinding
import run.jianyun.coplay.host.databinding.HomeCockpitScreenCompactBinding
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.ui.components.CockpitAmbientGlowView
import run.jianyun.coplay.ui.components.CockpitHeroMedallionView
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.AutomotiveText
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

    internal fun CoPlayActivity.allSettingsSections(content: LinearLayout) {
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
            diagnosticsState.exportButton = button(if (diagnosticsState.exportInProgress) getString(R.string.saving_report) else getString(R.string.save_diagnostic_report), false) {
                saveReportToDownloads()
            }.apply { isEnabled = !diagnosticsState.exportInProgress; textSize = 16f }
            row1.addView(diagnosticsState.exportButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(12) })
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
                minimumHeight = dp(CoPlayUiTokens.SETTINGS_ROW_MIN_HEIGHT_DP)
                val inset = dp(CoPlayUiTokens.AUTOMOTIVE_INSET_DP)
                val vertical = dp(CoPlayUiTokens.CONTROL_GAP_DP)
                setPaddingRelative(inset, vertical, inset, vertical)
                isClickable = true
                isFocusable = true
                background = CoPlaySurfaceViews.automotiveRipple(this@allSettingsSections, palette, palette.surface)
                foreground = focusRing(CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
                setOnClickListener {
                    OwnScreenStart.start(this@allSettingsSections, CarPlayScreen.intent(this@allSettingsSections)
                        .putExtra("picture_controls", true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
                val infoCol = column().apply {
                    addView(settingsLabel(getString(R.string.picture_adjustments), AutomotiveText.ROW_TITLE))
                    addView(settingsLabel(getString(R.string.quick_control_subtitle_picture), AutomotiveText.BODY,
                        palette.automotiveSecondaryText).apply {
                        setPadding(0, dp(CoPlayUiTokens.COMPACT_GAP_DP), 0, 0)
                    })
                }
                addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))
                addView(
                    ImageView(this@allSettingsSections).apply {
                        setImageResource(R.drawable.ic_dp_chevron)
                        imageTintList = ColorStateList.valueOf(ACCENT)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(dp(CoPlayUiTokens.INLINE_ICON_DP), dp(CoPlayUiTokens.INLINE_ICON_DP)).apply {
                        marginStart = dp(CoPlayUiTokens.CONTROL_GAP_DP)
                    },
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
            safeAreaButton.minHeight = dp(CoPlayActivity.CONTROL_HEIGHT_DP)
            card.addView(safeAreaButton, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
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
                matchButton(CoPlayActivity.SETTINGS_BLOCK_GAP_DP, CoPlayActivity.CONTROL_HEIGHT_DP))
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
                    setPadding(0, dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), 0, 0)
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
