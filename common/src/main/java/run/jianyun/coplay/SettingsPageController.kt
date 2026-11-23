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
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.ui.components.CockpitAmbientGlowView
import run.jianyun.coplay.ui.components.CockpitHeroMedallionView
import run.jianyun.coplay.ui.components.CoPlayArtwork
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
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.applyAutomotiveText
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

    internal fun CoPlayActivity.expandedSettingsShell(header: View, categoryScroll: ScrollView) = SettingsShell(
        context = this,
        palette = palette,
        header = header,
        reconnect = reconnectBar(),
        destinations = settingsRail(),
        pane = categoryScroll,
        railHeightChanged = ::fitSettingsRail,
        railFooter = settingsRailFooter(),
    ).also { settingsState.settingsRailScroll = it.rail }

    internal fun CoPlayActivity.settingsRailFooter(): View = column().apply {
        setPadding(dp(12), dp(10), dp(12), dp(12))
        val pill = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(CoPlayUiTokens.HIT_TARGET_DP)
            setPadding(dp(14), dp(10), dp(12), dp(10))
            foreground = focusRing(12)
            val dot = View(this@settingsRailFooter).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(MUTED)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { settingsState.railStatusDot = it }
            val textCol = column().apply {
                val primary = settingsLabel(getString(R.string.settings_rail_status_standby), AutomotiveText.STATUS, palette.automotiveSecondaryText).also { settingsState.railStatusText = it }
                val sub = settingsLabel("", AutomotiveText.DETAIL, palette.automotiveSecondaryText).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    visibility = View.GONE
                }.also { settingsState.railStatusSubText = it }
                addView(primary)
                addView(sub)
            }
            val chevron = ImageView(this@settingsRailFooter).apply {
                setImageResource(R.drawable.ic_dp_chevron)
                imageTintList = ColorStateList.valueOf(READY)
                visibility = View.GONE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { settingsState.railStatusChevron = it }
            addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(10) })
            addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chevron, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(6) })
            setOnClickListener {
                if (CarPlayBackgroundSession.hasSession()) openProjection()
            }
        }.also { settingsState.railFooterCard = it }
        addView(pill, LinearLayout.LayoutParams(-1, -2))
    }

    internal fun CoPlayActivity.settingsRail(): LinearLayout = column().apply {
        if (!isExpandedSettingsLayout) {
            background = CoPlayArtwork.cardSurface(this@settingsRail, palette)
            setPaddingRelative(dp(CoPlayUiTokens.CONTROL_GAP_DP), dp(CoPlayUiTokens.CONTROL_GAP_DP),
                dp(CoPlayUiTokens.CONTROL_GAP_DP), dp(CoPlayUiTokens.CONTROL_GAP_DP))
        }
        val categories = SettingsInformationArchitecture.primaryCategories
        categories.forEachIndexed { index, category ->
            addView(settingsRailDestination(category).apply {
                minimumHeight = dp(settingsState.settingsRailSpacing.itemDp)
            }, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = if (index == categories.lastIndex) 0 else dp(settingsState.settingsRailSpacing.gapDp)
            })
        }
    }

    internal fun CoPlayActivity.settingsRailDestinations(): ViewGroup? =
        ((settingsState.settingsRailScroll?.getChildAt(0) as? ViewGroup)?.getChildAt(0)) as? ViewGroup

    /** Use the measured viewport; preserve the hit targets and scroll if the labels need more room. */
    internal fun CoPlayActivity.fitSettingsRail(heightPx: Int) {
        val destinations = settingsRailDestinations() ?: return
        val spacing = SettingsLayoutPolicy.railSpacing(heightPx / resources.displayMetrics.density, destinations.childCount)
        if (spacing == settingsState.settingsRailSpacing) return
        settingsState.settingsRailSpacing = spacing
        for (index in 0 until destinations.childCount) {
            val destination = destinations.getChildAt(index)
            destination.minimumHeight = dp(spacing.itemDp)
            destination.layoutParams = (destination.layoutParams as LinearLayout.LayoutParams).apply {
                bottomMargin = if (index == destinations.childCount - 1) 0 else dp(spacing.gapDp)
            }
        }
    }

    internal fun CoPlayActivity.settingsRailDestination(category: SettingsCategory): View {
        val selected = settingsCategory == category || category == SettingsCategory.ABOUT &&
            settingsCategory in setOf(SettingsCategory.ADVANCED, SettingsCategory.DIAGNOSTICS, SettingsCategory.LANGUAGE)
        val title = settingsCategoryTitle(category)
        return row().apply {
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isSelected = selected
            foreground = focusRing(CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
            contentDescription = getString(R.string.settings_open_category, title)
            background = CoPlaySurfaceViews.automotiveRipple(this@settingsRailDestination, palette,
                fill = if (selected) palette.accentSoft else Color.TRANSPARENT,
                stroke = if (selected) palette.railSelectedOutline else null)
            val gap = dp(CoPlayUiTokens.CONTROL_GAP_DP)
            val verticalPadding = dp(CoPlayUiTokens.COMPACT_GAP_DP)
            setPaddingRelative(verticalPadding, verticalPadding, gap, verticalPadding)
            addView(View(this@settingsRailDestination).apply {
                background = GradientDrawable().apply {
                    setColor(if (selected) ACCENT else Color.TRANSPARENT)
                    cornerRadius = dp(2).toFloat()
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(4), dp(34)).apply { marginEnd = gap })
            val iconSize = dp(CoPlayUiTokens.INLINE_ICON_DP)
            addView(ImageView(this@settingsRailDestination).apply {
                setImageResource(settingsCategoryIcon(category))
                imageTintList = ColorStateList.valueOf(if (selected) ACCENT else TEXT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = gap })
            addView(settingsLabel(title, AutomotiveText.CATEGORY, if (selected) ACCENT else TEXT).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(0, -2, 1f))
            setOnClickListener { openSettingsCategory(category) }
        }
    }

    internal fun CoPlayActivity.settingsCategoryIcon(category: SettingsCategory): Int =
        SettingsCategoryPresentation.iconRes(category)

    internal fun CoPlayActivity.settingsCategoryTitle(category: SettingsCategory): String =
        getString(SettingsCategoryPresentation.titleRes(category))

    internal fun CoPlayActivity.settingsCategoryContent(content: LinearLayout) {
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

    internal fun CoPlayActivity.currentReadiness() = SettingsReadiness.of(
        setupError = setupError != null,
        active = CarPlayBackgroundSession.active,
        running = CarPlayBackgroundSession.hasSession(),
        wireless = AirPlayPersistence.loadWirelessEnabled(this),
        phoneChosen = CoPlayPreferences.phoneAddress(this) != null,
        hotspotSetupNeeded = AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            carHotspotDetailsMissing(),
    )

    internal fun CoPlayActivity.refreshReadiness() {
        val card = settingsState.readinessCard ?: return
        val state = currentReadiness()
        if (state == settingsState.renderedReadiness) return
        settingsState.renderedReadiness = state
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
        textCol.addView(settingsLabel(title, AutomotiveText.STATUS, tint))
        textCol.addView(settingsLabel(detail, AutomotiveText.BODY, palette.automotiveSecondaryText).apply {
            setPadding(0, dp(CoPlayUiTokens.COMPACT_GAP_DP), 0, 0)
        })
        bannerRow.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
        val action = when (state) {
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
            btn.applyAutomotiveStyle(palette, header = true)
            bannerRow.addView(
                btn,
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(CoPlayUiTokens.AUTOMOTIVE_GAP_DP) },
            )
        }
        card.addView(bannerRow)
        if (state != SettingsReadiness.CHOOSE_IPHONE) {
            val phone = button(chooseIphoneTitle(), false) { choosePhone() }.apply {
                applyAutomotiveStyle(palette)
            }
            card.addView(phone, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
            })
        }
    }

    internal fun CoPlayActivity.openSettingsCategory(category: SettingsCategory) {
        setSearchKeyboard(settingsState.settingsSearchBox, false)
        clearSettingsSearchState()
        settingsCategory = category
        render()
    }

    internal fun CoPlayActivity.settingsPageTitle(content: LinearLayout, title: String) {
        content.addView(settingsLabel(title, AutomotiveText.PAGE_TITLE).apply {
            ViewCompat.setAccessibilityHeading(this, true)
        })
        content.addView(space(CoPlayUiTokens.AUTOMOTIVE_INSET_DP))
    }

    internal fun CoPlayActivity.connectionSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.connection))
        val readiness = card()
        settingsState.readinessCard = readiness
        settingsState.renderedReadiness = null
        refreshReadiness()
        content.addView(readiness, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP) })
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.CONNECTION))
    }

    internal fun CoPlayActivity.displaySettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_display))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.DISPLAY))
    }

    internal fun CoPlayActivity.nightModeChoices() = carPlayNightModeChoices(AirPlayPersistence.isEcarxHeadUnit(this))

    internal fun CoPlayActivity.nightModeLabels(modes: List<CarPlayNightMode>) = modes.map { mode ->
        getString(when (mode) {
            CarPlayNightMode.SYSTEM -> R.string.carplay_night_system
            CarPlayNightMode.AMBIENT -> R.string.carplay_night_ambient
            CarPlayNightMode.VEHICLE -> R.string.carplay_night_vehicle
            CarPlayNightMode.DAY -> R.string.carplay_night_day
            CarPlayNightMode.NIGHT -> R.string.carplay_night_night
            CarPlayNightMode.SCHEDULE -> R.string.carplay_night_schedule
        })
    }

    internal fun CoPlayActivity.audioSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.audio))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.AUDIO))
    }

    internal fun CoPlayActivity.navigationSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_navigation_cluster))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.NAVIGATION))
    }

    internal fun CoPlayActivity.vehicleSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.settings_vehicle_controls))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.VEHICLE))
    }

    internal fun CoPlayActivity.diagnosticsSettings(content: LinearLayout) {
        settingsPageTitle(content, getString(R.string.diagnostics))
        renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.DIAGNOSTICS))
    }

    internal fun CoPlayActivity.showPermissionCheck() {
        val body = column().apply { setPadding(dp(CoPlayActivity.GROUP_GAP_DP), dp(CoPlayActivity.CONTROL_GAP_DP), dp(CoPlayActivity.GROUP_GAP_DP), dp(CoPlayActivity.CONTROL_GAP_DP)) }
        fun refresh() {
            body.removeAllViews()
            fun row(title: String, value: String, color: Int) {
                body.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(CoPlayActivity.NOTE_LINE_GAP_DP), 0, dp(CoPlayActivity.NOTE_LINE_GAP_DP))
                    addView(label(title, 16, TEXT), LinearLayout.LayoutParams(0, -2, 1f))
                    addView(label(value, 16, color), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(CoPlayActivity.SETTINGS_CONTROL_INSET_DP) })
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
            body.addView(label(getString(R.string.settings_permission_access), 18, TEXT).apply { setPadding(0, dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), 0, dp(CoPlayActivity.NOTE_ATTACH_GAP_DP)) })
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
            body.addView(label(getString(R.string.settings_permission_manifest), 18, TEXT).apply { setPadding(0, dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), 0, dp(CoPlayActivity.NOTE_ATTACH_GAP_DP)) })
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
    internal suspend fun CoPlayActivity.buildSettingsSearchIndex(): List<SettingsSearchResult> {
        // Category names first, so a card that only links to a category cannot claim its name.
        val categories = SettingsInformationArchitecture.primaryCategories
        val index = categories.associateByTo(linkedMapOf(), ::settingsCategoryTitle)
        for (category in categories) {
            val selected = settingsCategory
            val liveReadiness = settingsState.readinessCard
            val liveRenderedReadiness = settingsState.renderedReadiness
            val liveExport = diagnosticsState.exportButton
            val liveCarButton = carButtonCard
            val titles = mutableListOf(settingsCategoryTitle(category))
            val jobs = mutableListOf<Job>()
            try {
                settingsCategory = category
                searchIndexSink = titles
                settingsState.searchIndexJobs = jobs
                settingsCategoryContent(column())
            } finally {
                searchIndexSink = null
                settingsState.searchIndexJobs = null
                settingsCategory = selected
                settingsState.readinessCard = liveReadiness
                settingsState.renderedReadiness = liveRenderedReadiness
                diagnosticsState.exportButton = liveExport
                carButtonCard = liveCarButton
            }
            jobs.joinAll()
            titles.forEach { index.putIfAbsent(it, category) }
            delay(16)
        }
        return index.map { SettingsSearchResult(it.key, it.value) }
    }

    internal fun CoPlayActivity.startSettingsSearchIndex() {
        if (settingsState.settingsSearchIndex != null || settingsState.settingsSearchJob?.isActive == true) return
        settingsState.settingsSearchJob = lifecycleScope.launch {
            settingsState.settingsSearchIndex = buildSettingsSearchIndex()
            showSettingsSearchResults()
        }
    }

    internal fun <T> CoPlayActivity.settingsQuery(parent: LinearLayout, read: () -> T, build: (LinearLayout, T) -> Unit) {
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
        (settingsState.searchIndexJobs ?: settingsState.settingsQueryJobs).add(job)
    }

    internal fun CoPlayActivity.searchSettings(index: List<SettingsSearchResult>, query: String): List<SettingsSearchResult> {
        val words = query.trim().lowercase(Locale.getDefault()).split(Regex("\\s+")).filter(String::isNotEmpty)
        if (words.isEmpty()) return emptyList()
        return index.filter { result ->
            val haystack = "${result.title} ${settingsCategoryTitle(result.category)}".lowercase(Locale.getDefault())
            words.all(haystack::contains)
        }
    }

    internal fun CoPlayActivity.openSearchResult(result: SettingsSearchResult) {
        setSearchKeyboard(settingsState.settingsSearchBox, false)
        clearSettingsSearchState()
        if (result.category == SettingsCategory.AUDIO) audioTuningExpanded = true
        if (result.category == SettingsCategory.CONNECTION && listOf(
                R.string.settings_usb_auto_takeover, R.string.usb_auto_confirm_title, R.string.btn_auto_apply_permissions,
            ).any { result.title == getString(it) }) usbOptionsExpanded = true
        openSettingsCategory(result.category)
        val scroll = settingsState.rootScroll ?: return
        lifecycleScope.launch {
            settingsState.settingsQueryJobs.toList().joinAll()
            if (settingsState.rootScroll !== scroll) return@launch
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
                handler.postDelayed({ target.isPressed = false }, CoPlayActivity.SEARCH_HIGHLIGHT_MILLIS)
            }
        }
    }

    internal fun CoPlayActivity.descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    /**
     * The settings header search box; matches drop down under it as the driver types.
     * Indexing leaves this editor and its keyboard input connection in place.
     */
    internal fun CoPlayActivity.settingsSearchField(compact: Boolean): EditText = SettingsSearchEditText(this).apply {
        settingsState.settingsSearchBox = this
        setSingleLine()
        hint = getString(R.string.settings_search_hint)
        contentDescription = getString(R.string.settings_search)
        applyAutomotiveText(AutomotiveText.BODY)
        setTextColor(TEXT)
        setHintTextColor(palette.automotiveSecondaryText)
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
        isFocusableInTouchMode = settingsState.settingsSearchRestoreFocus
        setText(settingsState.settingsSearchQuery)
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
            if (settingsState.settingsSearchBox === this && settingsState.settingsSearchPopup?.isShowing == true) {
                positionSettingsSearchResults(this, settingsState.settingsSearchPopup!!)
            }
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = view.viewTreeObserver.addOnGlobalLayoutListener(followWindow)
            override fun onViewDetachedFromWindow(view: View) = view.viewTreeObserver.removeOnGlobalLayoutListener(followWindow)
        })
        if (settingsState.settingsSearchRestoreFocus) {
            settingsState.settingsSearchRestoreFocus = false
            post {
                if (settingsState.settingsSearchBox !== this) return@post
                requestFocus()
                setSearchKeyboard(this, true)
                showSettingsSearchResults()
            }
        }
    }

    internal fun CoPlayActivity.onSettingsSearchChanged(box: EditText) {
        if (box !== settingsState.settingsSearchBox) return
        settingsState.settingsSearchQuery = box.text.toString()
        if (settingsState.settingsSearchQuery.isEmpty()) {
            // Keep this search's index when the query is cleared. Closing search invalidates it.
            settingsState.settingsSearchPopup?.dismiss()
            return
        }
        if (settingsState.settingsSearchIndex != null) {
            showSettingsSearchResults()
            return
        }
        startSettingsSearchIndex()
    }

    internal fun CoPlayActivity.settingsSearchResults(): List<SettingsSearchResult> =
        settingsState.settingsSearchIndex?.let { searchSettings(it, settingsState.settingsSearchQuery) }.orEmpty()

    internal fun CoPlayActivity.showSettingsSearchResults() {
        val box = settingsState.settingsSearchBox ?: return
        if (settingsState.settingsSearchIndex == null || settingsState.settingsSearchQuery.isBlank() || !box.isAttachedToWindow) {
            settingsState.settingsSearchPopup?.dismiss()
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
        val existing = settingsState.settingsSearchPopup?.takeIf { it.isShowing }
        val scroll = (existing?.contentView as? ScrollView) ?: ScrollView(this)
        scroll.removeAllViews()
        scroll.addView(list)
        if (existing != null) {
            positionSettingsSearchResults(box, existing)
            return
        }
        settingsState.settingsSearchPopup = PopupWindow(scroll, box.width, 0, false).apply {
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

    internal fun CoPlayActivity.positionSettingsSearchResults(box: EditText, popup: PopupWindow) {
        val visible = android.graphics.Rect()
        box.getWindowVisibleDisplayFrame(visible)
        val location = IntArray(2)
        box.getLocationOnScreen(location)
        val top = location[1] + box.height + dp(CoPlayActivity.SETTINGS_SEARCH_RESULTS_GAP_DP)
        val width = minOf(box.width, visible.width())
        val maxHeight = minOf(
            visible.bottom - top,
            dp(if (resources.configuration.screenHeightDp < 600)
                CoPlayActivity.SETTINGS_SEARCH_RESULTS_SHORT_HEIGHT_DP else CoPlayActivity.SETTINGS_SEARCH_RESULTS_HEIGHT_DP),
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

    internal fun CoPlayActivity.settingsSearchRow(result: SettingsSearchResult): View = column().apply {
        val category = settingsCategoryTitle(result.category)
        isClickable = true
        isFocusable = true
        contentDescription = "${result.title}, $category"
        foreground = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), null, null), focusRing(12)))
        minimumHeight = dp(CoPlayUiTokens.SETTINGS_ROW_MIN_HEIGHT_DP)
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(CoPlayUiTokens.CONTROL_GAP_DP), dp(CoPlayUiTokens.COMPACT_GAP_DP),
            dp(CoPlayUiTokens.CONTROL_GAP_DP), dp(CoPlayUiTokens.COMPACT_GAP_DP))
        addView(settingsLabel(result.title, AutomotiveText.ROW_TITLE))
        addView(settingsLabel(category, AutomotiveText.BODY, palette.automotiveSecondaryText))
        setOnClickListener { openSearchResult(result) }
    }

    internal fun CoPlayActivity.closeSettingsSearch() {
        val box = settingsState.settingsSearchBox
        setSearchKeyboard(box, false)
        clearSettingsSearchState()
        box?.clearFocus()
        render()
        descendants(window.decorView).firstOrNull { it.tag == CoPlayActivity.SETTINGS_SEARCH_BUTTON_TAG }?.requestFocus()
    }

    internal fun CoPlayActivity.clearSettingsSearchState() {
        settingsState.settingsSearchJob?.cancel()
        settingsState.settingsSearchJob = null
        settingsState.settingsSearchQuery = ""
        settingsState.settingsSearchExpanded = false
        settingsState.settingsSearchIndex = null
        settingsState.settingsSearchRestoreFocus = false
        settingsState.settingsSearchPopup?.dismiss()
    }

    internal fun CoPlayActivity.setSearchKeyboard(view: View?, show: Boolean) {
        view ?: return
        val keyboard = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        if (show) keyboard.showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        else keyboard.hideSoftInputFromWindow(view.windowToken, 0)
    }
