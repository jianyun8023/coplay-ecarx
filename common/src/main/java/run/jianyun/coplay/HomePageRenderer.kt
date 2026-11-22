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

    internal fun CoPlayActivity.inflateHomeCockpitScreen(compact: Boolean): View {
        val landscape = !compact && resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            resources.configuration.screenWidthDp >= 720
        val themedContext = wrapHomeMaterialContext(this, palette)
        val inflater = android.view.LayoutInflater.from(themedContext)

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
            styleThemeButton(binding.headerThemeButton)
            binding.headerSettingsButton.setOnClickListener {
                page = "settings"
                render()
            }
            binding.headerCarHomeButton.setOnClickListener {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            }
            binding.headerLiveDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ACCENT)
            }
            homeState.homeHeaderLiveDot = binding.headerLiveDot
            homeState.homeHeaderLiveSummary = binding.headerLiveSummary
            bindCardsAndHero(
                heroBinding = binding.heroCard,
                navCard = binding.homeNavigationCard,
                musicCard = binding.homeMusicCard,
                vehicleCard = binding.homeVehicleCard,
            )
            binding.root
        } else {
            val binding = HomeCockpitScreenCompactBinding.inflate(inflater)
            styleThemeButton(binding.compactThemeButton)
            binding.compactSettingsButton.setOnClickListener {
                page = "settings"
                render()
            }
            binding.compactCarHomeButton.setOnClickListener {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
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

    internal fun CoPlayActivity.bindHomeHeroCard(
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
        val hasInlineWarningBanner = startupProblem != null || carHotspotOff() || !identityInstalled

        if (Build.VERSION.SDK_INT >= 28) {
            hero.heroCardRoot.outlineSpotShadowColor = if (appNight) 0xCC000000.toInt() else 0x26142030
            hero.heroCardRoot.outlineAmbientShadowColor = if (appNight) 0x80000000.toInt() else 0x16142030
        }

        // Top badges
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
        } else {
            hero.homeIdentityReadyBadge.visibility = View.GONE
        }

        hero.homeTransportChip.background = CoPlaySurfaceViews.surfaceDrawable(
            this, palette.button, null, CoPlayUiTokens.CHIP_RADIUS_DP,
        )
        homeState.homeCardTitle = hero.homeTransportChip

        // Center Hero Stage
        homeState.homeHeroAmbientGlow = hero.heroAmbientGlow
        homeState.homeHeroMedallion = hero.homeHeroMedallion.apply {
            applyPalette(palette)
            val sizePx = dp(
                when {
                    !landscape || compact -> 96
                    hasInlineWarningBanner -> 92
                    else -> 196
                },
            )
            layoutParams = layoutParams.apply { width = sizePx; height = sizePx }
        }
        status = hero.homeStatusTitle.apply {
            textSize = when {
                compact -> 22f
                hasInlineWarningBanner -> 24f
                else -> 34f
            }
        }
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

        // Inline Warning / Recovery / Update Banners
        val banners = hero.heroBannersContainer
        banners.removeAllViews()
        if (hotspotStartupRunning) {
            banners.addView(label(getString(when (hotspotStartupPhase) {
                CarHotspotSetup.Phase.STARTING -> R.string.settings_hotspot_starting
                CarHotspotSetup.Phase.WAITING_FOR_NETWORK -> R.string.settings_hotspot_waiting_network
                else -> R.string.settings_hotspot_checking
            }), 14, MUTED).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, 0, 0, dp(8))
            })
        }
        if (startupProblem != null) {
            val allowOnSystemScreen = startupProblem == CarHotspotTethering.Result.PERMISSION_REQUIRED &&
                CarHotspotTethering.appStartSupported()
            banners.addView(label(if (allowOnSystemScreen) getString(R.string.settings_write_settings_missing)
                else hotspotResultText(startupProblem), 13, WARNING).apply { setPadding(0, 0, 0, dp(6)) })
            if (!compact) banners.addView(
                if (allowOnSystemScreen) button(getString(R.string.settings_write_settings_allow), false) { openWriteSettingsAccess() }
                else button(getString(R.string.open_car_hotspot_settings), false) { openCarWifiSettings() },
                LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(10) },
            )
        } else if (carHotspotOff()) {
            val name = AirPlayPersistence.loadManualHotspotSsid(this)
            val off = if (name.isBlank()) getString(R.string.hotspot_details_off) else getString(R.string.msg_car_hotspot_off, name)
            banners.addView(label(off, 13, WARNING).apply { setPadding(0, 0, 0, dp(6)) })
            if (!compact) banners.addView(
                button(getString(R.string.open_car_hotspot_settings), false) { openCarWifiSettings() },
                LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(10) },
            )
        } else {
            homeState.homeLastProblem = label("", 13, WARNING).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, 0, 0, dp(8))
                visibility = View.GONE
            }.also(banners::addView)
        }

        if (!identityInstalled) {
            val alertRow = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(12), dp(10))
                background = CoPlaySurfaceViews.surfaceDrawable(this@bindHomeHeroCard, palette.warningSoft, WARNING, 14)
                val textCol = column().apply {
                    addView(label(getString(R.string.home_identity_missing), 14, WARNING, true))
                    setupError?.let { errorLine ->
                        addView(label(errorLine, 12, MUTED).apply { setPadding(0, dp(2), 0, 0) })
                    }
                }
                addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
                addView(
                    CoPlaySurfaceViews.createTagChip(
                        context = this@bindHomeHeroCard,
                        palette = palette,
                        label = getString(R.string.settings_mfi_identity_import),
                        textColor = WARNING,
                        fillColor = palette.surface,
                        strokeColor = WARNING,
                    ) {
                        pendingMfiIdentityFile = null
                        chooseMfiIdentityFiles()
                    },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) },
                )
            }
            banners.addView(alertRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }

        updates.availableUpdate?.let { release ->
            val message = getString(R.string.update_available_home)
            val tint = { alpha: Int -> (WARNING and 0x00FFFFFF) or (alpha shl 24) }
            val chip = GradientDrawable().apply {
                setColor(tint(0x26))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), tint(0x80))
            }
            banners.addView(label(message, 14, WARNING, true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(42)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isClickable = true
                isFocusable = true
                contentDescription = message
                background = RippleDrawable(
                    ColorStateList.valueOf(RIPPLE),
                    chip,
                    GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(12).toFloat() },
                )
                foreground = focusRing(radiusDp = 12)
                setOnClickListener { openAvailableUpdate(release) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }

        // Automotive-grade Dual Connection Info Tiles (Device + Link Mode)
        val phoneName = CoPlayPreferences.phoneAddress(this)?.let {
            CoPlayPreferences.phoneName(this)
        } ?: getString(R.string.home_device_unselected)
        val initialWired = HomeCardTransport.wired(
            CarPlayBackgroundSession.hasSession(),
            AirPlayPersistence.loadWirelessEnabled(this),
        )
        val iconPodBg = {
            CoPlaySurfaceViews.surfaceDrawable(
                this,
                fill = palette.accentSoft,
                stroke = ColorUtils.setAlphaComponent(palette.accent, if (appNight) 0x48 else 0x36),
                radiusDp = 13,
            )
        }
        hero.homeDeviceIconPod.background = iconPodBg()
        hero.homeLinkIconPod.background = iconPodBg()
        hero.homeDeviceCell.foreground = focusRing(18)
        hero.homeLinkCell.foreground = focusRing(18)
        if (compact) {
            hero.homeDeviceCell.minimumHeight = dp(68)
            hero.homeLinkCell.minimumHeight = dp(68)
            hero.homeDeviceValue.textSize = 15.5f
            hero.homeLinkValue.textSize = 15.5f
            hero.homePrimaryButton.layoutParams = hero.homePrimaryButton.layoutParams.apply { height = dp(58) }
            hero.homePrimaryButton.textSize = 18f
            hero.homeSecondaryActionRow.layoutParams = hero.homeSecondaryActionRow.layoutParams.apply { height = dp(50) }
            hero.homeUsbButton.textSize = 15f
            hero.homeDisconnectButton.textSize = 15f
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

        // Commanding Bottom MaterialButton Action Deck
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
