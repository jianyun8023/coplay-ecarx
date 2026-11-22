package run.jianyun.coplay

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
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
        val shape = CoPlaySurfaceViews.surfaceDrawable(this, palette.button, palette.outline, CoPlayUiTokens.CHIP_RADIUS_DP)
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
            val largeText = resources.configuration.fontScale >= 1.25f
            binding.homeNavigationCard.showTripDetails(!shortStage || !largeText)
            binding.homeMusicCard.sizeArtwork(
                if (shortStage || largeText) R.dimen.home_artwork_short_size else R.dimen.home_artwork_size,
            )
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
    if (!landscape) {
        val size = resources.getDimensionPixelSize(R.dimen.home_brand_badge_compact_size)
        hero.homeBrandBadgeFrame.layoutParams = hero.homeBrandBadgeFrame.layoutParams.apply {
            width = size
            height = size
        }
        hero.heroBottomSpacer.visibility = View.GONE
        (hero.heroRowsDivider.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(16)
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
            label(primaryMessage, 20, color, bold = secondaryMessage != null),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        if (!secondaryMessage.isNullOrBlank()) {
            textCol.addView(
                label(secondaryMessage, 20, color),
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
                textSize = 20f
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
        val problemText = label("", 20, WARNING)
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
    val initialWired = HomeCardTransport.wired(
        CarPlayBackgroundSession.hasSession(),
        AirPlayPersistence.loadWirelessEnabled(this),
    )
    val connectionCells = listOf(hero.homeDeviceCell, hero.homeLinkCell)
    for (cell in connectionCells) {
        cell.background = CoPlaySurfaceViews.automotiveRipple(
            cell.context, palette, palette.button, stroke = palette.outline,
        )
        cell.foreground = focusRing(CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
    }
    if (!landscape) {
        hero.homeDeviceValue.maxLines = 2
        hero.homeLinkValue.maxLines = 2
    }
    hero.homeDeviceValue.text = phoneName
    homeState.homeDeviceValue = hero.homeDeviceValue
    hero.homeDeviceCell.setOnClickListener { choosePhone() }

    homeState.homeLinkValue = hero.homeLinkValue
    homeState.homeLinkIcon = hero.homeLinkIcon
    renderHomeLink(initialWired)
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
        iconTint = ColorStateList.valueOf(palette.automotiveDanger)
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

internal fun CoPlayActivity.renderHomeLink(wired: Boolean) {
    homeState.homeLinkValue?.text = homeVehicle.linkSummary(wired)
    homeState.homeLinkIcon?.setImageResource(if (wired) R.drawable.ic_home_usb else R.drawable.ic_dp_connection)
}

internal fun CoPlayActivity.syncHomeBannersVisibility() {
    val container = homeState.homeBannersContainer ?: return
    val hasVisibleChild = (0 until container.childCount).any { container.getChildAt(it).visibility == View.VISIBLE }
    container.visibility = if (hasVisibleChild) View.VISIBLE else View.GONE
}
