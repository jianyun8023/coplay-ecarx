package run.jianyun.coplay

import run.jianyun.coplay.connection.reportLabel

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
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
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

    internal fun CoPlayActivity.advancedSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_engineering_lab))
        val caution = card().apply {
            addView(label(getString(R.string.settings_advanced_caution_title), 18, WARNING, true))
            addView(label(getString(R.string.settings_advanced_caution_description), 14, MUTED).apply {
                setPadding(0, dp(6), 0, 0)
            })
        }
        content.addView(caution, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP) })
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.ADVANCED))
    }

    internal fun CoPlayActivity.renderSections(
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


    internal fun CoPlayActivity.about(content: LinearLayout) {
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
            segments(card, getString(R.string.widget_style),
                listOf(getString(R.string.app_name), getString(R.string.widget_style_factory)),
                if (AirPlayPersistence.factoryWidgetStyle(this)) 1 else 0) { index ->
                AirPlayPersistence.saveFactoryWidgetStyle(this, index == 1)
                NavigationWidgetUpdater.refresh(this)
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
                label(getString(R.string.open_source_attribution), 15, MUTED),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            licenseRow.addView(
                compactActionButton(getString(R.string.settings_open_source_licenses), primary = false) {
                    val files = assets.list("licenses").orEmpty().sorted().toTypedArray()
                    appDialogBuilder().setTitle(R.string.settings_open_source_licenses)
                        .setItems(files) { _, index ->
                            val text = assets.open("licenses/${files[index]}").bufferedReader().use { it.readText() }
                            val body = label(text, 14, TEXT).apply {
                                setPadding(dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP),
                                    dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP))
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
            addView(ImageView(this@about).apply {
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
        content.addView(labBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(CoPlayActivity.CONTROL_GAP_DP) })
    }

    internal fun CoPlayActivity.openBackup(from: SettingsCategory = SettingsCategory.ABOUT) {
        backupOpenedFrom = from
        page = "backup"
        render()
    }

    internal fun CoPlayActivity.backup(content: LinearLayout) {
        val preferredPrefix = when (AirPlayPersistence.loadWirelessHotspotMode(this)) {
            WirelessHotspotMode.WIFI_P2P -> "p2p"
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> "ap"
            WirelessHotspotMode.MANUAL, WirelessHotspotMode.EXISTING_WIFI -> "wlan"
        }
        val addresses = SettingsBackupServer.addressCandidates(preferredPrefix)
        // The same page serves both; opened from Diagnostics, it says what the driver came for.
        val forReport = backupOpenedFrom == SettingsCategory.DIAGNOSTICS
        settingsPageTitle(content, getString(if (forReport) R.string.settings_report_on_phone else R.string.backup_title))
        var endpoint = backupEndpoint
        if ((backupServer == null || endpoint == null) && addresses.isEmpty()) {
            content.addView(space(CoPlayActivity.SETTINGS_BLOCK_GAP_DP))
            content.addView(settingsLabel(getString(R.string.backup_no_network), AutomotiveText.BODY, MUTED))
            return
        }
        if (backupServer == null || endpoint == null) {
            val created = SettingsBackupServer(
                page = backupPageHtml(),
                export = { SettingsBackupCodec.export(this, appVersionName()) },
                import = { document ->
                    SettingsBackupCodec.import(this, document).also {
                        if (it.applied > 0) NavigationWidgetUpdater.refresh(this)
                    }
                },
                report = { diagnosticReportText(applicationContext, setupReady = setupError == null, connectionPhase = connectionMachine.phase.reportLabel()).toByteArray(Charsets.UTF_8) },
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
                content.addView(space(CoPlayActivity.SETTINGS_BLOCK_GAP_DP))
                content.addView(settingsLabel(getString(R.string.backup_no_network), AutomotiveText.BODY, MUTED))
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
        content.addView(space(CoPlayActivity.SETTINGS_BLOCK_GAP_DP))
        content.addView(card().apply {
            addView(settingsLabel(getString(if (forReport) R.string.settings_report_on_phone_hint else R.string.backup_page_hint), AutomotiveText.BODY, MUTED))
            addView(qr, LinearLayout.LayoutParams(dp(240) + dp(24), dp(240) + dp(24)).apply {
                topMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP); gravity = Gravity.CENTER_HORIZONTAL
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

    internal fun CoPlayActivity.authenticationSetupError(target: MfiTarget): String? =
        runCatching { CoPlayBootstrap.ensure(this, target) }.exceptionOrNull()?.let {
            android.util.Log.e("CoPlaySetup", "CarPlay authentication could not be loaded", it)
            getString(if (it is MfiIdentityStore.Missing) R.string.setup_error_auth_missing else R.string.setup_error_auth)
        }

    internal fun CoPlayActivity.chooseMfiIdentityFiles() {
        launchCarButtonImagePicker(
            openDocument = { mfiIdentityDocumentPicker.launch(arrayOf("*/*")) },
            getContent = { mfiIdentityContentPicker.launch("*/*") },
            documentPickerIsSystem = documentPickerIsSystem(),
        ).onFailure { toast(getString(R.string.settings_mfi_identity_no_picker)) }
    }

    internal fun CoPlayActivity.importMfiIdentity(picked: List<Uri>) {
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

    internal fun CoPlayActivity.stopBackupServer() {
        backupServer?.stop()
        backupServer = null
        backupEndpoint = null
        backupSummary = null
    }

    internal fun CoPlayActivity.backupPageHtml(): ByteArray = assets.open("settings-backup.html").use { it.readBytes() }

    internal fun CoPlayActivity.updateRow(): View {
        val container = column().apply { setPadding(0, dp(12), 0, 0) }
        updates.updateMessage?.let { container.addView(label(it, 14, MUTED)) }
        updates.updateRelease?.takeIf { updates.updateStage != CoPlayUpdates.Stage.IDLE && updates.updateStage != CoPlayUpdates.Stage.CHECKING }?.let { release ->
            container.addView(label(getString(R.string.settings_update_notes_title, release.tagName), 16, TEXT, true))
            container.addView(label(release.notes.ifBlank { getString(R.string.settings_update_notes_empty) }, 14, MUTED)
                .apply { setPadding(0, dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), 0, 0) })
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

    internal fun CoPlayActivity.installedNotesRow(card: LinearLayout) {
        val build = appBuildNumber()
        val notes = UpdateAvailability.installedNotes(this, build)
        if (!updates.installedNotesShown || (notes == null && !updates.installedNotesLoading)) {
            if (updates.installedNotesShown) {
                card.addView(label(getString(R.string.settings_installed_notes_failed), 14, WARNING)
                    .apply { setPadding(0, dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), 0, 0) })
            }
            card.addView(button(getString(R.string.settings_installed_notes), false) { updates.showInstalledNotes() },
                matchButton(CoPlayActivity.SETTINGS_BLOCK_GAP_DP, 60))
            return
        }
        card.addView(label(getString(R.string.settings_update_notes_title, "v$build"), 16, TEXT, true)
            .apply { setPadding(0, dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), 0, 0) })
        val text = notes?.ifBlank { getString(R.string.settings_update_notes_empty) }
            ?: getString(R.string.settings_installed_notes_loading)
        card.addView(label(text, 14, MUTED).apply { setPadding(0, dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), 0, 0) })
    }

    internal fun CoPlayActivity.updateSourceChoice(card: LinearLayout) {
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
            .apply { setPadding(0, dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), 0, 0) })
    }

    internal fun CoPlayActivity.openAvailableUpdate(release: UpdateRelease) {
        updates.updateRelease = release
        updates.updateMessage = null
        updates.updateStage = CoPlayUpdates.Stage.AVAILABLE
        page = "settings"
        settingsCategory = SettingsCategory.ABOUT
        render()
    }

    internal fun CoPlayActivity.scheduleBackgroundUpdateChecks() {
        runCatching { BackgroundUpdateScheduler.schedule(applicationContext) }
            .onFailure { Log.i("CoPlay-Update", "background update scheduling unavailable", it) }
    }
