// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import androidx.core.net.toUri
import androidx.core.view.isNotEmpty
import kotlin.concurrent.thread
import run.jianyun.coplay.R.drawable as Icon
import run.jianyun.coplay.R.string as StringId
import run.jianyun.coplay.airplay.CarPlayDisplayScale
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.hud.EcarxCapabilities
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.EcarxTwilightSensor
import run.jianyun.coplay.hud.EcarxVehicleSignalProbe
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.media.NavigationAudioGain
import run.jianyun.coplay.orchestration.MfiTarget
import run.jianyun.coplay.telecom.PhoneAudioRoute
import run.jianyun.coplay.telecom.PhoneAudioRouteSettings
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens as Ui

internal fun CoPlayActivity.allSettingsSections(content: LinearLayout) {
    val prefs = AirPlayPersistence
    fun panel(key: SettingsSection, title: Int, icon: Int, build: (LinearLayout) -> Unit) =
        filteredSection(content, key, getString(title), icon, build)
    fun ecarxPanel(key: SettingsSection, title: Int, icon: Int, build: (LinearLayout) -> Unit) {
        if (settingsSectionFilter?.contains(key) != false && EcarxCapabilities.detect(this).identified) {
            section(content, getString(title), icon, build)
        }
    }
    fun LinearLayout.note(id: Int, top: Int = 0, bottom: Int = 0, color: Int = MUTED, size: Int = 14) {
        addView(label(getString(id), size, color).apply { setPadding(0, dp(top), 0, dp(bottom)) })
    }
    fun LinearLayout.switch(title: Int, hint: Int, current: Boolean, save: (Boolean) -> Unit) =
        toggle(this, getString(title), getString(hint), current, save = save)

    panel(SettingsSection.CARPLAY_CONTROLS, StringId.carplay_controls, Icon.ic_dp_controls) { card ->
        val fingers = listOf(0, 2, 3, 4)
        val labels = fingers.map { if (it == 0) getString(StringId.settings_gesture_disabled)
            else getString(StringId.settings_gesture_fingers_option, it) }
        choice(card, getString(StringId.settings_gesture_fingers_label), labels,
            fingers.indexOf(prefs.loadSettingsGestureFingers(this)).coerceAtLeast(0), reconnects = false) {
            prefs.saveSettingsGestureFingers(this, fingers[it])
        }
        card.note(StringId.settings_gesture_fingers_hint, top = 10)
    }
    panel(SettingsSection.WHEEL_KEYS, StringId.settings_wheel_keys, Icon.ic_dp_controls, ::wheelKeysSettings)
    panel(SettingsSection.CONNECTION_SETUP, StringId.connection_setup, Icon.ic_dp_connection) { card ->
        if (searchIndexSink == null) checkHotspotOnEntry()
        wirelessLinkControls(card)
    }
    panel(SettingsSection.AUTHENTICATION, StringId.mfi_certificate_signing_target, Icon.ic_dp_connection) { card ->
        val targets = listOf(MfiTarget.LOCAL, MfiTarget.USB_CH341)
        val current = targets.indexOf(prefs.loadMfiTarget(this))
        if (current >= 0) {
            choice(card, getString(StringId.mfi_certificate_signing_target),
                listOf(getString(StringId.local_offline), getString(StringId.usb_ch341)), current) {
                val target = targets[it]
                prefs.saveMfiTarget(this, target)
                setupError = authenticationSetupError(target)
                render()
            }
            card.note(StringId.settings_mfi_target_description)
        }
    }
    panel(SettingsSection.MFI_IDENTITY, StringId.settings_mfi_identity_title, Icon.ic_dp_connection) { card ->
        val installed = MfiIdentityStore.installed(noBackupFilesDir)
        val color = if (installed) READY else WARNING
        val badge = CoPlaySurfaceViews.createStatusBadge(this,
            getString(if (installed) StringId.home_identity_ready else StringId.home_identity_missing),
            color, color, if (installed) palette.successSoft else palette.warningSoft)
        card.addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(compactActionButton(getString(StringId.settings_mfi_identity_import), !installed) {
                pendingMfiIdentityFile = null
                chooseMfiIdentityFiles()
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(Ui.CONTROL_GAP_DP) })
        })
    }
    panel(SettingsSection.DIAGNOSTICS, StringId.diagnostics, Icon.ic_dp_diagnostics) { card ->
        fun pair(left: Int, onLeft: () -> Unit, right: Int, onRight: () -> Unit): SettingButton {
            val line = row()
            val first = compactActionButton(getString(left), false, onLeft)
            val second = compactActionButton(getString(right), false, onRight)
            line.addView(first, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            line.addView(second, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
            card.addView(line)
            return second
        }
        val saving = diagnosticsState.exportInProgress
        diagnosticsState.exportButton = pair(StringId.settings_permission_check, ::showPermissionCheck,
            if (saving) StringId.saving_report else StringId.save_diagnostic_report, ::saveReportToDownloads)
            .apply { isEnabled = !saving }
        pair(StringId.choose_save_location, ::chooseReportDestination, StringId.settings_report_on_phone) { openBackup() }
        card.addView(label(getString(StringId.reports_download_directory_hint) +
            getString(StringId.nothing_is_sent_automatically_protocol_payloads_and_creden), 14, MUTED).apply {
            setPadding(0, dp(12), 0, 0)
        })
        if (EcarxCapabilities.detect(this).identified) {
            card.addView(compactActionButton(getString(StringId.settings_audio_reselect), false, ::confirmAudioReselection))
            laneMaterialControls(card)
        }
    }
    panel(SettingsSection.AUTOMATIC_CONNECTION, StringId.automatic_connection, Icon.ic_dp_automation) { card ->
        card.switch(StringId.open_after_the_car_starts, StringId.availability_depends_on_your_head_unit_s_startup_settings,
            prefs.loadAutoStartOnBoot(this) && BootReceiverSettings.isEnabled(this)) { enabled ->
            runCatching { prefs.saveAutoStartOnBoot(this, enabled) }.onFailure {
                toast(getString(StringId.settings_boot_autostart_failed))
                render()
            }
        }
        appOpenActionControl(card)
        card.switch(StringId.connect_when_iphone_bluetooth_connects, StringId.connect_when_iphone_bluetooth_connects_description,
            CoPlayPreferences.connectOnPhoneBluetooth(this)) { on ->
            CoPlayPreferences.saveConnectOnPhoneBluetooth(this, on)
            if (on) {
                if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    bluetoothAutoConnectPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else if (CoPlayPreferences.phoneAddress(this) == null) choosePhone()
            }
        }
        settingsDetails(card, StringId.connection_usb_options, usbOptionsExpanded, { usbOptionsExpanded = it }) { body ->
            body.switch(StringId.settings_usb_auto_takeover, StringId.settings_usb_auto_takeover_description,
                prefs.loadUsbAutoTakeover(this)) { prefs.saveUsbAutoTakeover(this, it) }
            val granted = UsbPermissionSetup.Permission.ACCESSIBILITY.granted(this)
            body.switch(StringId.usb_auto_confirm_title, StringId.usb_auto_confirm_subtitle, granted) {
                if (it) promptEnableUsbAutoConfirm() else {
                    if (!UsbAutoConfirmService.openSettings(this)) toast(getString(StringId.wheel_keys_no_settings))
                    render()
                }
            }
            if (granted) body.note(StringId.usb_auto_confirm_active_hint, top = 4, bottom = 8, color = READY)
            else body.addView(button(getString(StringId.btn_auto_apply_permissions), true, ::autoApplyPermissions),
                matchButton(top = 8, height = 54))
        }
    }
    panel(SettingsSection.DISPLAY_AND_PERFORMANCE, StringId.display_and_performance, Icon.ic_dp_display) { card ->
        val modes = nightModeChoices()
        val current = prefs.loadCarPlayNightMode(this)
        val ambient = column()
        val vehicle = column()
        val schedule = column()
        fun select(mode: CarPlayNightMode) {
            ambient.visibility = if (mode == CarPlayNightMode.AMBIENT) View.VISIBLE else View.GONE
            vehicle.visibility = if (mode == CarPlayNightMode.VEHICLE) View.VISIBLE else View.GONE
            schedule.visibility = if (mode == CarPlayNightMode.SCHEDULE) View.VISIBLE else View.GONE
        }
        val icons = modes.map { mode ->
            when (mode) {
                CarPlayNightMode.SYSTEM -> Icon.ic_cp_display
                CarPlayNightMode.VEHICLE -> Icon.ic_dp_car
                CarPlayNightMode.AMBIENT -> Icon.ic_cp_ambient_light
                CarPlayNightMode.SCHEDULE -> Icon.ic_cp_clock
                CarPlayNightMode.DAY -> Icon.ic_cp_sun
                CarPlayNightMode.NIGHT -> Icon.ic_cp_moon
            }
        }
        choice(card, getString(StringId.carplay_night_mode), nightModeLabels(modes), modes.indexOf(current),
            reconnects = false, optionIcons = icons) { index ->
            val next = modes[index]
            prefs.saveCarPlayNightMode(this, next)
            select(next)
            handler.post { checkForAppearanceChange() }
        }
        card.note(StringId.carplay_night_time_note, bottom = 18)
        select(current)
        val twilight = EcarxTwilightSensor.supported(this)
        ambient.note(if (twilight) StringId.settings_carplay_night_outside_twilight_hint else StringId.carplay_night_ambient_hint, bottom = 18)
        if (!twilight) ambientLightThresholdControl(ambient)
        nightDelaySettingControl(ambient, StringId.ambient_delay_title, StringId.ambient_delay_hint, 0..60, 0,
            StringId.ambient_delay_summary, { prefs.loadAmbientDelaySeconds(this) }, { prefs.saveAmbientDelaySeconds(this, it) })
        vehicle.note(StringId.carplay_night_vehicle_hint, bottom = 18)
        schedule.note(StringId.carplay_night_schedule_hint, bottom = 18)
        scheduleTimeControl(schedule, true)
        scheduleTimeControl(schedule, false)
        card.addView(ambient)
        card.addView(vehicle)
        card.addView(schedule)

        val title = getString(StringId.picture_adjustments)
        searchIndexSink?.invoke(title)
        card.addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(Ui.SETTINGS_ROW_MIN_HEIGHT_DP)
            val inset = dp(Ui.AUTOMOTIVE_INSET_DP)
            val gap = dp(Ui.CONTROL_GAP_DP)
            setPaddingRelative(inset, gap, inset, gap)
            background = CoPlayArtwork.settingsRowSurface(context, palette)
            foreground = focusRing(Ui.AUTOMOTIVE_CONTROL_RADIUS_DP)
            isFocusable = true
            setOnClickListener {
                OwnScreenStart.start(this@allSettingsSections, CarPlayScreen.intent(this@allSettingsSections)
                    .putExtra("picture_controls", true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
            addView(column().apply {
                addView(settingsLabel(title, AutomotiveText.ROW_TITLE))
                addView(settingsLabel(getString(StringId.quick_control_subtitle_picture), AutomotiveText.BODY, palette.automotiveSecondaryText)
                    .apply { setPadding(0, dp(Ui.COMPACT_GAP_DP), 0, 0) })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val edge = dp(Ui.INLINE_ICON_DP)
            addView(ImageView(context).apply {
                setImageResource(Icon.ic_dp_chevron)
                imageTintList = ColorStateList.valueOf(ACCENT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(edge, edge).apply { marginStart = gap })
        })
        card.switch(StringId.settings_carplay_corner_mask, StringId.settings_carplay_corner_mask_description,
            prefs.loadBlackCornerRadiusDp(this) != 0) { enabled ->
            prefs.saveBlackCornerRadiusDp(this, if (enabled) CarPlayBlackCornerOverlay.OP3CAR_MASK else 0)
        }
        carPlaySizeControl(card)
        resolutionSettingControl(card, StringId.resolution, StringId.custom_resolution_hint,
            CarPlayDisplayScale.MIN_PERCENT..CarPlayDisplayScale.MAX_PERCENT, 100, StringId.custom_resolution_summary,
            { prefs.loadDisplayScalePercent(this) }, { prefs.saveDisplayScalePercent(this, it) })
        frameRateControl(card)
        carPlayDockControl(card)
        addSystemBarControls(prefs.loadHideTopBar(this), prefs.loadHideBottomBar(this),
            { prefs.saveHideTopBar(this, it); applyFullscreenMode() },
            { prefs.saveHideBottomBar(this, it); applyFullscreenMode() }) { id, checked, save ->
            card.switch(id, if (id == StringId.hide_the_status_bar) StringId.settings_hide_status_bar_description
                else StringId.settings_hide_navigation_bar_description, checked, save)
        }
    }
    ecarxPanel(SettingsSection.ECARX_CLUSTER_DISPLAY, StringId.settings_ecarx_cluster_display, Icon.ic_dp_display) { card ->
        fun editorButton(title: Int, rect: SafeAreaRect?, openEditor: (Button) -> Unit) {
            val editor = button(clusterRectSetting(title, rect), false) {}
            editor.tag = title
            editor.minHeight = dp(CoPlayActivity.CONTROL_HEIGHT_DP)
            editor.setOnClickListener { openEditor(editor) }
            card.addView(editor, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
            })
        }
        editorButton(StringId.settings_ecarx_cluster_safe_area, prefs.loadClusterSafeAreaRect(this),
            ::openClusterSafeAreaEditor)
        editorButton(StringId.settings_cluster_junction_layout, prefs.loadClusterJunctionRect(this),
            ::openClusterJunctionLayoutEditor)
    }
    panel(SettingsSection.EXPERIMENTAL_DISPLAY, StringId.settings_experimental_display, Icon.ic_dp_display) { card ->
        card.switch(StringId.settings_fps_counter, StringId.settings_fps_counter_description,
            prefs.loadFpsCounter(this)) { prefs.saveFpsCounter(this, it) }
        card.switch(StringId.right_hand_drive, StringId.place_carplay_s_controls_closer_to_the_driver,
            prefs.loadRightHandDrive(this)) {
            prefs.saveRightHandDrive(this, it)
            markReconnectNeeded()
        }
        val ecarx = prefs.isEcarxHeadUnit(this)
        if (ecarx) {
            val laneAssistance = EcarxOutputSettings.laneVisionFallbackEnabled(this)
            lateinit var junctionControl: Switch
            card.switch(StringId.settings_lane_vision_fallback, StringId.settings_lane_vision_fallback_description,
                laneAssistance) { enabled ->
                EcarxOutputSettings.setLaneVisionFallbackEnabled(this, enabled)
                junctionControl.isEnabled = enabled
                NavigationOutputs.ecarxChanged()
            }
            junctionControl = toggle(card, getString(StringId.settings_cluster_junction_image),
                getString(StringId.settings_cluster_junction_image_description),
                EcarxOutputSettings.clusterJunctionImageEnabled(this), enabled = laneAssistance) {
                EcarxOutputSettings.setClusterJunctionImageEnabled(this, it)
            }
        }
        if (ecarx) card.switch(StringId.settings_cluster_lane_preview, StringId.settings_cluster_lane_preview_description,
            EcarxOutputSettings.clusterLanePreviewEnabled(this)) {
            EcarxOutputSettings.setClusterLanePreviewEnabled(this, it)
            NavigationOutputs.ecarxChanged()
        }
        if (ecarx) card.switch(StringId.settings_ecarx_cluster_mirror_main, StringId.settings_ecarx_cluster_mirror_main_description,
            EcarxOutputSettings.mirrorMainScreen(this)) {
            EcarxOutputSettings.setMirrorMainScreen(this, it)
            markReconnectNeeded()
        }
        card.addView(button(getString(StringId.settings_hotspot_probe_title), false, ::openHotspotProbe),
            matchButton(CoPlayActivity.SETTINGS_BLOCK_GAP_DP, CoPlayActivity.CONTROL_HEIGHT_DP))
        card.switch(StringId.launcher_map_sharing, StringId.launcher_map_sharing_description,
            prefs.loadLauncherMapSharing(this)) {
            prefs.saveLauncherMapSharing(this, it)
            if (!ecarx && !it) markReconnectNeeded()
        }
    }
    panel(SettingsSection.MEDIA_OUTPUT, StringId.settings_media_output_mode, Icon.ic_dp_audio) { card ->
        val modes = listOf(MediaSessionMode.ECARX, MediaSessionMode.ANDROID)
        val current = MediaSessionSettings.mode(this)
        segments(card, getString(StringId.settings_media_output_mode),
            listOf(getString(StringId.settings_media_output_ecarx), getString(StringId.settings_media_output_android)),
            modes.indexOf(current)) {
            MediaSessionSettings.setMode(this, modes[it])
            render()
            markReconnectNeeded()
        }
        card.note(StringId.settings_media_output_description)
        if (current == MediaSessionMode.ANDROID) card.switch(StringId.settings_hy_artwork_broadcast,
            StringId.settings_hy_artwork_broadcast_description, MediaSessionSettings.hyArtworkBroadcast(this)) {
            MediaSessionSettings.setHyArtworkBroadcast(this, it)
        }
        if (EcarxVehicleSignalProbe.supported(this)) {
            card.switch(StringId.settings_music_pause_door, StringId.settings_music_pause_door_description,
                MusicPauseSettings.enabled(this, MusicPauseTrigger.DOOR)) {
                MusicPauseSettings.setEnabled(this, MusicPauseTrigger.DOOR, it)
            }
            card.switch(StringId.settings_music_pause_engine_off, StringId.settings_music_pause_engine_off_description,
                MusicPauseSettings.enabled(this, MusicPauseTrigger.ENGINE_OFF)) {
                MusicPauseSettings.setEnabled(this, MusicPauseTrigger.ENGINE_OFF, it)
            }
        }
    }
    panel(SettingsSection.ADVANCED_MEDIA, StringId.settings_advanced_media, Icon.ic_dp_advanced) { card ->
        fun nextConnection(title: Int, description: Int, value: Boolean, save: (android.content.Context, Boolean) -> Unit) {
            card.switch(title, description, value) {
                save(this, it)
                markReconnectNeeded()
            }
        }
        nextConnection(StringId.efficient_video, StringId.use_hevc_leave_off_for_the_widest_head_unit_compatibility,
            prefs.loadHevcEnabled(this), prefs::saveHevcEnabled)
        nextConnection(StringId.settings_direct_video_output, StringId.settings_direct_video_output_description,
            prefs.loadDirectVideoOutput(this), prefs::saveDirectVideoOutput)
        nextConnection(StringId.settings_low_latency_decoder, StringId.settings_low_latency_decoder_description,
            prefs.loadLowLatencyDecoder(this), prefs::saveLowLatencyDecoder)
        nextConnection(StringId.call_echo_cancellation, StringId.call_echo_cancellation_description,
            prefs.loadCallEchoCancellation(this), prefs::saveCallEchoCancellation)
        nextConnection(StringId.call_voice_filter, StringId.call_voice_filter_description,
            prefs.loadCallVoiceFilter(this), prefs::saveCallVoiceFilter)
        card.switch(StringId.phone_audio_route, StringId.phone_audio_route_description, PhoneAudioRouteSettings.carPlayCalls(this)) {
            PhoneAudioRouteSettings.setCarPlayCalls(this, it)
            PhoneAudioRoute.settingsChanged(this)
        }
        card.switch(StringId.phone_audio_route_apps, StringId.phone_audio_route_apps_description, PhoneAudioRouteSettings.voipApps(this)) {
            PhoneAudioRouteSettings.setVoipApps(this, it)
            PhoneAudioRoute.settingsChanged(this)
            if (it && !WheelKeyService.connected()) thread(name = "coplay-phone-audio-enable") {
                WheelKeyService.enable(this)
            }
        }
        audioFocusControls(card)
        if (resources.getBoolean(R.bool.config_advanced_audio_channel_mapping)) {
            nextConnection(StringId.advanced_audio_channel_mapping, StringId.use_usage_content_type_routing_instead_of_stream_type,
                prefs.loadAdvancedAudioChannelMapping(this), prefs::saveAdvancedAudioChannelMapping)
        }
        nextConnection(StringId.main_buffered_audio, StringId.main_buffered_audio_description,
            prefs.loadMainBufferedAudio(this), prefs::saveMainBufferedAudio)
        nextConnection(StringId.settings_speech_without_low_rates, StringId.settings_speech_without_low_rates_description,
            prefs.loadSpeechWithout8And16Khz(this), prefs::saveSpeechWithout8And16Khz)
        nextConnection(StringId.settings_call_at_call_rate, StringId.settings_call_at_call_rate_description,
            prefs.loadCallAtCallRate(this), prefs::saveCallAtCallRate)
    }
    panel(SettingsSection.CAR_BUTTON, StringId.car_button_in_carplay, Icon.ic_dp_car) { card ->
        carButtonCard = card
        carButtonControls(card)
    }
    panel(SettingsSection.AUDIO_ROUTING, StringId.audio_routing, Icon.ic_dp_audio) { card ->
        val follows = prefs.loadNavigationFollowsIphone(this)
        if (EcarxCapabilities.detect(this).identified) {
            card.switch(StringId.settings_navigation_follows_iphone, StringId.settings_navigation_follows_iphone_description, follows) {
                prefs.saveNavigationFollowsIphone(this, it)
                markReconnectNeeded()
                render()
            }
        }
        if (!follows) {
            val db = prefs.loadNavigationAudioAttenuationDb(this)
            val title = getString(StringId.settings_navigation_attenuation)
            fun value(level: Int) = getString(StringId.settings_navigation_attenuation_value, level)
            val steps = (NavigationAudioGain.MIN_DB..NavigationAudioGain.MAX_DB).toList()
            card.addView(overlaySliderRow(title, steps, db, ::value).apply {
                slider.contentDescription = title + ": " + value(db)
                onSave = {
                    prefs.saveNavigationAudioAttenuationDb(this@allSettingsSections, it)
                    CarPlayBackgroundSession.snapshot()?.sink?.setNavigationAttenuationDb(it)
                    slider.contentDescription = title + ": " + value(it)
                }
            })
            card.note(StringId.settings_navigation_attenuation_description, top = CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
        }
        settingsDetails(card, StringId.settings_audio_tuning, audioTuningExpanded, { audioTuningExpanded = it }) { body ->
            mediaChannelControl(body)
            if (!follows) navigationChannelControl(body)
            musicBufferChoice(body, wireless = true)
            musicBufferChoice(body, wireless = false)
            val carAudio = prefs.loadCarBluetoothAudio(this)
            val yieldControl = toggle(body, getString(StringId.settings_bluetooth_media_yield),
                getString(StringId.settings_bluetooth_media_yield_description),
                CarBluetoothProfileGuard.mediaOnlyEnabled(this), enabled = !carAudio) {
                CarBluetoothProfileGuard.saveMediaOnlyEnabled(this, it)
                markReconnectNeeded()
            }
            body.switch(StringId.settings_car_bluetooth_audio, StringId.settings_car_bluetooth_audio_description, carAudio) {
                prefs.saveCarBluetoothAudio(this, it)
                yieldControl.isEnabled = !it
                markReconnectNeeded()
            }
        }
    }
    panel(SettingsSection.NAVIGATION_WHEEL, StringId.settings_navigation_wheel_volume, Icon.ic_dp_audio, ::navigationWheelControls)
    panel(SettingsSection.LOCATION, StringId.location, Icon.ic_dp_navigation) { card ->
        card.switch(StringId.report_location_to_iphone, StringId.sends_precise_android_location_as_carplay_gps_data_when_th,
            prefs.loadLocationReportingEnabled(this), ::onLocationReportingChanged)
        card.note(StringId.location_reporting_reconnects)
    }
    ecarxPanel(SettingsSection.LOCATION, StringId.ecarx_navigation, Icon.ic_dp_navigation, ::ecarxNavigationOutputs)
    panel(SettingsSection.LAUNCHER_BUBBLE, StringId.settings_launcher_bubble, Icon.ic_dp_bubble) { card ->
        val on = prefs.loadLauncherBubble(this)
        card.switch(StringId.settings_launcher_bubble, StringId.settings_launcher_bubble_description, on) { enabled ->
            prefs.saveLauncherBubble(this, enabled)
            if (enabled && !LauncherBubble.permitted(this)) openOverlayPermission()
            if (!enabled) LauncherBubble.hide()
        }
        if (on) {
            val sizes = LauncherBubbleLayout.sizePercents
            choice(card, getString(StringId.settings_launcher_bubble_size), sizes.map { getString(StringId.percent_value, it) },
                sizes.indexOf(prefs.loadLauncherBubbleSize(this)), reconnects = false) {
                prefs.saveLauncherBubbleSize(this, sizes[it])
            }
            val allowed = LauncherBubble.permitted(this)
            card.note(if (allowed) StringId.center_map_overlay_allowed else StringId.center_map_overlay_missing,
                color = if (allowed) MUTED else WARNING)
        }
    }
    panel(SettingsSection.PERMISSIONS_AND_HELP, StringId.permissions_and_connection_help, Icon.ic_dp_permissions) { card ->
        card.note(StringId.nearby_devices_connects_your_iphone_microphone_enables_sir, size = 15)
        val actions = row()
        fun action(id: Int, click: () -> Unit) {
            val layout = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            if (actions.isNotEmpty()) layout.marginStart = dp(10)
            actions.addView(compactActionButton(getString(id), false, click), layout)
        }
        action(StringId.app_permissions) {
            openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
        action(StringId.bluetooth_settings, ::openBluetoothSettings)
        action(StringId.wireless_connection_help, ::wirelessHelp)
        card.addView(actions)
    }
    languageSettings(content)
}
