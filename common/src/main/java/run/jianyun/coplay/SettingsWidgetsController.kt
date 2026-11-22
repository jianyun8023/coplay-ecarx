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
import run.jianyun.coplay.ui.components.applyAutomotiveText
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

    internal fun CoPlayActivity.displayVersion() = "${appVersionName()} (v${appBuildNumber()})"
    internal fun CoPlayActivity.languageSettings(content: LinearLayout) {
        filteredSection(content, SettingsSection.LANGUAGE,
            getString(R.string.language_section_title), R.drawable.ic_dp_language) { card ->
            card.addView(label(getString(R.string.language_hint), 14, MUTED))
            val current = AppLocale.preference(this)
            val languageButton = button("${getString(R.string.language_app_language)} · ${AppLocale.displayName(this, current)}", false) { }
            languageButton.setOnClickListener { AppLocale.showPicker(this) }
            card.addView(languageButton, matchButton(12, 60))
        }
    }

    internal fun CoPlayActivity.section(parent: LinearLayout, title: String, icon: Int? = null, build: (LinearLayout) -> Unit) {
        searchIndexSink?.add(title)
        val automotive = page == "settings"
        val card = card().apply {
            tag = title
            if (automotive) background = CoPlaySurfaceViews.surfaceDrawable(this@section, palette.surface,
                radiusDp = CoPlayUiTokens.AUTOMOTIVE_CARD_RADIUS_DP)
        }
        val headingGroup = column().apply { setPadding(0, 0, 0, dp(14)) }
        val heading = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(12)) }
        val iconSize = dp(if (automotive) CoPlayUiTokens.INLINE_ICON_DP else 22)
        if (icon != null) heading.addView(ImageView(this).apply {
            setImageResource(icon); imageTintList = ColorStateList.valueOf(ACCENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(iconSize, iconSize).apply {
            marginEnd = dp(if (automotive) CoPlayUiTokens.CONTROL_GAP_DP else 10)
        })
        heading.addView(
            if (automotive) settingsLabel(title, AutomotiveText.SECTION_TITLE).apply {
                ViewCompat.setAccessibilityHeading(this, true)
            } else label(title, 18, TEXT, true,
                centreGlyphs = icon != null && usesChineseGlyphAlignment(resources.configuration.locales[0].language, title)),
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        headingGroup.addView(heading)
        headingGroup.addView(CoPlaySurfaceViews.dividerView(this, palette))
        card.addView(headingGroup)
        build(card)
        if (automotive) normalizeSpacing(card)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(if (automotive) CoPlayUiTokens.AUTOMOTIVE_INSET_DP else CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
        })
    }
    internal fun CoPlayActivity.audioFocusControls(parent: LinearLayout) {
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

    internal fun CoPlayActivity.settingsDetails(parent: LinearLayout, title: Int, expanded: Boolean,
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
        parent.addView(control, matchButton(CoPlayActivity.SETTINGS_BLOCK_GAP_DP, CoPlayActivity.CONTROL_HEIGHT_DP))
        parent.addView(details)
    }

    internal fun CoPlayActivity.filteredSection(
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
    internal fun CoPlayActivity.reconnectingToggle(parent: LinearLayout, title: String, description: String,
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

    internal fun CoPlayActivity.segments(parent: LinearLayout, title: String, options: List<String>, value: Int, save: (Int) -> Unit) {
        searchIndexSink?.add(title)
        val automotive = page == "settings"
        val redundantHeading = parent.tag == title
        if (!redundantHeading) {
            parent.addView((if (automotive) settingsLabel(title, AutomotiveText.ROW_TITLE) else label(title, 15, TEXT, true)).apply {
                tag = CoPlayActivity.SEGMENT_LABEL
            }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(CoPlayActivity.CONTROL_GAP_DP)
            })
        }
        val track = CoPlaySurfaceViews.createSegmentedTrack(
            context = this,
            palette = palette,
            options = options,
            selectedIndex = value,
            compact = isCompactLayout,
            automotive = automotive,
            onSelected = save,
        )
        parent.addView(track, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(if (redundantHeading) 0 else CoPlayActivity.NOTE_ATTACH_GAP_DP)
        })
    }

    // Save music rhythm only after the vehicle audio interface is reachable.
    internal fun CoPlayActivity.ambientBrightnessText(level: Int): String =
        if (level <= 0) getString(R.string.settings_ambient_minimum) else getString(R.string.settings_ambient_brightness_value, level)

    internal fun CoPlayActivity.musicBufferChoice(card: LinearLayout, wireless: Boolean) {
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
    internal fun CoPlayActivity.choice(parent: LinearLayout, title: String, options: List<String>, current: Int, reconnects: Boolean = true,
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


    /**
     * One vertical rhythm for every card, whatever margins each control builder chose:
     * buttons are one height with one gap, a note under a button closes its group with a larger gap,
     * and the last item adds nothing to the card's own padding.
     */
    internal fun CoPlayActivity.normalizeSpacing(container: LinearLayout, isCard: Boolean = true) {
        if (container.orientation != LinearLayout.VERTICAL) return
        for (i in container.childCount - 1 downTo 0) {
            if (container.getChildAt(i).tag == CoPlayActivity.SPACER) container.removeViewAt(i)
        }
        fun isNote(view: View?) = view is TextView && view !is Button && view.tag != CoPlayActivity.SEGMENT_LABEL
        fun isToggleRow(view: View?) = view is LinearLayout && view.orientation == LinearLayout.HORIZONTAL &&
            (0 until view.childCount).any { view.getChildAt(it) is Switch }
        fun isControl(view: View?) = view is Button || isToggleRow(view)
        val automotive = page == "settings"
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
                    if (automotive && child is SettingButton) child.applyAutomotiveStyle(palette)
                    lp.height = if (automotive || child.tag == R.string.settings_ecarx_cluster_safe_area)
                        ViewGroup.LayoutParams.WRAP_CONTENT else dp(CoPlayActivity.CONTROL_HEIGHT_DP)
                    lp.topMargin = 0
                    lp.bottomMargin = dp(if (isNote(next)) CoPlayActivity.NOTE_ATTACH_GAP_DP else CoPlayActivity.CONTROL_GAP_DP)
                }
                // Toggle rows carried their own vertical padding, which doubled the gap after a button.
                isToggleRow(child) -> {
                    if (!automotive || !SettingsWidgets.applyAutomotiveSwitchRow(child as LinearLayout, palette)) {
                        child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                    } else lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    lp.topMargin = 0
                    lp.bottomMargin = dp(if (isNote(next)) CoPlayActivity.NOTE_ATTACH_GAP_DP else CoPlayActivity.CONTROL_GAP_DP)
                }
                child is TextView -> {
                    if (child.tag == CoPlayActivity.SEGMENT_LABEL) {
                        child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                        lp.topMargin = if (i > 1) dp(CoPlayActivity.NOTE_ATTACH_GAP_DP) else 0
                        lp.bottomMargin = dp(CoPlayActivity.NOTE_ATTACH_GAP_DP)
                    } else {
                        if (automotive) {
                            child.applyAutomotiveText(AutomotiveText.BODY)
                            if (child.currentTextColor == MUTED) child.setTextColor(palette.automotiveSecondaryText)
                        }
                        if (!isNote(previous)) noteFollowsButton = isControl(previous)
                        child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                        lp.topMargin = 0
                        // Lines of one note stay together; the gap after the last line closes the group.
                        lp.bottomMargin = dp(when {
                            isNote(next) -> CoPlayActivity.NOTE_LINE_GAP_DP
                            noteFollowsButton -> CoPlayActivity.GROUP_GAP_DP
                            else -> CoPlayActivity.CONTROL_GAP_DP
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
                i > 0 || !isCard -> { lp.topMargin = 0; lp.bottomMargin = dp(CoPlayActivity.CONTROL_GAP_DP) }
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
