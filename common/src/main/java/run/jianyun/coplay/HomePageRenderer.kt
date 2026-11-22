package run.jianyun.coplay

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import run.jianyun.coplay.host.R
import run.jianyun.coplay.host.databinding.HomeCarplayHeroCardBinding
import run.jianyun.coplay.host.databinding.HomeCockpitScreenBinding
import run.jianyun.coplay.host.databinding.HomeCockpitScreenCompactBinding
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.orchestration.WirelessHotspotMode
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.home.HomeMusicCard
import run.jianyun.coplay.ui.home.HomeNavigationCard
import run.jianyun.coplay.ui.home.HomeVehicleBasicsCard
import run.jianyun.coplay.ui.home.HomeVehicleMetric
import run.jianyun.coplay.ui.home.wrapHomeMaterialContext

private const val HOME_WIDE_MIN_WIDTH_DP = 1440
private const val HOME_SINGLE_ROW_MIN_WIDTH_DP = 1760
private const val HOME_SHORT_STAGE_HEIGHT_DP = 880

internal fun CoPlayActivity.inflateHomeCockpitScreen(compact: Boolean): View {
    val landscape = !compact && resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        resources.configuration.screenWidthDp >= HOME_WIDE_MIN_WIDTH_DP
    val themedContext = wrapHomeMaterialContext(this, palette)
    val inflater = LayoutInflater.from(themedContext)

    fun styleThemeButton(btn: ImageButton) {
        btn.setImageResource(if (appNight) R.drawable.ic_dp_night else R.drawable.ic_dp_day)
        btn.imageTintList = ColorStateList.valueOf(ACCENT)
        btn.contentDescription = getString(
            if (appNight) R.string.settings_switch_to_light_appearance else R.string.settings_switch_to_dark_appearance,
        )
        btn.tag = CoPlayActivity.APPEARANCE_BUTTON_TAG
        val shape = CoPlaySurfaceViews.surfaceDrawable(this, palette.button, palette.automotiveOutline, CoPlayUiTokens.CHIP_RADIUS_DP)
        btn.background = RippleDrawable(
            ColorStateList.valueOf(RIPPLE),
            shape,
            GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(999).toFloat() },
        )
        btn.foreground = focusRing(CoPlayUiTokens.CHIP_RADIUS_DP)
        btn.setOnClickListener {
            AirPlayPersistence.saveAppAppearance(
                this,
                if (appNight) AppAppearance.LIGHT else AppAppearance.DARK,
            )
            rememberLaunchAppearance()
            requestAppearanceRender(focusAppearanceButton = true)
        }
    }

    fun bindCardsAndHero(
        heroBinding: HomeCarplayHeroCardBinding,
        navCard: HomeNavigationCard,
        musicCard: HomeMusicCard,
        vehicleCard: HomeVehicleBasicsCard,
    ) {
        bindHomeHeroCard(heroBinding, compact, landscape)
        homeState.homeNavigationCard = navCard.apply {
            configure(palette, compact) {
                if (CarPlayBackgroundSession.hasSession()) openProjection()
            }
        }
        homeState.homeMusicCard = musicCard.apply {
            configure(
                palette = palette,
                compact = compact,
                onReturnToCarPlay = { if (CarPlayBackgroundSession.hasSession()) openProjection() },
                onMediaCommand = { command -> CarPlayMediaSession.dispatchUiMediaCommand(command) },
            )
        }
        homeVehicle.bindCard(vehicleCard.apply {
            configure(
                palette = palette,
                compact = compact,
                onCustomize = { homeVehicle.openPicker() },
                onMetricClick = { metric ->
                    when (metric) {
                        HomeVehicleMetric.DAY_NIGHT -> {
                            AirPlayPersistence.saveAppAppearance(
                                this@inflateHomeCockpitScreen,
                                if (appNight) AppAppearance.LIGHT else AppAppearance.DARK,
                            )
                            rememberLaunchAppearance()
                            requestAppearanceRender()
                        }
                        HomeVehicleMetric.LOCATION_SOURCE -> {
                            page = "settings"
                            settingsCategory = SettingsCategory.NAVIGATION
                            render()
                        }
                        else -> homeVehicle.openPicker()
                    }
                },
            )
        })
    }

    return if (landscape) {
        val binding = HomeCockpitScreenBinding.inflate(inflater)
        binding.root.setBackgroundColor(palette.background)
        binding.homeStageScroll.onMeasureViewport = { width, height ->
            val shortStage = height <= dp(HOME_SHORT_STAGE_HEIGHT_DP)
            binding.homeNavigationCard.showTripDetails(!shortStage || resources.configuration.fontScale < 1.25f)
            binding.homeVehicleCard.useSingleRow(shortStage && width >= dp(HOME_SINGLE_ROW_MIN_WIDTH_DP))
        }
        styleThemeButton(binding.headerThemeButton)
        binding.headerSettingsButton.setOnClickListener {
            page = "settings"
            render()
        }
        binding.headerCarHomeButton.setOnClickListener {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        binding.headerSettingsButton.foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
        binding.headerCarHomeButton.foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
        bindCardsAndHero(
            heroBinding = binding.heroCard,
            navCard = binding.homeNavigationCard,
            musicCard = binding.homeMusicCard,
            vehicleCard = binding.homeVehicleCard,
        )
        binding.root
    } else {
        val binding = HomeCockpitScreenCompactBinding.inflate(inflater)
        binding.root.setBackgroundColor(palette.background)
        styleThemeButton(binding.compactThemeButton)
        binding.compactSettingsButton.setOnClickListener {
            page = "settings"
            render()
        }
        binding.compactCarHomeButton.setOnClickListener {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        for (button in listOf(binding.compactSettingsButton, binding.compactCarHomeButton)) {
            button.foreground = focusRing(CoPlayUiTokens.PILL_RADIUS_DP)
            button.contentDescription = button.text
            button.text = ""
            button.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            button.layoutParams = button.layoutParams.apply { width = dp(CoPlayUiTokens.HIT_TARGET_DP) }
            button.setPadding(0, 0, 0, 0)
            button.iconPadding = 0
        }
        bindCardsAndHero(
            heroBinding = binding.compactHeroCard,
            navCard = binding.compactNavigationCard,
            musicCard = binding.compactMusicCard,
            vehicleCard = binding.compactVehicleCard,
        )
        binding.root
    }
}

private fun CoPlayActivity.bindHomeHeroCard(
    hero: HomeCarplayHeroCardBinding,
    compact: Boolean,
    landscape: Boolean,
) {
    val identityInstalled = MfiIdentityStore.installed(noBackupFilesDir)
    val startupProblem = hotspotStartupResult?.takeIf {
        it != CarHotspotTethering.Result.READY && it != CarHotspotTethering.Result.CANCELLED &&
            CarHotspotSettings.shouldEnable(this, true, AirPlayPersistence.loadWirelessHotspotMode(this)) &&
            CarHotspotStatus.isEnabled(this) != true
    }
    hero.homeStatusDot.background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(ACCENT)
    }
    homeState.homeStatusDot = hero.homeStatusDot
    homeState.homeStatusBadgeText = hero.homeStatusBadgeText
    homeState.homeStatusBadge = hero.homeStatusBadge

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
    val connectionHint = when (AirPlayPersistence.loadWirelessHotspotMode(this)) {
        WirelessHotspotMode.EXISTING_WIFI -> getString(R.string.existing_wifi_hint)
        WirelessHotspotMode.MANUAL -> getString(R.string.hotspot_hint_manual)
        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> getString(R.string.hotspot_hint_local)
        else -> getString(R.string.hotspot_hint_p2p)
    }
    homeState.homeConnectionHint = hero.homeConnectionHint.apply {
        text = connectionHint
        visibility = if (compact) View.GONE else View.VISIBLE
    }
    homeState.homeConnectedHint = hero.homeConnectedHint.apply {
        visibility = View.GONE
    }

    val banners = hero.heroBannersContainer
    fun addBanner(view: View) = banners.addView(
        view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(12) },
    )
    fun bannerLabel(message: String, color: Int) = label(message, 26, color)
    fun bannerAction(title: String, onClick: () -> Unit) = button(title, false, onClick).apply {
        applyAutomotiveStyle(palette)
        textSize = 24f
    }

    if (hotspotStartupRunning) {
        addBanner(bannerLabel(getString(when (hotspotStartupPhase) {
            CarHotspotSetup.Phase.STARTING -> R.string.settings_hotspot_starting
            CarHotspotSetup.Phase.WAITING_FOR_NETWORK -> R.string.settings_hotspot_waiting_network
            else -> R.string.settings_hotspot_checking
        }), palette.automotiveSecondaryText))
    }
    if (startupProblem != null) {
        val allowOnSystemScreen = startupProblem == CarHotspotTethering.Result.PERMISSION_REQUIRED &&
            CarHotspotTethering.appStartSupported()
        addBanner(bannerLabel(if (allowOnSystemScreen) getString(R.string.settings_write_settings_missing)
            else hotspotResultText(startupProblem), WARNING))
        if (!compact) addBanner(
            if (allowOnSystemScreen) bannerAction(getString(R.string.settings_write_settings_allow)) { openWriteSettingsAccess() }
            else bannerAction(getString(R.string.open_car_hotspot_settings)) { openCarWifiSettings() },
        )
    } else if (carHotspotOff()) {
        val name = AirPlayPersistence.loadManualHotspotSsid(this)
        val off = if (name.isBlank()) getString(R.string.hotspot_details_off) else getString(R.string.msg_car_hotspot_off, name)
        addBanner(bannerLabel(off, WARNING))
        if (!compact) addBanner(
            bannerAction(getString(R.string.open_car_hotspot_settings)) { openCarWifiSettings() },
        )
    } else {
        homeState.homeLastProblem = bannerLabel("", WARNING).apply {
            visibility = View.GONE
        }.also(::addBanner)
    }

    if (!identityInstalled) {
        addBanner(bannerLabel(getString(R.string.home_identity_missing), WARNING))
        setupError?.let { addBanner(bannerLabel(it, WARNING)) }
        addBanner(bannerAction(getString(R.string.settings_mfi_identity_import)) {
            pendingMfiIdentityFile = null
            chooseMfiIdentityFiles()
        })
    }

    updates.availableUpdate?.let { release ->
        addBanner(bannerAction(getString(R.string.update_available_home)) { openAvailableUpdate(release) })
    }

    val phoneName = CoPlayPreferences.phoneAddress(this)?.let {
        CoPlayPreferences.phoneName(this)
    } ?: getString(R.string.home_device_unselected)
    val initialWired = HomeCardTransport.wired(
        CarPlayBackgroundSession.hasSession(),
        AirPlayPersistence.loadWirelessEnabled(this),
    )
    val connectionCells = listOf(hero.homeDeviceCell, hero.homeLinkCell)
    for (cell in connectionCells) {
        cell.background = CoPlaySurfaceViews.automotiveRipple(cell.context, palette, palette.button)
        cell.foreground = focusRing(CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
    }
    if (!landscape) {
        hero.homeConnectionTilesRow.orientation = LinearLayout.VERTICAL
        for (cell in connectionCells) {
            cell.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) }
        }
    }
    hero.homeDeviceValue.text = phoneName
    homeState.homeDeviceValue = hero.homeDeviceValue
    hero.homeDeviceCell.setOnClickListener { choosePhone() }

    hero.homeLinkValue.text = homeVehicle.linkSummary(initialWired)
    homeState.homeLinkValue = hero.homeLinkValue
    hero.homeLinkCell.setOnClickListener {
        page = "settings"
        settingsCategory = SettingsCategory.CONNECTION
        render()
    }

    sessionState.connectButton = hero.homePrimaryButton.apply {
        foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette.copy(focusRing = ON_ACCENT), 16)
        setOnClickListener {
            if (CarPlayBackgroundSession.hasSession()) openProjection()
            else connect(true)
        }
    }
    hero.homeUsbButton.foreground = focusRing(16)
    hero.homeUsbButton.setOnClickListener { connect(false) }
    sessionState.disconnectButton = hero.homeDisconnectButton.apply {
        setTextColor(palette.automotiveDanger)
        backgroundTintList = ColorStateList.valueOf(palette.automotiveDangerSurface)
        strokeColor = ColorStateList.valueOf(palette.automotiveDanger)
        foreground = focusRing(16)
        visibility = View.GONE
        setOnClickListener {
            sessionState.disconnectButton?.isEnabled = false
            CarPlayBackgroundSession.stop { runOnUiThread { refreshStatus() } }
        }
    }
}
