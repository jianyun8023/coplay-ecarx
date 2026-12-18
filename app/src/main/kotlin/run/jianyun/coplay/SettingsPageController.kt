// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.isGone
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import run.jianyun.coplay.network.WirelessHotspotMode
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens as Ui
import run.jianyun.coplay.ui.components.applyAutomotiveText
import run.jianyun.coplay.ui.home.HomeKit
import run.jianyun.coplay.ui.settings.SettingsShell
import run.jianyun.coplay.ui.tokens.CoPlayTokens

internal data class SettingsSearchResult(val title: String, val category: SettingsCategory)

internal fun CoPlayActivity.expandedSettingsShell(header: View, categoryScroll: ScrollView): SettingsShell {
    val shell = SettingsShell(this, palette, header, reconnectBar(), settingsRail(), categoryScroll,
        ::fitSettingsRail, settingsRailFooter())
    settingsState.settingsRailScroll = shell.rail
    return shell
}

internal fun CoPlayActivity.settingsRailFooter(): View {
    val footer = row()
    val inset = dp(Ui.AUTOMOTIVE_INSET_DP)
    footer.setPaddingRelative(inset, dp(Ui.COMPACT_GAP_DP), inset, dp(Ui.COMPACT_GAP_DP))
    footer.minimumHeight = dp(Ui.HIT_TARGET_DP)
    footer.gravity = Gravity.CENTER_VERTICAL
    val diameter = dp(CoPlayTokens.Size.statusDot)
    val dot = HomeKit.statusDot(this, MUTED)
    footer.addView(dot, LinearLayout.LayoutParams(diameter, diameter))
    val title = settingsLabel("", AutomotiveText.STATUS)
    val detail = settingsLabel("", AutomotiveText.DETAIL, MUTED)
    footer.addView(column().apply {
        addView(title)
        addView(detail)
    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(Ui.COMPACT_GAP_DP) })
    val chevron = HomeKit.chevron(this, palette)
    footer.addView(chevron)
    footer.foreground = focusRing(Ui.AUTOMOTIVE_CONTROL_RADIUS_DP)
    footer.setOnClickListener { openProjection() }
    settingsState.railFooterCard = footer
    settingsState.railStatusText = title
    settingsState.railStatusSubText = detail
    settingsState.railStatusChevron = chevron
    settingsState.railStatusDot = dot
    return footer
}

internal fun CoPlayActivity.settingsRail(): LinearLayout = column().apply {
    val spacing = settingsState.settingsRailSpacing
    SettingsInformationArchitecture.primaryCategories.forEachIndexed { position, category ->
        addView(settingsRailDestination(category), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (position != 0) topMargin = dp(spacing.gapDp)
        })
    }
}

internal fun CoPlayActivity.settingsRailDestinations(): ViewGroup? {
    val wrapper = settingsState.settingsRailScroll?.getChildAt(0) as? ViewGroup
    return wrapper?.getChildAt(0) as? ViewGroup
}

internal fun CoPlayActivity.fitSettingsRail(heightPx: Int) {
    val destinations = settingsRailDestinations() ?: return
    val available = heightPx / resources.displayMetrics.density
    val spacing = SettingsLayoutPolicy.railSpacing(available, destinations.childCount)
    settingsState.settingsRailSpacing = spacing
    destinations.children.forEachIndexed { index, item ->
        item.minimumHeight = dp(spacing.itemDp)
        val lp = item.layoutParams as LinearLayout.LayoutParams
        val gap = if (index > 0) dp(spacing.gapDp) else 0
        if (lp.topMargin != gap) {
            lp.topMargin = gap
            item.layoutParams = lp
        }
    }
}

internal fun CoPlayActivity.settingsRailDestination(category: SettingsCategory): View {
    val name = settingsCategoryTitle(category)
    val selected = category == settingsCategory
    val color = if (selected) ACCENT else TEXT
    return row().apply {
        isSelected = selected
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(settingsState.settingsRailSpacing.itemDp)
        isFocusable = true
        contentDescription = getString(R.string.settings_open_category, name)
        background = CoPlaySurfaceViews.automotiveRipple(context, palette, if (selected) palette.accentSoft else Color.TRANSPARENT, null)
        foreground = focusRing(Ui.AUTOMOTIVE_CONTROL_RADIUS_DP)
        val marker = View(context).apply {
            background = CoPlaySurfaceViews.surfaceDrawable(context, color, null, CoPlayTokens.Radius.pill)
            visibility = if (selected) View.VISIBLE else View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(marker, LinearLayout.LayoutParams(dp(CoPlayTokens.Border.focusWidth), dp(Ui.ACTION_ICON_DP)).apply {
            marginStart = dp(Ui.COMPACT_GAP_DP)
            marginEnd = dp(Ui.CONTROL_GAP_DP)
        })
        addView(HomeKit.icon(context, settingsCategoryIcon(category), Ui.INLINE_ICON_DP, color).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        })
        addView(settingsLabel(name, AutomotiveText.CATEGORY, color), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dp(Ui.CONTROL_GAP_DP)
            marginEnd = dp(Ui.COMPACT_GAP_DP)
        })
        setOnClickListener { openSettingsCategory(category) }
    }
}

internal fun CoPlayActivity.settingsCategoryIcon(category: SettingsCategory): Int =
    SettingsCategoryPresentation.iconRes(category)

internal fun CoPlayActivity.settingsCategoryTitle(category: SettingsCategory): String =
    getString(SettingsCategoryPresentation.titleRes(category))

internal fun CoPlayActivity.settingsCategoryContent(content: LinearLayout) =
    renderSettingsCategory(settingsCategory, content)

private fun CoPlayActivity.renderSettingsCategory(category: SettingsCategory, content: LinearLayout) {
    when (category) {
        SettingsCategory.OVERVIEW, SettingsCategory.CONNECTION -> connectionSettings(content)
        SettingsCategory.DISPLAY -> displaySettings(content)
        SettingsCategory.NAVIGATION -> navigationSettings(content)
        SettingsCategory.AUDIO -> audioSettings(content)
        SettingsCategory.VEHICLE -> vehicleSettings(content)
        SettingsCategory.DIAGNOSTICS -> diagnosticsSettings(content)
        SettingsCategory.ABOUT -> about(content)
        SettingsCategory.ADVANCED -> advancedSettings(content)
        SettingsCategory.LANGUAGE -> categorySections(category, content)
    }
}

private fun CoPlayActivity.categorySections(category: SettingsCategory, content: LinearLayout) {
    settingsPageTitle(content, settingsCategoryTitle(category))
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(category))
}

internal fun CoPlayActivity.openSettingsCategory(category: SettingsCategory) {
    clearSettingsSearchState()
    coordinator.openSettings(category)
    render()
}

internal fun CoPlayActivity.settingsPageTitle(content: LinearLayout, title: String) {
    val heading = settingsLabel(title, AutomotiveText.PAGE_TITLE)
    ViewCompat.setAccessibilityHeading(heading, true)
    content.addView(heading, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
    })
}

internal fun CoPlayActivity.displaySettings(content: LinearLayout) = categorySections(SettingsCategory.DISPLAY, content)
internal fun CoPlayActivity.audioSettings(content: LinearLayout) = categorySections(SettingsCategory.AUDIO, content)
internal fun CoPlayActivity.vehicleSettings(content: LinearLayout) = categorySections(SettingsCategory.VEHICLE, content)
internal fun CoPlayActivity.navigationSettings(content: LinearLayout) = categorySections(SettingsCategory.NAVIGATION, content)
internal fun CoPlayActivity.diagnosticsSettings(content: LinearLayout) = categorySections(SettingsCategory.DIAGNOSTICS, content)

internal fun CoPlayActivity.nightModeChoices() = carPlayNightModeChoices(AirPlayPersistence.isEcarxHeadUnit(this))

internal fun CoPlayActivity.nightModeLabels(modes: List<CarPlayNightMode>): List<String> = modes.map {
    getString(when (it) {
        CarPlayNightMode.SYSTEM -> R.string.carplay_night_system
        CarPlayNightMode.VEHICLE -> R.string.carplay_night_vehicle
        CarPlayNightMode.AMBIENT -> R.string.carplay_night_ambient
        CarPlayNightMode.SCHEDULE -> R.string.carplay_night_schedule
        CarPlayNightMode.DAY -> R.string.carplay_night_day
        CarPlayNightMode.NIGHT -> R.string.carplay_night_night
    })
}

internal fun CoPlayActivity.currentReadiness(): SettingsReadiness = SettingsReadiness.of(
    setupError = setupError != null,
    active = CarPlayBackgroundSession.active,
    running = CarPlayBackgroundSession.hasSession(),
    wireless = AirPlayPersistence.loadWirelessEnabled(this),
    phoneChosen = CoPlayPreferences.phoneAddress(this) != null,
    hotspotSetupNeeded = AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL && carHotspotDetailsMissing(),
)

internal fun CoPlayActivity.connectionSettings(content: LinearLayout) {
    settingsPageTitle(content, settingsCategoryTitle(SettingsCategory.CONNECTION))
    val panel = card()
    content.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
    })
    settingsState.readinessCard = panel
    settingsState.renderedReadiness = null
    refreshReadiness()
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.CONNECTION))
}

internal fun CoPlayActivity.refreshReadiness() {
    val panel = settingsState.readinessCard ?: return
    val state = currentReadiness()
    if (settingsState.renderedReadiness == state) return
    settingsState.renderedReadiness = state
    val heading = when (state) {
        SettingsReadiness.SETUP_ERROR, SettingsReadiness.HOTSPOT_SETUP -> R.string.setup_needs_attention
        SettingsReadiness.CONNECTED -> R.string.carplay_connected
        SettingsReadiness.CONNECTING -> R.string.connecting_to_your_iphone
        SettingsReadiness.CHOOSE_IPHONE -> R.string.settings_choose_iphone_title
        SettingsReadiness.READY_USB, SettingsReadiness.READY_WIRELESS -> R.string.ready
    }
    val description = when (state) {
        SettingsReadiness.SETUP_ERROR -> setupError.orEmpty()
        SettingsReadiness.CHOOSE_IPHONE -> getString(R.string.settings_choose_iphone_description)
        SettingsReadiness.HOTSPOT_SETUP -> getString(R.string.save_the_name_and_password_from_the_car_s_hotspot_settings)
        SettingsReadiness.CONNECTED -> getString(R.string.settings_ready_connected)
        SettingsReadiness.CONNECTING -> getString(R.string.settings_connecting_description)
        SettingsReadiness.READY_WIRELESS -> getString(R.string.settings_ready_wireless, CoPlayPreferences.phoneName(this))
        SettingsReadiness.READY_USB -> getString(R.string.settings_ready_usb)
    }
    val line = row().apply { gravity = Gravity.CENTER_VERTICAL }
    line.addView(HomeKit.icon(this, R.drawable.ic_settings_phone, Ui.ACTION_ICON_DP, ACCENT),
        LinearLayout.LayoutParams(dp(Ui.HIT_TARGET_DP), dp(Ui.HIT_TARGET_DP)).apply {
            marginEnd = dp(Ui.AUTOMOTIVE_GAP_DP)
        })
    val copy = column().apply {
        addView(settingsLabel(getString(heading), AutomotiveText.STATUS, if (state.needsAction) WARNING else READY))
        addView(settingsLabel(description, AutomotiveText.BODY, palette.automotiveSecondaryText),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(Ui.COMPACT_GAP_DP) })
    }
    line.addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    val action = when (state) {
        SettingsReadiness.SETUP_ERROR -> actionButton(getString(R.string.settings_mfi_identity_import), true) {
            pendingMfiIdentityFile = null
            chooseMfiIdentityFiles()
        }
        SettingsReadiness.CHOOSE_IPHONE -> actionButton(getString(R.string.settings_choose_iphone_action), true, ::choosePhone)
        else -> null
    }
    action?.let {
        it.applyAutomotiveStyle(palette, header = true)
        line.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(Ui.CONTROL_GAP_DP) })
    }
    panel.removeAllViews()
    panel.addView(line)
    if (state != SettingsReadiness.CHOOSE_IPHONE) {
        val picker = button(chooseIphoneTitle(), false, ::choosePhone)
        picker.applyAutomotiveStyle(palette)
        panel.addView(picker, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(Ui.CONTROL_GAP_DP) })
    }
}

internal fun CoPlayActivity.showPermissionCheck() {
    val rows = column()
    val inset = dp(Ui.AUTOMOTIVE_INSET_DP)
    rows.setPaddingRelative(inset, dp(Ui.CONTROL_GAP_DP), inset, dp(Ui.CONTROL_GAP_DP))
    fun entry(name: String, status: Int, good: Boolean) {
        rows.addView(row().apply {
            minimumHeight = dp(Ui.ROW_MIN_HEIGHT_DP)
            gravity = Gravity.CENTER_VERTICAL
            addView(settingsLabel(name, AutomotiveText.DETAIL), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(settingsLabel(getString(status), AutomotiveText.DETAIL, if (good) READY else MUTED))
        })
    }
    fun access(name: Int, granted: Boolean) = entry(getString(name),
        if (granted) R.string.settings_permission_granted else R.string.settings_permission_denied, granted)
    fun refresh() {
        val snapshot = PermissionDiagnosticSnapshot.read(this)
        rows.removeAllViews()
        rows.addView(settingsLabel(getString(R.string.settings_permission_uid, snapshot.uid), AutomotiveText.STATUS))
        val signed = snapshot.signature == PackageManager.SIGNATURE_MATCH
        entry(getString(R.string.settings_permission_signature),
            if (signed) R.string.settings_permission_signature_match else R.string.settings_permission_signature_mismatch, signed)
        rows.addView(settingsLabel(getString(R.string.settings_permission_access), AutomotiveText.SECTION_TITLE))
        for ((key, granted) in snapshot.access) {
            val name = when (key) {
                UsbPermissionSetup.Permission.USAGE -> R.string.settings_permission_usage
                UsbPermissionSetup.Permission.OVERLAY -> R.string.settings_permission_overlay
                UsbPermissionSetup.Permission.ACCESSIBILITY -> R.string.settings_permission_usb_service
            }
            access(name, granted)
        }
        access(R.string.settings_permission_wheel_service, snapshot.wheelAllowed)
        entry(getString(R.string.settings_permission_wheel_connection),
            if (snapshot.wheelConnected) R.string.settings_permission_connected else R.string.settings_permission_disconnected,
            snapshot.wheelConnected)
        rows.addView(settingsLabel(getString(R.string.settings_permission_manifest), AutomotiveText.SECTION_TITLE))
        for ((name, state) in snapshot.permissions) {
            entry(name.removePrefix("android.permission."), when (state) {
                PermissionDiagnosticSnapshot.State.GRANTED -> R.string.settings_permission_granted
                PermissionDiagnosticSnapshot.State.DENIED -> R.string.settings_permission_denied
                PermissionDiagnosticSnapshot.State.UNKNOWN -> R.string.settings_permission_unknown
                PermissionDiagnosticSnapshot.State.UNAVAILABLE -> R.string.settings_permission_unavailable
            }, state == PermissionDiagnosticSnapshot.State.GRANTED)
        }
    }
    refresh()
    val dialog = appDialogBuilder().setTitle(R.string.settings_permission_check)
        .setView(ScrollView(appDialogContext()).apply { addView(rows) })
        .setNeutralButton(R.string.settings_permission_refresh, null)
        .setPositiveButton(R.string.close, null).show()
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { refresh() }
}

internal fun CoPlayActivity.startSettingsSearchIndex() {
    val state = settingsState
    if (state.settingsSearchIndex != null || state.settingsSearchJob?.isActive == true) return
    state.settingsSearchJob = lifecycleScope.launch {
        state.settingsSearchIndex = buildSettingsSearchIndex()
        showSettingsSearchResults()
    }
}

internal suspend fun CoPlayActivity.buildSettingsSearchIndex(): List<SettingsSearchResult> {
    val categories = SettingsInformationArchitecture.primaryCategories
    val index = linkedMapOf<String, SettingsCategory>()
    for (category in categories) index[settingsCategoryTitle(category)] = category
    for (category in categories) {
        delay(1)
        val labels = mutableListOf<String>()
        val queries = mutableListOf<Job>()
        try {
            val previousSink = searchIndexSink
            val previousJobs = settingsState.trackSearchIndexJob
            val readiness = settingsState.readinessCard
            val shown = settingsState.renderedReadiness
            val export = diagnosticsState.exportButton
            val car = carButtonCard
            val liveHotspot = manualHotspotControls
            try {
                manualHotspotControls = null
                searchIndexSink = { labels.add(it) }
                settingsState.trackSearchIndexJob = { queries.add(it) }
                renderSettingsCategory(category, column())
            } finally {
                searchIndexSink = previousSink
                settingsState.trackSearchIndexJob = previousJobs
                settingsState.readinessCard = readiness
                settingsState.renderedReadiness = shown
                diagnosticsState.exportButton = export
                carButtonCard = car
                manualHotspotControls?.close()
                manualHotspotControls = liveHotspot
            }
            queries.joinAll()
            for (label in labels) if (label.isNotBlank()) index.putIfAbsent(label, category)
        } finally {
            queries.forEach { it.cancel() }
        }
    }
    return index.map { (title, category) -> SettingsSearchResult(title, category) }
}

internal fun <T> CoPlayActivity.settingsQuery(
    parent: LinearLayout,
    read: () -> T,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    build: (LinearLayout, T) -> Unit,
) {
    val slot = column()
    parent.addView(slot)
    val sink = searchIndexSink
    val trackJob: (Job) -> Unit = settingsState.trackSearchIndexJob ?: { settingsState.settingsQueryJobs.add(it) }
    val task = lifecycleScope.launch {
        val value = withContext(dispatcher) { read() }
        val previous = searchIndexSink
        try {
            searchIndexSink = sink
            build(slot, value)
            normalizeSpacing(slot, false)
        } finally {
            searchIndexSink = previous
        }
    }
    trackJob(task)
}

internal fun CoPlayActivity.searchSettings(index: List<SettingsSearchResult>, query: String): List<SettingsSearchResult> {
    if (query.isBlank()) return emptyList()
    val locale = resources.configuration.locales[0]
    val terms = query.trim().lowercase(locale).split(Regex("\\s+"))
    return index.filter { result ->
        val text = (result.title + " " + settingsCategoryTitle(result.category)).lowercase(locale)
        terms.all(text::contains)
    }
}

internal fun CoPlayActivity.descendants(view: View): Sequence<View> = sequence {
    yield(view)
    if (view is ViewGroup) for (child in view.children) yieldAll(descendants(child))
}

internal fun CoPlayActivity.openSearchResult(result: SettingsSearchResult) {
    val state = settingsState
    setSearchKeyboard(state.settingsSearchBox, false)
    if (result.category == SettingsCategory.AUDIO) audioTuningExpanded = true
    if (result.category == SettingsCategory.CONNECTION && listOf(R.string.settings_usb_auto_takeover,
            R.string.usb_auto_confirm_title, R.string.btn_auto_apply_permissions).any { getString(it) == result.title }) {
        usbOptionsExpanded = true
    }
    openSettingsCategory(result.category)
    val scroll = state.rootScroll ?: return
    val pending = state.settingsQueryJobs.toList()
    lifecycleScope.launch {
        pending.joinAll()
        if (scroll !== state.rootScroll) return@launch
        val matches = descendants(scroll).filter { view ->
            val label = (view as? TextView)?.text?.toString()
            view.contentDescription == result.title || label == result.title || label?.startsWith(result.title + VALUE_SEPARATOR) == true
        }
        val target = matches.firstOrNull { it.isClickable }
            ?: matches.firstOrNull() ?: return@launch
        for (ancestor in generateSequence(target) { it.parent as? View }) {
            if (ancestor.isGone) (ancestor.tag as? SettingButton)?.performClick()
        }
        val button = generateSequence(target) { it.parent as? View }.takeWhile { it !== scroll }
            .firstOrNull { it.isClickable } ?: target
        scroll.doOnLayout {
            if (scroll !== state.rootScroll) return@doOnLayout
            val bounds = Rect()
            button.getDrawingRect(bounds)
            scroll.offsetDescendantRectToMyCoords(button, bounds)
            scroll.smoothScrollTo(0, (bounds.top - dp(Ui.CONTROL_GAP_DP)).coerceAtLeast(0))
            button.requestFocus()
            button.isPressed = true
            button.postDelayed({ button.isPressed = false }, CoPlayActivity.SEARCH_HIGHLIGHT_MILLIS)
        }
    }
}

internal fun CoPlayActivity.settingsSearchField(compact: Boolean): EditText {
    val box = SettingsSearchEditText(this)
    box.apply {
        inputType = InputType.TYPE_CLASS_TEXT
        setSingleLine()
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        hint = getString(R.string.settings_search_hint)
        contentDescription = getString(R.string.settings_search)
        setTextColor(TEXT)
        setHintTextColor(palette.automotiveSecondaryText)
        applyAutomotiveText(if (compact) AutomotiveText.DETAIL else AutomotiveText.CURRENT_VALUE)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        background = CoPlaySurfaceViews.surfaceDrawable(context, palette.panel, palette.border, CoPlayTokens.Radius.pill)
        val inset = dp(if (compact) Ui.CONTROL_GAP_DP else Ui.AUTOMOTIVE_INSET_DP)
        setPaddingRelative(inset, 0, inset, 0)
        val iconSize = dp(Ui.INLINE_ICON_DP)
        val icon = context.getDrawable(R.drawable.ic_dp_search)?.mutate()?.apply {
            setBounds(0, 0, iconSize, iconSize)
            setTint(palette.automotiveSecondaryText)
        }
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawablePadding = dp(Ui.COMPACT_GAP_DP)
        setText(settingsState.settingsSearchQuery)
        setSelection(length())
        doAfterTextChanged { onSettingsSearchChanged(this) }
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                setSearchKeyboard(this, false)
                showSettingsSearchResults()
                true
            } else false
        }
    }
    settingsState.settingsSearchBox = box
    box.doOnLayout {
        if (settingsState.settingsSearchBox !== box) return@doOnLayout
        if (settingsState.settingsSearchRestoreFocus) {
            settingsState.settingsSearchRestoreFocus = false
            box.requestFocus()
            setSearchKeyboard(box, true)
        }
        showSettingsSearchResults()
    }
    return box
}

internal fun CoPlayActivity.onSettingsSearchChanged(box: EditText) {
    if (box !== settingsState.settingsSearchBox) return
    settingsState.settingsSearchQuery = box.text.toString()
    if (settingsState.settingsSearchQuery.isNotBlank()) startSettingsSearchIndex()
    showSettingsSearchResults()
}

internal fun CoPlayActivity.settingsSearchResults(): List<SettingsSearchResult> =
    searchSettings(settingsState.settingsSearchIndex.orEmpty(), settingsState.settingsSearchQuery)

internal fun CoPlayActivity.showSettingsSearchResults() {
    val state = settingsState
    val anchor = state.settingsSearchBox ?: return
    state.settingsSearchPopup?.dismiss()
    state.settingsSearchPopup = null
    if (!state.settingsSearchExpanded || state.settingsSearchQuery.isBlank() ||
        state.settingsSearchIndex == null || !anchor.isAttachedToWindow || anchor.width == 0) return
    val list = column()
    val results = settingsSearchResults()
    if (results.isEmpty()) {
        val empty = settingsLabel(getString(R.string.settings_search_empty), AutomotiveText.BODY, MUTED)
        val inset = dp(Ui.AUTOMOTIVE_INSET_DP)
        empty.setPadding(inset, inset, inset, inset)
        list.addView(empty)
    } else {
        for (result in results) {
            if (list.childCount > 0) list.addView(CoPlaySurfaceViews.dividerView(this, palette))
            list.addView(settingsSearchRow(result))
        }
    }
    val scroller = ScrollView(this).apply { addView(list) }
    val popup = PopupWindow(scroller, anchor.width, WRAP_CONTENT, false).apply {
        setBackgroundDrawable(CoPlayArtwork.cardSurface(this@showSettingsSearchResults, palette))
        isOutsideTouchable = false
        inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
        elevation = dp(Ui.COMPACT_GAP_DP).toFloat()
    }
    state.settingsSearchPopup = popup
    positionSettingsSearchResults(anchor, popup)
}

internal fun CoPlayActivity.positionSettingsSearchResults(box: EditText, popup: PopupWindow) {
    val gap = dp(CoPlayActivity.SETTINGS_SEARCH_RESULTS_GAP_DP)
    val cap = dp(if (isCompactLayout) CoPlayActivity.SETTINGS_SEARCH_RESULTS_SHORT_HEIGHT_DP
        else CoPlayActivity.SETTINGS_SEARCH_RESULTS_HEIGHT_DP)
    val maxHeight = minOf(cap, popup.getMaxAvailableHeight(box, gap))
    if (maxHeight <= 0 || box.width <= 0) return
    popup.contentView.measure(View.MeasureSpec.makeMeasureSpec(box.width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
    val height = popup.contentView.measuredHeight
    if (popup.isShowing) popup.update(box, 0, gap, box.width, height)
    else {
        popup.width = box.width
        popup.height = height
        popup.showAsDropDown(box, 0, gap)
    }
}

internal fun CoPlayActivity.settingsSearchRow(result: SettingsSearchResult): View = column().apply {
    val horizontal = dp(Ui.AUTOMOTIVE_INSET_DP)
    val vertical = dp(Ui.COMPACT_GAP_DP)
    setPaddingRelative(horizontal, vertical, horizontal, vertical)
    minimumHeight = dp(Ui.HIT_TARGET_DP)
    gravity = Gravity.CENTER_VERTICAL
    background = CoPlaySurfaceViews.automotiveRipple(context, palette, Color.TRANSPARENT, null)
    foreground = focusRing(Ui.AUTOMOTIVE_CONTROL_RADIUS_DP)
    addView(settingsLabel(result.title, AutomotiveText.ROW_TITLE))
    val category = settingsCategoryTitle(result.category)
    if (category != result.title) addView(settingsLabel(category, AutomotiveText.DETAIL, ACCENT))
    isFocusable = true
    setOnClickListener { openSearchResult(result) }
}

internal fun CoPlayActivity.closeSettingsSearch() {
    setSearchKeyboard(settingsState.settingsSearchBox, false)
    clearSettingsSearchState()
    render()
    window.decorView.findViewWithTag<View>(CoPlayActivity.SETTINGS_SEARCH_BUTTON_TAG)?.requestFocus()
}

internal fun CoPlayActivity.clearSettingsSearchState() {
    settingsState.apply {
        settingsSearchJob?.cancel()
        settingsSearchJob = null
        settingsSearchIndex = null
        settingsSearchExpanded = false
        settingsSearchRestoreFocus = false
        settingsSearchQuery = ""
        settingsSearchPopup?.dismiss()
        settingsSearchPopup = null
        settingsSearchBox = null
    }
}

internal fun CoPlayActivity.setSearchKeyboard(view: View?, show: Boolean) {
    if (view == null) return
    val keyboard = getSystemService(InputMethodManager::class.java)
    if (show) keyboard?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    else keyboard?.hideSoftInputFromWindow(view.windowToken, 0)
}
