// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import run.jianyun.coplay.update.CoPlayUpdates
import run.jianyun.coplay.update.appBuildNumber
import run.jianyun.coplay.update.appVersionName
import android.net.Uri
import android.text.util.Linkify
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import run.jianyun.coplay.CoPlayActivity.Companion.CONTROL_GAP_DP
import run.jianyun.coplay.CoPlayActivity.Companion.CONTROL_HEIGHT_DP
import run.jianyun.coplay.CoPlayActivity.Companion.SETTINGS_BLOCK_GAP_DP
import run.jianyun.coplay.backup.SettingsBackupCodec
import run.jianyun.coplay.backup.SettingsBackupEndpoint
import run.jianyun.coplay.backup.SettingsBackupServer
import run.jianyun.coplay.backup.SettingsQrCode
import run.jianyun.coplay.connection.reportLabel
import run.jianyun.coplay.orchestration.MfiTarget
import run.jianyun.coplay.network.WirelessHotspotMode
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.home.HomeKit
import run.jianyun.coplay.ui.tokens.CoPlayTokens as Tokens
import run.jianyun.coplay.update.BackgroundUpdateScheduler
import run.jianyun.coplay.update.UpdateAvailability
import run.jianyun.coplay.update.UpdateMirror
import run.jianyun.coplay.update.UpdateRelease
import java.io.IOException
import java.net.URI

internal fun CoPlayActivity.advancedSettings(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.settings_engineering_lab))
    val caution = card().apply {
        addView(settingsLabel(getString(R.string.settings_advanced_caution_title), AutomotiveText.STATUS, WARNING))
        addView(settingsLabel(getString(R.string.settings_advanced_caution_description), AutomotiveText.BODY, MUTED),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(Tokens.Space.gapHairline) })
    }
    content.addView(caution, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = dp(SETTINGS_BLOCK_GAP_DP)
    })
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.ADVANCED))
}

internal fun CoPlayActivity.renderSections(content: LinearLayout, sections: Set<SettingsSection>) {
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
    section(content, getString(R.string.about_ecarx_edition_version, displayVersion()), R.drawable.ic_dp_about) { panel ->
        panel.addView(label(getString(R.string.an_independent_carplay_receiver_for_android_head_units_wir), 15, MUTED))
        if (UpdateAvailability.enabled(this)) {
            val idle = updates.updateStage in setOf(CoPlayUpdates.Stage.IDLE, CoPlayUpdates.Stage.FAILED)
            if (idle && updates.updateMessage == null && !updates.installedNotesShown) {
                val actionRow = row()
                actionRow.addView(compactActionButton(getString(R.string.update_check), false) {
                    updates.checkForUpdates()
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                actionRow.addView(compactActionButton(getString(R.string.settings_installed_notes), false) {
                    updates.showInstalledNotes()
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginStart = dp(CONTROL_GAP_DP)
                })
                panel.addView(actionRow)
            } else {
                panel.addView(updateRow())
                installedNotesRow(panel)
            }
            updateSourceChoice(panel)
            toggle(
                panel,
                getString(R.string.settings_background_update_checks),
                getString(R.string.settings_background_update_checks_description),
                UpdateAvailability.backgroundChecksEnabled(this),
            ) { enabled ->
                UpdateAvailability.saveBackgroundChecksEnabled(this, enabled)
            }
        }
    }

    val appearanceTitle = getString(R.string.settings_app_appearance)
    section(content, appearanceTitle, R.drawable.ic_dp_display) { panel ->
        val appearances = listOf(AppAppearance.AUTO, AppAppearance.DARK, AppAppearance.LIGHT)
        val appearanceLabels = listOf(
            getString(R.string.settings_app_appearance_auto),
            getString(R.string.settings_app_appearance_dark),
            getString(R.string.settings_app_appearance_light),
        )
        segments(panel, appearanceTitle, appearanceLabels, appearances.indexOf(AirPlayPersistence.loadAppAppearance(this))) {
            AirPlayPersistence.saveAppAppearance(this, appearances[it])
            rememberLaunchAppearance()
            handler.post { checkForAppearanceChange() }
        }
        segments(
            panel,
            getString(R.string.widget_style),
            listOf(getString(R.string.app_name), getString(R.string.widget_style_factory)),
            if (AirPlayPersistence.factoryWidgetStyle(this)) 1 else 0,
        ) {
            AirPlayPersistence.saveFactoryWidgetStyle(this, it == 1)
            NavigationWidgetUpdater.refresh(this)
        }
    }

    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.ABOUT))

    fun descriptionAction(description: Int, actionTitle: Int, action: () -> Unit): LinearLayout = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(settingsLabel(getString(description), AutomotiveText.BODY, MUTED), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(compactActionButton(getString(actionTitle), false, action), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = dp(SETTINGS_BLOCK_GAP_DP)
        })
    }
    section(content, getString(R.string.backup_title), R.drawable.ic_dp_advanced) { panel ->
        panel.addView(descriptionAction(R.string.backup_open_description, R.string.backup_open) { openBackup() })
    }
    section(content, getString(R.string.made_possible_by_open_source), R.drawable.ic_dp_about) { panel ->
        panel.addView(descriptionAction(R.string.open_source_attribution, R.string.settings_open_source_licenses) {
            val files = assets.list("licenses").orEmpty().sorted()
            appDialogBuilder().setTitle(R.string.settings_open_source_licenses)
                .setItems(files.toTypedArray()) { _, index ->
                    val name = files[index]
                    val text = assets.open("licenses/$name").bufferedReader().use { it.readText() }
                    val document = settingsLabel(text, AutomotiveText.DETAIL).apply {
                        val padding = dp(SETTINGS_BLOCK_GAP_DP)
                        setPadding(padding, padding, padding, padding)
                        setTextIsSelectable(true)
                        Linkify.addLinks(this, Linkify.WEB_URLS)
                    }
                    appDialogBuilder().setTitle(name)
                        .setView(ScrollView(appDialogContext()).apply { addView(document) })
                        .setPositiveButton(R.string.close, null)
                        .show()
                }
                .setPositiveButton(R.string.close, null)
                .show()
        })
    }

    val engineering = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Tokens.Space.cardPaddingCompact), dp(14), dp(Tokens.Space.gapSmall), dp(14))
        background = rounded(SURFACE, BORDER)
        val icon = HomeKit.icon(context, R.drawable.ic_dp_advanced, Tokens.Icon.inline, MUTED).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(icon, LinearLayout.LayoutParams(dp(Tokens.Icon.inline), dp(Tokens.Icon.inline)).apply { marginEnd = dp(CONTROL_GAP_DP) })
        addView(settingsLabel(getString(R.string.settings_advanced_caution_title), AutomotiveText.DETAIL, MUTED), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(compactActionButton(getString(R.string.settings_engineering_lab), false) {
            openSettingsCategory(SettingsCategory.ADVANCED)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(CONTROL_GAP_DP) })
    }
    content.addView(engineering, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(CONTROL_GAP_DP) })
}

internal fun CoPlayActivity.openBackup(from: SettingsCategory = SettingsCategory.ABOUT) {
    backupOpenedFrom = from
    page = "backup"
    render()
}

internal fun CoPlayActivity.backup(content: LinearLayout) {
    val batch = diagnosticsState.laneTransfer
    val reportPage = backupOpenedFrom == SettingsCategory.DIAGNOSTICS
    val title = when {
        batch != null -> R.string.lane_samples_export
        reportPage -> R.string.settings_report_on_phone
        else -> R.string.backup_title
    }
    val hint = when {
        batch != null -> R.string.lane_samples_download_hint
        reportPage -> R.string.settings_report_on_phone_hint
        else -> R.string.backup_page_hint
    }
    val landing = if (reportPage) "#report" else ""
    settingsPageTitle(content, getString(title))
    val preferred = when (AirPlayPersistence.loadWirelessHotspotMode(this)) {
        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> "ap"
        else -> "wlan"
    }
    val addresses = SettingsBackupServer.addressCandidates(preferred)
    val currentServer = backupServer
    val currentEndpoint = backupEndpoint
    fun noNetwork() {
        content.addView(space(SETTINGS_BLOCK_GAP_DP))
        content.addView(settingsLabel(getString(R.string.backup_no_network), AutomotiveText.BODY, MUTED))
    }
    if (addresses.isEmpty()) {
        noNetwork()
        return
    }

    val server: SettingsBackupServer
    val endpoint: SettingsBackupEndpoint
    if (currentServer != null && currentEndpoint != null) {
        server = currentServer
        endpoint = currentEndpoint
    } else {
        val app = applicationContext
        val version = appVersionName()
        val codePage = app.assets.open("settings-code.html").use { it.readBytes() }
        val candidate = if (batch != null) SettingsBackupServer(
            page = laneMaterialPage(batch), laneTransfer = batch, codePage = codePage,
        ) else SettingsBackupServer(
            page = backupPageHtml(),
            export = { SettingsBackupCodec.export(app, version) },
            import = { bytes ->
                SettingsBackupCodec.import(app, bytes).also { if (it.applied > 0) NavigationWidgetUpdater.refresh(app) }
            },
            report = {
                diagnosticReportText(app, setupReady = setupError == null, connectionPhase = connectionMachine.phase.reportLabel())
                    .toByteArray(Charsets.UTF_8)
            },
            codePage = codePage,
        )
        candidate.landing = landing
        candidate.onCodeEntryClosed = {
            handler.post { if (!isFinishing && !isDestroyed && backupServer === candidate) render() }
        }
        candidate.onIdle = {
            handler.post {
                if (isFinishing || isDestroyed || backupServer !== candidate) return@post
                stopBackupServer()
                openSettingsCategory(backupOpenedFrom)
            }
        }
        candidate.onImported = { outcome ->
            handler.post {
                if (isFinishing || isDestroyed) return@post
                backupSummary = if (outcome.invalid) getString(R.string.backup_import_invalid)
                    else getString(R.string.backup_summary, outcome.applied, outcome.skipped)
                if (!outcome.invalid && outcome.applied > 0) markReconnectNeeded()
                render()
            }
        }
        val started = candidate.start()
        if (started == null) {
            candidate.stop()
            noNetwork()
            return
        }
        server = candidate
        endpoint = started
        backupServer = server
        backupEndpoint = endpoint
        backupSummary = null
    }
    server.landing = landing

    val address = addresses.first()
    val qrSide = dp(240)
    val imageSide = qrSide + dp(Tokens.Space.cardPaddingV)
    val qr = SettingsQrCode.encode(endpoint.url(address) + landing, qrSide)
    val panel = card().apply {
        addView(settingsLabel(getString(hint), AutomotiveText.BODY, MUTED).apply { gravity = Gravity.CENTER })
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(qr)
        }, LinearLayout.LayoutParams(imageSide, imageSide).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(SETTINGS_BLOCK_GAP_DP)
        })
        backupSummary?.let {
            addView(settingsLabel(it, AutomotiveText.BODY).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(SETTINGS_BLOCK_GAP_DP) })
        }
        val codeHint = if (server.codeEntryOpen) {
            getString(R.string.backup_type_address, endpoint.typedAddress(address), endpoint.code.chunked(3).joinToString(" "))
        } else {
            getString(R.string.backup_code_entry_closed)
        }
        addView(settingsLabel(codeHint, AutomotiveText.CURRENT_VALUE).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(SETTINGS_BLOCK_GAP_DP) })
        if (addresses.size > 1) {
            val alternates = addresses.drop(1).joinToString("\n") { getString(R.string.backup_other_addresses, it) }
            addView(settingsLabel(alternates, AutomotiveText.DETAIL, MUTED).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(SETTINGS_BLOCK_GAP_DP) })
        }
    }
    content.addView(space(SETTINGS_BLOCK_GAP_DP))
    content.addView(panel)
}

internal fun CoPlayActivity.authenticationSetupError(target: MfiTarget): String? =
    runCatching { CoPlayBootstrap.ensure(this, target) }.exceptionOrNull()?.let { failure ->
        Log.w("CoPlayActivity", "Could not load the CarPlay authentication identity", failure)
        getString(if (failure is MfiIdentityStore.Missing) R.string.setup_error_auth_missing else R.string.setup_error_auth)
    }

internal fun CoPlayActivity.chooseMfiIdentityFiles() {
    launchCarButtonImagePicker(
        openDocument = { mfiIdentityDocumentPicker.launch(arrayOf("*/*")) },
        getContent = { mfiIdentityContentPicker.launch("*/*") },
        documentPickerIsSystem = documentPickerIsSystem(),
    ).onFailure { toast(getString(R.string.settings_mfi_identity_no_picker)) }
}

internal fun CoPlayActivity.importMfiIdentity(picked: List<Uri>) {
    val files = (listOfNotNull(pendingMfiIdentityFile) + picked).distinct()
    pendingMfiIdentityFile = null
    if (picked.isEmpty()) return
    when (files.size) {
        1 -> {
            pendingMfiIdentityFile = files.single()
            toast(getString(R.string.settings_mfi_identity_pick_other))
            chooseMfiIdentityFiles()
        }
        2 -> {
            Thread({
                val imported = runCatching {
                    val bytes = files.map { uri ->
                        val input = contentResolver.openInputStream(uri) ?: throw IOException("Identity file is unavailable")
                        MfiIdentityStore.readBounded(input)
                    }
                    MfiIdentityStore.import(noBackupFilesDir, bytes[0], bytes[1])
                }
                handler.post {
                    if (isFinishing || isDestroyed) return@post
                    imported.onSuccess {
                        CoPlayBootstrap.invalidate()
                        setupError = authenticationSetupError(AirPlayPersistence.loadMfiTarget(this))
                        toast(getString(R.string.settings_mfi_identity_imported))
                        markReconnectNeeded()
                        render()
                    }.onFailure {
                        Log.w("CoPlayActivity", "Could not import the CarPlay authentication identity", it)
                        toast(getString(R.string.settings_mfi_identity_import_failed))
                    }
                }
            }, "coplay-mfi-import").start()
        }
        else -> toast(getString(R.string.settings_mfi_identity_pick_two))
    }
}

internal fun CoPlayActivity.stopBackupServer() {
    diagnosticsState.laneTransfer = null
    backupServer?.stop()
    backupServer = null
    backupEndpoint = null
    backupSummary = null
}

internal fun CoPlayActivity.backupPageHtml(): ByteArray =
    assets.open("settings-backup.html").use { it.readBytes() }

internal fun CoPlayActivity.updateRow(): View {
    val stage = updates.updateStage
    val message = updates.updateMessage
    val release = updates.updateRelease
    return column().apply {
        setPadding(0, dp(CONTROL_GAP_DP), 0, 0)
        if (message != null) addView(label(message, 14, MUTED))
        if (release != null && stage != CoPlayUpdates.Stage.IDLE && stage != CoPlayUpdates.Stage.CHECKING) {
            addView(label(getString(R.string.settings_update_notes_title, release.tagName), 16, TEXT, bold = true))
            val notes = release.notes.ifBlank { getString(R.string.settings_update_notes_empty) }
            addView(label(notes, 14, MUTED), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(SETTINGS_BLOCK_GAP_DP)
            })
        }

        when (stage) {
            CoPlayUpdates.Stage.IDLE, CoPlayUpdates.Stage.FAILED ->
                addView(button(getString(R.string.update_check), false) { updates.checkForUpdates() },
                    matchButton(top = if (message == null) 0 else Tokens.Space.gapTiny, height = CONTROL_HEIGHT_DP))
            CoPlayUpdates.Stage.CHECKING -> addView(label(getString(R.string.update_checking), 14, MUTED))
            CoPlayUpdates.Stage.AVAILABLE ->
                addView(button(getString(R.string.update_download), true) { updates.downloadUpdate() },
                    matchButton(top = Tokens.Space.gapTiny, height = CONTROL_HEIGHT_DP))
            CoPlayUpdates.Stage.DOWNLOADING ->
                addView(label(getString(R.string.update_downloading, updates.updateProgress ?: 0), 14, MUTED))
            CoPlayUpdates.Stage.VERIFYING -> addView(label(getString(R.string.update_verifying), 14, MUTED))
            CoPlayUpdates.Stage.READY -> {
                addView(button(getString(R.string.update_install, release?.tagName.orEmpty()), true) { updates.installUpdate() },
                    matchButton(top = Tokens.Space.gapTiny, height = CONTROL_HEIGHT_DP))
                updates.updateSavedPath?.let {
                    addView(label(getString(R.string.update_saved_to, it), 13, MUTED),
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(Tokens.Space.gapTiny) })
                }
            }
        }
    }
}

internal fun CoPlayActivity.installedNotesRow(card: LinearLayout) {
    val build = appBuildNumber()
    val notes = UpdateAvailability.installedNotes(this, build)
    if (!updates.installedNotesShown || (notes == null && !updates.installedNotesLoading)) {
        if (updates.installedNotesShown) {
            card.addView(label(getString(R.string.settings_installed_notes_failed), 14, WARNING),
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(SETTINGS_BLOCK_GAP_DP) })
        }
        card.addView(button(getString(R.string.settings_installed_notes), false) { updates.showInstalledNotes() },
            matchButton(top = SETTINGS_BLOCK_GAP_DP, height = CONTROL_HEIGHT_DP))
        return
    }

    card.addView(label(getString(R.string.settings_update_notes_title, "v$build"), 16, TEXT, bold = true),
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(SETTINGS_BLOCK_GAP_DP) })
    val caption = notes?.ifBlank { getString(R.string.settings_update_notes_empty) }
        ?: getString(R.string.settings_installed_notes_loading)
    card.addView(label(caption, 14, MUTED), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = dp(SETTINGS_BLOCK_GAP_DP)
    })
}

internal fun CoPlayActivity.updateSourceChoice(card: LinearLayout) {
    val custom = UpdateAvailability.customMirror(this)
    val routes = (listOf(UpdateMirror.AUTO, UpdateMirror.DIRECT) + UpdateMirror.BUILT_IN + listOfNotNull(custom)).distinct()
    val options = routes.map { route ->
        when (route) {
            UpdateMirror.AUTO -> getString(R.string.settings_update_source_auto)
            UpdateMirror.DIRECT -> getString(R.string.settings_update_source_direct)
            else -> URI(route).host
        }
    } + getString(R.string.settings_update_source_custom)
    val selected = routes.indexOf(UpdateAvailability.mirror(this)).coerceAtLeast(0)

    choice(card, getString(R.string.settings_update_source), options, selected, reconnects = false) { option ->
        val route = routes.getOrNull(option)
        if (route != null) {
            UpdateAvailability.saveMirror(this, route)
            updates.updateRoute = null
        } else {
            textInput(getString(R.string.settings_update_source_custom), custom ?: "https://", secret = false) { input ->
                val prefix = UpdateMirror.normalize(input)
                if (prefix == null) {
                    toast(getString(R.string.settings_update_source_invalid))
                } else {
                    UpdateAvailability.saveMirror(this, prefix)
                    updates.updateRoute = null
                }
                render()
            }
        }
    }
    card.addView(label(getString(R.string.settings_update_source_description), 14, MUTED),
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(SETTINGS_BLOCK_GAP_DP) })
}

internal fun CoPlayActivity.openAvailableUpdate(release: UpdateRelease) {
    updates.updateRelease = release
    updates.updateMessage = null
    updates.updateStage = CoPlayUpdates.Stage.AVAILABLE
    openSettingsCategory(SettingsCategory.ABOUT)
}

internal fun CoPlayActivity.scheduleBackgroundUpdateChecks() = BackgroundUpdateScheduler.scheduleAsync(this)
