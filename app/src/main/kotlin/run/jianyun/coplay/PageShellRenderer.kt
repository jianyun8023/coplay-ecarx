// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import run.jianyun.coplay.navigation.Screen
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.home.HomeViewState
import run.jianyun.coplay.ui.theme.CoPlayTheme
import run.jianyun.coplay.ui.tokens.CoPlayTokens

internal fun CoPlayActivity.focusLabel(view: View): String? =
    descendants(view).filterIsInstance<TextView>().map { it.text.toString() }.firstOrNull(String::isNotBlank)

internal fun CoPlayActivity.render() = render(appearanceOnly = false)

internal fun CoPlayActivity.render(appearanceOnly: Boolean, preferredFocusTag: Any? = null) {
    val state = settingsState
    val screen = coordinator.screen
    connectionMachine.observe(CarPlayBackgroundSession.active, CarPlayBackgroundSession.hasSession(),
        projectionRequested, setupError != null)
    AppLocale.enforce(this)
    refreshAppearance()
    applyWindowAppearance()
    if (!appearanceOnly) cancelKeyLearning()
    if (state.renderedPage == Screen.Backup.id && screen != Screen.Backup) stopBackupServer()
    if (screen != Screen.Connection && screen != Screen.Setup && screen != Screen.Settings(SettingsCategory.CONNECTION)) {
        hotspotEntryChecked = false
    }
    val samePage = state.renderedPage == page
    val samePane = samePage && (screen !is Screen.Settings || screen.category == state.renderedSettingsCategory)
    val bodyY = if (samePane) state.pendingScrollY ?: state.rootScroll?.scrollY ?: 0 else 0
    val railY = if (samePage) state.pendingRailScrollY ?: state.settingsRailScroll?.scrollY ?: 0 else 0
    val focused = currentFocus?.takeIf { appearanceOnly }?.let {
        CoPlayActivity.FocusSnapshot(it.tag, it.contentDescription?.toString(), focusLabel(it))
    }
    val railFocus = samePage && (state.pendingRailFocus || state.settingsRailScroll?.hasFocus() == true)
    val searchFocus = state.settingsSearchRestoreFocus || state.settingsSearchBox?.hasFocus() == true
    state.pendingScrollY = bodyY
    state.pendingRailScrollY = railY
    state.pendingRailFocus = railFocus
    state.settingsSearchRestoreFocus = searchFocus
    state.settingsQueryJobs.forEach { it.cancel() }
    state.settingsQueryJobs.clear()
    state.settingsSearchPopup?.dismiss()
    state.settingsSearchPopup = null
    state.settingsSearchBox = null
    if (screen !is Screen.Settings) clearSettingsSearchState()
    state.rootScroll = null
    state.settingsRailScroll = null
    state.reconnectBar = null
    state.railStatusDot = null
    state.railStatusText = null
    state.railStatusSubText = null
    state.railStatusChevron = null
    state.railFooterCard = null
    state.readinessCard = null
    state.renderedReadiness = null
    diagnosticsState.exportButton = null
    carButtonCard = null
    homeState = HomeViewState()
    if (screen != Screen.Home) homeVehicle.bindCard(null)
    sessionState.connectButton = null
    sessionState.disconnectButton = null
    sessionState.lastRunning = null

    val root = column().apply { setBackgroundColor(BG) }
    if (screen == Screen.Home) {
        home(root)
    } else {
        val content = column()
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        state.rootScroll = scroll
        val compact = isCompactLayout
        val header = if (usesSettingsLayout) settingsHeader(compact) else standardHeader(compact)
        val rail = screen is Screen.Settings && isExpandedSettingsLayout
        if (rail) {
            content.setPadding(0, 0, 0, dp(CoPlayTokens.Space.gapSmall))
            root.addView(expandedSettingsShell(header, scroll), MATCH_PARENT, MATCH_PARENT)
        } else {
            if (usesSettingsLayout) root.addView(header) else content.addView(header)
            root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            val pad = dp(if (compact) CoPlayTokens.Space.gapSmall else CoPlayTokens.Space.pageH)
            content.setPaddingRelative(pad, dp(if (compact) 10 else 24), pad, pad)
        }
        when (screen) {
            is Screen.Settings -> {
                if (!rail) {
                    content.addView(reconnectBar())
                    content.addView(settingsRail())
                }
                settingsCategoryContent(content)
            }
            Screen.Setup -> setupGuide(content, root)
            Screen.Connection -> connectionSetup(content)
            Screen.Backup -> backup(content)
            Screen.CarPlayStarting -> {
                content.gravity = Gravity.CENTER
                content.addView(ImageView(this).apply { setImageResource(R.drawable.ic_coplay) },
                    dp(CoPlayTokens.Size.brandBadge), dp(CoPlayTokens.Size.brandBadge))
                content.addView(settingsLabel(getString(R.string.opening_carplay), AutomotiveText.PAGE_TITLE).apply {
                    gravity = Gravity.CENTER
                    val gap = dp(CoPlayTokens.Space.gapSmall)
                    setPadding(0, gap, 0, gap)
                })
                if (!Build.FINGERPRINT.contains("robolectric", ignoreCase = true)) content.addView(ProgressBar(this))
            }
            Screen.Home -> Unit
        }
    }
    val padding = Rect(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val occupied = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        view.setPadding(padding.left + occupied.left, padding.top + occupied.top, padding.right + occupied.right, padding.bottom + occupied.bottom)
        insets
    }
    setContentView(root)
    ViewCompat.requestApplyInsets(root)
    state.renderedPage = page
    state.renderedSettingsCategory = (screen as? Screen.Settings)?.category
    syncHomeSessionSubscription()
    refreshStatus()
    root.doOnLayout {
        if (root.parent == null || coordinator.screen != screen) return@doOnLayout
        state.pendingScrollY = null
        state.pendingRailScrollY = null
        state.pendingRailFocus = false
        state.settingsSearchRestoreFocus = false
        val target = when {
            searchFocus && state.settingsSearchExpanded -> state.settingsSearchBox
            railFocus -> settingsRailDestinations()?.let { container -> descendants(container).firstOrNull { it.isSelected } }
            preferredFocusTag != null -> root.findViewWithTag<View>(preferredFocusTag)
            focused != null -> {
                val candidates = descendants(root).filter { it.isFocusable }
                focused.tag?.let { tag -> candidates.firstOrNull { it.tag == tag } }
                    ?: focused.contentDescription?.let { name -> candidates.firstOrNull { it.contentDescription?.toString() == name } }
                    ?: focused.label?.let { name -> candidates.firstOrNull { focusLabel(it) == name } }
            }
            else -> null
        }

        state.rootScroll?.scrollTo(0, bodyY)
        state.settingsRailScroll?.scrollTo(0, railY)
        target?.requestFocus()
        if (railFocus && target != null) target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
        if (searchFocus && target != null && target == state.settingsSearchBox) {
            setSearchKeyboard(target, true)
            showSettingsSearchResults()
        }
    }
}

internal fun CoPlayActivity.navigateBack() {
    when (val next = CoPlayBackPolicy.decide(page, settingsState.settingsSearchExpanded, setupState.setupStep,
        setupState.connectionSettingsReturnCategory, backupOpenedFrom)) {
        CoPlayBackPolicy.Decision.CloseSearch -> closeSettingsSearch()
        CoPlayBackPolicy.Decision.CloseSetup -> closeSetupGuide()
        CoPlayBackPolicy.Decision.SetupPrevious -> { setupState.setupStep--; render() }
        is CoPlayBackPolicy.Decision.CloseBackup -> { stopBackupServer(); openSettingsCategory(next.category) }
        is CoPlayBackPolicy.Decision.ReturnFromConnection -> {
            setupState.connectionSettingsReturnCategory = null
            openSettingsCategory(next.category)
        }
        CoPlayBackPolicy.Decision.Home -> { coordinator.toHome(); render() }
    }
}

internal fun CoPlayActivity.standardHeader(compact: Boolean): LinearLayout = row().apply {
    gravity = Gravity.CENTER_VERTICAL
    addView(label(getString(R.string.app_name), CoPlayTokens.Type.pageTitle.toInt(), TEXT, true),
        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    addView(appearanceButton())
    addView(headerButton(getString(R.string.car_home), R.drawable.ic_cp_car_home, compact, ::goHomeFirst))
}

internal fun CoPlayActivity.settingsHeader(compact: Boolean): LinearLayout = row().apply {
    gravity = Gravity.CENTER_VERTICAL
    minimumHeight = dp(CoPlayTokens.Size.headerHeight)
    background = CoPlayArtwork.headerPanorama(context, palette)
    val edge = dp(if (compact) CoPlayTokens.Space.gapSmall else CoPlayTokens.Space.pageH)
    setPaddingRelative(edge, 0, edge, 0)
    val gap = dp(if (compact) CoPlayActivity.SETTINGS_HEADER_COMPACT_GAP_DP else CoPlayActivity.SETTINGS_HEADER_GAP_DP)
    fun attach(view: View) = addView(view, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = gap })
    val settings = coordinator.screen is Screen.Settings
    val expandedSearch = settings && settingsState.settingsSearchExpanded
    val iconOnly = compact || !isExpandedSettingsLayout
    attach(settingsHeaderAction(R.drawable.ic_dp_back, getString(R.string.back), iconOnly, ::navigateBack))
    val title = settingsLabel(getString(if (settings) R.string.settings else R.string.app_name), AutomotiveText.PAGE_TITLE)
    ViewCompat.setAccessibilityHeading(title, true)
    addView(title, LinearLayout.LayoutParams(if (expandedSearch) WRAP_CONTENT else 0, WRAP_CONTENT,
        if (expandedSearch) 0f else 1f).apply { marginStart = gap })
    if (expandedSearch) {
        val box = settingsSearchField(compact)
        addView(box, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = gap })
        box.doOnLayout {
            if (box.width < box.paint.measureText(box.hint.toString()) + box.compoundPaddingLeft + box.compoundPaddingRight) {
                title.visibility = View.GONE
            }
        }
    } else if (settings) {
        attach(settingsHeaderAction(R.drawable.ic_dp_search, getString(R.string.settings_search), iconOnly) {
            settingsState.settingsSearchExpanded = true
            settingsState.settingsSearchRestoreFocus = true
            render()
            startSettingsSearchIndex()
        }.apply { tag = CoPlayActivity.SETTINGS_SEARCH_BUTTON_TAG })
    }
    attach(appearanceButton())
}

internal fun CoPlayActivity.appearanceButton(): ImageButton =
    iconButton(if (appNight) R.drawable.ic_cp_sun else R.drawable.ic_cp_moon,
        getString(if (appNight) R.string.settings_switch_to_light_appearance else R.string.settings_switch_to_dark_appearance)) {
        CoPlayTheme.toggle(this)
        rememberLaunchAppearance()
        requestAppearanceRender(focusAppearanceButton = true)
    }.apply {
        tag = CoPlayActivity.APPEARANCE_BUTTON_TAG
        background = CoPlaySurfaceViews.automotiveRipple(context, palette, Color.TRANSPARENT, null)
        foreground = focusRing(CoPlayTokens.Radius.pill)
    }

internal fun CoPlayActivity.home(content: LinearLayout) {
    content.addView(inflateHomeCockpitScreen(isCompactLayout), MATCH_PARENT, MATCH_PARENT)
}
