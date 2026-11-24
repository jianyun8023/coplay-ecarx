// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import run.jianyun.coplay.ui.tokens.CoPlayTokens
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CarPlayMediaSession
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.components.AlbumArtworkView
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import java.util.Locale

private const val IDLE_TIME = "--:--"

/** Design-kit 24-unit icon grid: each transport target insets its glyph by the leftover edge. */
private const val ICON_GRID_DP = CoPlayTokens.Icon.sheet

/** Design-kit media transport geometry: secondary targets 52dp, the primary play/pause 66dp. */
private val SIDE_TARGET_DP = CoPlayTokens.Size.mediaButton
private val MAIN_TARGET_DP = CoPlayTokens.Size.mediaPrimaryButton
private const val TRANSPORT_GAP_DP = CoPlayTokens.Space.cardPaddingH

/**
 * Now Playing card of the Home cockpit: source tag, album artwork, track hierarchy, progress and the
 * three transport controls.
 *
 * Composed in Kotlin (LinearLayout + [HomeKit] primitives only) because the XML/ViewBinding/
 * MaterialCardView version forced the API 28 ConstraintLayout solver into infinite recursion on the
 * nested Home cards (see commit 72e6f624) and pinned the tests to SDK 33. The public surface and the
 * view ids are unchanged so `HomePageRenderer`, `HomeViewState` and the UI tests keep resolving the
 * same nodes.
 *
 * Design kit v1.0.0: 24dp card on `surfaceTop -> surface`, 23sp section title, source tag pill on
 * `primarySoft` with the `blue` information colour, 26/19/17sp metadata hierarchy, 6dp progress
 * track and 52/66dp circular transport targets on `panelTop` and `accent`.
 */
internal class MediaCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolvePaletteFromContext(context)
    private var onReturnToCarPlay: () -> Unit = {}
    private var onMediaCommand: (Int) -> Unit = {}
    private var currentlyConnected = false
    private var playActiveBackground: Drawable? = null
    private var playIdleBackground: Drawable? = null

    private val surface: LinearLayout = HomeKit.card(context, palette).apply {
        id = R.id.musicCardSurface
    }

    private val headerIcon: ImageView = HomeKit.icon(context, R.drawable.ic_cp_music, CoPlayTokens.Icon.cardHeader, palette.accent)

    private val headerTitle: TextView =
        HomeKit.label(context, context.getString(R.string.home_music_title), CoPlayTokens.Type.cardTitle, palette.primaryText, medium = true).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            id = R.id.musicHeaderTitle
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }

    private val statusBadge: LinearLayout =
        HomeKit.chip(context, "", palette.blue, palette.accentSoft).apply { id = R.id.musicStatusBadge }

    private val statusIcon: ImageView =
        HomeKit.icon(context, R.drawable.ic_dp_audio, 20, palette.blue).apply { id = R.id.musicStatusIcon }

    private val statusText: TextView =
        (statusBadge.getChildAt(statusBadge.childCount - 1) as TextView).apply {
            id = R.id.musicStatusBadgeText
            maxWidth = HomeKit.dp(context, 168)
        }

    private val header: LinearLayout = HomeKit.row(context).apply {
        addView(headerIcon)
        addView(
            headerTitle,
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = HomeKit.dp(context, 10)
            },
        )
        addView(statusBadge, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private val artwork: AlbumArtworkView = AlbumArtworkView(context).apply {
        id = R.id.musicArtwork
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        applyPalette(palette)
    }

    private val titleView: TextView =
        HomeKit.label(context, "", CoPlayTokens.Type.mediaTitle, palette.primaryText, medium = true).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            id = R.id.musicTitleView
        }

    private val artistView: TextView =
        HomeKit.label(context, "", CoPlayTokens.Type.mediaArtist, palette.secondaryText, maxLines = 1).apply {
            id = R.id.musicArtistView
        }

    private val albumView: TextView =
        HomeKit.label(context, "", CoPlayTokens.Type.mediaAlbum, palette.subtle, maxLines = 1).apply {
            id = R.id.musicAlbumView
        }

    private val stage: LinearLayout = HomeKit.row(context).apply {
        id = R.id.musicHeroStage
        val artworkEdge = resources.getDimensionPixelSize(R.dimen.home_artwork_size)
        addView(
            artwork,
            LayoutParams(artworkEdge, artworkEdge).apply {
                marginEnd = HomeKit.dp(context, 16)
            },
        )
        addView(
            HomeKit.column(context).apply {
                addView(titleView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(
                    artistView,
                    LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = HomeKit.dp(context, 8)
                    },
                )
                addView(
                    albumView,
                    LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = HomeKit.dp(context, 4)
                    },
                )
            },
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
    }

    private val progressBar = CoPlaySurfaceViews.ProgressStripView(context, showPosition = true).apply {
        id = R.id.musicProgressBar
    }

    private val elapsedView: TextView =
        HomeKit.value(context, IDLE_TIME, CoPlayTokens.Type.meta, palette.secondaryText).apply { id = R.id.musicElapsedView }

    private val durationView: TextView =
        HomeKit.value(context, IDLE_TIME, CoPlayTokens.Type.meta, palette.secondaryText).apply { id = R.id.musicDurationView }

    private val hintView: TextView =
        HomeKit.label(context, "", CoPlayTokens.Type.meta, palette.secondaryText, maxLines = 1).apply {
            id = R.id.musicTransportHintView
            gravity = Gravity.CENTER
        }

    private val timeRow: LinearLayout = HomeKit.row(context).apply {
        id = R.id.musicTimeRow
        addView(elapsedView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(
            hintView,
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = HomeKit.dp(context, 8)
                marginEnd = HomeKit.dp(context, 8)
            },
        )
        addView(
            durationView,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END
            },
        )
    }

    private val prevButton: ImageButton =
        transportButton(R.id.musicPrevButton, R.drawable.ic_cp_skip_back, R.string.home_music_prev, SIDE_TARGET_DP)

    private val playPauseButton: ImageButton =
        transportButton(R.id.musicPlayPauseButton, R.drawable.ic_cp_play, R.string.home_music_play_pause, MAIN_TARGET_DP)

    private val nextButton: ImageButton =
        transportButton(R.id.musicNextButton, R.drawable.ic_cp_skip_forward, R.string.home_music_next, SIDE_TARGET_DP)

    private val transportRow: LinearLayout = HomeKit.row(context).apply {
        id = R.id.musicTransportRow
        gravity = Gravity.CENTER
        addView(prevButton, LayoutParams(HomeKit.dp(context, SIDE_TARGET_DP), HomeKit.dp(context, SIDE_TARGET_DP)))
        addView(HomeKit.gap(context, TRANSPORT_GAP_DP, vertical = false))
        addView(playPauseButton, LayoutParams(HomeKit.dp(context, MAIN_TARGET_DP), HomeKit.dp(context, MAIN_TARGET_DP)))
        addView(HomeKit.gap(context, TRANSPORT_GAP_DP, vertical = false))
        addView(nextButton, LayoutParams(HomeKit.dp(context, SIDE_TARGET_DP), HomeKit.dp(context, SIDE_TARGET_DP)))
    }

    constructor(
        context: Context,
        palette: CoPlayPalette,
        compact: Boolean = false,
        onReturnToCarPlay: () -> Unit,
        onMediaCommand: (Int) -> Unit,
    ) : this(context) {
        configure(palette, compact, onReturnToCarPlay, onMediaCommand)
    }

    init {
        if (id == View.NO_ID) id = R.id.homeMusicCard
        orientation = VERTICAL
        addView(surface, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        surface.addView(header, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        surface.addView(
            stage,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = HomeKit.dp(context, 12)
            },
        )
        surface.addView(
            progressBar,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                HomeKit.dp(context, CoPlayTokens.Size.progress),
            ).apply { topMargin = HomeKit.dp(context, 12) },
        )
        surface.addView(
            timeRow,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = HomeKit.dp(context, 2)
            },
        )
        surface.addView(
            transportRow,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = HomeKit.dp(context, 12)
            },
        )

        setOnClickListener { if (currentlyConnected) onReturnToCarPlay() }
        prevButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.PREVIOUS) }
        playPauseButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.PLAY_PAUSE) }
        nextButton.setOnClickListener { if (currentlyConnected) onMediaCommand(CarPlayMediaButton.NEXT) }

        statusBadge.addView(
            statusIcon,
            0,
            LayoutParams(HomeKit.dp(context, 20), HomeKit.dp(context, 20)).apply {
                marginEnd = HomeKit.dp(context, 7)
            },
        )

        applyPalette()
    }

    private fun configure(
        palette: CoPlayPalette,
        compact: Boolean = false,
        onReturnToCarPlay: () -> Unit,
        onMediaCommand: (Int) -> Unit,
    ) {
        this.palette = palette
        this.onReturnToCarPlay = onReturnToCarPlay
        this.onMediaCommand = onMediaCommand
        applyPalette()
        sizeArtwork(
            HomeKit.dp(
                context,
                when {
                    compact -> CoPlayTokens.Size.artworkCompact
                    resources.configuration.fontScale >= 1.25f -> CoPlayTokens.Size.artworkShort
                    else -> CoPlayTokens.Size.artwork
                },
            ),
        )
        val stageParams = stage.layoutParams as? LayoutParams
            ?: LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        stageParams.topMargin = HomeKit.dp(context, if (compact) 10 else 12)
        stage.layoutParams = stageParams
    }

    fun refreshProgress(media: CarPlayMediaSession.NowPlayingUiSnapshot) {
        val hasTrack = elapsedView.visibility == View.VISIBLE
        val connected = currentlyConnected
        val durationMs = media.durationMillis?.takeIf { connected && it > 0L }
        val elapsedMs = if (connected && hasTrack) media.currentElapsedMillis() else null
        val showProgress = hasTrack && (durationMs != null || elapsedMs != null)
        progressBar.visibility = if (showProgress) View.VISIBLE else View.GONE
        if (durationMs != null && elapsedMs != null) {
            val fraction = elapsedMs.toFloat() / durationMs.toFloat()
            progressBar.setFraction(fraction)
            elapsedView.text = formatTime(elapsedMs)
            durationView.text = formatTime(durationMs)
        } else {
            progressBar.setFraction(0f)
            elapsedView.text = if (elapsedMs != null) formatTime(elapsedMs) else IDLE_TIME
            durationView.text = if (durationMs != null) formatTime(durationMs) else IDLE_TIME
        }
    }

    private fun sizeArtwork(edge: Int) {
        val params = artwork.layoutParams as? LayoutParams ?: LayoutParams(edge, edge)
        if (params.width == edge && params.height == edge) return
        params.width = edge
        params.height = edge
        artwork.layoutParams = params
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

        // Header pill: the kit's "source tag" role. Without a source app it still names the transport state.
        statusText.text = when {
            resolvedSource != null -> resolvedSource
            playing -> context.getString(R.string.home_glance_playing)
            hasTrack -> context.getString(R.string.home_glance_paused)
            else -> context.getString(R.string.home_music_idle_badge)
        }

        artwork.bind(
            if (connected) media.artwork?.takeUnless { it.isRecycled } else null,
            isActive = playing,
        )

        if (hasTrack) {
            titleView.text = resolvedTitle
            titleView.setTextColor(palette.primaryText)
            artistView.text = resolvedArtist ?: resolvedSource ?: context.getString(R.string.home_glance_playing)
            artistView.visibility = View.VISIBLE
            albumView.text = resolvedAlbum ?: ""
            albumView.visibility = if (resolvedAlbum == null) View.GONE else View.VISIBLE
        } else {
            titleView.text = context.getString(R.string.home_music_idle_headline)
            titleView.setTextColor(palette.secondaryText)
            // The empty-state hint already carries this sentence; do not print it twice.
            artistView.visibility = View.GONE
            albumView.visibility = View.GONE
        }

        elapsedView.visibility = if (hasTrack) View.VISIBLE else View.GONE
        durationView.visibility = elapsedView.visibility
        refreshProgress(media)

        // Empty state: 暂无播放内容, plus the same recovery hint the old card used for "no session".
        hintView.text = when {
            playing -> context.getString(R.string.home_glance_playing)
            hasTrack -> context.getString(R.string.home_glance_paused)
            connected -> context.getString(R.string.home_music_connected_hint)
            else -> context.getString(R.string.home_music_idle_artist)
        }
        // The kit's playing row is progress + times only; the state word would sit between them.
        hintView.visibility = if (playing) View.GONE else View.VISIBLE

        val controlsAvailable = connected
        transportRow.visibility = if (controlsAvailable) View.VISIBLE else View.GONE
        playPauseButton.setImageResource(if (playing) R.drawable.ic_cp_pause else R.drawable.ic_cp_play)
        playPauseButton.background = if (controlsAvailable) playActiveBackground else playIdleBackground
        playPauseButton.imageTintList = ColorStateList.valueOf(
            if (controlsAvailable) palette.onAccent else palette.secondaryText,
        )
        prevButton.imageTintList = ColorStateList.valueOf(
            if (controlsAvailable) palette.primaryText else palette.secondaryText,
        )
        nextButton.imageTintList = ColorStateList.valueOf(
            if (controlsAvailable) palette.primaryText else palette.secondaryText,
        )
        for (button in listOf(prevButton, playPauseButton, nextButton)) {
            button.isEnabled = controlsAvailable
        }
    }

    /**
     * Only a card that owns a definite height hands the remaining space to the artwork stage, which
     * keeps the transport row pinned to the bottom of a tall dashboard cell. A compact card that is
     * measured against the scroll viewport stays content-sized instead of stretching to it.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val stageParams = stage.layoutParams as? LayoutParams
        if (stageParams != null) {
            val weight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) 1f else 0f
            if (stageParams.weight != weight) stageParams.weight = weight
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun applyPalette() {
        surface.background = CoPlayArtwork.cardSurface(context, palette)
        HomeKit.applyFocus(this, palette, CoPlayUiTokens.HOME_HERO_RADIUS_DP)

        headerIcon.imageTintList = ColorStateList.valueOf(palette.accent)
        headerTitle.setTextColor(palette.primaryText)

        statusBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            palette.accentSoft,
            null,
            CoPlayUiTokens.PILL_RADIUS_DP,
        )
        statusIcon.imageTintList = ColorStateList.valueOf(palette.blue)
        statusText.setTextColor(palette.blue)

        artwork.applyPalette(palette)
        titleView.setTextColor(palette.primaryText)
        artistView.setTextColor(palette.secondaryText)
        albumView.setTextColor(palette.subtle)
        elapsedView.setTextColor(palette.secondaryText)
        durationView.setTextColor(palette.secondaryText)
        hintView.setTextColor(palette.secondaryText)

        progressBar.fillColor = palette.accent
        progressBar.trackColor = palette.trackOff

        styleTransportButton(prevButton, palette.panelTop, palette.border)
        styleTransportButton(nextButton, palette.panelTop, palette.border)
        playActiveBackground = styleTransportButton(playPauseButton, palette.accent, null)
        playIdleBackground = styleTransportButton(playPauseButton, palette.panelTop, palette.border)
        playPauseButton.background = playActiveBackground
    }

    /** Applies the kit ripple, press shape and focus ring; returns the ripple so state changes reuse it. */
    private fun styleTransportButton(button: ImageButton, fill: Int, stroke: Int?): Drawable? {
        val radius = CoPlayUiTokens.PILL_RADIUS_DP
        val face = CoPlaySurfaceViews.surfaceDrawable(context, fill, stroke, radius)
        face.orientation = GradientDrawable.Orientation.TOP_BOTTOM
        face.colors = intArrayOf(ColorUtils.blendARGB(fill, palette.surfaceTop, 0.09f), fill)
        button.background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            CoPlayArtwork.material(context, palette, face, radius, accentShadow = fill == palette.accent, circular = true),
            CoPlaySurfaceViews.surfaceDrawable(context, palette.primaryText, null, radius),
        )
        HomeKit.applyFocus(button, palette, CoPlayUiTokens.PILL_RADIUS_DP)
        return button.background
    }

    /** Circular transport target sized from the kit target, inset so the icon keeps the 24-unit grid. */
    private fun transportButton(viewId: Int, iconRes: Int, labelRes: Int, targetDp: Int): ImageButton =
        ImageButton(context).apply {
            id = viewId
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val inset = HomeKit.dp(context, ((targetDp - ICON_GRID_DP) / 2).coerceAtLeast(0))
            setPadding(inset, inset, inset, inset)
            contentDescription = context.getString(labelRes)
            isClickable = true
            isFocusable = true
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
