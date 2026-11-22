package run.jianyun.coplay.ui.home

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DimenRes
import androidx.core.graphics.ColorUtils
import com.google.android.material.card.MaterialCardView
import run.jianyun.coplay.CarPlayMediaSession
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.GlanceText
import run.jianyun.coplay.NavigationWidgetUpdater
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.host.R
import run.jianyun.coplay.host.databinding.HomeMusicCardBinding
import run.jianyun.coplay.host.databinding.HomeNavigationCardBinding
import run.jianyun.coplay.host.databinding.HomeVehicleCardBinding
import run.jianyun.coplay.host.databinding.HomeVehicleTileBinding
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.transport.VehicleGear
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

private fun isDarkPalette(palette: CoPlayPalette): Boolean =
    ColorUtils.calculateLuminance(palette.surface) < 0.5

internal fun wrapHomeMaterialContext(context: Context, palette: CoPlayPalette): Context {
    val ta = context.obtainStyledAttributes(intArrayOf(R.attr.coplayCardBackground))
    val hasTheme = try {
        ta.hasValue(0)
    } finally {
        ta.recycle()
    }
    if (hasTheme) return context
    val styleRes = if (isDarkPalette(palette)) R.style.Theme_CoPlay_Home_Dark else R.style.Theme_CoPlay_Home_Light
    return ContextThemeWrapper(context, styleRes)
}

private fun resolvePaletteFromContext(context: Context): CoPlayPalette {
    val ta = context.obtainStyledAttributes(intArrayOf(R.attr.coplaySurface))
    return try {
        val surface = ta.getColor(0, CoPlayPalette.DARK.surface)
        if (ColorUtils.calculateLuminance(surface) < 0.5) CoPlayPalette.DARK else CoPlayPalette.LIGHT
    } finally {
        ta.recycle()
    }
}

/** Splits a formatted distance or measurement string like "350 米" or "39.4 L" into number + unit. */
internal fun splitMetricNumberAndUnit(raw: String): Pair<String, String?> {
    val trimmed = raw.trim()
    val spaceIdx = trimmed.indexOf(' ')
    if (spaceIdx <= 0 || spaceIdx >= trimmed.lastIndex) return trimmed to null
    val head = trimmed.substring(0, spaceIdx)
    val tail = trimmed.substring(spaceIdx + 1).trim()
    val looksNumeric = head.any { it.isDigit() } || head == "--"
    return if (looksNumeric && tail.isNotEmpty()) head to tail else trimmed to null
}

/** Keeps metric value and unit baseline-aligned on one line whenever they fit, stacking vertically only on overflow. */
internal class InlineMetricReadingLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {
    private val inlineGapPx = CoPlayUiTokens.dp(context, 8)
    private val stackedGapPx = CoPlayUiTokens.dp(context, 2)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val valueView = getChildAt(0) as? TextView
        val unitView = getChildAt(1) as? TextView
        if (valueView != null && unitView != null && unitView.visibility == View.VISIBLE) {
            val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val mode = MeasureSpec.getMode(widthMeasureSpec)
            val needed = ceil(Layout.getDesiredWidth(valueView.text, valueView.paint)).toInt() +
                valueView.paddingLeft + valueView.paddingRight +
                inlineGapPx +
                ceil(Layout.getDesiredWidth(unitView.text, unitView.paint)).toInt() +
                unitView.paddingLeft + unitView.paddingRight
            val fitsInline = mode == MeasureSpec.UNSPECIFIED || available <= 0 || needed <= available
            orientation = if (fitsInline) HORIZONTAL else VERTICAL
            isBaselineAligned = fitsInline
            val unitLp = unitView.layoutParams as LayoutParams
            unitLp.marginStart = if (fitsInline) inlineGapPx else 0
            unitLp.topMargin = if (fitsInline) 0 else stackedGapPx
            unitLp.resolveLayoutDirection(layoutDirection)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/**
 * Right-top-left Home card dedicated to live CarPlay turn-by-turn navigation guidance,
 * real-time 0x5204 lane guidance strip, destination, and structured 3-column trip computer.
 */
internal class HomeNavigationCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : MaterialCardView(wrapHomeMaterialContext(context, resolvePaletteFromContext(context)), attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolvePaletteFromContext(this.context)
    private var onReturnToCarPlay: () -> Unit = {}
    private val binding: HomeNavigationCardBinding
    private var currentlyConnected = false

    constructor(
        context: Context,
        palette: CoPlayPalette,
        compact: Boolean = false,
        onReturnToCarPlay: () -> Unit,
    ) : this(wrapHomeMaterialContext(context, palette)) {
        configure(palette, compact, onReturnToCarPlay)
    }

    init {
        cardElevation = resources.getDimension(R.dimen.home_card_elevation)
        radius = resources.getDimension(R.dimen.home_card_radius)
        setCardBackgroundColor(palette.surface)
        strokeColor = palette.outline
        strokeWidth = CoPlayUiTokens.dp(this.context, 1).coerceAtLeast(1)
        preventCornerOverlap = false
        useCompatPadding = false

        binding = HomeNavigationCardBinding.inflate(LayoutInflater.from(this.context), this, true)
        binding.navStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.automotiveSecondaryText)
        }
        binding.navMetricsBar.background = CoPlaySurfaceViews.surfaceDrawable(this.context, palette.button, stroke = null, radiusDp = 14)
        binding.navFooterHintBar.background = CoPlaySurfaceViews.surfaceDrawable(this.context, palette.accentSoft, stroke = null, radiusDp = 14)
        binding.navLaneStrip.applyPalette(palette)
        foreground = CoPlaySurfaceViews.focusRingDrawable(this.context, palette, 24)
        setOnClickListener { if (currentlyConnected) onReturnToCarPlay() }
        bind(CarPlayGlance.snapshot(), CarPlayGlance.currentLanes())
    }

    fun configure(
        palette: CoPlayPalette,
        compact: Boolean = false,
        onReturnToCarPlay: () -> Unit,
    ) {
        this.palette = palette
        this.onReturnToCarPlay = onReturnToCarPlay
        setCardBackgroundColor(palette.surface)
        strokeColor = palette.outline
        binding.navMetricsBar.background = CoPlaySurfaceViews.surfaceDrawable(context, palette.button, stroke = null, radiusDp = 14)
        binding.navFooterHintBar.background = CoPlaySurfaceViews.surfaceDrawable(context, palette.accentSoft, stroke = null, radiusDp = 14)
        binding.navLaneStrip.applyPalette(palette)
        if (compact) {
            binding.navArrowBox.layoutParams = binding.navArrowBox.layoutParams.apply {
                width = CoPlayUiTokens.dp(context, 76)
                height = width
            }
            binding.navHeroStage.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = CoPlayUiTokens.dp(context, 10)
            }
        }
        bind(CarPlayGlance.snapshot(), CarPlayGlance.currentLanes())
    }

    fun showTripDetails(visible: Boolean) {
        binding.navTripDetails.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun bindLanes(lanes: List<LaneGuidanceLane>) {
        val snapshot = CarPlayGlance.snapshot()
        val guiding = snapshot.connected && snapshot.maneuverType != null
        binding.navLaneStrip.bind(if (guiding) lanes else emptyList())
    }

    fun bind(
        snapshot: CarPlayGlance.Snapshot,
        lanes: List<LaneGuidanceLane> = CarPlayGlance.currentLanes(),
    ) {
        currentlyConnected = snapshot.connected
        isClickable = snapshot.connected
        isFocusable = snapshot.connected

        val maneuver = snapshot.maneuverType
        val guiding = snapshot.connected && maneuver != null
        val badgeColor = when {
            guiding -> palette.success
            snapshot.connected -> palette.accent
            else -> palette.automotiveSecondaryText
        }
        val badgeBg = when {
            guiding -> palette.successSoft
            snapshot.connected -> palette.accentSoft
            else -> palette.button
        }
        (binding.navStatusDot.background as? GradientDrawable)?.setColor(badgeColor)
        binding.navStatusBadgeText.text = context.getString(
            when {
                guiding -> R.string.home_nav_guiding_badge
                snapshot.connected -> R.string.home_glance_live_badge
                else -> R.string.home_glance_idle_badge
            },
        )
        binding.navStatusBadgeText.setTextColor(badgeColor)
        binding.navStatusBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = badgeBg,
            stroke = null,
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )

        binding.navPrimaryText.setTextAppearance(
            if (guiding) R.style.TextAppearance_CoPlay_Home_Value else R.style.TextAppearance_CoPlay_Home_Heading,
        )
        binding.navSecondaryText.setTextAppearance(
            if (guiding) R.style.TextAppearance_CoPlay_Home_Heading else R.style.TextAppearance_CoPlay_Home_Status,
        )

        when {
            !snapshot.connected -> {
                binding.navArrowBox.background = CoPlaySurfaceViews.surfaceDrawable(context, palette.button, stroke = null, radiusDp = 20)
                binding.navArrowIcon.setImageResource(R.drawable.ic_dp_navigation)
                binding.navArrowIcon.imageTintList = ColorStateList.valueOf(palette.automotiveSecondaryText)
                binding.navPrimaryText.text = context.getString(R.string.home_glance_idle_headline)
                binding.navPrimaryUnit.visibility = View.GONE
                binding.navSecondaryText.text = context.getString(R.string.home_glance_idle_detail)
                binding.navDestinationText.visibility = View.GONE
                binding.navLaneStrip.bind(emptyList())
                binding.navMetricsBar.visibility = View.GONE
                binding.navFooterHintBar.visibility = View.GONE
            }
            maneuver == null -> {
                binding.navArrowBox.background = CoPlaySurfaceViews.surfaceDrawable(context, palette.accentSoft, stroke = null, radiusDp = 20)
                binding.navArrowIcon.setImageResource(R.drawable.ic_dp_navigation)
                binding.navArrowIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                binding.navPrimaryText.text = context.getString(R.string.home_glance_no_route_headline)
                binding.navPrimaryUnit.visibility = View.GONE
                binding.navSecondaryText.text = context.getString(R.string.widget_no_route)
                binding.navDestinationText.visibility = View.GONE
                binding.navLaneStrip.bind(emptyList())
                binding.navMetricsBar.visibility = View.GONE
                binding.navFooterHintBar.visibility = View.VISIBLE
                binding.navFooterHintIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                binding.navFooterHintText.text = context.getString(R.string.home_nav_footer_connected)
                binding.navFooterHintText.setTextColor(palette.accent)
            }
            else -> {
                binding.navArrowBox.background = CoPlaySurfaceViews.surfaceDrawable(context, palette.accentSoft, stroke = null, radiusDp = 20)
                binding.navArrowIcon.setImageResource(NavigationWidgetUpdater.arrow(maneuver, snapshot.drivingSide))
                binding.navArrowIcon.imageTintList = ColorStateList.valueOf(palette.accent)

                val distanceRaw = GlanceText.distance(context, snapshot.distanceMeters.toLong())
                val (num, unit) = splitMetricNumberAndUnit(distanceRaw)
                binding.navPrimaryText.text = num
                if (unit != null) {
                    binding.navPrimaryUnit.text = unit
                    binding.navPrimaryUnit.visibility = View.VISIBLE
                } else {
                    binding.navPrimaryUnit.visibility = View.GONE
                }

                binding.navSecondaryText.text = snapshot.road.ifBlank { context.getString(R.string.home_glance_no_route_headline) }
                val dest = snapshot.destination.trim()
                if (dest.isNotEmpty() && !dest.equals(snapshot.road.trim(), ignoreCase = true)) {
                    binding.navDestinationText.text = context.getString(R.string.home_nav_destination_prefix, dest)
                    binding.navDestinationText.visibility = View.VISIBLE
                } else {
                    binding.navDestinationText.visibility = View.GONE
                }
                binding.navLaneStrip.bind(lanes)

                val hasTripMetrics = snapshot.arrivalEpochSeconds != null ||
                    snapshot.remainingMeters != null || snapshot.remainingSeconds != null
                if (hasTripMetrics) {
                    binding.navEtaValue.text = snapshot.arrivalEpochSeconds?.let {
                        DateFormat.getTimeFormat(context).format(Date(it * 1000))
                    } ?: "--"
                    binding.navDistanceValue.text = snapshot.remainingMeters?.let { GlanceText.distance(context, it) } ?: "--"
                    binding.navTimeValue.text = snapshot.remainingSeconds?.let { GlanceText.duration(context, it) } ?: "--"
                    binding.navMetricsBar.visibility = View.VISIBLE
                    binding.navFooterHintBar.visibility = View.GONE
                } else {
                    binding.navMetricsBar.visibility = View.GONE
                    binding.navFooterHintBar.visibility = View.VISIBLE
                    binding.navFooterHintIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                    binding.navFooterHintText.text = context.getString(R.string.home_nav_footer_connected)
                    binding.navFooterHintText.setTextColor(palette.accent)
                }
            }
        }
    }
}

/** Now Playing metadata and transport controls on the Home page. */
internal class HomeMusicCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : MaterialCardView(wrapHomeMaterialContext(context, resolvePaletteFromContext(context)), attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolvePaletteFromContext(this.context)
    private var onReturnToCarPlay: () -> Unit = {}
    private var onMediaCommand: (Int) -> Unit = {}
    private val binding: HomeMusicCardBinding
    private var currentlyConnected = false

    constructor(
        context: Context,
        palette: CoPlayPalette,
        compact: Boolean = false,
        onReturnToCarPlay: () -> Unit,
        onMediaCommand: (Int) -> Unit,
    ) : this(wrapHomeMaterialContext(context, palette)) {
        configure(palette, compact, onReturnToCarPlay, onMediaCommand)
    }

    init {
        cardElevation = resources.getDimension(R.dimen.home_card_elevation)
        radius = resources.getDimension(R.dimen.home_card_radius)
        setCardBackgroundColor(palette.surface)
        strokeColor = palette.outline
        strokeWidth = CoPlayUiTokens.dp(this.context, 1).coerceAtLeast(1)
        preventCornerOverlap = false
        useCompatPadding = false

        binding = HomeMusicCardBinding.inflate(LayoutInflater.from(this.context), this, true)
        binding.musicArtwork.applyPalette(palette)
        binding.musicProgressBar.applyPalette(palette)
        foreground = CoPlaySurfaceViews.focusRingDrawable(this.context, palette, 24)

        setOnClickListener { if (currentlyConnected) onReturnToCarPlay() }
        binding.musicPrevButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.PREVIOUS) }
        binding.musicPlayPauseButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.PLAY_PAUSE) }
        binding.musicNextButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.NEXT) }
        for (button in listOf(binding.musicPrevButton, binding.musicPlayPauseButton, binding.musicNextButton)) {
            button.foreground = CoPlaySurfaceViews.focusRingDrawable(this.context, palette, CoPlayUiTokens.PILL_RADIUS_DP)
        }

        bind(CarPlayMediaSession.uiSnapshot(), CarPlayGlance.snapshot())
    }

    fun configure(
        palette: CoPlayPalette,
        compact: Boolean = false,
        onReturnToCarPlay: () -> Unit,
        onMediaCommand: (Int) -> Unit,
    ) {
        this.palette = palette
        this.onReturnToCarPlay = onReturnToCarPlay
        this.onMediaCommand = onMediaCommand
        setCardBackgroundColor(palette.surface)
        strokeColor = palette.outline
        binding.musicArtwork.applyPalette(palette)
        binding.musicProgressBar.applyPalette(palette)
        sizeArtwork(if (compact) R.dimen.home_artwork_compact_size else R.dimen.home_artwork_size)
        if (compact) {
            binding.musicHeroStage.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = CoPlayUiTokens.dp(context, 10)
            }
        }
        bind(CarPlayMediaSession.uiSnapshot(), CarPlayGlance.snapshot())
    }

    fun sizeArtwork(@DimenRes dimension: Int) {
        val edge = resources.getDimensionPixelSize(dimension)
        val params = binding.musicArtwork.layoutParams
        if (params.width == edge) return
        params.width = edge
        params.height = edge
        binding.musicArtwork.layoutParams = params
    }

    fun bind(media: CarPlayMediaSession.NowPlayingUiSnapshot, glance: CarPlayGlance.Snapshot) {
        val connected = media.connected || glance.connected
        currentlyConnected = connected
        isClickable = connected
        isFocusable = connected

        val fallbackParts = glance.song?.takeIf { connected && it.isNotBlank() }?.split(" — ", limit = 2)
        val resolvedTitle = media.title?.takeIf { connected && it.isNotBlank() }
            ?: fallbackParts?.getOrNull(0)?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedArtist = media.artist?.takeIf { connected && it.isNotBlank() }
            ?: fallbackParts?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedAlbum = media.album?.takeIf { connected && it.isNotBlank() }
        val resolvedSource = media.sourceApp?.takeIf { connected && it.isNotBlank() }
        val playing = connected && (media.playing || glance.playing)
        val hasTrack = resolvedTitle != null

        val activeArtwork = if (connected) media.artwork?.takeUnless { it.isRecycled } else null
        val badgeColor = when {
            playing -> palette.accent
            hasTrack -> palette.primaryText
            else -> palette.automotiveSecondaryText
        }
        val badgeBg = if (playing) palette.accentSoft else palette.button
        binding.musicStatusIcon.imageTintList = ColorStateList.valueOf(badgeColor)
        binding.musicStatusBadgeText.text = when {
            resolvedSource != null -> resolvedSource
            playing -> context.getString(R.string.home_glance_playing)
            hasTrack -> context.getString(R.string.home_glance_paused)
            else -> context.getString(R.string.home_music_idle_badge)
        }
        binding.musicStatusBadgeText.setTextColor(badgeColor)
        binding.musicStatusBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = badgeBg,
            stroke = null,
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )

        // Artwork & metadata hierarchy
        binding.musicArtwork.bind(activeArtwork, isActive = playing)
        if (hasTrack) {
            binding.musicTitleView.text = resolvedTitle
            binding.musicTitleView.setTextColor(palette.primaryText)
            binding.musicArtistView.text = resolvedArtist ?: resolvedSource ?: context.getString(R.string.home_glance_playing)
            binding.musicArtistView.setTextColor(palette.automotiveSecondaryText)
            binding.musicAlbumView.text = resolvedAlbum
            binding.musicAlbumView.visibility = if (resolvedAlbum == null) View.GONE else View.VISIBLE
        } else {
            binding.musicTitleView.text = context.getString(R.string.home_music_idle_headline)
            binding.musicTitleView.setTextColor(palette.automotiveSecondaryText)
            binding.musicArtistView.text = context.getString(
                if (connected) R.string.home_music_connected_hint else R.string.home_music_idle_artist,
            )
            binding.musicArtistView.setTextColor(palette.automotiveSecondaryText)
            binding.musicAlbumView.visibility = View.GONE
        }

        // Progress bar & tabular timestamps
        val durationMs = media.durationMillis?.takeIf { connected && it > 0L }
        val elapsedMs = if (connected && hasTrack) media.currentElapsedMillis() else null
        binding.musicProgressBar.visibility = if (durationMs != null || elapsedMs != null) View.VISIBLE else View.GONE
        binding.musicTimeRow.visibility = if (hasTrack) View.VISIBLE else View.GONE
        if (durationMs != null && elapsedMs != null) {
            val fraction = (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            binding.musicProgressBar.bind(fraction, isActive = true, accentColor = palette.accent)
            binding.musicElapsedView.text = formatTime(elapsedMs)
            binding.musicDurationView.text = formatTime(durationMs)
        } else {
            binding.musicProgressBar.bind(0f, isActive = false)
            binding.musicElapsedView.text = if (elapsedMs != null) formatTime(elapsedMs) else "--:--"
            binding.musicDurationView.text = if (durationMs != null) formatTime(durationMs) else "--:--"
        }
        binding.musicTransportHintView.text = when {
            playing -> context.getString(R.string.home_glance_playing)
            hasTrack -> context.getString(R.string.home_glance_paused)
            else -> ""
        }

        binding.musicPlayPauseButton.setImageResource(if (playing) R.drawable.ic_dp_media_pause else R.drawable.ic_dp_media_play)
        binding.musicPrevButton.background = CoPlaySurfaceViews.automotiveRipple(
            context, palette, palette.button, stroke = palette.outline, radiusDp = 999,
        )
        binding.musicNextButton.background = CoPlaySurfaceViews.automotiveRipple(
            context, palette, palette.button, stroke = palette.outline, radiusDp = 999,
        )
        binding.musicPlayPauseButton.background = CoPlaySurfaceViews.automotiveRipple(
            context,
            palette,
            fill = if (connected) palette.accent else palette.button,
            stroke = if (connected) null else palette.outline,
            radiusDp = 999,
        )
        binding.musicPrevButton.imageTintList = ColorStateList.valueOf(if (connected) palette.primaryText else palette.automotiveSecondaryText)
        binding.musicNextButton.imageTintList = ColorStateList.valueOf(if (connected) palette.primaryText else palette.automotiveSecondaryText)
        binding.musicPlayPauseButton.imageTintList = ColorStateList.valueOf(if (connected) palette.onAccent else palette.automotiveSecondaryText)
        binding.musicPrevButton.isEnabled = connected
        binding.musicPlayPauseButton.isEnabled = connected
        binding.musicNextButton.isEnabled = connected
        binding.musicTransportRow.alpha = if (connected) 1f else 0.62f
    }

    private fun formatTime(millis: Long): String {
        val totalSeconds = (millis / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }
}

/** Home telemetry tiles bound to the driver's configured metrics. */
internal class HomeVehicleBasicsCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : MaterialCardView(wrapHomeMaterialContext(context, resolvePaletteFromContext(context)), attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolvePaletteFromContext(this.context)
    private var compactMode = false
    private var onCustomize: () -> Unit = {}
    private var onMetricClick: (HomeVehicleMetric) -> Unit = { onCustomize() }
    private val binding: HomeVehicleCardBinding
    private val tileBindings: List<HomeVehicleTileBinding>
    private val boundMetrics = MutableList(HomeVehicleMetric.SLOT_COUNT) { HomeVehicleMetric.DEFAULTS[it] }

    constructor(
        context: Context,
        palette: CoPlayPalette,
        compact: Boolean = false,
        onCustomize: () -> Unit,
        onMetricClick: (HomeVehicleMetric) -> Unit = { onCustomize() },
    ) : this(wrapHomeMaterialContext(context, palette)) {
        configure(palette, compact, onCustomize, onMetricClick)
    }

    init {
        cardElevation = resources.getDimension(R.dimen.home_card_elevation)
        radius = resources.getDimension(R.dimen.home_card_radius)
        setCardBackgroundColor(palette.surface)
        strokeColor = palette.outline
        strokeWidth = CoPlayUiTokens.dp(this.context, 1).coerceAtLeast(1)
        preventCornerOverlap = false
        useCompatPadding = false

        binding = HomeVehicleCardBinding.inflate(LayoutInflater.from(this.context), this, true)
        tileBindings = listOf(binding.vehicleTile0, binding.vehicleTile1, binding.vehicleTile2, binding.vehicleTile3)
        styleCustomizeChip()
        binding.vehicleCustomizeChip.isFocusable = true
        binding.vehicleCustomizeChip.setOnClickListener { onCustomize() }
        tileBindings.forEachIndexed { idx, tile ->
            tile.tileCardRoot.foreground = CoPlaySurfaceViews.focusRingDrawable(this.context, palette, 16)
            tile.tileCardRoot.isFocusable = true
            tile.tileCardRoot.setOnClickListener { onMetricClick(boundMetrics[idx]) }
        }
    }

    private fun styleCustomizeChip() {
        binding.vehicleCustomizeChip.setTextColor(palette.primaryText)
        binding.vehicleCustomizeChip.background = CoPlaySurfaceViews.automotiveRipple(
            context, palette, palette.button, stroke = palette.outline, radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )
        binding.vehicleCustomizeChip.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayUiTokens.PILL_RADIUS_DP)
    }

    fun configure(
        palette: CoPlayPalette,
        compact: Boolean = false,
        onCustomize: () -> Unit,
        onMetricClick: (HomeVehicleMetric) -> Unit = { onCustomize() },
    ) {
        this.palette = palette
        this.compactMode = compact
        this.onCustomize = onCustomize
        this.onMetricClick = onMetricClick
        setCardBackgroundColor(palette.surface)
        strokeColor = palette.outline
        styleCustomizeChip()
        if (compact) {
            binding.vehicleCardSurface.setPadding(
                CoPlayUiTokens.dp(context, 16), CoPlayUiTokens.dp(context, 16),
                CoPlayUiTokens.dp(context, 16), CoPlayUiTokens.dp(context, 16),
            )
            binding.vehicleGrid.layoutParams = (binding.vehicleGrid.layoutParams as LinearLayout.LayoutParams).apply {
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                weight = 0f
            }
            val gap = resources.getDimensionPixelSize(R.dimen.home_gap_small)
            binding.vehicleFirstRow.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            binding.vehicleSecondRow.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = gap }
            for (tile in tileBindings) {
                tile.tileReadingSpacer.visibility = View.GONE
            }
        }
    }

    fun useSingleRow(singleRow: Boolean) {
        val orientation = if (singleRow) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (binding.vehicleGrid.orientation == orientation) return
        binding.vehicleGrid.orientation = orientation
        val gap = resources.getDimensionPixelSize(R.dimen.home_gap_small)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        binding.vehicleFirstRow.layoutParams = if (singleRow) {
            LinearLayout.LayoutParams(0, match, 1f).apply { marginEnd = gap }
        } else if (compactMode) {
            LinearLayout.LayoutParams(match, wrap)
        } else {
            LinearLayout.LayoutParams(match, wrap, 1f)
        }
        binding.vehicleSecondRow.layoutParams = if (singleRow) {
            LinearLayout.LayoutParams(0, match, 1f)
        } else if (compactMode) {
            LinearLayout.LayoutParams(match, wrap).apply { topMargin = gap }
        } else {
            LinearLayout.LayoutParams(match, wrap, 1f).apply { topMargin = gap }
        }
        updateColumnWeights()
    }

    private fun updateColumnWeights() {
        val singleRow = binding.vehicleGrid.orientation == LinearLayout.HORIZONTAL
        // Reserve room for long readings without moving the other tiles as the values change.
        val weights = boundMetrics.map { metric ->
            if (!singleRow) 1f else when (metric) {
                HomeVehicleMetric.ODOMETER -> 1.35f
                HomeVehicleMetric.TIRE_PRESSURE -> 1.7f
                else -> 1f
            }
        }
        for ((tile, weight) in tileBindings.zip(weights)) {
            setColumnWeight(tile.tileCardRoot, weight)
        }
        if (singleRow) {
            setColumnWeight(binding.vehicleFirstRow, weights[0] + weights[1])
            setColumnWeight(binding.vehicleSecondRow, weights[2] + weights[3])
        }
    }

    private fun setColumnWeight(view: View, weight: Float) {
        val params = view.layoutParams as LinearLayout.LayoutParams
        if (params.weight == weight) return
        params.weight = weight
        view.layoutParams = params
    }

    private fun gearLetter(gear: VehicleGear?): String? = when (gear) {
        VehicleGear.PARK -> "P"
        VehicleGear.REVERSE -> "R"
        VehicleGear.NEUTRAL -> "N"
        VehicleGear.DRIVE -> "D"
        else -> null
    }

    fun bind(
        selectedMetrics: List<HomeVehicleMetric>,
        snapshot: HomeVehicleTelemetry.Snapshot,
        nightNow: Boolean,
    ) {
        val normalized = HomeVehicleMetric.normalize(selectedMetrics)
        normalized.forEachIndexed { index, metric ->
            val tile = tileBindings.getOrNull(index) ?: return@forEachIndexed
            boundMetrics[index] = metric
            val display = HomeVehicleTelemetry.formatTile(context, metric, snapshot, nightNow)
            val accentColor = when (display.tone) {
                HomeVehicleTelemetry.Tone.NEUTRAL -> palette.primaryText
                HomeVehicleTelemetry.Tone.ACCENT -> palette.accent
                HomeVehicleTelemetry.Tone.SUCCESS -> palette.success
                HomeVehicleTelemetry.Tone.WARNING -> palette.warning
                HomeVehicleTelemetry.Tone.DANGER -> palette.automotiveDanger
            }
            tile.tileMetricIcon.setImageResource(
                when (metric) {
                    HomeVehicleMetric.FUEL_LEVEL -> R.drawable.ic_home_fuel
                    HomeVehicleMetric.RANGE -> R.drawable.ic_home_range
                    HomeVehicleMetric.SPEED_GEAR -> R.drawable.ic_dp_dashboard
                    HomeVehicleMetric.DOORS -> R.drawable.ic_home_doors
                    HomeVehicleMetric.ODOMETER -> R.drawable.ic_home_odometer
                    HomeVehicleMetric.TIRE_PRESSURE -> R.drawable.ic_home_tire
                    HomeVehicleMetric.DAY_NIGHT -> if (nightNow) R.drawable.ic_dp_night else R.drawable.ic_dp_day
                    HomeVehicleMetric.LOCATION_SOURCE -> R.drawable.ic_home_location
                },
            )
            tile.tileMetricIcon.imageTintList = ColorStateList.valueOf(
                if (display.tone == HomeVehicleTelemetry.Tone.NEUTRAL) palette.accent else accentColor,
            )
            tile.tileLabel.text = context.getString(metric.labelRes)
            tile.tileDetail.text = display.detail
            val showDetail = !display.available || display.tone == HomeVehicleTelemetry.Tone.WARNING ||
                display.tone == HomeVehicleTelemetry.Tone.DANGER || metric == HomeVehicleMetric.DOORS ||
                metric == HomeVehicleMetric.LOCATION_SOURCE
            tile.tileDetail.visibility = if (showDetail && display.detail.isNotBlank()) View.VISIBLE else View.GONE
            val (number, unit) = if (metric == HomeVehicleMetric.SPEED_GEAR) {
                (snapshot.speedKmh?.roundToInt()?.toString() ?: "--") to "km/h"
            } else {
                splitMetricNumberAndUnit(display.value)
            }
            tile.tileValue.setTextAppearance(
                if (unit != null || !display.available) R.style.TextAppearance_CoPlay_Home_Value
                else R.style.TextAppearance_CoPlay_Home_Heading,
            )
            tile.tileValue.setTextColor(accentColor)
            tile.tileValue.text = number
            tile.tileUnit.text = unit
            tile.tileUnit.visibility = if (unit == null) View.GONE else View.VISIBLE
            if (metric == HomeVehicleMetric.SPEED_GEAR) {
                val gear = gearLetter(snapshot.gear)
                if (gear != null) {
                    tile.tileGearBadge.text = gear
                    tile.tileGearBadge.setTextColor(palette.accent)
                    tile.tileGearBadge.background = CoPlaySurfaceViews.surfaceDrawable(
                        context,
                        fill = palette.accentSoft,
                        stroke = ColorUtils.setAlphaComponent(palette.accent, if (isDarkPalette(palette)) 0x60 else 0x45),
                        radiusDp = 8,
                    )
                    tile.tileGearBadge.visibility = View.VISIBLE
                } else {
                    tile.tileGearBadge.visibility = View.GONE
                }
            } else {
                tile.tileGearBadge.visibility = View.GONE
            }
            tile.tileCardRoot.contentDescription = "${context.getString(metric.labelRes)} ${display.value}${if (display.detail.isNotEmpty()) "，" + display.detail else ""}"
        }
        if (binding.vehicleGrid.orientation == LinearLayout.HORIZONTAL) updateColumnWeights()
    }
}

/**
 * Automotive 2-column tile picker letting the user choose exactly 4 vehicle metrics from the 8-item pool.
 */
internal object HomeVehicleMetricPickerDialog {
    fun show(
        context: Context,
        dialogBuilder: AlertDialog.Builder,
        palette: CoPlayPalette,
        currentSelection: List<HomeVehicleMetric>,
        onSaved: (List<HomeVehicleMetric>) -> Unit,
    ): AlertDialog {
        fun dp(value: Int) = CoPlayUiTokens.dp(context, value)
        val chosen = HomeVehicleMetric.normalize(currentSelection).toMutableList()
        val counterView = TextView(context).apply {
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val ph = dp(12)
            val pv = dp(5)
            setPadding(ph, pv, ph, pv)
        }
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(12))
            addView(counterView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(10))
        }
        val tileHolders = linkedMapOf<HomeVehicleMetric, Pair<LinearLayout, CheckBox>>()
        var dialogRef: AlertDialog? = null

        fun refreshState() {
            val count = chosen.size
            val complete = count == HomeVehicleMetric.SLOT_COUNT
            counterView.text = context.getString(R.string.home_vehicle_picker_count, count)
            counterView.setTextColor(if (complete) palette.accent else palette.warning)
            counterView.background = CoPlaySurfaceViews.surfaceDrawable(
                context,
                fill = if (complete) palette.accentSoft else palette.warningSoft,
                stroke = null,
                radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
            )
            val atLimit = count >= HomeVehicleMetric.SLOT_COUNT
            for ((metric, pair) in tileHolders) {
                val (tile, box) = pair
                val isSelected = metric in chosen
                if (box.isChecked != isSelected) box.isChecked = isSelected
                val enabled = isSelected || !atLimit
                box.isEnabled = enabled
                tile.isEnabled = enabled
                tile.alpha = if (enabled) 1f else 0.48f
                tile.background = RippleDrawable(
                    ColorStateList.valueOf(palette.ripple),
                    CoPlaySurfaceViews.glassTileDrawable(
                        context,
                        palette,
                        active = isSelected,
                        radiusDp = 14,
                    ),
                    GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = dp(14).toFloat()
                    },
                )
            }
            dialogRef?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = complete
        }

        val columns = if (context.resources.displayMetrics.widthPixels >= dp(760)) 2 else 1
        HomeVehicleMetric.entries.chunked(columns).forEachIndexed { rowIndex, rowMetrics ->
            val gridRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            rowMetrics.forEachIndexed { colIndex, metric ->
                val check = CheckBox(context).apply {
                    isChecked = metric in chosen
                    buttonTintList = ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(palette.accent, palette.automotiveSecondaryText),
                    )
                    isClickable = false
                    isFocusable = false
                }
                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(
                        TextView(context).apply {
                            text = context.getString(metric.labelRes)
                            textSize = 16f
                            setTextColor(palette.primaryText)
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                    addView(
                        TextView(context).apply {
                            text = context.getString(metric.descriptionRes)
                            textSize = 13f
                            setTextColor(palette.automotiveSecondaryText)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = dp(2) },
                    )
                }
                val tile = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(68)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    isClickable = true
                    isFocusable = true
                    foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, 14)
                    addView(check, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    addView(
                        textCol,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = dp(10)
                        },
                    )
                    setOnClickListener {
                        if (metric in chosen) {
                            chosen.remove(metric)
                            refreshState()
                        } else if (chosen.size < HomeVehicleMetric.SLOT_COUNT) {
                            chosen.add(metric)
                            refreshState()
                        }
                    }
                }
                tileHolders[metric] = tile to check
                gridRow.addView(
                    tile,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (colIndex > 0) marginStart = dp(12)
                    },
                )
            }
            listContainer.addView(
                gridRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (rowIndex > 0) topMargin = dp(10)
                },
            )
        }

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(headerRow)
            addView(ScrollView(context).apply { addView(listContainer) })
        }

        val dialog = dialogBuilder
            .setTitle(R.string.home_vehicle_picker_title)
            .setView(body)
            .setNeutralButton(R.string.home_vehicle_picker_reset, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                if (chosen.size == HomeVehicleMetric.SLOT_COUNT) onSaved(chosen.toList())
            }
            .create()
        dialogRef = dialog
        dialog.setOnShowListener {
            val targetWidth = dp(860).coerceAtMost((context.resources.displayMetrics.widthPixels * 0.88f).toInt())
            dialog.window?.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                chosen.clear()
                chosen.addAll(HomeVehicleMetric.DEFAULTS)
                refreshState()
            }
            refreshState()
        }
        refreshState()
        dialog.show()
        return dialog
    }
}
