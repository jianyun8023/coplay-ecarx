// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import run.jianyun.coplay.update.appBuildNumber
import run.jianyun.coplay.update.appVersionName
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.children
import run.jianyun.coplay.media.MediaAudioBuffer
import run.jianyun.coplay.settings.SettingsWidgets
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens as Ui
import run.jianyun.coplay.ui.components.applyAutomotiveText
import run.jianyun.coplay.ui.home.HomeKit

internal fun CoPlayActivity.displayVersion(): String = "${appVersionName()} (v${appBuildNumber()})"

internal fun CoPlayActivity.languageSettings(content: LinearLayout) {
    filteredSection(content, SettingsSection.LANGUAGE, getString(R.string.language_section_title), R.drawable.ic_dp_language) { body ->
        val language = AppLocale.displayName(this, AppLocale.preference(this))
        body.addView(button(getString(R.string.language_app_language) + VALUE_SEPARATOR + language, false) {
            AppLocale.showPicker(this)
        })
        body.addView(choiceNote(getString(R.string.language_hint)))
    }
}

internal fun CoPlayActivity.section(
    parent: LinearLayout, title: String, icon: Int? = null, build: (LinearLayout) -> Unit,
) {
    searchIndexSink?.invoke(title)
    val panel = card().apply { tag = title }
    val heading = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        icon?.let {
            val edge = Ui.INLINE_ICON_DP + Ui.COMPACT_GAP_DP * 2
            addView(HomeKit.icon(context, it, edge, ACCENT).apply {
                val inset = dp(Ui.COMPACT_GAP_DP)
                setPadding(inset, inset, inset, inset)
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                background = CoPlaySurfaceViews.surfaceDrawable(context, palette.accentSoft, null, Ui.CONTROL_GAP_DP)
            })
        }
        addView(settingsLabel(title, AutomotiveText.SECTION_TITLE), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            if (icon != null) marginStart = dp(Ui.CONTROL_GAP_DP)
        })
        ViewCompat.setAccessibilityHeading(this, true)
    }
    panel.addView(column().apply {
        addView(heading)
        setPaddingRelative(0, 0, 0, dp(Ui.AUTOMOTIVE_GAP_DP))
    })
    build(panel)
    normalizeSpacing(panel)
    parent.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
    })
}

internal fun CoPlayActivity.audioFocusControls(parent: LinearLayout) {
    val focus = AirPlayPersistence.loadAudioFocusEnabled(this)
    val follows = AirPlayPersistence.loadNavigationFollowsIphone(this)
    val dependents = column().apply { visibility = if (focus) View.VISIBLE else View.GONE }
    if (!follows) toggle(parent, getString(R.string.contrib_audio_home_toggle_audio_focus),
        getString(R.string.contrib_audio_home_toggle_audio_focus_desc), focus) { on ->
        AirPlayPersistence.saveAudioFocusEnabled(this, on)
        dependents.visibility = if (on) View.VISIBLE else View.GONE
        markReconnectNeeded()
    }
    parent.addView(dependents)
    toggle(dependents, getString(R.string.audio_focus_auto_yield), getString(R.string.audio_focus_auto_yield_desc),
        AirPlayPersistence.loadAudioFocusAutoYield(this)) {
        AirPlayPersistence.saveAudioFocusAutoYield(this, it)
        markReconnectNeeded()
    }
    if (!follows) toggle(dependents, getString(R.string.settings_navigation_prompt_audio_focus),
        getString(R.string.settings_navigation_prompt_audio_focus_description),
        AirPlayPersistence.loadNavigationPromptAudioFocus(this)) {
        AirPlayPersistence.saveNavigationPromptAudioFocus(this, it)
        markReconnectNeeded()
    }
    toggle(parent, getString(R.string.settings_disable_media_key_audio_focus),
        getString(R.string.settings_disable_media_key_audio_focus_description),
        AirPlayPersistence.loadDisableMediaKeyAudioFocus(this)) {
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(this, it)
        markReconnectNeeded()
    }
}

internal fun CoPlayActivity.settingsDetails(
    parent: LinearLayout, title: Int, expanded: Boolean, saveExpanded: (Boolean) -> Unit, build: (LinearLayout) -> Unit,
) {
    val body = column()
    build(body)
    body.visibility = if (expanded) View.VISIBLE else View.GONE
    fun caption(open: Boolean) = getString(title) + VALUE_SEPARATOR +
        getString(if (open) R.string.settings_collapse else R.string.settings_expand)
    val trigger = button(caption(expanded), false) {}
    trigger.setOnClickListener {
        val opening = body.visibility != View.VISIBLE
        saveExpanded(opening)
        body.visibility = if (opening) View.VISIBLE else View.GONE
        trigger.text = caption(opening)
    }
    body.tag = trigger
    parent.addView(trigger, matchButton(height = CoPlayActivity.CONTROL_HEIGHT_DP))
    parent.addView(body)
}

internal fun CoPlayActivity.filteredSection(
    parent: LinearLayout, key: SettingsSection, title: String, icon: Int? = null, build: (LinearLayout) -> Unit,
) {
    if (settingsSectionFilter?.contains(key) != false) section(parent, title, icon, build)
}

internal fun CoPlayActivity.segments(
    parent: LinearLayout, title: String, options: List<String>, value: Int, save: (Int) -> Unit,
) {
    searchIndexSink?.invoke(title)
    if (title != parent.tag) parent.addView(settingsLabel(title, AutomotiveText.ROW_TITLE).apply { tag = CoPlayActivity.SEGMENT_LABEL })
    parent.addView(CoPlaySurfaceViews.createSegmentedTrack(this, palette, options, value, automotive = usesSettingsLayout,
        onSelected = save))
}

internal fun CoPlayActivity.ambientBrightnessText(level: Int): String =
    getString(R.string.settings_ambient_brightness_value, level)

internal fun CoPlayActivity.musicBufferChoice(card: LinearLayout, wireless: Boolean) {
    val presets = if (wireless) MediaAudioBuffer.wirelessPresets else MediaAudioBuffer.wiredPresets
    val labels = presets.map { millis ->
        when (millis) {
            MediaAudioBuffer.MOST_STABLE_MILLIS -> getString(R.string.s_1000_ms_most_stable)
            MediaAudioBuffer.DEFAULT_MILLIS -> getString(R.string.s_300_ms_default)
            else -> getString(R.string.settings_music_buffer_ms, millis)
        }
    }
    val title = getString(if (wireless) R.string.settings_music_buffer_wireless else R.string.settings_music_buffer_wired)
    choice(card, title, labels, presets.indexOf(AirPlayPersistence.loadMediaBufferMillis(this, wireless)), reconnects = false) {
        AirPlayPersistence.saveMediaBufferMillis(this, wireless, presets[it])
        if (AirPlayPersistence.loadWirelessEnabled(this) == wireless) markReconnectNeeded()
    }
}

internal fun CoPlayActivity.choice(
    parent: LinearLayout, title: String, options: List<String>, current: Int, reconnects: Boolean = true,
    enabled: Boolean = true, optionIcons: List<Int>? = null, save: (Int) -> Unit,
) {
    var applied = current.coerceIn(options.indices)
    fun summary() = getString(R.string.contrib_audio_home_choice_summary, title, options[applied])
    val picker = button(summary(), false) {}
    picker.isEnabled = enabled
    picker.setOnClickListener {
        var draft = applied
        val dialog = appDialogBuilder().setTitle(title)
        if (optionIcons != null) dialog.setChoiceTiles(options, optionIcons, draft) { draft = it }
        else dialog.setSingleChoiceItems(options.toTypedArray(), draft) { _, index -> draft = index }
        val reconnect = reconnects && CarPlayBackgroundSession.hasSession()
        val confirm = if (reconnect) R.string.apply_and_reconnect else R.string.save
        dialog.setNegativeButton(R.string.cancel, null).setPositiveButton(confirm) { _, _ ->
            if (draft != applied) {
                applied = draft
                picker.text = summary()
                save(applied)
                if (reconnect) connect(AirPlayPersistence.loadWirelessEnabled(this))
            }
        }.show()
    }
    parent.addView(picker, matchButton(height = CoPlayActivity.CONTROL_HEIGHT_DP))
}

internal fun CoPlayActivity.normalizeSpacing(container: LinearLayout, isCard: Boolean = true) {
    if (container.orientation != LinearLayout.VERTICAL) return
    container.children.filter { it.tag == CoPlayActivity.SPACER }.toList().forEach(container::removeView)
    val items = container.children.toList()
    val lastVisible = items.indexOfLast { it.visibility != View.GONE }
    val automotive = usesSettingsLayout
    var afterControl = false
    fun isNote(view: View?) = view is TextView && view !is Button && view.tag != CoPlayActivity.SEGMENT_LABEL
    for ((index, child) in items.withIndex()) {
        if (index == 0 && isCard && child is LinearLayout) continue
        val lp = child.layoutParams as LinearLayout.LayoutParams
        val group = child as? LinearLayout
        val nested = group?.orientation == LinearLayout.VERTICAL
        val next = items.getOrNull(index + 1)
        val control = child is Button || (group != null && group.children.any { it is android.widget.Switch })
        when {
            nested -> normalizeSpacing(requireNotNull(group), false)
            child is SettingButton -> {
                if (automotive) child.applyAutomotiveStyle(palette)
                lp.height = if (automotive || child.tag == R.string.settings_ecarx_cluster_safe_area) WRAP_CONTENT
                    else dp(CoPlayActivity.CONTROL_HEIGHT_DP)
            }
            group != null && automotive -> SettingsWidgets.applyAutomotiveSwitchRow(group, palette)
            child is TextView && child !is Button && automotive -> {
                child.applyAutomotiveText(if (child.tag == CoPlayActivity.SEGMENT_LABEL) AutomotiveText.ROW_TITLE else AutomotiveText.BODY)
                child.setPaddingRelative(child.paddingStart, 0, child.paddingEnd, 0)
            }
        }
        lp.topMargin = if (child.tag == CoPlayActivity.SEGMENT_LABEL && index > 0) dp(CoPlayActivity.NOTE_ATTACH_GAP_DP) else 0
        val gap = when {
            nested || (isCard && index == lastVisible) -> 0
            child.tag == CoPlayActivity.SEGMENT_LABEL -> CoPlayActivity.NOTE_ATTACH_GAP_DP
            isNote(child) && isNote(next) -> CoPlayActivity.NOTE_LINE_GAP_DP
            control && isNote(next) -> CoPlayActivity.NOTE_ATTACH_GAP_DP
            afterControl && isNote(child) -> CoPlayActivity.GROUP_GAP_DP
            else -> CoPlayActivity.CONTROL_GAP_DP
        }
        lp.bottomMargin = dp(gap)
        child.layoutParams = lp
        if (!isNote(child)) afterControl = control
    }
}
