// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.Intent
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import androidx.core.view.isVisible
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.orchestration.CarPlayTransport
import run.jianyun.coplay.network.WirelessHotspotMode
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens
import run.jianyun.coplay.ui.home.HomeCockpitScreen
import run.jianyun.coplay.ui.home.HomeVehicleMetric
import run.jianyun.coplay.ui.home.setImageResourceIfChanged
import run.jianyun.coplay.ui.home.setTextIfChanged
import run.jianyun.coplay.ui.theme.CoPlayTheme
import run.jianyun.coplay.ui.tokens.CoPlayTokens as Tokens

internal fun CoPlayActivity.inflateHomeCockpitScreen(compact: Boolean): View {
    val configuration = resources.configuration
    val wide = !compact && configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        configuration.screenWidthDp >= 1440
    val horizontalBanners = wide && configuration.fontScale < 1.25f

    val toggleAppearance = {
        CoPlayTheme.toggle(this)
        rememberLaunchAppearance()
        requestAppearanceRender(focusAppearanceButton = true)
    }
    val customize = { homeVehicle.openPicker(::applyFullscreenMode) }
    val state = homeState
    val screen = HomeCockpitScreen(
        context = this,
        palette = palette,
        compact = compact,
        onTheme = toggleAppearance,
        onSettings = {
            page = "settings"
            render()
        },
        onCarHome = { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) },
        onReturnToCarPlay = { if (CarPlayBackgroundSession.hasSession()) openProjection() },
        onMediaCommand = { CarPlayMediaSession.dispatchUiMediaCommand(it) },
        onCustomizeVehicle = customize,
        onVehicleMetric = { metric ->
            when (metric) {
                HomeVehicleMetric.DAY_NIGHT -> toggleAppearance()
                HomeVehicleMetric.LOCATION_SOURCE -> openSettingsCategory(SettingsCategory.NAVIGATION)
                else -> customize()
            }
        },
        onVisibilityChanged = { if (homeState === state) syncHomeSessionSubscription() },
    )

    screen.header.appearanceButton.tag = CoPlayActivity.APPEARANCE_BUTTON_TAG
    state.screen = screen
    homeVehicle.bindCard(screen.homeVehicleCard)
    val hero = screen.heroCard
    homeState.apply {
        homeNavigationCard = screen.homeNavigationCard
        homeMusicCard = screen.homeMusicCard
        homeCardTitle = hero.homeTransportChip
        homeStatusDot = hero.homeStatusDot
        homeStatusIcon = hero.homeStatusIcon
        homeStatusBadgeText = hero.homeStatusBadgeText
        homeConnectionHint = hero.homeConnectionHint
        homeConnectedHint = hero.homeConnectedHint
        homeBannersContainer = hero.heroBannersContainer
        homeDeviceValue = hero.homeDeviceValue
        homeDeviceSummary = hero.homeDeviceSummary
        homeLinkValue = hero.homeLinkValue
        homeLinkIcon = hero.homeLinkIcon
    }
    val identityInstalled = MfiIdentityStore.installed(noBackupFilesDir)
    hero.homeIdentityReadyBadge.visibility = if (identityInstalled && !compact) View.VISIBLE else View.GONE

    fun banner(
        title: String,
        details: String? = null,
        actionTitle: String? = null,
        ink: Int = WARNING,
        fill: Int = palette.warningSoft,
        action: (() -> Unit)? = null,
    ) {
        val inlineAction = horizontalBanners && actionTitle != null
        val stroke = ColorUtils.setAlphaComponent(ink, if (appNight) 0x70 else 0x55)
        val panel = (if (inlineAction) row() else column()).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = CoPlaySurfaceViews.surfaceDrawable(context, fill, stroke, Tokens.Radius.inner)
            setPadding(dp(14), dp(Tokens.Touch.gap), dp(14), dp(Tokens.Touch.gap))
        }
        val text = column().apply {
            addView(label(title, Tokens.Type.meta.toInt(), ink, bold = details != null))
            if (!details.isNullOrBlank()) {
                addView(label(details, Tokens.Type.meta.toInt(), ink), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(2)
                })
            }
        }
        panel.addView(text, if (inlineAction) LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (actionTitle != null && action != null) {
            val control = button(actionTitle, false, action).apply {
                applyAutomotiveStyle(palette)
                textSize = Tokens.Type.meta
                minimumHeight = dp(CoPlayUiTokens.HIT_TARGET_DP)
                minHeight = minimumHeight
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = CoPlaySurfaceViews.automotiveRipple(context, palette, SURFACE, stroke)
            }
            panel.addView(control, LinearLayout.LayoutParams(if (inlineAction) WRAP_CONTENT else MATCH_PARENT, WRAP_CONTENT).apply {
                if (inlineAction) marginStart = dp(Tokens.Space.gapTiny) else topMargin = dp(Tokens.Space.gapTiny)
            })
        }
        hero.heroBannersContainer.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(Tokens.Space.gapTiny)
        })
    }

    val hotspotMode = AirPlayPersistence.loadWirelessHotspotMode(this)
    val startupProblem = hotspotStartupResult?.takeIf {
        it != CarHotspotTethering.Result.READY && it != CarHotspotTethering.Result.CANCELLED &&
            CarHotspotSettings.shouldEnable(this, true, hotspotMode) && CarHotspotStatus.isEnabled(this) != true
    }
    if (hotspotStartupRunning) {
        val message = when (hotspotStartupPhase) {
            CarHotspotSetup.Phase.WAITING_FOR_NETWORK -> R.string.settings_hotspot_waiting_network
            CarHotspotSetup.Phase.STARTING -> R.string.settings_hotspot_starting
            else -> R.string.settings_hotspot_checking
        }
        banner(getString(message), ink = TEXT, fill = BUTTON)
    }

    when {
        startupProblem != null -> {
            val grant = startupProblem == CarHotspotTethering.Result.PERMISSION_REQUIRED && CarHotspotTethering.appStartSupported()
            val actionTitle = getString(if (grant) R.string.settings_write_settings_allow else R.string.open_car_hotspot_settings)
            banner(
                title = if (grant) getString(R.string.settings_write_settings_missing) else hotspotResultText(startupProblem),
                actionTitle = actionTitle.takeUnless { compact },
                action = if (grant) this::openWriteSettingsAccess else this::openCarWifiSettings,
            )
        }
        carHotspotOff() -> {
            val ssid = storedSsid()
            banner(
                title = if (ssid.isBlank()) getString(R.string.hotspot_details_off)
                    else getString(R.string.msg_car_hotspot_off, ssid),
                actionTitle = getString(R.string.open_car_hotspot_settings).takeUnless { compact },
                action = this::openCarWifiSettings,
            )
        }
        else -> {
            val lastProblem = label("", Tokens.Type.meta.toInt(), WARNING)
            val container = column().apply {
                visibility = View.GONE
                background = CoPlaySurfaceViews.surfaceDrawable(
                    context, palette.warningSoft, ColorUtils.setAlphaComponent(WARNING, if (appNight) 0x70 else 0x55), Tokens.Radius.inner,
                )
                val horizontal = dp(Tokens.Space.gapSmall)
                val vertical = dp(Tokens.Touch.gap)
                setPadding(horizontal, vertical, horizontal, vertical)
                addView(lastProblem)
            }
            homeState.homeLastProblem = lastProblem
            homeState.homeLastProblemContainer = container
            hero.heroBannersContainer.addView(container, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(Tokens.Space.gapTiny)
            })
        }
    }

    if (!identityInstalled) {
        banner(
            title = getString(R.string.home_identity_missing),
            details = setupError,
            actionTitle = getString(R.string.settings_mfi_identity_import),
        ) {
            pendingMfiIdentityFile = null
            chooseMfiIdentityFiles()
        }
    }
    updates.availableUpdate?.let { release ->
        banner(
            title = getString(R.string.update_available_home),
            actionTitle = getString(R.string.update_available_home),
            ink = ACCENT,
            fill = palette.accentSoft,
        ) { openAvailableUpdate(release) }
    }
    syncHomeBannersVisibility()

    hero.homeDeviceCell.setOnClickListener { choosePhone() }
    hero.homeLinkCell.setOnClickListener { openSettingsCategory(SettingsCategory.CONNECTION) }
    sessionState.connectButton = hero.homePrimaryButton.apply {
        setOnClickListener {
            val pendingHost = CarPlayScreen.current()?.takeIf { it.waitingForFirstFrame }
            when {
                pendingHost != null -> pendingHost.retryPendingConnection()
                CarPlayBackgroundSession.hasSession() -> openProjection()
                else -> connect(true)
            }
        }
    }
    hero.homeUsbButton.setOnClickListener { connect(false) }
    sessionState.disconnectButton = hero.homeDisconnectButton.apply {
        visibility = View.GONE
        setOnClickListener {
            isEnabled = false
            CarPlayBackgroundSession.stop { this@inflateHomeCockpitScreen.handler.post { refreshStatus() } }
        }
    }
    return screen
}

internal fun CoPlayActivity.renderHomeTransport() {
    val transport = homeState.homeCardTitle ?: return
    val controller = CarPlayBackgroundSession.snapshot()?.controller
    val wired = controller?.transport == CarPlayTransport.WIRED
    transport.setTextIfChanged(getString(if (wired) R.string.home_usb_carplay else R.string.home_wireless_carplay))
    homeState.homeLinkIcon?.setImageResourceIfChanged(if (wired) R.drawable.ic_cp_usb else R.drawable.ic_cp_wifi)
    val hint = homeState.homeConnectionHint
    if (wired) {
        homeState.homeLinkValue?.setTextIfChanged(getString(R.string.home_link_usb))
        hint?.visibility = View.GONE
        return
    }

    val mode = controller?.wirelessHotspotMode ?: AirPlayPersistence.loadWirelessHotspotMode(this)
    val (link, hintRes) = when (mode) {
        WirelessHotspotMode.MANUAL -> R.string.home_link_hotspot to R.string.hotspot_hint_manual
        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> R.string.home_link_local_hotspot to R.string.hotspot_hint_local
        WirelessHotspotMode.EXISTING_WIFI -> R.string.home_link_existing_wifi to R.string.existing_wifi_hint
        WirelessHotspotMode.WIFI_P2P -> R.string.home_link_p2p to R.string.hotspot_hint_p2p
    }
    val ssid = if (mode != WirelessHotspotMode.MANUAL) null else {
        (if (controller != null) controller.manualHotspotSsid else storedSsid())?.trim()?.takeIf(String::isNotEmpty)
    }
    val linkLabel = getString(link)
    homeState.homeLinkValue?.setTextIfChanged(if (ssid == null) linkLabel else linkLabel + VALUE_SEPARATOR + ssid)
    hint?.apply {
        setTextIfChanged(getString(hintRes))
        visibility = if (CarPlayBackgroundSession.active) View.GONE else View.VISIBLE
    }
}

internal fun CoPlayActivity.syncHomeBannersVisibility() {
    homeState.homeBannersContainer?.apply {
        visibility = if (children.any { it.isVisible }) View.VISIBLE else View.GONE
    }
}
