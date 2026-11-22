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

    internal fun CoPlayActivity.focusLabel(view: View): String? = when (view) {
        is TextView -> view.text?.toString()
        is ViewGroup -> descendants(view).filterIsInstance<TextView>()
            .firstOrNull { it.text.isNotEmpty() }?.text?.toString()
        else -> null
    }

    internal fun CoPlayActivity.render() = render(appearanceOnly = false)

    /** Reflect authoritative runtime flags into the single connection state machine (no control flow). */
    private fun CoPlayActivity.syncConnectionPhase() {
        connectionMachine.observe(
            active = run.jianyun.coplay.CarPlayBackgroundSession.active,
            session = run.jianyun.coplay.CarPlayBackgroundSession.hasSession(),
            projectionRequested = projectionRequested,
            setupError = setupError != null,
        )
    }

    internal fun CoPlayActivity.render(appearanceOnly: Boolean, preferredFocusTag: Any? = null) {
        syncConnectionPhase()
        settingsState.settingsQueryJobs.forEach { it.cancel() }
        settingsState.settingsQueryJobs.clear()
        if (page != "connection" && page != "setup" && (page != "settings" || settingsCategory != SettingsCategory.CONNECTION)) hotspotEntryChecked = false
        AppLocale.enforce(this)
        refreshAppearance()
        applyWindowAppearance()
        // A pending assignment belongs to the widgets being replaced, never to another page.
        if (!appearanceOnly) cancelKeyLearning()
        // The backup server lives only while its page is shown, however the driver left it.
        if (page != "backup" && backupServer != null) stopBackupServer()
        val focusSnapshot = if (appearanceOnly) {
            currentFocus?.let { focused ->
                CoPlayActivity.FocusSnapshot(
                    tag = preferredFocusTag ?: focused.tag,
                    contentDescription = focused.contentDescription?.toString(),
                    label = focusLabel(focused),
                )
            } ?: preferredFocusTag?.let { CoPlayActivity.FocusSnapshot(it, null, null) }
        } else null
        // A restore still waiting for layout keeps its target: the old page was never laid out.
        val sameDestination = settingsState.renderedPage == page &&
            (page != "settings" || settingsState.renderedSettingsCategory == settingsCategory)
        val previousScrollY = (settingsState.pendingScrollY ?: settingsState.rootScroll?.scrollY)?.takeIf { sameDestination }
        // The rail is one destination even when its selected category changes.
        val keepRailPosition = settingsState.renderedPage == "settings" && page == "settings"
        val previousRailScrollY = (settingsState.pendingRailScrollY ?: settingsState.settingsRailScroll?.scrollY)
            ?.takeIf { keepRailPosition }
        val restoreRailFocus = keepRailPosition &&
            (settingsState.pendingRailFocus || settingsState.settingsRailScroll?.hasFocus() == true)
        settingsState.settingsRailScroll = null
        // The results hang off the old header; the new header reopens them if the search continues.
        settingsState.settingsSearchPopup?.dismiss()
        settingsState.settingsSearchPopup = null
        settingsState.settingsSearchRestoreFocus = settingsState.settingsSearchRestoreFocus ||
            (settingsState.settingsSearchExpanded && settingsState.settingsSearchBox?.hasFocus() == true)
        settingsState.settingsSearchBox = null
        if (page != "settings") clearSettingsSearchState()
        status = null; homeState.homeConnectionHint = null; homeState.homeConnectedHint = null; homeState.homeLastProblem = null; sessionState.connectButton = null; sessionState.disconnectButton = null; sessionState.lastRunning = null; carButtonCard = null
        homeState.homeStatusDot = null; homeState.homeStatusBadgeText = null; homeState.homeStatusBadge = null; homeState.homeHeroMedallion = null
        homeState.homeHeroAmbientGlow = null; homeState.homeHeaderLiveDot = null; homeState.homeHeaderLiveSummary = null
        homeState.homeDeviceValue = null; homeState.homeLinkValue = null; homeState.homeNavigationCard = null; homeState.homeMusicCard = null
        homeState.lastHomeGlance = null; homeState.lastHomeMedia = null
        homeVehicle.detach()
        settingsState.railStatusDot = null; settingsState.railStatusText = null; settingsState.railStatusSubText = null; settingsState.railStatusChevron = null; settingsState.railFooterCard = null
        settingsState.reconnectBar = null
        settingsState.readinessCard = null
        diagnosticsState.exportButton = null
        val compact = isCompactLayout
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; clipToPadding = false }
        settingsState.rootScroll = scroll
        val content = column()
        val header = if (page == "settings") settingsHeader(compact) else standardHeader(compact)
        val root: View = if (page == "settings" && isExpandedSettingsLayout) {
            content.setPadding(dp(28), dp(22), dp(28), dp(36))
            scroll.addView(
                MaxWidthSettingsContainer(this).apply {
                    addView(
                        content,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                },
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL,
                ),
            )
            settingsCategoryContent(content)
            expandedSettingsShell(header, scroll)
        } else if (page == "home") {
            settingsState.rootScroll = null
            inflateHomeCockpitScreen(compact)
        } else {
            scroll.addView(content)
            if (compact) content.setPadding(dp(12), dp(10), dp(12), dp(12))
            else content.setPadding(dp(32), dp(24), dp(32), dp(32))
            content.addView(header)
            content.addView(space(when {
                compact && (page == "settings" || page == "home") -> CoPlayActivity.SETTINGS_BLOCK_GAP_DP
                compact -> 8
                else -> 24
            }))
            if (page == "settings") content.addView(reconnectBar(), LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
            })
            when (page) {
                "connection" -> connectionSetup(content)
                "setup" -> setupGuide(content)
                "settings" -> {
                    content.addView(settingsRail())
                    content.addView(space(CoPlayActivity.SETTINGS_BLOCK_GAP_DP))
                    settingsCategoryContent(content)
                }
                "backup" -> backup(content)
                "carplay-starting" -> {
                    val panel = column().apply { gravity = Gravity.CENTER }
                    panel.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_coplay)
                        contentDescription = getString(R.string.carplay_icon)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }, LinearLayout.LayoutParams(dp(112), dp(112)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                    panel.addView(label(getString(R.string.connecting_to_your_iphone), 26, TEXT, true).apply {
                        gravity = Gravity.CENTER
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
                    panel.addView(ProgressBar(this).apply {
                        // Indeterminate spinner drives an infinite AnimatorSet frame loop; under
                        // Robolectric that starves the paused-looper idle() of later tests. Keep the
                        // real animation on-device, but freeze it in the test sandbox.
                        if (isRobolectricSandbox()) isIndeterminate = false
                    }, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = dp(24)
                    })
                    content.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))
                }
                else -> home(content)
            }
            scroll
        }
        // Keep the background full screen, but all controls inside the camera and
        // visible system/keyboard bounds. Insets are physical pixels, not scaled dp.
        val baseLeft = root.paddingLeft
        val baseTop = root.paddingTop
        val baseRight = root.paddingRight
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(baseLeft + safe.left, baseTop + safe.top,
                baseRight + safe.right, baseBottom + safe.bottom)
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
        settingsState.renderedPage = page
        settingsState.renderedSettingsCategory = settingsCategory.takeIf { page == "settings" }
        refreshStatus()
        focusSnapshot?.let { snapshot ->
            root.doOnLayout {
                descendants(root).firstOrNull { candidate ->
                    candidate.isFocusable && when {
                        snapshot.tag != null -> candidate.tag == snapshot.tag
                        snapshot.contentDescription != null ->
                            candidate.contentDescription?.toString() == snapshot.contentDescription
                        snapshot.label != null -> focusLabel(candidate) == snapshot.label
                        else -> false
                    }
                }?.requestFocus()
            }
        }
        settingsState.pendingScrollY = previousScrollY
        // A stopped window still dispatches pre-draw but skips layout, so wait for a real layout;
        // the listener stays on this view and goes away with it.
        previousScrollY?.let { y ->
            scroll.doOnLayout {
                if (settingsState.rootScroll === scroll) {
                    scroll.scrollTo(0, y)
                    settingsState.pendingScrollY = null
                }
            }
        }
        val rail = settingsState.settingsRailScroll
        settingsState.pendingRailScrollY = previousRailScrollY.takeIf { rail != null }
        settingsState.pendingRailFocus = restoreRailFocus && rail != null
        rail?.doOnLayout {
            if (settingsState.settingsRailScroll !== rail) return@doOnLayout
            previousRailScrollY?.let { rail.scrollTo(0, it) }
            val destinations = settingsRailDestinations() ?: return@doOnLayout
            val selected = (0 until destinations.childCount)
                .map(destinations::getChildAt).firstOrNull { it.isSelected }
            if (selected != null) {
                if (restoreRailFocus) selected.requestFocus()
                selected.requestRectangleOnScreen(android.graphics.Rect(0, 0, selected.width, selected.height), true)
            }
            settingsState.pendingRailScrollY = null
            settingsState.pendingRailFocus = false
        }
    }

    internal fun CoPlayActivity.standardHeader(compact: Boolean): LinearLayout = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        val controlHeight = dp(if (compact) 44 else 50)
        val logoSize = dp(if (compact) 30 else 36)
        addView(ImageView(this@standardHeader).apply {
            setImageResource(R.drawable.ic_coplay)
            contentDescription = getString(R.string.carplay)
        }, LinearLayout.LayoutParams(logoSize, logoSize))
        val titleRow = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(if (compact) dp(8) else dp(12), 0, 0, 0)
            addView(
                label(getString(R.string.diplay), if (compact) 20 else 25, TEXT, true,
                    centreGlyphs = resources.configuration.locales[0].language != "zh"),
                LinearLayout.LayoutParams(-2, controlHeight),
            )
        }
        addView(titleRow, LinearLayout.LayoutParams(0, controlHeight, 1f))
        addView(appearanceButton(), LinearLayout.LayoutParams(controlHeight, controlHeight).apply {
            marginEnd = dp(if (compact) 8 else 10)
        })
        if (page == "home") {
            addView(
                headerButton(getString(R.string.settings), R.drawable.ic_dp_controls, compact) {
                    page = "settings"
                    render()
                },
                LinearLayout.LayoutParams(-2, controlHeight).apply {
                    marginEnd = dp(if (compact) 8 else 10)
                },
            )
        }
        addView(headerButton(if (page == "home") getString(R.string.car_home) else getString(R.string.back),
            if (page == "home") R.drawable.ic_dp_car else R.drawable.ic_dp_back, compact) {
            if (page == "home") startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            else navigateBack()
        }, LinearLayout.LayoutParams(-2, controlHeight))
    }

    internal fun CoPlayActivity.navigateBack() {
        val decision = CoPlayBackPolicy.decide(
            page = page,
            searchExpanded = settingsState.settingsSearchExpanded,
            setupStep = setupState.setupStep,
            connectionReturnCategory = setupState.connectionSettingsReturnCategory,
            backupOpenedFrom = backupOpenedFrom,
        )
        when (decision) {
            CoPlayBackPolicy.Decision.CloseSearch -> { closeSettingsSearch(); return }
            is CoPlayBackPolicy.Decision.CloseBackup -> {
                stopBackupServer(); page = "settings"; settingsCategory = decision.category
            }
            CoPlayBackPolicy.Decision.SetupPrevious -> setupState.setupStep--
            CoPlayBackPolicy.Decision.CloseSetup -> { closeSetupGuide(); return }
            is CoPlayBackPolicy.Decision.ReturnFromConnection -> {
                page = "settings"; settingsCategory = decision.category
                setupState.connectionSettingsReturnCategory = null
            }
            CoPlayBackPolicy.Decision.Home -> {
                page = "home"; setupState.connectionSettingsReturnCategory = null
            }
        }
        render()
    }

    internal fun CoPlayActivity.settingsHeader(compact: Boolean): LinearLayout = row().apply {
        val controlHeight = dp(if (compact) 44 else 52)
        val iconOnlySearch = compact || resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        gravity = Gravity.CENTER_VERTICAL
        addView(headerButton(getString(R.string.back), R.drawable.ic_dp_back, compact, ::navigateBack),
            LinearLayout.LayoutParams(-2, if (compact) dp(44) else dp(52)))
        val settingsTitle = label(getString(R.string.settings), if (compact) 20 else 26, TEXT, true,
            centreGlyphs = true).apply {
            setPadding(dp(12), 0, dp(12), 0)
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        // Reserve the action buttons first; only the title may shrink in a narrow header.
        addView(settingsTitle, LinearLayout.LayoutParams(
            if (settingsState.settingsSearchExpanded) -2 else 0, controlHeight,
            if (settingsState.settingsSearchExpanded) 0f else 1f,
        ))
        val searchGap = dp(if (compact) CoPlayActivity.SETTINGS_HEADER_COMPACT_GAP_DP else CoPlayActivity.SETTINGS_HEADER_GAP_DP)
        if (settingsState.settingsSearchExpanded) {
            val searchField = settingsSearchField(compact)
            addView(searchField, LinearLayout.LayoutParams(0, controlHeight, 1f).apply {
                marginEnd = searchGap
            })
            searchField.doOnLayout {
                // Give a squeezed editor the title's space, using the current locale and font scale.
                val hintWidth = searchField.paint.measureText(searchField.hint.toString())
                val requiredWidth = hintWidth + searchField.compoundPaddingLeft + searchField.compoundPaddingRight
                if (searchField.width < requiredWidth) {
                    settingsTitle.visibility = View.GONE
                    searchField.layoutParams = (searchField.layoutParams as LinearLayout.LayoutParams).apply {
                        marginStart = searchGap
                    }
                }
            }
        } else {
            val openSearch = {
                settingsState.settingsSearchExpanded = true
                settingsState.settingsSearchRestoreFocus = true
                render()
                startSettingsSearchIndex()
            }
            val searchButton = if (iconOnlySearch) {
                iconButton(R.drawable.ic_dp_search, getString(R.string.settings_search), openSearch).apply {
                    imageTintList = ColorStateList.valueOf(TEXT)
                }
            } else {
                headerButton(getString(R.string.settings_search_hint), R.drawable.ic_dp_search, compact, openSearch)
            }.apply {
                tag = CoPlayActivity.SETTINGS_SEARCH_BUTTON_TAG
                contentDescription = getString(R.string.settings_search)
            }
            addView(searchButton, LinearLayout.LayoutParams(if (iconOnlySearch) controlHeight else -2, controlHeight).apply {
                marginEnd = searchGap
            })
        }
        addView(appearanceButton(), LinearLayout.LayoutParams(controlHeight, controlHeight))
    }

    internal fun CoPlayActivity.appearanceButton(): ImageButton = iconButton(
        icon = if (appNight) R.drawable.ic_dp_night else R.drawable.ic_dp_day,
        description = getString(if (appNight) R.string.settings_switch_to_light_appearance
            else R.string.settings_switch_to_dark_appearance),
    ) {
        AirPlayPersistence.saveAppAppearance(
            this,
            if (appNight) AppAppearance.LIGHT else AppAppearance.DARK,
        )
        rememberLaunchAppearance()
        requestAppearanceRender(focusAppearanceButton = true)
    }.apply {
        tag = CoPlayActivity.APPEARANCE_BUTTON_TAG
    }

    /**
     * Inflates the standardized XML + ConstraintLayout + Material Components + ViewBinding Home screen.
     * Switches cleanly between Theme.CoPlay.Home.Dark and Theme.CoPlay.Home.Light without hand-built layouts.
     */

    internal fun CoPlayActivity.home(content: LinearLayout) {
        content.addView(inflateHomeCockpitScreen(isCompactLayout), LinearLayout.LayoutParams(-1, -1))
    }

private fun isRobolectricSandbox(): Boolean =
    Build.FINGERPRINT.contains("robolectric", ignoreCase = true) ||
        Build.HARDWARE.contains("robolectric", ignoreCase = true)
