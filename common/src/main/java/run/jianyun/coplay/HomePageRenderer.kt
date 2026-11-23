package run.jianyun.coplay

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import run.jianyun.coplay.host.R
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.orchestration.CarPlayTransport
import run.jianyun.coplay.orchestration.WirelessHotspotMode
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.home.HomeCockpitScreen
import run.jianyun.coplay.ui.theme.CoPlayTheme
import run.jianyun.coplay.ui.home.ConnectionCard
import run.jianyun.coplay.ui.home.HomeVehicleMetric

/**
 * Home screen assembly and binding.
 *
 * The screen itself is a Kotlin-composed [HomeCockpitScreen] (no XML, no ViewBinding, no
 * ConstraintLayout); this file only wires state sources to that screen and owns the hero binder.
 */
internal fun CoPlayActivity.inflateHomeCockpitScreen(compact: Boolean): View {
    val landscape = !compact && resources.configuration.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
        resources.configuration.screenWidthDp >= 1440

    fun toggleAppearance() {
        CoPlayTheme.toggle(this)
        rememberLaunchAppearance()
        requestAppearanceRender(focusAppearanceButton = true)
    }

    val screen = HomeCockpitScreen(
        context = this,
        palette = palette,
        compact = compact,
        onTheme = { toggleAppearance() },
        onSettings = {
            page = "settings"
            render()
        },
        onCarHome = {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        },
        onReturnToCarPlay = { if (CarPlayBackgroundSession.hasSession()) openProjection() },
        onMediaCommand = { command -> CarPlayMediaSession.dispatchUiMediaCommand(command) },
        onCustomizeVehicle = { homeVehicle.openPicker(::applyFullscreenMode) },
        onVehicleMetric = { metric ->
            when (metric) {
                HomeVehicleMetric.DAY_NIGHT -> toggleAppearance()
                HomeVehicleMetric.LOCATION_SOURCE -> {
                    page = "settings"
                    settingsCategory = SettingsCategory.NAVIGATION
                    render()
                }
                else -> homeVehicle.openPicker(::applyFullscreenMode)
            }
        },
    )

    screen.header.appearanceButton.tag = CoPlayActivity.APPEARANCE_BUTTON_TAG

    homeState.homeNavigationCard = screen.homeNavigationCard
    homeState.homeMusicCard = screen.homeMusicCard
    homeVehicle.bindCard(screen.homeVehicleCard)

    bindHomeHeroCard(screen.heroCard, compact, landscape)
    return screen
}

private fun CoPlayActivity.bindHomeHeroCard(
    hero: ConnectionCard,
    compact: Boolean,
    landscape: Boolean,
) {
    val identityInstalled = MfiIdentityStore.installed(noBackupFilesDir)
    val startupProblem = hotspotStartupResult?.takeIf {
        it != CarHotspotTethering.Result.READY && it != CarHotspotTethering.Result.CANCELLED &&
            CarHotspotSettings.shouldEnable(this, true, AirPlayPersistence.loadWirelessHotspotMode(this)) &&
            CarHotspotStatus.isEnabled(this) != true
    }

    homeState.homeStatusDot = hero.homeStatusDot
    homeState.homeStatusIcon = hero.homeStatusIcon
    homeState.homeStatusBadgeText = hero.homeStatusBadgeText

    if (identityInstalled && !compact) {
        hero.homeIdentityReadyBadge.visibility = View.VISIBLE
        hero.homeIdentityReadyBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            this, palette.successSoft, null, CoPlayUiTokens.PILL_RADIUS_DP,
        )
        hero.homeIdentityReadyDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(READY)
        }
        hero.homeIdentityReadyText.setTextColor(READY)
    }

    homeState.homeCardTitle = hero.homeTransportChip
    homeState.homeConnectionHint = hero.homeConnectionHint
    homeState.homeConnectedHint = hero.homeConnectedHint.apply {
        visibility = View.GONE
    }

    val banners = hero.heroBannersContainer
    homeState.homeBannersContainer = banners
    val inlineBannerAction = landscape && resources.configuration.fontScale < 1.25f

    fun alertCard(
        primaryMessage: String,
        secondaryMessage: String? = null,
        color: Int = WARNING,
        fillColor: Int = palette.warningSoft,
        actionTitle: String? = null,
        onAction: (() -> Unit)? = null,
    ): LinearLayout {
        val strokeColor = ColorUtils.setAlphaComponent(color, if (appNight) 0x70 else 0x55)
        val container = LinearLayout(this).apply {
            orientation = if (inlineBannerAction && actionTitle != null) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = CoPlaySurfaceViews.surfaceDrawable(this@bindHomeHeroCard, fillColor, strokeColor, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        textCol.addView(
            label(primaryMessage, 18, color, bold = secondaryMessage != null),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        if (!secondaryMessage.isNullOrBlank()) {
            textCol.addView(
                label(secondaryMessage, 18, color),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(2) },
            )
        }
        container.addView(
            textCol,
            if (inlineBannerAction && actionTitle != null) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            },
        )
        if (actionTitle != null && onAction != null) {
            val actionBtn = button(actionTitle, false, onAction).apply {
                applyAutomotiveStyle(palette)
                textSize = 18f
                minHeight = dp(CoPlayUiTokens.HIT_TARGET_DP)
                minimumHeight = dp(CoPlayUiTokens.HIT_TARGET_DP)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = CoPlaySurfaceViews.automotiveRipple(
                    this@bindHomeHeroCard, palette, palette.surface, stroke = strokeColor,
                )
            }
            val btnParams = if (inlineBannerAction) {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(10)
                }
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                }
            }
            container.addView(actionBtn, btnParams)
        }
        return container
    }

    fun addBanner(view: View) {
        banners.addView(
            view,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(10) },
        )
    }

    if (hotspotStartupRunning) {
        addBanner(
            alertCard(
                primaryMessage = getString(when (hotspotStartupPhase) {
                    CarHotspotSetup.Phase.STARTING -> R.string.settings_hotspot_starting
                    CarHotspotSetup.Phase.WAITING_FOR_NETWORK -> R.string.settings_hotspot_waiting_network
                    else -> R.string.settings_hotspot_checking
                }),
                color = palette.primaryText,
                fillColor = palette.button,
            ),
        )
    }
    if (startupProblem != null) {
        val allowOnSystemScreen = startupProblem == CarHotspotTethering.Result.PERMISSION_REQUIRED &&
            CarHotspotTethering.appStartSupported()
        addBanner(
            alertCard(
                primaryMessage = if (allowOnSystemScreen) getString(R.string.settings_write_settings_missing)
                else hotspotResultText(startupProblem),
                actionTitle = if (compact) null else getString(
                    if (allowOnSystemScreen) R.string.settings_write_settings_allow else R.string.open_car_hotspot_settings,
                ),
                onAction = if (compact) null else {
                    if (allowOnSystemScreen) ({ openWriteSettingsAccess() }) else ({ openCarWifiSettings() })
                },
            ),
        )
    } else if (carHotspotOff()) {
        val name = AirPlayPersistence.loadManualHotspotSsid(this)
        val off = if (name.isBlank()) getString(R.string.hotspot_details_off) else getString(R.string.msg_car_hotspot_off, name)
        addBanner(
            alertCard(
                primaryMessage = off,
                actionTitle = if (compact) null else getString(R.string.open_car_hotspot_settings),
                onAction = if (compact) null else ({ openCarWifiSettings() }),
            ),
        )
    } else {
        val problemText = label("", 18, WARNING)
        val problemBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = CoPlaySurfaceViews.surfaceDrawable(
                this@bindHomeHeroCard,
                palette.warningSoft,
                ColorUtils.setAlphaComponent(WARNING, if (appNight) 0x70 else 0x55),
                16,
            )
            setPadding(dp(16), dp(12), dp(16), dp(12))
            visibility = View.GONE
            addView(problemText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        homeState.homeLastProblem = problemText
        homeState.homeLastProblemContainer = problemBox
        addBanner(problemBox)
    }

    if (!identityInstalled) {
        addBanner(
            alertCard(
                primaryMessage = getString(R.string.home_identity_missing),
                secondaryMessage = setupError,
                actionTitle = getString(R.string.settings_mfi_identity_import),
                onAction = {
                    pendingMfiIdentityFile = null
                    chooseMfiIdentityFiles()
                },
            ),
        )
    }

    updates.availableUpdate?.let { release ->
        addBanner(
            alertCard(
                primaryMessage = getString(R.string.update_available_home),
                color = ACCENT,
                fillColor = palette.accentSoft,
                actionTitle = getString(R.string.update_available_home),
                onAction = { openAvailableUpdate(release) },
            ),
        )
    }
    syncHomeBannersVisibility()

    val phoneName = CoPlayPreferences.phoneAddress(this)?.let {
        CoPlayPreferences.phoneName(this)
    } ?: getString(R.string.home_device_unselected)
    hero.homeDeviceValue.text = phoneName
    hero.homeDeviceSummary.text = phoneName
    homeState.homeDeviceValue = hero.homeDeviceValue
    homeState.homeDeviceSummary = hero.homeDeviceSummary
    hero.homeDeviceCell.setOnClickListener { choosePhone() }

    homeState.homeLinkValue = hero.homeLinkValue
    homeState.homeLinkIcon = hero.homeLinkIcon
    hero.homeLinkCell.setOnClickListener {
        page = "settings"
        settingsCategory = SettingsCategory.CONNECTION
        render()
    }

    sessionState.connectButton = hero.homePrimaryButton.apply {
        setOnClickListener {
            if (CarPlayBackgroundSession.hasSession()) openProjection()
            else connect(true)
        }
    }
    hero.homeUsbButton.setOnClickListener { connect(false) }
    sessionState.disconnectButton = hero.homeDisconnectButton.apply {
        visibility = View.GONE
        setOnClickListener {
            sessionState.disconnectButton?.isEnabled = false
            CarPlayBackgroundSession.stop { runOnUiThread { refreshStatus() } }
        }
    }
}

internal fun CoPlayActivity.renderHomeTransport() {
    val title = homeState.homeCardTitle ?: return
    val session = CarPlayBackgroundSession.snapshot()?.controller
    val wired = session?.transport == CarPlayTransport.WIRED
    title.setText(if (wired) R.string.home_usb_carplay else R.string.home_wireless_carplay)
    homeState.homeLinkIcon?.setImageResource(if (wired) R.drawable.ic_cp_usb else R.drawable.ic_cp_wifi)
    val hint = homeState.homeConnectionHint
    hint?.visibility = if (wired || CarPlayBackgroundSession.active) View.GONE else View.VISIBLE
    if (wired) {
        homeState.homeLinkValue?.setText(R.string.home_link_usb)
        return
    }
    val mode = session?.wirelessHotspotMode ?: AirPlayPersistence.loadWirelessHotspotMode(this)
    hint?.setText(when (mode) {
        WirelessHotspotMode.EXISTING_WIFI -> R.string.existing_wifi_hint
        WirelessHotspotMode.MANUAL -> R.string.hotspot_hint_manual
        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> R.string.hotspot_hint_local
        WirelessHotspotMode.WIFI_P2P -> R.string.hotspot_hint_p2p
    })
    homeState.homeLinkValue?.text = when (mode) {
        WirelessHotspotMode.MANUAL -> {
            val ssid = if (session == null) AirPlayPersistence.loadManualHotspotSsid(this) else session.manualHotspotSsid
            val label = getString(R.string.home_link_hotspot)
            ssid?.trim()?.takeIf { it.isNotEmpty() }?.let { "$label · $it" } ?: label
        }
        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> getString(R.string.home_link_local_hotspot)
        WirelessHotspotMode.EXISTING_WIFI -> getString(R.string.home_link_existing_wifi)
        WirelessHotspotMode.WIFI_P2P -> getString(R.string.home_link_p2p)
    }
}

internal fun CoPlayActivity.syncHomeBannersVisibility() {
    val container = homeState.homeBannersContainer ?: return
    val hasVisibleChild = (0 until container.childCount).any { container.getChildAt(it).visibility == View.VISIBLE }
    container.visibility = if (hasVisibleChild) View.VISIBLE else View.GONE
}
