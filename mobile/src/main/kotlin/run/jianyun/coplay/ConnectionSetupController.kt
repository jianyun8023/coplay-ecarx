// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.Gravity
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.home.HomeKit
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.widget.doAfterTextChanged
import run.jianyun.coplay.ConnectionDiagnostics.Source as ConnectionTraceSource
import run.jianyun.coplay.navigation.Screen
import run.jianyun.coplay.network.CarHotspotConfigRead
import run.jianyun.coplay.network.CarHotspotConfigWrite
import run.jianyun.coplay.network.CarHotspotSavedCredentials
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.network.CarWifiClientGuard
import run.jianyun.coplay.network.HotspotCredentials
import run.jianyun.coplay.network.WifiP2pChannels
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline
import run.jianyun.coplay.orchestration.ManualHotspotSecurity
import run.jianyun.coplay.orchestration.ManualHotspotValidation
import run.jianyun.coplay.orchestration.WirelessHotspotMode
import run.jianyun.coplay.setup.SetupGuide
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.tokens.CoPlayTokens

internal fun CoPlayActivity.storedSsid() = AirPlayPersistence.loadManualHotspotSsid(this)
internal fun CoPlayActivity.storedInterface() = AirPlayPersistence.loadManualHotspotInterface(this)
internal fun CoPlayActivity.storedPassword() = AirPlayPersistence.loadManualHotspotPassphrase(this)
internal fun CoPlayActivity.hotspotError(ssid: String, password: String): String? =
    ManualHotspotValidation.error(ssid, password)?.let { getString(it.messageResource()) }

internal fun CoPlayActivity.carHotspotDetailsMissing() = pendingCarHotspotSetup || hotspotError(storedSsid(), storedPassword()) != null

internal fun CoPlayActivity.carHotspotOff() =
    AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
        CarHotspotSettings.reportedOff(this, CarHotspotStatus.isEnabled(this))

internal fun CoPlayActivity.openWriteSettingsAccess() {
    openSystem(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", packageName, null)))
}

private fun CoPlayActivity.connectionInUse() =
    projectionRequested || CarPlayBackgroundSession.hasSession() || hotspotStartupRunning

internal fun CoPlayActivity.openHotspotProbe() {
    hotspotProbeDialog?.dismiss()
    val controls = HotspotProbeControls(this, { connectionInUse() || carHotspotConfigBusy || manualHotspotControls?.isBusy == true },
        labelFactory = { label(it, CoPlayTokens.Type.meta.toInt(), TEXT) },
        buttonFactory = { title, action -> button(title, false, action) })
    hotspotProbeControls = controls
    val panel = ScrollView(appDialogContext()).apply { addView(controls.build()) }
    hotspotProbeDialog = appDialogBuilder().setTitle(R.string.settings_hotspot_probe_title)
        .setView(panel).setNegativeButton(R.string.close, null).create().also { dialog ->
            dialog.setOnDismissListener {
                controls.close()
                hotspotProbeControls = null
                hotspotProbeDialog = null
            }
            dialog.show()
        }
}

internal fun CoPlayActivity.autoHotspotWanted() = CarHotspotSettings.enabled(this) &&
    (pendingCarHotspotSetup || AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL)

internal fun CoPlayActivity.startupHotspotEligible() =
    CarHotspotSetup.shouldStartOnLaunch(applicationContext, CarPlayBackgroundSession.hasSession()) ||
        (pendingCarHotspotSetup && autoHotspotWanted() && !CarPlayBackgroundSession.hasSession())

private fun CoPlayActivity.recordHotspot(detail: String) =
    SettingsActionDiagnostics.record(applicationContext, SettingsActionDiagnostics.Action.MANUAL_HOTSPOT, detail)

internal fun CoPlayActivity.startCarHotspotOnLaunch(connectSource: ConnectionTraceSource? = null) {
    if (isDestroyed || isFinishing || projectionRequested || manualHotspotBusy() ||
        !(if (connectSource == null) startupHotspotEligible() else autoHotspotWanted() && !CarPlayBackgroundSession.hasSession())) {
        if (connectSource != null) leaveCarPlayStartingPage()
        return
    }
    if (connectSource != null) hotspotConnectSource = connectSource
    if (hotspotStartupRunning) return
    startupHotspotCancelled = false
    hotspotStartupRunning = true
    hotspotStartupPhase = CarHotspotSetup.Phase.CHECKING
    hotspotStartupResult = null
    val mode = AirPlayPersistence.loadWirelessHotspotMode(this)
    val app = applicationContext
    fun cancelled() = startupHotspotCancelled || !CarHotspotSettings.enabled(app)
    StartupHotspot.whenIdle {
        Thread({
            CarPlayStartupTimeline.record(app, CarPlayStartupTimeline.Stage.HOTSPOT_PREPARE_BEGIN, mode)
            val outcome = if (cancelled()) CarHotspotTethering.Result.CANCELLED else runCatching {
                prepareHotspot(::cancelled) { phase ->
                    handler.post {
                        if (!cancelled() && !isDestroyed && !isFinishing && hotspotStartupPhase != phase) {
                            hotspotStartupPhase = phase
                            render()
                        }
                    }
                }
            }.getOrDefault(CarHotspotTethering.Result.FAILED)
            val ready = outcome == CarHotspotTethering.Result.READY
            val credentials = if (ready && !cancelled() && CarHotspotConfigWrite.supported()) {
                CarHotspotConfigRead.read(app, log = ::recordHotspot).credentials
            } else null
            val attachManually = outcome == CarHotspotTethering.Result.UNSUPPORTED && CarHotspotStatus.isEnabled(app) == null
            if (ready) CarPlayStartupTimeline.record(app, CarPlayStartupTimeline.Stage.HOTSPOT_PREPARE_END, mode)
            handler.post {
                val source = hotspotConnectSource
                hotspotConnectSource = null
                hotspotStartupRunning = false
                hotspotStartupPhase = null
                if (cancelled() || isDestroyed || isFinishing) return@post
                hotspotStartupResult = outcome
                if (ready) {
                    hotspotStartupPhase = CarHotspotSetup.Phase.READY
                    if (credentials != null) {
                        saveHotspotCredentials(credentials.ssid, credentials.passphrase, credentials.security, storedInterface())
                        AirPlayPersistence.saveWirelessHotspotMode(this, WirelessHotspotMode.MANUAL)
                        pendingCarHotspotSetup = false
                    }
                }
                render()
                if (source != null) {
                    if (ready || attachManually) connectPreparedWithSource(true, source)
                    else {
                        leaveCarPlayStartingPage()
                        toast(hotspotResultText(outcome))
                    }
                }
            }
        }, "coplay-launch-hotspot").start()
    }
}

internal fun CoPlayActivity.hotspotResultText(result: CarHotspotTethering.Result): String = getString(when (result) {
    CarHotspotTethering.Result.READY -> R.string.hotspot_control_on
    CarHotspotTethering.Result.PERMISSION_REQUIRED -> R.string.hotspot_control_missing
    CarHotspotTethering.Result.UNSUPPORTED -> R.string.hotspot_control_unsupported
    CarHotspotTethering.Result.TIMED_OUT -> R.string.hotspot_control_timeout
    CarHotspotTethering.Result.CANCELLED -> R.string.settings_manual_hotspot_cancelled
    CarHotspotTethering.Result.FAILED -> R.string.hotspot_control_failed
})

internal fun CoPlayActivity.checkHotspotOnEntry() {
    if (hotspotEntryChecked) return
    hotspotEntryChecked = true
    handler.post {
        val screen = coordinator.screen
        if (!isDestroyed && !isFinishing && autoHotspotWanted() && (screen == Screen.Connection ||
                screen == Screen.Setup || screen == Screen.Settings(SettingsCategory.CONNECTION))) startCarHotspotOnLaunch()
    }
}

internal fun CoPlayActivity.invalidateCarHotspotConfig() {
    carHotspotConfigGeneration++
    carHotspotConfigStatus = null
}

private fun CoPlayActivity.canAccessHotspot(requireOff: Boolean): Boolean {
    if (isFinishing || isDestroyed) return false
    if (manualHotspotBusy() || connectionInUse()) {
        toast(getString(R.string.settings_manual_hotspot_disconnect))
        return false
    }
    if (requireOff && CarHotspotStatus.isEnabled(this) != false) {
        toast(getString(R.string.settings_hotspot_modify_when_off))
        return false
    }
    return true
}

private fun <T> CoPlayActivity.runConfigOperation(read: () -> T, complete: (T) -> Unit) {
    val revision = carHotspotConfigGeneration
    carHotspotConfigBusy = true
    carHotspotConfigStatus = R.string.settings_hotspot_reading
    render()
    Thread({
        val result = read()
        handler.post {
            carHotspotConfigBusy = false
            if (!isDestroyed && !isFinishing && revision == carHotspotConfigGeneration) complete(result)
        }
    }, "coplay-hotspot-config").start()
}

internal fun CoPlayActivity.importCarHotspotConfig(edit: Boolean = false) {
    if (!canAccessHotspot(edit)) return
    val app = applicationContext
    val revision = carHotspotConfigGeneration
    runConfigOperation({ CarHotspotConfigRead.read(app, log = ::recordHotspot) }) { result ->
        val saved = result.credentials
        carHotspotConfigStatus = when {
            saved != null -> R.string.settings_car_hotspot_config_imported
            result.reason == CarHotspotConfigRead.Reason.UNSUPPORTED_SDK -> R.string.settings_car_hotspot_config_unsupported
            else -> R.string.settings_hotspot_read_failed
        }
        if (saved != null && !edit) {
            saveHotspotCredentials(saved.ssid, saved.passphrase, saved.security, storedInterface())
            AirPlayPersistence.saveWirelessHotspotMode(this, WirelessHotspotMode.MANUAL)
            pendingCarHotspotSetup = false
            markReconnectNeeded()
        }
        render()
        if (saved != null && edit) {
            askHotspotCredentials(carCredentials = saved) { name, key, security, _ ->
                if (carHotspotConfigGeneration == revision) {
                    writeCarHotspotConfigNow(HotspotCredentials(name, key, security, AirPlayPersistence.loadManualHotspotBand(this)))
                }
            }
        } else carHotspotConfigStatus?.let { toast(getString(it)) }
    }
}

internal fun CoPlayActivity.writeCarHotspotConfigNow(credentials: HotspotCredentials) {
    if (!canAccessHotspot(true)) return
    val app = applicationContext
    runConfigOperation({ CarHotspotConfigWrite.write(app, credentials, log = ::recordHotspot) }) { outcome ->
        carHotspotConfigStatus = when (outcome.result) {
            CarHotspotConfigWrite.Result.WRITTEN -> {
                saveHotspotCredentials(outcome.ssid ?: credentials.ssid, credentials.passphrase, credentials.security, storedInterface())
                AirPlayPersistence.saveWirelessHotspotMode(this, WirelessHotspotMode.MANUAL)
                pendingCarHotspotSetup = false
                markReconnectNeeded()
                R.string.settings_car_hotspot_config_written
            }
            CarHotspotConfigWrite.Result.SKIPPED -> R.string.settings_car_hotspot_config_wpa3
            CarHotspotConfigWrite.Result.OPEN_REJECTED -> R.string.settings_car_hotspot_config_open
            else -> R.string.settings_car_hotspot_config_failed
        }
        render()
        toast(getString(requireNotNull(carHotspotConfigStatus)))
    }
}

internal fun CoPlayActivity.saveHotspotCredentials(ssid: String, password: String, security: ManualHotspotSecurity,
    interfaceName: String) {
    AirPlayPersistence.saveManualHotspotSsid(this, ssid)
    AirPlayPersistence.saveManualHotspotPassphrase(this, password)
    AirPlayPersistence.saveManualHotspotSecurity(this, security)
    AirPlayPersistence.saveManualHotspotInterface(this, interfaceName)
}

internal fun CoPlayActivity.openBluetoothSettings() = openSystem(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
internal fun CoPlayActivity.openCarWifiSettings() {
    runCatching { startActivity(Intent("com.android.settings.WIFI_TETHER_SETTINGS")) }
        .onFailure { openSystem(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
}
internal fun CoPlayActivity.openCarClientWifiSettings() {
    val wifi = Intent(Settings.ACTION_WIFI_SETTINGS)
    if (settingsLiveInLauncher(wifi.resolveActivity(packageManager)?.packageName)) goHomeFirst()
    openSystem(wifi)
}
internal fun CoPlayActivity.settingsLiveInLauncher(packageName: String?): Boolean = packageName != null &&
    packageName == Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).resolveActivity(packageManager)?.packageName

internal fun CoPlayActivity.goHomeFirst() {
    runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
}

internal fun CoPlayActivity.carHotspotOffDialog() {
    appDialogBuilder().setTitle(R.string.car_hotspot_is_off).setMessage(getString(R.string.msg_car_hotspot_off, storedSsid()))
        .setPositiveButton(R.string.open_car_hotspot_settings) { _, _ -> openCarWifiSettings() }
        .setNeutralButton(R.string.connect) { _, _ ->
            CarHotspotSettings.setOffReportIgnored(this, true)
            connect(true)
        }.setNegativeButton(R.string.cancel, null).show()
}

internal fun CoPlayActivity.openSetupGuide(fromSettings: Boolean) {
    setupState.setupFromSettings = fromSettings
    setupState.setupStep = SetupGuide.STEP_CONNECTION
    coordinator.navigate(Screen.Setup)
    render()
}

internal fun CoPlayActivity.closeSetupGuide(connectNow: Boolean = false) {
    SetupGuide.markSeen(this)
    if (setupState.setupFromSettings) coordinator.openSettings(settingsCategory) else coordinator.toHome()
    setupState.setupFromSettings = false
    setupState.setupStep = SetupGuide.STEP_CONNECTION
    render()
    if (connectNow) connect(AirPlayPersistence.loadWirelessEnabled(this))
}

internal fun CoPlayActivity.setupGuide(content: LinearLayout) {
    setupState.setupStep = setupState.setupStep.coerceIn(SetupGuide.STEP_CONNECTION, SetupGuide.STEP_DONE)
    val progress = row()
    repeat(SetupGuide.STEP_COUNT) { step ->
        progress.addView(View(this).apply { setBackgroundColor(if (step <= setupState.setupStep) ACCENT else BORDER) },
            LinearLayout.LayoutParams(0, dp(CoPlayTokens.Border.focusWidth), 1f).apply { if (step > 0) marginStart = dp(CoPlayTokens.Space.gapHairline) })
    }
    content.addView(progress)
    when (setupState.setupStep) {
        SetupGuide.STEP_CONNECTION -> setupConnectionStep(content)
        SetupGuide.STEP_IPHONE -> setupIphoneStep(content)
        SetupGuide.STEP_FEATURES -> setupFeaturesStep(content)
        else -> { setupDoneStep(content); return }
    }
    val actions = row()
    val height = dp(CoPlayActivity.CONTROL_HEIGHT_DP)
    actions.addView(button(getString(R.string.setup_skip), false) { closeSetupGuide() },
        LinearLayout.LayoutParams(0, height, 1f))
    actions.addView(actionButton(getString(R.string.setup_next), true) {
        setupState.setupStep++
        render()
    }, LinearLayout.LayoutParams(0, height, 1f).apply { marginStart = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP) })
    content.addView(actions, matchButton(top = CoPlayActivity.CONTROL_GAP_DP, height = CoPlayActivity.CONTROL_HEIGHT_DP))
}

internal fun CoPlayActivity.setupTitle(content: LinearLayout, title: Int, description: String) {
    if (setupState.setupStep < SetupGuide.STEP_COUNT) {
        content.addView(settingsLabel(getString(R.string.setup_step_of, setupState.setupStep + 1, SetupGuide.STEP_COUNT), AutomotiveText.DETAIL, ACCENT))
    }
    settingsPageTitle(content, getString(title))
    content.addView(settingsLabel(description, AutomotiveText.BODY, MUTED))
    content.addView(space(CoPlayActivity.SETTINGS_BLOCK_GAP_DP))
}

internal fun CoPlayActivity.setupConnectionStep(content: LinearLayout) {
    setupTitle(content, R.string.setup_connection_title, getString(R.string.setup_connection_description))
    section(content, getString(R.string.connection_setup)) { panel ->
        checkHotspotOnEntry()
        wirelessLinkControls(panel)
    }
}

internal fun CoPlayActivity.chooseIphoneTitle(): String = if (CoPlayPreferences.phoneAddress(this) == null) {
    getString(R.string.choose_iphone)
} else getString(R.string.choose_iphone_prefix) + CoPlayPreferences.phoneName(this)

internal fun CoPlayActivity.setupIphoneStep(content: LinearLayout) {
    setupTitle(content, R.string.setup_iphone_title, getString(R.string.keep_bluetooth_and_wi_fi_on_your_iphone_pair_with_the_car))
    section(content, getString(R.string.pair_your_iphone)) { panel ->
        panel.addView(settingsLabel(CoPlayPreferences.phoneAddress(this)?.let { CoPlayPreferences.phoneName(this) }
            ?: getString(R.string.setup_iphone_none), AutomotiveText.BODY))
        panel.addView(button(chooseIphoneTitle(), true, ::choosePhone), matchButton())
        panel.addView(button(getString(R.string.open_bluetooth), false, ::openBluetoothSettings), matchButton(top = CoPlayActivity.CONTROL_GAP_DP))
    }
}

internal fun CoPlayActivity.appOpenActionControl(card: LinearLayout) {
    val labels = listOf(R.string.connection_open_home, R.string.default_connection_last_used,
        R.string.default_connection_wireless, R.string.default_connection_usb).map { getString(it) }
    choice(card, getString(R.string.default_connection_mode), labels, CoPlayPreferences.defaultConnectionMode(this).ordinal,
        reconnects = false) { index -> CoPlayPreferences.saveDefaultConnectionMode(this, DefaultConnectionMode.entries[index]) }
}

internal fun CoPlayActivity.setupFeaturesStep(content: LinearLayout) {
    setupTitle(content, R.string.setup_features_title, getString(R.string.setup_features_description))
    SetupGuide.features().filter { it.status != SetupGuide.Status.HIDDEN }.forEach { entry ->
        val auto = entry.feature == SetupGuide.Feature.AUTO_CONNECT
        section(content, getString(if (auto) R.string.automatic_connection else R.string.location)) { panel ->
            if (auto) appOpenActionControl(panel)
            else toggle(panel, getString(R.string.report_location_to_iphone),
                getString(R.string.sends_precise_android_location_as_carplay_gps_data_when_th),
                AirPlayPersistence.loadLocationReportingEnabled(this), save = ::onLocationReportingChanged)
            panel.addView(setupBadges(entry))
        }
    }
}

internal fun CoPlayActivity.setupBadges(entry: SetupGuide.Entry): LinearLayout = row().apply {
    if (entry.status != SetupGuide.Status.HIDDEN) {
        val tested = entry.status == SetupGuide.Status.TESTED
        addView(settingsLabel(getString(if (tested) R.string.setup_badge_tested else R.string.setup_badge_experimental),
            AutomotiveText.DETAIL, if (tested) READY else WARNING))
    }
}

internal fun CoPlayActivity.setupDoneStep(content: LinearLayout) {
    setupTitle(content, R.string.setup_done_title, getString(R.string.setup_done_description))
    content.addView(actionButton(getString(R.string.connect_phone), true) { closeSetupGuide(true) }, matchButton())
    content.addView(button(getString(R.string.settings), false) {
        setupState.setupFromSettings = true
        closeSetupGuide()
    }, matchButton(top = CoPlayActivity.CONTROL_GAP_DP))
    content.addView(button(getString(R.string.done), false) { closeSetupGuide() }, matchButton(top = CoPlayActivity.CONTROL_GAP_DP))
}

internal fun CoPlayActivity.connectionSetup(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.connection_setup))
    section(content, getString(R.string.s_1_choose_your_connection)) { panel ->
        checkHotspotOnEntry()
        wirelessLinkControls(panel)
    }
    section(content, getString(R.string.s_2_pair_your_iphone)) { panel ->
        panel.addView(settingsLabel(getString(R.string.keep_bluetooth_and_wi_fi_on_your_iphone_pair_with_the_car), AutomotiveText.BODY))
        panel.addView(button(getString(R.string.open_bluetooth), false, ::openBluetoothSettings), matchButton())
        panel.addView(button(chooseIphoneTitle(), false, ::choosePhone), matchButton())
    }
    section(content, getString(R.string.s_3_connect)) { panel ->
        panel.addView(button(getString(R.string.connect_phone), true) { connect(true) }, matchButton())
        panel.addView(button(getString(R.string.connect_with_usb), false) { connect(false) }, matchButton())
    }
}

internal fun CoPlayActivity.wifiDirectChannelLabel(channel: Int): String = when {
    channel == WifiP2pChannels.AUTO -> getString(R.string.auto)
    channel in WifiP2pChannels.bandChoices -> getString(R.string.settings_wifi_direct_auto_band, WifiP2pChannels.band(channel)?.label)
    else -> getString(R.string.wifi_direct_channel_choice, channel, getString(if (channel < 15) R.string.s_2_4_ghz else R.string.s_5_ghz))
}

internal fun CoPlayActivity.wifiDirectChannelControl(parent: LinearLayout) {
    val channels = listOf(WifiP2pChannels.AUTO) + WifiP2pChannels.bandChoices + WifiP2pChannels.channels
    val choices = channels.map(::wifiDirectChannelLabel).toTypedArray()
    fun summary() = getString(R.string.wifi_direct_channel_summary, wifiDirectChannelLabel(AirPlayPersistence.loadWifiP2pPreferredChannel(this)))
    lateinit var control: Button
    control = button(summary(), false) {
        var selection = channels.indexOf(AirPlayPersistence.loadWifiP2pPreferredChannel(this))
        appDialogBuilder().setTitle(R.string.wifi_direct_channel_title)
            .setSingleChoiceItems(choices, selection) { _, index -> selection = index }
            .setPositiveButton(R.string.save) { _, _ ->
                AirPlayPersistence.saveWifiP2pPreferredChannel(this, channels[selection])
                control.text = summary()
                markReconnectNeeded()
            }.setNegativeButton(R.string.cancel, null).show()
    }
    parent.addView(control, matchButton())
    parent.addView(choiceNote(getString(R.string.wifi_direct_channel_description)))
    parent.addView(choiceNote(getString(R.string.settings_wifi_direct_band_note)))
}

internal fun CoPlayActivity.showChannelDialog(title: String, current: Int, onApply: (Int) -> Unit) {
    val channels = AirPlayPersistence.AUDIO_CHANNELS
    var selected = current.coerceIn(channels)
    appDialogBuilder().setTitle(title)
        .setSingleChoiceItems(channels.map { it.toString() }.toTypedArray(), selected) { _, index -> selected = index }
        .setPositiveButton(R.string.save) { _, _ -> onApply(selected) }.setNegativeButton(R.string.cancel, null).show()
}

internal fun CoPlayActivity.mediaChannelControl(parent: LinearLayout) = audioChannelControl(parent, navigation = false)
internal fun CoPlayActivity.navigationChannelControl(parent: LinearLayout) = audioChannelControl(parent, navigation = true)

private fun CoPlayActivity.audioChannelControl(parent: LinearLayout, navigation: Boolean) {
    val title = getString(if (navigation) R.string.contrib_audio_home_nav_channel_label else R.string.contrib_audio_home_media_channel_label)
    fun current() = if (navigation) AirPlayPersistence.loadNavigationAudioChannel(this) else AirPlayPersistence.loadMediaAudioChannel(this)
    fun summary(value: Int) = getString(R.string.contrib_audio_home_choice_summary, title, value.toString())
    lateinit var control: Button
    control = button(summary(current()), false) {
        val previous = current()
        showChannelDialog(title, previous) { value ->
            if (navigation) applyNavigationChannel(value, previous, control, ::summary)
            else applyMediaChannel(value, previous, control, ::summary)
        }
    }
    parent.addView(control, matchButton())
    if (navigation) parent.addView(choiceNote(getString(R.string.contrib_audio_home_nav_channel_note)))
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

internal fun CoPlayActivity.wirelessLinkControls(parent: LinearLayout) {
    val savedMode = AirPlayPersistence.loadWirelessHotspotMode(this)
    val mode = if (pendingCarHotspotSetup || savedMode == WirelessHotspotMode.LOCAL_ONLY_HOTSPOT)
        WirelessHotspotMode.MANUAL else savedMode
    val modes = AirPlayPersistence.wirelessHotspotModes
    fun editSaved(lan: Boolean, select: Boolean = true) {
        askHotspotCredentials(existingWifi = lan) { name, key, security, iface ->
            if (lan) {
                AirPlayPersistence.saveExistingWifiCredentials(this, name, key)
                AirPlayPersistence.saveExistingWifiInterface(this, iface)
            } else {
                saveHotspotCredentials(name, key, security, iface)
            }
            if (select) {
                pendingCarHotspotSetup = false
                applyWirelessLink(if (lan) WirelessHotspotMode.EXISTING_WIFI else WirelessHotspotMode.MANUAL)
                markReconnectNeeded()
            } else {
                render()
                toast(getString(R.string.saved_for_your_next_connection))
            }
        }
    }
    val names = listOf(R.string.settings_built_in_car_hotspot_recommended, R.string.wifi_direct,
        R.string.existing_wifi_title).map { getString(it) }
    searchIndexSink?.addAll(names)
    fun choose(index: Int) {
        when (val selected = modes[index]) {
            WirelessHotspotMode.MANUAL -> {
                invalidateCarHotspotConfig()
                pendingCarHotspotSetup = true
                render()
                if (CarHotspotSettings.enabled(this)) handler.post { startCarHotspotOnLaunch() }
            }
            WirelessHotspotMode.EXISTING_WIFI -> editSaved(true)
            else -> { pendingCarHotspotSetup = false; applyWirelessLink(selected) }
        }
    }
    if (coordinator.screen is Screen.Settings || resources.configuration.screenWidthDp >= 850) {
        parent.addView(CoPlaySurfaceViews.createSegmentedTrack(this, palette, names, modes.indexOf(mode),
            automotive = coordinator.screen is Screen.Settings, selectOnClick = false,
            icons = listOf(R.drawable.ic_settings_hotspot, R.drawable.ic_settings_wifi, R.drawable.ic_settings_network),
            onSelected = ::choose))
    } else {
        names.forEachIndexed { index, name ->
            parent.addView(button(name, mode == modes[index]) { choose(index) }, matchButton())
        }
    }
    fun addAction(title: String, primary: Boolean = false, action: () -> Unit) =
        parent.addView(button(title, primary, action), matchButton(top = CoPlayActivity.CONTROL_GAP_DP))
    when (mode) {
        WirelessHotspotMode.WIFI_P2P -> {
            parent.addView(choiceNote(getString(R.string.hotspot_mode_p2p_desc)))
            wifiDirectChannelControl(parent)
            toggle(parent, getString(R.string.settings_wifi_direct_scan_pause), getString(R.string.settings_wifi_direct_scan_pause_description),
                AirPlayPersistence.loadWifiDirectScanPause(this)) {
                AirPlayPersistence.saveWifiDirectScanPause(this, it)
                markReconnectNeeded()
            }
            addAction(getString(R.string.open_car_wi_fi_settings), action = ::openCarClientWifiSettings)
        }
        WirelessHotspotMode.EXISTING_WIFI -> {
            parent.addView(choiceNote(getString(R.string.existing_wifi_instructions)))
            addAction(getString(R.string.existing_wifi_details)) { editSaved(true, select = false) }
            addAction(getString(R.string.open_car_wi_fi_settings), action = ::openCarClientWifiSettings)
        }
        WirelessHotspotMode.MANUAL, WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> {
            val readHotspot = if (CarHotspotConfigWrite.supported()) {
                actionButton(getString(R.string.settings_car_hotspot_config_title), false) { importCarHotspotConfig() }.apply {
                    applyAutomotiveStyle(palette, header = true)
                    isEnabled = !carHotspotConfigBusy
                }
            } else null
            parent.addView(row().apply {
                gravity = Gravity.CENTER_VERTICAL
                background = CoPlayArtwork.settingsRowSurface(context, palette)
                val inset = dp(CoPlayUiTokens.AUTOMOTIVE_INSET_DP)
                setPadding(inset, dp(CoPlayTokens.Space.gapSmall), inset, dp(CoPlayTokens.Space.gapSmall))
                minimumHeight = dp(CoPlayUiTokens.SETTINGS_ROW_MIN_HEIGHT_DP)
                addView(HomeKit.icon(context, R.drawable.ic_settings_hotspot,
                    CoPlayTokens.Icon.cardHeader, ACCENT), LinearLayout.LayoutParams(dp(CoPlayTokens.Icon.cardHeader), dp(CoPlayTokens.Icon.cardHeader)).apply {
                        marginEnd = dp(CoPlayTokens.Space.gapSmall)
                    })
                addView(column().apply {
                    addView(settingsLabel(getString(R.string.hotspot_setup), AutomotiveText.ROW_TITLE))
                    addView(settingsLabel(storedSsid().ifBlank { getString(R.string.settings_hotspot_summary) }, AutomotiveText.BODY, MUTED))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (readHotspot != null && !isCompactLayout) {
                    addView(readHotspot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(CoPlayTokens.Space.gapSmall) })
                }
            })
            if (readHotspot != null && isCompactLayout) parent.addView(readHotspot, matchButton())
            carHotspotConfigStatus?.let { parent.addView(choiceNote(getString(it))) }
            toggle(parent, getString(R.string.auto_car_hotspot_title), getString(R.string.settings_auto_hotspot_summary),
                CarHotspotSettings.enabled(this)) { enabled ->
                CarHotspotSettings.setEnabled(this, enabled)
                startupHotspotCancelled = !enabled
                if (enabled && !CarHotspotTethering.permitted(this)) {
                    hotspotStartupResult = CarHotspotTethering.Result.PERMISSION_REQUIRED
                    openWriteSettingsAccess()
                } else if (enabled) handler.post { startCarHotspotOnLaunch() } else hotspotStartupResult = null
                render()
            }
            if (carHotspotDetailsMissing()) addAction(getString(R.string.save_hotspot_details_and_use_this_mode), primary = true) { editSaved(false) }
            if (!CarHotspotTethering.permitted(this)) {
                parent.addView(choiceNote(getString(R.string.settings_write_settings_missing)))
                addAction(getString(R.string.settings_write_settings_allow), action = ::openWriteSettingsAccess)
            }
            if (hotspotStartupRunning) {
                val status = when (hotspotStartupPhase) {
                    CarHotspotSetup.Phase.STARTING -> R.string.settings_hotspot_starting
                    CarHotspotSetup.Phase.WAITING_FOR_NETWORK -> R.string.settings_hotspot_waiting_network
                    else -> R.string.settings_hotspot_checking
                }
                parent.addView(choiceNote(getString(status)))
            }
            settingsDetails(parent, R.string.settings_hotspot_more, hotspotDetailsExpanded || settingsState.settingsSearchQuery.isNotBlank(),
                { hotspotDetailsExpanded = it }) { panel ->
                panel.addView(choiceNote(getString(R.string.hotspot_mode_manual_desc)))
                panel.addView(choiceNote(getString(R.string.settings_auto_car_hotspot_system_description)))
                if (CarHotspotConfigWrite.supported()) {
                    panel.addView(button(getString(R.string.settings_hotspot_modify), false) { importCarHotspotConfig(edit = true) }, matchButton())
                    panel.addView(choiceNote(getString(R.string.settings_hotspot_modify_description)))
                }
                if (!carHotspotDetailsMissing()) {
                    panel.addView(button(getString(R.string.edit_saved_hotspot_prefix) + storedSsid(), false) { editSaved(false) }, matchButton())
                }
                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P && CarHotspotSettings.enabled(this)) {
                    toggle(panel, getString(R.string.settings_keep_car_wifi_off_title),
                        getString(R.string.settings_keep_car_wifi_off_description), CarWifiClientGuard.keepOff(this)) { keep ->
                        CarWifiClientGuard.setKeepOff(this, keep)
                        if (!keep) {
                            val app = applicationContext
                            Thread({
                                val outcome = CarWifiClientGuard.restore(app, CarPlayBackgroundSession.hasSession() || hotspotStartupRunning)
                                val message = when (outcome) {
                                    CarWifiClientGuard.Restore.NOW -> R.string.settings_keep_car_wifi_off_restored
                                    CarWifiClientGuard.Restore.NEXT_START -> R.string.settings_keep_car_wifi_off_restored_later
                                    CarWifiClientGuard.Restore.FAILED -> R.string.settings_keep_car_wifi_off_restore_failed
                                    CarWifiClientGuard.Restore.NOT_NEEDED -> null
                                }
                                handler.post { if (message != null && !isDestroyed) toast(getString(message)) }
                            }, "coplay-restore-wifi").start()
                        }
                    }
                }
                val manual = manualHotspotControls ?: ManualHotspotControls(this, {
                    connectionInUse() || hotspotProbeControls?.isBusy == true || carHotspotConfigBusy
                }, ::openCarWifiSettings, ::openWriteSettingsAccess,
                    labelFactory = { label(it, CoPlayTokens.Type.meta.toInt(), TEXT) },
                    buttonFactory = { title, click -> button(title, false, click) }).also { manualHotspotControls = it }
                panel.addView(manual.build())
            }
        }
    }
}

internal fun CoPlayActivity.askHotspotCredentials(
    existingWifi: Boolean = false,
    carCredentials: CarHotspotSavedCredentials? = null,
    done: (String, String, ManualHotspotSecurity, String) -> Unit,
) {
    val dialogContext = appDialogContext()
    val form = LinearLayout(dialogContext).apply {
        orientation = LinearLayout.VERTICAL
        val pad = dp(CoPlayTokens.Space.cardPaddingCompact)
        setPadding(pad, pad, pad, pad)
    }
    fun field(title: Int, initial: String, type: Int): EditText = EditText(dialogContext).apply {
        hint = getString(title)
        setSingleLine()
        inputType = type
        setText(initial)
        form.addView(this)
    }
    val editCar = carCredentials != null
    val title = when {
        existingWifi -> R.string.existing_wifi_details
        editCar -> R.string.settings_hotspot_modify
        else -> R.string.car_hotspot_details
    }
    val description = when {
        existingWifi -> R.string.existing_wifi_instructions
        editCar -> R.string.settings_hotspot_modify_description
        else -> R.string.settings_hotspot_manual_description
    }
    form.addView(settingsLabel(getString(description), AutomotiveText.DETAIL, MUTED))
    val name = field(if (existingWifi) R.string.existing_wifi_ssid else R.string.hotspot_name,
        if (existingWifi) AirPlayPersistence.loadExistingWifiSsid(this) else carCredentials?.ssid ?: storedSsid(), InputType.TYPE_CLASS_TEXT)
    val protectedText = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    val password = field(if (existingWifi) R.string.existing_wifi_password else R.string.hotspot_password,
        if (existingWifi) AirPlayPersistence.loadExistingWifiPassphrase(this) else carCredentials?.passphrase ?: storedPassword(), protectedText)
    form.addView(CheckBox(dialogContext).apply {
        setText(R.string.show_password)
        setOnCheckedChangeListener { _, visible ->
            password.inputType = if (visible) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else protectedText
            password.setSelection(password.length())
        }
    })
    val protectedModes = listOf(ManualHotspotSecurity.WPA2, ManualHotspotSecurity.WPA3_TRANSITION, ManualHotspotSecurity.WPA3)
    val names = listOf(R.string.wpa2, R.string.wpa3_transition, R.string.wpa3).map { getString(it) }
    var security = (carCredentials?.security ?: AirPlayPersistence.loadManualHotspotSecurity(this)).takeIf { it in protectedModes }
        ?: ManualHotspotSecurity.WPA2
    if (!existingWifi) {
        val picker = button(getString(R.string.security), false) {}
        fun refresh() {
            picker.isEnabled = password.length() > 0
            picker.text = getString(R.string.contrib_audio_home_choice_summary, getString(R.string.security),
                if (picker.isEnabled) names[protectedModes.indexOf(security)] else getString(R.string.open))
        }
        picker.setOnClickListener {
            var selected = protectedModes.indexOf(security)
            appDialogBuilder().setTitle(R.string.security)
                .setSingleChoiceItems(names.toTypedArray(), selected) { _, index -> selected = index }
                .setPositiveButton(R.string.save) { _, _ -> security = protectedModes[selected]; refresh() }
                .setNegativeButton(R.string.cancel, null).show()
        }
        refresh()
        form.addView(picker)
        password.doAfterTextChanged { refresh() }
    }
    val iface = if (editCar) null else field(if (existingWifi) R.string.settings_existing_wifi_interface else R.string.settings_hotspot_interface,
        if (existingWifi) AirPlayPersistence.loadExistingWifiInterface(this) else storedInterface(), InputType.TYPE_CLASS_TEXT)
    if (iface != null) form.addView(choiceNote(getString(if (existingWifi) R.string.settings_existing_wifi_interface_description else R.string.settings_hotspot_interface_description)))
    val warning = settingsLabel(getString(R.string.settings_hotspot_name_non_english), AutomotiveText.DETAIL, WARNING)
    form.addView(warning)
    fun updateWarning() { warning.visibility = if (!existingWifi && ManualHotspotValidation.nameMayNotReachIphone(name.text.toString())) View.VISIBLE else View.GONE }
    updateWarning()
    name.doAfterTextChanged { updateWarning() }
    val dialog = appDialogBuilder().setTitle(title).setView(ScrollView(dialogContext).apply { addView(form) })
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(if (editCar) R.string.settings_hotspot_save_to_car else R.string.save, null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val ssid = name.text.toString()
        val key = password.text.toString()
        val invalid = ManualHotspotValidation.error(ssid, key)
        if (invalid != null) {
            val invalidField = if (invalid == ManualHotspotValidation.Error.PASSWORD_LENGTH) password else name
            invalidField.error = getString(invalid.messageResource())
            invalidField.requestFocus()
        } else {
            val mode = if (key.isEmpty()) ManualHotspotSecurity.OPEN else if (existingWifi) ManualHotspotSecurity.WPA2 else security
            dialog.dismiss()
            done(ssid, key, mode, iface?.text?.toString()?.trim() ?: storedInterface())
        }
    }
}
