package run.jianyun.coplay.ui.home

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CarPlayMediaSession
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.GlanceText
import run.jianyun.coplay.NavigationWidgetUpdater
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.host.R
import run.jianyun.coplay.transport.VehicleGear
import run.jianyun.coplay.ui.components.AlbumArtworkView
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.components.MediaProgressBarView
import run.jianyun.coplay.ui.components.VehicleDialGaugeView
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Right-top-left Home card dedicated to live CarPlay turn-by-turn navigation guidance,
 * destination, and a structured 3-column trip computer bar (ETA, remaining distance, remaining time).
 */
internal class HomeNavigationCard(
    context: Context,
    private val palette: CoPlayPalette,
    private val compact: Boolean,
    private val onReturnToCarPlay: () -> Unit,
) : LinearLayout(context) {

    private val statusDot: View
    private val statusBadgeText: TextView
    private val statusBadge: LinearLayout
    private val arrowBox: LinearLayout
    private val arrowIcon: ImageView
    private val primaryText: TextView
    private val secondaryText: TextView
    private val destinationText: TextView
    private val metricsBar: LinearLayout
    private val etaValue: TextView
    private val distanceValue: TextView
    private val timeValue: TextView
    private val footerHintBar: LinearLayout
    private val footerHintIcon: ImageView
    private val footerHintText: TextView
    private var currentlyConnected = false

    init {
        orientation = VERTICAL
        val padH = CoPlayUiTokens.dp(context, if (compact) 16 else 22)
        val padV = CoPlayUiTokens.dp(context, if (compact) 14 else 20)
        setPadding(padH, padV, padH, padV)
        val cardShape = CoPlaySurfaceViews.cockpitCardDrawable(context, palette)
        background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            cardShape,
            GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = CoPlayUiTokens.dp(context, CoPlayUiTokens.CARD_RADIUS_DP).toFloat()
            },
        )
        foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayUiTokens.CARD_RADIUS_DP)
        setOnClickListener { if (currentlyConnected) onReturnToCarPlay() }

        // Header row
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(context).apply {
                text = context.getString(R.string.home_nav_title)
                textSize = 15f
                setTextColor(palette.secondaryText)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.secondaryText)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        statusBadgeText = TextView(context).apply {
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }
        statusBadge = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val bh = CoPlayUiTokens.dp(context, 11)
            val bv = CoPlayUiTokens.dp(context, 4)
            setPadding(bh, bv, bh, bv)
            addView(
                statusDot,
                LayoutParams(CoPlayUiTokens.dp(context, 6), CoPlayUiTokens.dp(context, 6)).apply {
                    marginEnd = CoPlayUiTokens.dp(context, 6)
                },
            )
            addView(statusBadgeText)
        }
        header.addView(statusBadge)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Main turn-by-turn centerpiece
        val navRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val boxSize = CoPlayUiTokens.dp(context, if (compact) 56 else 80)
        arrowIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_dp_navigation)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        arrowBox = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = false, radiusDp = 18)
            val iconSize = CoPlayUiTokens.dp(context, if (compact) 28 else 40)
            addView(arrowIcon, LayoutParams(iconSize, iconSize))
        }
        navRow.addView(
            arrowBox,
            LayoutParams(boxSize, boxSize).apply { marginEnd = CoPlayUiTokens.dp(context, 16) },
        )

        val navTextCol = LinearLayout(context).apply { orientation = VERTICAL }
        primaryText = TextView(context).apply {
            textSize = if (compact) 21f else 30f
            setTextColor(palette.primaryText)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        secondaryText = TextView(context).apply {
            textSize = if (compact) 13.5f else 15f
            setTextColor(palette.secondaryText)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(CoPlayUiTokens.dpf(context, 2f), 1f)
        }
        destinationText = TextView(context).apply {
            textSize = 13f
            setTextColor(palette.accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        navTextCol.addView(primaryText)
        navTextCol.addView(
            secondaryText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = CoPlayUiTokens.dp(context, 4)
            },
        )
        navTextCol.addView(
            destinationText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = CoPlayUiTokens.dp(context, 5)
            },
        )
        navRow.addView(navTextCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            navRow,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = CoPlayUiTokens.dp(context, 12)
                bottomMargin = CoPlayUiTokens.dp(context, 12)
            },
        )

        // Bottom 3-column structured trip metrics bar (shown during active guidance)
        fun metricCell(captionRes: Int, accentValue: Boolean = false): Pair<LinearLayout, TextView> {
            val valView = TextView(context).apply {
                text = "--"
                textSize = if (compact) 14f else 16f
                setTextColor(if (accentValue) palette.accent else palette.primaryText)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val cell = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding(CoPlayUiTokens.dp(context, 6), CoPlayUiTokens.dp(context, 8), CoPlayUiTokens.dp(context, 6), CoPlayUiTokens.dp(context, 8))
                addView(
                    TextView(context).apply {
                        text = context.getString(captionRes)
                        textSize = 11.5f
                        setTextColor(palette.secondaryText)
                        maxLines = 1
                        gravity = Gravity.CENTER_HORIZONTAL
                    },
                )
                addView(
                    valView,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = CoPlayUiTokens.dp(context, 3)
                    },
                )
            }
            return cell to valView
        }

        val (etaCell, etaVal) = metricCell(R.string.home_nav_metric_eta, accentValue = true)
        val (distCell, distVal) = metricCell(R.string.home_nav_metric_distance)
        val (timeCell, timeVal) = metricCell(R.string.home_nav_metric_time)
        etaValue = etaVal
        distanceValue = distVal
        timeValue = timeVal

        fun verticalHairline() = View(context).apply {
            setBackgroundColor(palette.divider)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        metricsBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = CoPlayUiTokens.dp(context, if (compact) 52 else 64)
            background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = false, radiusDp = 14)
            addView(etaCell, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(verticalHairline(), LayoutParams(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), CoPlayUiTokens.dp(context, 30)))
            addView(distCell, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(verticalHairline(), LayoutParams(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), CoPlayUiTokens.dp(context, 30)))
            addView(timeCell, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            visibility = View.GONE
        }
        addView(metricsBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Idle / standby footer bar (matching height so Navigation & Music cards align flush)
        footerHintIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_dp_navigation)
            imageTintList = ColorStateList.valueOf(palette.secondaryText)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        footerHintText = TextView(context).apply {
            textSize = 13f
            setTextColor(palette.secondaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        footerHintBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = CoPlayUiTokens.dp(context, if (compact) 46 else 64)
            setPadding(CoPlayUiTokens.dp(context, 14), CoPlayUiTokens.dp(context, 10), CoPlayUiTokens.dp(context, 14), CoPlayUiTokens.dp(context, 10))
            background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = false, radiusDp = 14)
            addView(
                footerHintIcon,
                LayoutParams(CoPlayUiTokens.dp(context, 18), CoPlayUiTokens.dp(context, 18)).apply {
                    marginEnd = CoPlayUiTokens.dp(context, 10)
                },
            )
            addView(footerHintText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(footerHintBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        bind(CarPlayGlance.snapshot())
    }

    fun bind(snapshot: CarPlayGlance.Snapshot) {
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
        (statusDot.background as? GradientDrawable)?.setColor(badgeColor)
        statusBadgeText.text = context.getString(
            when {
                guiding -> R.string.home_nav_guiding_badge
                snapshot.connected -> R.string.home_glance_live_badge
                else -> R.string.home_glance_idle_badge
            },
        )
        statusBadgeText.setTextColor(badgeColor)
        statusBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = badgeBg,
            stroke = null,
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )

        when {
            !snapshot.connected -> {
                arrowBox.background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = false, radiusDp = 18)
                arrowIcon.setImageResource(R.drawable.ic_dp_navigation)
                arrowIcon.imageTintList = ColorStateList.valueOf(palette.secondaryText)
                primaryText.text = context.getString(R.string.home_glance_idle_headline)
                secondaryText.text = context.getString(R.string.home_glance_idle_detail)
                destinationText.visibility = View.GONE
                metricsBar.visibility = View.GONE
                footerHintBar.visibility = View.VISIBLE
                footerHintIcon.imageTintList = ColorStateList.valueOf(palette.secondaryText)
                footerHintText.text = context.getString(R.string.home_nav_footer_idle)
                footerHintText.setTextColor(palette.secondaryText)
            }
            maneuver == null -> {
                arrowBox.background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = true, radiusDp = 18)
                arrowIcon.setImageResource(R.drawable.ic_dp_navigation)
                arrowIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                primaryText.text = context.getString(R.string.home_glance_no_route_headline)
                secondaryText.text = context.getString(R.string.widget_no_route)
                destinationText.visibility = View.GONE
                metricsBar.visibility = View.GONE
                footerHintBar.visibility = View.VISIBLE
                footerHintIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                footerHintText.text = context.getString(R.string.home_nav_footer_connected)
                footerHintText.setTextColor(palette.accent)
            }
            else -> {
                arrowBox.background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = true, radiusDp = 18)
                arrowIcon.setImageResource(NavigationWidgetUpdater.arrow(maneuver, snapshot.drivingSide))
                arrowIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                primaryText.text = GlanceText.distance(context, snapshot.distanceMeters.toLong())
                secondaryText.text = snapshot.road.ifBlank { context.getString(R.string.home_glance_no_route_headline) }
                val dest = snapshot.destination.trim()
                if (dest.isNotEmpty() && !dest.equals(snapshot.road.trim(), ignoreCase = true)) {
                    destinationText.text = context.getString(R.string.home_nav_destination_prefix, dest)
                    destinationText.visibility = View.VISIBLE
                } else {
                    destinationText.visibility = View.GONE
                }
                val hasTripMetrics = snapshot.arrivalEpochSeconds != null ||
                    snapshot.remainingMeters != null || snapshot.remainingSeconds != null
                if (hasTripMetrics) {
                    etaValue.text = snapshot.arrivalEpochSeconds?.let {
                        DateFormat.getTimeFormat(context).format(Date(it * 1000))
                    } ?: "--"
                    distanceValue.text = snapshot.remainingMeters?.let { GlanceText.distance(context, it) } ?: "--"
                    timeValue.text = snapshot.remainingSeconds?.let { GlanceText.duration(context, it) } ?: "--"
                    metricsBar.visibility = View.VISIBLE
                    footerHintBar.visibility = View.GONE
                } else {
                    metricsBar.visibility = View.GONE
                    footerHintBar.visibility = View.VISIBLE
                    footerHintIcon.imageTintList = ColorStateList.valueOf(palette.accent)
                    footerHintText.text = context.getString(R.string.home_nav_footer_connected)
                    footerHintText.setTextColor(palette.accent)
                }
            }
        }
    }
}

/**
 * Right-top-right Home card dedicated to rich CarPlay Now Playing media:
 * rounded album cover art (or sculptural vinyl placeholder), song title, artist, album & source app,
 * live extrapolated progress bar with timestamps, and tactile transport controls.
 */
internal class HomeMusicCard(
    context: Context,
    private val palette: CoPlayPalette,
    private val compact: Boolean,
    private val onReturnToCarPlay: () -> Unit,
    private val onMediaCommand: (Int) -> Unit,
) : LinearLayout(context) {

    private val statusDot: View
    private val statusBadgeText: TextView
    private val statusBadge: LinearLayout
    private val artworkView: AlbumArtworkView
    private val titleView: TextView
    private val artistView: TextView
    private val albumView: TextView
    private val progressBar: MediaProgressBarView
    private val elapsedView: TextView
    private val durationView: TextView
    private val transportHintView: TextView
    private val prevButton: ImageButton
    private val playPauseButton: ImageButton
    private val nextButton: ImageButton
    private val transportBar: LinearLayout
    private var currentlyConnected = false

    init {
        orientation = VERTICAL
        val padH = CoPlayUiTokens.dp(context, if (compact) 16 else 22)
        val padV = CoPlayUiTokens.dp(context, if (compact) 14 else 20)
        setPadding(padH, padV, padH, padV)
        val cardShape = CoPlaySurfaceViews.cockpitCardDrawable(context, palette)
        background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            cardShape,
            GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = CoPlayUiTokens.dp(context, CoPlayUiTokens.CARD_RADIUS_DP).toFloat()
            },
        )
        foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayUiTokens.CARD_RADIUS_DP)
        setOnClickListener { if (currentlyConnected) onReturnToCarPlay() }

        // Header row: "正在播放" left, source app / play status capsule right
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(context).apply {
                text = context.getString(R.string.home_music_title)
                textSize = 15f
                setTextColor(palette.secondaryText)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.secondaryText)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        statusBadgeText = TextView(context).apply {
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusBadge = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val bh = CoPlayUiTokens.dp(context, 11)
            val bv = CoPlayUiTokens.dp(context, 4)
            setPadding(bh, bv, bh, bv)
            addView(
                statusDot,
                LayoutParams(CoPlayUiTokens.dp(context, 6), CoPlayUiTokens.dp(context, 6)).apply {
                    marginEnd = CoPlayUiTokens.dp(context, 6)
                },
            )
            addView(statusBadgeText)
        }
        header.addView(statusBadge)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Main media row: 92dp album cover + title / artist / album metadata stack
        val mediaRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val artSize = CoPlayUiTokens.dp(context, if (compact) 64 else 92)
        artworkView = AlbumArtworkView(context, palette)
        mediaRow.addView(
            artworkView,
            LayoutParams(artSize, artSize).apply { marginEnd = CoPlayUiTokens.dp(context, 16) },
        )

        val metaCol = LinearLayout(context).apply { orientation = VERTICAL }
        titleView = TextView(context).apply {
            textSize = if (compact) 17f else 22f
            setTextColor(palette.primaryText)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        artistView = TextView(context).apply {
            textSize = if (compact) 13.5f else 15f
            setTextColor(palette.secondaryText)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        albumView = TextView(context).apply {
            textSize = if (compact) 12f else 13f
            setTextColor(palette.secondaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        metaCol.addView(titleView)
        metaCol.addView(
            artistView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = CoPlayUiTokens.dp(context, 5)
            },
        )
        metaCol.addView(
            albumView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = CoPlayUiTokens.dp(context, 4)
            },
        )
        mediaRow.addView(metaCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            mediaRow,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = CoPlayUiTokens.dp(context, 10)
                bottomMargin = CoPlayUiTokens.dp(context, 10)
            },
        )

        // Progress bar + timestamps
        progressBar = MediaProgressBarView(context, palette)
        addView(
            progressBar,
            LayoutParams(LayoutParams.MATCH_PARENT, CoPlayUiTokens.dp(context, 12)),
        )
        elapsedView = TextView(context).apply {
            text = "--:--"
            textSize = 11.5f
            setTextColor(palette.secondaryText)
            maxLines = 1
        }
        transportHintView = TextView(context).apply {
            textSize = 11.5f
            setTextColor(palette.secondaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }
        durationView = TextView(context).apply {
            text = "--:--"
            textSize = 11.5f
            setTextColor(palette.secondaryText)
            maxLines = 1
            gravity = Gravity.END
        }
        val timeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(elapsedView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(transportHintView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = CoPlayUiTokens.dp(context, 8)
                marginEnd = CoPlayUiTokens.dp(context, 8)
            })
            addView(durationView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        addView(
            timeRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = CoPlayUiTokens.dp(context, 2)
            },
        )

        // Compact tactile transport control bar (Prev / Play-Pause / Next)
        fun transportButton(iconRes: Int, descriptionRes: Int, primary: Boolean, command: Int): ImageButton =
            ImageButton(context).apply {
                setImageResource(iconRes)
                contentDescription = context.getString(descriptionRes)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = CoPlayUiTokens.dp(context, if (primary) 10 else 11)
                setPadding(pad, pad, pad, pad)
                background = RippleDrawable(
                    ColorStateList.valueOf(palette.ripple),
                    if (primary) CoPlaySurfaceViews.surfaceDrawable(context, palette.accentSoft, null, 12) else null,
                    GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = CoPlayUiTokens.dp(context, 12).toFloat()
                    },
                )
                foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, 12)
                setOnClickListener { if (currentlyConnected) onMediaCommand(command) }
            }

        prevButton = transportButton(R.drawable.ic_dp_media_prev, R.string.home_music_prev, false, CarPlayMediaButton.PREVIOUS)
        playPauseButton = transportButton(R.drawable.ic_dp_media_play, R.string.home_music_play_pause, true, CarPlayMediaButton.PLAY_PAUSE)
        nextButton = transportButton(R.drawable.ic_dp_media_next, R.string.home_music_next, false, CarPlayMediaButton.NEXT)

        val btnH = CoPlayUiTokens.dp(context, if (compact) 40 else 44)
        transportBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(CoPlayUiTokens.dp(context, 6), CoPlayUiTokens.dp(context, 4), CoPlayUiTokens.dp(context, 6), CoPlayUiTokens.dp(context, 4))
            background = CoPlaySurfaceViews.glassTileDrawable(context, palette, active = false, radiusDp = 14)
            addView(prevButton, LayoutParams(0, btnH, 1f))
            addView(playPauseButton, LayoutParams(0, btnH, 1.15f).apply {
                marginStart = CoPlayUiTokens.dp(context, 6)
                marginEnd = CoPlayUiTokens.dp(context, 6)
            })
            addView(nextButton, LayoutParams(0, btnH, 1f))
        }
        addView(
            transportBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = CoPlayUiTokens.dp(context, 8)
            },
        )

        bind(CarPlayMediaSession.uiSnapshot(), CarPlayGlance.snapshot())
    }

    fun bind(media: CarPlayMediaSession.NowPlayingUiSnapshot, glance: CarPlayGlance.Snapshot) {
        val connected = media.connected || glance.connected
        currentlyConnected = connected
        isClickable = connected
        isFocusable = connected

        // Resolve full metadata from CarPlayMediaSession first, falling back to CarPlayGlance song string
        val fallbackParts = glance.song?.takeIf { connected && it.isNotBlank() }?.split(" — ", limit = 2)
        val resolvedTitle = media.title?.takeIf { connected && it.isNotBlank() }
            ?: fallbackParts?.getOrNull(0)?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedArtist = media.artist?.takeIf { connected && it.isNotBlank() }
            ?: fallbackParts?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedAlbum = media.album?.takeIf { connected && it.isNotBlank() }
        val resolvedSource = media.sourceApp?.takeIf { connected && it.isNotBlank() }
        val playing = connected && (media.playing || glance.playing)
        val hasTrack = resolvedTitle != null

        // Header badge (shows source app when available, otherwise live playback state)
        val badgeColor = when {
            playing -> palette.accent
            hasTrack -> palette.primaryText
            connected -> palette.secondaryText
            else -> palette.secondaryText
        }
        val badgeBg = when {
            playing -> palette.accentSoft
            else -> palette.button
        }
        (statusDot.background as? GradientDrawable)?.setColor(if (playing) palette.accent else palette.secondaryText)
        statusBadgeText.text = when {
            resolvedSource != null -> resolvedSource
            playing -> context.getString(R.string.home_glance_playing)
            hasTrack -> context.getString(R.string.home_glance_paused)
            else -> context.getString(R.string.home_music_idle_badge)
        }
        statusBadgeText.setTextColor(badgeColor)
        statusBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = badgeBg,
            stroke = null,
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )

        // Album artwork & rich text hierarchy
        artworkView.bind(if (connected) media.artwork else null, isActive = playing)
        if (hasTrack) {
            titleView.text = resolvedTitle
            titleView.setTextColor(palette.primaryText)
            artistView.text = resolvedArtist ?: resolvedSource ?: context.getString(R.string.home_glance_playing)
            artistView.setTextColor(if (playing) palette.accent else palette.secondaryText)
            albumView.text = resolvedAlbum
                ?: resolvedSource?.takeIf { resolvedArtist != null && statusBadgeText.text?.toString() != it }
                ?: context.getString(R.string.home_glance_media_wheel_hint)
        } else {
            titleView.text = context.getString(R.string.home_music_idle_headline)
            titleView.setTextColor(palette.secondaryText)
            artistView.text = context.getString(
                if (connected) R.string.home_music_connected_hint else R.string.home_music_idle_artist,
            )
            artistView.setTextColor(palette.secondaryText)
            albumView.text = context.getString(R.string.home_music_idle_detail)
        }

        // Progress bar & tabular MM:SS timestamps
        val durationMs = media.durationMillis?.takeIf { connected && it > 0L }
        val elapsedMs = if (connected && hasTrack) media.currentElapsedMillis() else null
        if (durationMs != null && elapsedMs != null) {
            val fraction = (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            progressBar.bind(fraction, isActive = true)
            elapsedView.text = formatTime(elapsedMs)
            durationView.text = formatTime(durationMs)
        } else {
            progressBar.bind(0f, isActive = false)
            elapsedView.text = if (elapsedMs != null) formatTime(elapsedMs) else "--:--"
            durationView.text = if (durationMs != null) formatTime(durationMs) else "--:--"
        }
        transportHintView.text = when {
            playing -> context.getString(R.string.home_glance_playing)
            hasTrack -> context.getString(R.string.home_glance_paused)
            else -> ""
        }

        // Tactile transport controls state
        playPauseButton.setImageResource(if (playing) R.drawable.ic_dp_media_pause else R.drawable.ic_dp_media_play)
        val controlTint = if (connected) palette.primaryText else palette.secondaryText
        prevButton.imageTintList = ColorStateList.valueOf(controlTint)
        nextButton.imageTintList = ColorStateList.valueOf(controlTint)
        playPauseButton.imageTintList = ColorStateList.valueOf(if (connected) palette.accent else palette.secondaryText)
        playPauseButton.background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            CoPlaySurfaceViews.surfaceDrawable(
                context,
                fill = if (connected) palette.accentSoft else palette.button,
                stroke = null,
                radiusDp = 12,
            ),
            GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = CoPlayUiTokens.dp(context, 12).toFloat()
            },
        )
        prevButton.isEnabled = connected
        playPauseButton.isEnabled = connected
        nextButton.isEnabled = connected
        transportBar.alpha = if (connected) 1f else 0.45f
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
 * Right-bottom Home card displaying a user-customizable 2x2 grid of 4 digital automotive instrument tiles
 * pairing bold tabular telemetry figures on the left with custom 270-degree circular arc gauges on the right.
 */
internal class HomeVehicleBasicsCard(
    context: Context,
    private val palette: CoPlayPalette,
    private val compact: Boolean,
    private val onCustomize: () -> Unit,
    private val onMetricClick: (HomeVehicleMetric) -> Unit = { onCustomize() },
) : LinearLayout(context) {

    private data class CellViews(
        val container: LinearLayout,
        val indicatorDot: View,
        val labelView: TextView,
        val valueView: TextView,
        val detailView: TextView,
        val dialGauge: VehicleDialGaugeView,
        var boundMetric: HomeVehicleMetric = HomeVehicleMetric.FUEL_LEVEL,
    )

    private val cells = mutableListOf<CellViews>()

    init {
        orientation = VERTICAL
        val padH = CoPlayUiTokens.dp(context, if (compact) 16 else 26)
        val padV = CoPlayUiTokens.dp(context, if (compact) 14 else 22)
        setPadding(padH, padV, padH, padV)
        background = CoPlaySurfaceViews.cockpitCardDrawable(context, palette)

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(context).apply {
                text = context.getString(R.string.home_vehicle_title)
                textSize = 15f
                setTextColor(palette.secondaryText)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            CoPlaySurfaceViews.createTagChip(
                context = context,
                palette = palette,
                label = context.getString(R.string.home_vehicle_customize),
                textColor = palette.accent,
                fillColor = palette.accentSoft,
                strokeColor = null,
                onClick = onCustomize,
            ),
        )
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val gap = CoPlayUiTokens.dp(context, if (compact) 10 else 14)
        for (rowIndex in 0 until 2) {
            val gridRow = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (colIndex in 0 until 2) {
                val cell = createCell()
                gridRow.addView(
                    cell.first,
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (colIndex > 0) marginStart = gap
                    },
                )
                cells += cell.second
            }
            addView(
                gridRow,
                LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    topMargin = if (rowIndex == 0) CoPlayUiTokens.dp(context, 16) else gap
                },
            )
        }
    }

    private fun createCell(): Pair<LinearLayout, CellViews> {
        val padH = CoPlayUiTokens.dp(context, if (compact) 14 else 22)
        val padV = CoPlayUiTokens.dp(context, if (compact) 12 else 18)
        val indicatorDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.secondaryText)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val labelView = TextView(context).apply {
            textSize = if (compact) 13f else 14.5f
            setTextColor(palette.secondaryText)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val labelRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                indicatorDot,
                LayoutParams(CoPlayUiTokens.dp(context, 7), CoPlayUiTokens.dp(context, 7)).apply {
                    marginEnd = CoPlayUiTokens.dp(context, 8)
                },
            )
            addView(labelView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        val valueView = TextView(context).apply {
            textSize = if (compact) 21f else 34f
            setTextColor(palette.primaryText)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val detailView = TextView(context).apply {
            textSize = if (compact) 12f else 13.5f
            setTextColor(palette.secondaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(labelRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(
                valueView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = CoPlayUiTokens.dp(context, if (compact) 6 else 8)
                },
            )
            addView(
                detailView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = CoPlayUiTokens.dp(context, 4)
                },
            )
        }
        val dialGauge = VehicleDialGaugeView(context, palette)
        val dialSize = CoPlayUiTokens.dp(context, if (compact) 48 else 72)

        val box = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = CoPlayUiTokens.dp(context, if (compact) 86 else 128)
            setPadding(padH, padV, CoPlayUiTokens.dp(context, if (compact) 12 else 18), padV)
            background = RippleDrawable(
                ColorStateList.valueOf(palette.ripple),
                CoPlaySurfaceViews.glassTileDrawable(context, palette, active = false, radiusDp = 16),
                GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = CoPlayUiTokens.dp(context, 16).toFloat()
                },
            )
            foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, radiusDp = 16)
            addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(
                dialGauge,
                LayoutParams(dialSize, dialSize).apply {
                    marginStart = CoPlayUiTokens.dp(context, if (compact) 8 else 12)
                },
            )
        }
        val views = CellViews(box, indicatorDot, labelView, valueView, detailView, dialGauge)
        box.setOnClickListener { onMetricClick(views.boundMetric) }
        return box to views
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
        when (metric) {
            HomeVehicleMetric.FUEL_LEVEL -> {
                val liters = snapshot.fuelLiters
                if (liters != null) {
                    val ratio = (liters / 54f).coerceIn(0f, 1f)
                    val pct = (ratio * 100f).roundToInt().coerceIn(0, 100)
                    dial.bind(ratio.coerceAtLeast(0.04f), semanticColor, badgeText = "$pct%")
                } else {
                    dial.bind(0f, semanticColor, iconRes = R.drawable.ic_dp_vehicle)
                }
            }
            HomeVehicleMetric.RANGE -> {
                val km = snapshot.rangeKm
                val ratio = if (km != null) (km / 700f).coerceIn(0.04f, 1f) else 0f
                dial.bind(ratio, semanticColor, iconRes = R.drawable.ic_dp_navigation)
            }
            HomeVehicleMetric.SPEED_GEAR -> {
                val kmh = snapshot.speedKmh
                val ratio = if (kmh != null) (kmh / 160f).coerceIn(0.05f, 1f) else if (snapshot.gear != null) 0.12f else 0f
                val letter = gearLetter(snapshot.gear)
                dial.bind(ratio, semanticColor, badgeText = letter, iconRes = R.drawable.ic_dp_dashboard)
            }
            HomeVehicleMetric.DOORS -> {
                val ratio = if (hasSignal) 1f else 0f
                dial.bind(ratio, semanticColor, iconRes = R.drawable.ic_dp_car)
            }
            HomeVehicleMetric.ODOMETER -> {
                val ratio = if (snapshot.odometerKm != null) 0.72f else 0f
                dial.bind(ratio, semanticColor, iconRes = R.drawable.ic_dp_overview)
            }
            HomeVehicleMetric.TIRE_PRESSURE -> {
                val avg = snapshot.tires.values.mapNotNull { it.pressureKpa }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
                val ratio = if (avg != null) (avg / 300f).coerceIn(0.08f, 1f) else 0f
                dial.bind(ratio, semanticColor, iconRes = R.drawable.ic_dp_diagnostics)
            }
            HomeVehicleMetric.DAY_NIGHT -> {
                dial.bind(1f, semanticColor, iconRes = if (nightNow) R.drawable.ic_dp_night else R.drawable.ic_dp_day)
            }
            HomeVehicleMetric.LOCATION_SOURCE -> {
                dial.bind(if (hasSignal) 1f else 0.25f, semanticColor, iconRes = R.drawable.ic_dp_connection)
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
            val cell = cells.getOrNull(index) ?: return@forEachIndexed
            cell.boundMetric = metric
            val display = HomeVehicleTelemetry.formatTile(context, metric, snapshot, nightNow)
            val accentColor = when (display.tone) {
                HomeVehicleTelemetry.Tone.NEUTRAL -> palette.primaryText
                HomeVehicleTelemetry.Tone.ACCENT -> palette.accent
                HomeVehicleTelemetry.Tone.SUCCESS -> palette.success
                HomeVehicleTelemetry.Tone.WARNING -> palette.warning
                HomeVehicleTelemetry.Tone.DANGER -> palette.danger
            }
            val dialColor = when (display.tone) {
                HomeVehicleTelemetry.Tone.NEUTRAL -> if (display.value == "--") palette.secondaryText else palette.accent
                else -> accentColor
            }
            val dotColor = when (display.tone) {
                HomeVehicleTelemetry.Tone.NEUTRAL -> palette.secondaryText
                else -> accentColor
            }
            (cell.indicatorDot.background as? GradientDrawable)?.setColor(dotColor)
            cell.labelView.text = context.getString(metric.labelRes)
            cell.valueView.text = display.value
            cell.valueView.setTextColor(accentColor)
            cell.detailView.text = display.detail
            bindDial(
                dial = cell.dialGauge,
                metric = metric,
                snapshot = snapshot,
                nightNow = nightNow,
                semanticColor = dialColor,
                hasSignal = display.value != "--",
            )
            cell.container.contentDescription = "${context.getString(metric.labelRes)} ${display.value}"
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
            dialog.window?.let { window ->
                val maxWidth = dp(860)
                val targetWidth = (context.resources.displayMetrics.widthPixels * 0.86f).toInt().coerceAtMost(maxWidth)
                window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            refreshState()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                chosen.clear()
                chosen.addAll(HomeVehicleMetric.DEFAULTS)
                refreshState()
            }
        }
        dialog.show()
        refreshState()
        return dialog
    }
}
