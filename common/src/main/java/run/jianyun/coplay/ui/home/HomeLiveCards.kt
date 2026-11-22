package run.jianyun.coplay.ui.home

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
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
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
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
import run.jianyun.coplay.ui.components.VehicleDialGaugeView
import java.util.Date
import java.util.Locale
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

private fun applyCardShadowTint(card: MaterialCardView, palette: CoPlayPalette) {
    if (Build.VERSION.SDK_INT >= 28) {
        val isDark = isDarkPalette(palette)
        card.outlineSpotShadowColor = if (isDark) 0xCC000000.toInt() else 0x26142030
        card.outlineAmbientShadowColor = if (isDark) 0x80000000.toInt() else 0x16142030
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

/**
 * Right-top-left Home card dedicated to live CarPlay turn-by-turn navigation guidance,
 * real-time 0x5204 lane guidance strip, destination, and structured 3-column trip computer.
 * Backed by standard Android XML + ConstraintLayout + MaterialCardView + ViewBinding.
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
        cardElevation = CoPlayUiTokens.dpf(context, 8f)
        radius = CoPlayUiTokens.dpf(context, 22f)
        setCardBackgroundColor(Color.TRANSPARENT)
        strokeWidth = 0
        preventCornerOverlap = false
        useCompatPadding = false
        applyCardShadowTint(this, palette)

        binding = HomeNavigationCardBinding.inflate(LayoutInflater.from(this.context), this, true)
        binding.navStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.secondaryText)
        }
        binding.navLaneStrip.applyPalette(palette)
        foreground = CoPlaySurfaceViews.focusRingDrawable(this.context, palette, 22)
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
        applyCardShadowTint(this, palette)
        binding.navLaneStrip.applyPalette(palette)
        if (compact) {
            binding.navPrimaryText.textSize = 22f
            binding.navPrimaryUnit.textSize = 14f
            binding.navSecondaryText.textSize = 13.5f
        }
        bind(CarPlayGlance.snapshot(), CarPlayGlance.currentLanes())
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
            else -> palette.secondaryText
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

        // Subtle overhead ambient glow during active turn-by-turn guidance
        binding.navAmbientGlow.configure(
            palette = palette,
            color = if (guiding) palette.accent else palette.secondaryText,
            anchorX = 0.22f,
            anchorY = 0.36f,
            radiusFraction = 0.72f,
            peakAlphaDark = 44,
            peakAlphaLight = 20,
            active = guiding,
        )

        when {
            !snapshot.connected -> {
                binding.navArrowBox.background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = false, radiusDp = 20)
                binding.navArrowIcon.setImageResource(R.drawable.ic_dp_navigation)
                binding.navArrowIcon.imageTintList = ColorStateList.valueOf(palette.secondaryText)
                binding.navPrimaryText.text = context.getString(R.string.home_glance_idle_headline)
                binding.navPrimaryUnit.visibility = View.GONE
                binding.navSecondaryText.text = context.getString(R.string.home_glance_idle_detail)
                binding.navDestinationText.visibility = View.GONE
                binding.navLaneStrip.bind(emptyList())
                binding.navMetricsBar.visibility = View.GONE
                binding.navFooterHintBar.visibility = View.VISIBLE
                binding.navFooterHintIcon.imageTintList = ColorStateList.valueOf(palette.secondaryText)
                binding.navFooterHintText.text = context.getString(R.string.home_nav_footer_idle)
                binding.navFooterHintText.setTextColor(palette.secondaryText)
            }
            maneuver == null -> {
                binding.navArrowBox.background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = true, radiusDp = 20)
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
                binding.navArrowBox.background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = true, radiusDp = 20)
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

/**
 * Right-top-right Home card dedicated to rich CarPlay Now Playing media:
 * dynamic Palette-extracted album cover ambient atmosphere glow, 98dp shadowed album artwork,
 * animated equalizer bars, title / artist / album hierarchy, luminous progress track,
 * and asymmetric sculptural transport controls.
 * Backed by standard Android XML + ConstraintLayout + MaterialCardView + ViewBinding.
 */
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
    private var lastArtworkKey: Long = 0L
    @Volatile private var cachedArtworkAccent: Int? = null

    private companion object {
        val PALETTE_EXECUTOR: java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "coplay-home-palette").apply { isDaemon = true }
            }
    }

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
        cardElevation = CoPlayUiTokens.dpf(context, 8f)
        radius = CoPlayUiTokens.dpf(context, 22f)
        setCardBackgroundColor(Color.TRANSPARENT)
        strokeWidth = 0
        preventCornerOverlap = false
        useCompatPadding = false
        applyCardShadowTint(this, palette)

        binding = HomeMusicCardBinding.inflate(LayoutInflater.from(this.context), this, true)
        binding.musicStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.secondaryText)
        }
        binding.musicArtwork.applyPalette(palette)
        binding.musicProgressBar.applyPalette(palette)
        foreground = CoPlaySurfaceViews.focusRingDrawable(this.context, palette, 22)

        setOnClickListener { if (currentlyConnected) onReturnToCarPlay() }
        binding.musicPrevButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.PREVIOUS) }
        binding.musicPlayPauseButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.PLAY_PAUSE) }
        binding.musicNextButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.NEXT) }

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
        applyCardShadowTint(this, palette)
        binding.musicArtwork.applyPalette(palette)
        binding.musicProgressBar.applyPalette(palette)
        if (compact) {
            binding.musicTitleView.textSize = 18f
            binding.musicArtistView.textSize = 13.5f
        }
        bind(CarPlayMediaSession.uiSnapshot(), CarPlayGlance.snapshot())
    }

    private fun extractAlbumAtmosphereColor(bitmap: Bitmap?): Int? {
        val bmp = bitmap?.takeUnless { it.isRecycled } ?: return null
        val key = (System.identityHashCode(bmp).toLong() shl 32) xor ((bmp.width.toLong() shl 16) or bmp.height.toLong())
        if (key == lastArtworkKey) return cachedArtworkAccent
        lastArtworkKey = key
        cachedArtworkAccent = null
        // Extract off the main thread; callers fall back to palette.accent until the swatch is ready.
        PALETTE_EXECUTOR.execute {
            val extracted = runCatching {
                val p = Palette.from(bmp).maximumColorCount(12).generate()
                val candidate = p.vibrantSwatch?.rgb
                    ?: p.lightVibrantSwatch?.rgb
                    ?: p.dominantSwatch?.rgb
                    ?: p.mutedSwatch?.rgb
                candidate?.let { normalizeAtmosphereTint(it) }
            }.getOrNull()
            if (key == lastArtworkKey) {
                cachedArtworkAccent = extracted
                post { requestLayout(); invalidate() }
            }
        }
        return cachedArtworkAccent
    }

    /** Ensures extracted album color stays luminous in dark mode and tasteful/readable in light mode. */
    private fun normalizeAtmosphereTint(rawColor: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(rawColor, hsl)
        val isDark = isDarkPalette(palette)
        hsl[1] = hsl[1].coerceIn(0.38f, 0.88f)
        hsl[2] = if (isDark) hsl[2].coerceIn(0.58f, 0.74f) else hsl[2].coerceIn(0.32f, 0.46f)
        return ColorUtils.HSLToColor(hsl)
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
        val albumTint = extractAlbumAtmosphereColor(activeArtwork)
        val mediaAccent = albumTint ?: palette.accent
        val mediaAccentSoft = ColorUtils.setAlphaComponent(mediaAccent, if (isDarkPalette(palette)) 0x30 else 0x22)

        // Lush radial ambient color aura driven by album artwork
        binding.musicAmbientGlow.configure(
            palette = palette,
            color = mediaAccent,
            anchorX = 0.24f,
            anchorY = 0.38f,
            radiusFraction = 0.86f,
            peakAlphaDark = if (albumTint != null) 78 else 46,
            peakAlphaLight = if (albumTint != null) 42 else 22,
            active = connected && (hasTrack || activeArtwork != null),
        )

        // Equalizer bars next to card header
        binding.musicEqualizer.bind(playing, mediaAccent)

        // Header badge (source app or playback status)
        val badgeColor = when {
            playing -> mediaAccent
            hasTrack -> palette.primaryText
            else -> palette.secondaryText
        }
        val badgeBg = if (playing) mediaAccentSoft else palette.button
        (binding.musicStatusDot.background as? GradientDrawable)?.setColor(if (playing) mediaAccent else palette.secondaryText)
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
            binding.musicArtistView.setTextColor(if (playing) mediaAccent else palette.secondaryText)
            binding.musicAlbumView.text = resolvedAlbum
                ?: resolvedSource?.takeIf { resolvedArtist != null && binding.musicStatusBadgeText.text?.toString() != it }
                ?: context.getString(R.string.home_glance_media_wheel_hint)
        } else {
            binding.musicTitleView.text = context.getString(R.string.home_music_idle_headline)
            binding.musicTitleView.setTextColor(palette.secondaryText)
            binding.musicArtistView.text = context.getString(
                if (connected) R.string.home_music_connected_hint else R.string.home_music_idle_artist,
            )
            binding.musicArtistView.setTextColor(palette.secondaryText)
            binding.musicAlbumView.text = context.getString(R.string.home_music_idle_detail)
        }

        // Progress bar & tabular timestamps
        val durationMs = media.durationMillis?.takeIf { connected && it > 0L }
        val elapsedMs = if (connected && hasTrack) media.currentElapsedMillis() else null
        if (durationMs != null && elapsedMs != null) {
            val fraction = (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            binding.musicProgressBar.bind(fraction, isActive = true, accentColor = mediaAccent)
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

        // Asymmetric tactile transport deck styling
        binding.musicPlayPauseButton.setImageResource(if (playing) R.drawable.ic_dp_media_pause else R.drawable.ic_dp_media_play)
        val sideBg = {
            RippleDrawable(
                ColorStateList.valueOf(palette.ripple),
                CoPlaySurfaceViews.glassTileDrawable(context, palette, active = false, radiusDp = 999),
                GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = CoPlayUiTokens.dpf(context, 999f) },
            )
        }
        binding.musicPrevButton.background = sideBg()
        binding.musicNextButton.background = sideBg()
        binding.musicPrevButton.imageTintList = ColorStateList.valueOf(if (connected) palette.primaryText else palette.secondaryText)
        binding.musicNextButton.imageTintList = ColorStateList.valueOf(if (connected) palette.primaryText else palette.secondaryText)

        val centerFill = if (connected) mediaAccentSoft else palette.button
        val centerStroke = if (connected) ColorUtils.setAlphaComponent(mediaAccent, if (isDarkPalette(palette)) 0x70 else 0x55) else null
        binding.musicPlayPauseButton.background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            CoPlaySurfaceViews.surfaceDrawable(context, fill = centerFill, stroke = centerStroke, radiusDp = 999),
            GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = CoPlayUiTokens.dpf(context, 999f) },
        )
        binding.musicPlayPauseButton.imageTintList = ColorStateList.valueOf(if (connected) mediaAccent else palette.secondaryText)
        binding.musicPrevButton.isEnabled = connected
        binding.musicPlayPauseButton.isEnabled = connected
        binding.musicNextButton.isEnabled = connected
        binding.musicTransportRow.alpha = if (connected) 1f else 0.44f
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

/**
 * Right-bottom Home card displaying a user-customizable 2x2 grid of digital automotive instrument tiles.
 * Pairs split tabular numbers + baseline units + sculpted gear pills with 270-degree ticked sweep-gradient dials.
 * Backed by standard Android XML + ConstraintLayout + MaterialCardView + ViewBinding.
 */
internal class HomeVehicleBasicsCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : MaterialCardView(wrapHomeMaterialContext(context, resolvePaletteFromContext(context)), attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolvePaletteFromContext(this.context)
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
        cardElevation = CoPlayUiTokens.dpf(context, 8f)
        radius = CoPlayUiTokens.dpf(context, 22f)
        setCardBackgroundColor(Color.TRANSPARENT)
        strokeWidth = 0
        preventCornerOverlap = false
        useCompatPadding = false
        applyCardShadowTint(this, palette)

        binding = HomeVehicleCardBinding.inflate(LayoutInflater.from(this.context), this, true)
        tileBindings = listOf(binding.vehicleTile0, binding.vehicleTile1, binding.vehicleTile2, binding.vehicleTile3)
        styleCustomizeChip()
        binding.vehicleCustomizeChip.setOnClickListener { onCustomize() }
        tileBindings.forEachIndexed { idx, tile ->
            tile.tileDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.secondaryText)
            }
            tile.tileDial.applyPalette(palette)
            tile.tileCardRoot.foreground = CoPlaySurfaceViews.focusRingDrawable(this.context, palette, 16)
            tile.tileCardRoot.setOnClickListener { onMetricClick(boundMetrics[idx]) }
        }
    }

    private fun styleCustomizeChip() {
        val shape = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = palette.accentSoft,
            stroke = ColorUtils.setAlphaComponent(palette.accent, if (isDarkPalette(palette)) 0x45 else 0x35),
            radiusDp = CoPlayUiTokens.CHIP_RADIUS_DP,
        )
        binding.vehicleCustomizeChip.setTextColor(palette.accent)
        binding.vehicleCustomizeChip.background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            shape,
            GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = CoPlayUiTokens.dpf(context, CoPlayUiTokens.CHIP_RADIUS_DP.toFloat())
            },
        )
        binding.vehicleCustomizeChip.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayUiTokens.CHIP_RADIUS_DP)
    }

    fun configure(
        palette: CoPlayPalette,
        compact: Boolean = false,
        onCustomize: () -> Unit,
        onMetricClick: (HomeVehicleMetric) -> Unit = { onCustomize() },
    ) {
        this.palette = palette
        this.onCustomize = onCustomize
        this.onMetricClick = onMetricClick
        applyCardShadowTint(this, palette)
        styleCustomizeChip()
        tileBindings.forEach { tile ->
            tile.tileDial.applyPalette(palette)
            if (compact) {
                tile.tileValue.textSize = 22f
                tile.tileUnit.textSize = 12.5f
                tile.tileLabel.textSize = 13f
            }
        }
    }

    private fun gearLetter(gear: VehicleGear?): String? = when (gear) {
        VehicleGear.PARK -> "P"
        VehicleGear.REVERSE -> "R"
        VehicleGear.NEUTRAL -> "N"
        VehicleGear.DRIVE -> "D"
        else -> null
    }

    private fun bindDial(
        dial: VehicleDialGaugeView,
        metric: HomeVehicleMetric,
        snapshot: HomeVehicleTelemetry.Snapshot,
        nightNow: Boolean,
        semanticColor: Int,
        hasSignal: Boolean,
    ) {
        val isDark = isDarkPalette(palette)
        val warnEnd = if (isDark) 0xFFFF5A5A.toInt() else 0xFFC62828.toInt()
        val healthyEnd = if (isDark) 0xFF66FFF0.toInt() else 0xFF00A896.toInt()
        val endColor = when (semanticColor) {
            palette.warning, palette.danger -> warnEnd
            palette.accent -> healthyEnd
            else -> ColorUtils.blendARGB(semanticColor, Color.WHITE, if (isDark) 0.25f else 0.08f)
        }
        when (metric) {
            HomeVehicleMetric.FUEL_LEVEL -> {
                val liters = snapshot.fuelLiters
                if (liters != null) {
                    val ratio = (liters / 54f).coerceIn(0f, 1f)
                    val pct = (ratio * 100f).roundToInt().coerceIn(0, 100)
                    dial.bind(ratio.coerceAtLeast(0.04f), semanticColor, badgeText = "$pct%", endColor = endColor)
                } else {
                    dial.bind(0f, semanticColor, iconRes = R.drawable.ic_dp_vehicle, endColor = endColor)
                }
            }
            HomeVehicleMetric.RANGE -> {
                val km = snapshot.rangeKm
                val ratio = if (km != null) (km / 700f).coerceIn(0.04f, 1f) else 0f
                dial.bind(ratio, semanticColor, iconRes = R.drawable.ic_dp_navigation, endColor = endColor)
            }
            HomeVehicleMetric.SPEED_GEAR -> {
                val kmh = snapshot.speedKmh
                val ratio = if (kmh != null) (kmh / 160f).coerceIn(0.05f, 1f) else if (snapshot.gear != null) 0.12f else 0f
                dial.bind(ratio, semanticColor, badgeText = gearLetter(snapshot.gear), iconRes = R.drawable.ic_dp_dashboard, endColor = endColor)
            }
            HomeVehicleMetric.DOORS -> {
                dial.bind(if (hasSignal) 1f else 0f, semanticColor, iconRes = R.drawable.ic_dp_car, endColor = endColor)
            }
            HomeVehicleMetric.ODOMETER -> {
                dial.bind(if (snapshot.odometerKm != null) 0.72f else 0f, semanticColor, iconRes = R.drawable.ic_dp_overview, endColor = endColor)
            }
            HomeVehicleMetric.TIRE_PRESSURE -> {
                val avg = snapshot.tires.values.mapNotNull { it.pressureKpa }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
                val ratio = if (avg != null) (avg / 300f).coerceIn(0.08f, 1f) else 0f
                dial.bind(ratio, semanticColor, iconRes = R.drawable.ic_dp_diagnostics, endColor = endColor)
            }
            HomeVehicleMetric.DAY_NIGHT -> {
                dial.bind(1f, semanticColor, iconRes = if (nightNow) R.drawable.ic_dp_night else R.drawable.ic_dp_day, endColor = endColor)
            }
            HomeVehicleMetric.LOCATION_SOURCE -> {
                dial.bind(if (hasSignal) 1f else 0.25f, semanticColor, iconRes = R.drawable.ic_dp_connection, endColor = endColor)
            }
        }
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
                HomeVehicleTelemetry.Tone.DANGER -> palette.danger
            }
            val dialColor = when (display.tone) {
                HomeVehicleTelemetry.Tone.NEUTRAL -> if (!display.available) palette.secondaryText else palette.accent
                else -> accentColor
            }
            val dotColor = if (display.tone == HomeVehicleTelemetry.Tone.NEUTRAL) palette.secondaryText else accentColor

            (tile.tileDot.background as? GradientDrawable)?.setColor(dotColor)
            tile.tileLabel.text = context.getString(metric.labelRes)
            tile.tileValue.setTextColor(accentColor)
            tile.tileDetail.text = display.detail

            // Split numeric value, unit, and optional sculpted Gear Pill badge for authentic automotive typography
            if (metric == HomeVehicleMetric.SPEED_GEAR) {
                val speed = snapshot.speedKmh
                tile.tileValue.text = speed?.roundToInt()?.toString() ?: "--"
                tile.tileUnit.text = "km/h"
                tile.tileUnit.visibility = View.VISIBLE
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
                val (num, unit) = splitMetricNumberAndUnit(display.value)
                tile.tileValue.text = num
                if (unit != null) {
                    tile.tileUnit.text = unit
                    tile.tileUnit.visibility = View.VISIBLE
                } else {
                    tile.tileUnit.visibility = View.GONE
                }
            }

            bindDial(
                dial = tile.tileDial,
                metric = metric,
                snapshot = snapshot,
                nightNow = nightNow,
                semanticColor = dialColor,
                hasSignal = display.available,
            )
            tile.tileCardRoot.contentDescription = "${context.getString(metric.labelRes)} ${display.value}${if (display.detail.isNotEmpty()) "，" + display.detail else ""}"
        }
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
                        intArrayOf(palette.accent, palette.secondaryText),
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
                            setTextColor(palette.secondaryText)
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
