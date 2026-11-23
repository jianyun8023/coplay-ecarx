package run.jianyun.coplay

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.RemoteViews
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.host.R
import run.jianyun.coplay.ui.home.splitMetricNumberAndUnit
import java.util.Date

/**
 * A home-screen widget with CarPlay's next turn (arrow, distance, road), arrival and the
 * song. A standard Android widget, so it works in any launcher that hosts widgets; the factory home
 * accepts only its listed widgets. A widget cannot show video, so there is no live map here.
 */
open class NavigationWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        NavigationWidgetUpdater.attach(context)
        manager.updateAppWidget(ids, NavigationWidgetUpdater.views(context, CarPlayGlance.snapshot(), javaClass))
    }
}

class LargeNavigationWidget : NavigationWidget()

/** Follows [CarPlayGlance] and redraws every placed widget, at most once a second. */
internal object NavigationWidgetUpdater {
    private const val MIN_INTERVAL_MILLIS = 1_000L
    private val layouts = mapOf(
        NavigationWidget::class.java to R.layout.widget_navigation,
        LargeNavigationWidget::class.java to R.layout.widget_navigation_large,
    )

    private val worker = Handler(HandlerThread("coplay-widget").apply { start() }.looper)
    @Volatile private var context: Context? = null
    private var lastRender = 0L // worker thread
    private var pending = false // worker thread
    private val render = Runnable {
        pending = false
        lastRender = SystemClock.elapsedRealtime()
        val app = context ?: return@Runnable
        val manager = AppWidgetManager.getInstance(app)
        val placed = layouts.keys.mapNotNull { provider ->
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(app, provider)) }.getOrNull()
            if (ids == null || ids.isEmpty()) null else provider to ids
        }
        if (placed.isEmpty()) return@Runnable
        val glance = CarPlayGlance.snapshot()
        for ((provider, ids) in placed) {
            runCatching { manager.updateAppWidget(ids, views(app, glance, provider)) }
        }
        // Route state has expiry deadlines. Keep checking while an instruction is visible,
        // including when the iPhone stops sending updates without ending the session.
        if (glance.connected && glance.maneuverType != null) schedule()
    }

    fun attach(appContext: Context) {
        if (context != null) return
        context = appContext.applicationContext
        CarPlayGlance.listener = { worker.post(::schedule) }
        worker.post(::schedule)
    }

    private fun schedule() {
        if (pending) return
        pending = true
        val wait = (lastRender + MIN_INTERVAL_MILLIS - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        worker.postDelayed(render, wait)
    }

    fun views(context: Context, glance: CarPlayGlance.Snapshot, provider: Class<out NavigationWidget>): RemoteViews {
        val views = RemoteViews(context.packageName, layouts.getValue(provider))
        val large = provider == LargeNavigationWidget::class.java
        val target = if (glance.connected) CarPlayHostActivity::class.java else CoPlayActivity::class.java
        views.setOnClickPendingIntent(
            R.id.widget_root,
            PendingIntent.getActivity(
                context, 0, Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        val turn = glance.maneuverType.takeIf { glance.connected }
        val distance = when {
            turn != null -> GlanceText.distance(context, glance.distanceMeters.toLong())
            glance.connected -> "CarPlay"
            else -> "CoPlay"
        }
        val reading = if (large && turn != null) {
            val (number, unit) = splitMetricNumberAndUnit(distance)
            SpannableString(distance).apply {
                if (unit != null) setSpan(RelativeSizeSpan(0.48f), number.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else distance
        views.setTextViewText(R.id.widget_distance, reading)
        views.setImageViewResource(R.id.widget_arrow, turn?.let { arrow(it, glance.drivingSide) } ?: R.drawable.ic_dp_navigation)
        val road = when {
            !glance.connected -> context.getString(R.string.widget_not_connected)
            turn == null -> context.getString(R.string.widget_no_route)
            else -> glance.road
        }
        views.setTextViewText(R.id.widget_road, road)
        val route = glance.takeIf { turn != null }
        val arrival = route?.arrivalEpochSeconds?.let { DateFormat.getTimeFormat(context).format(Date(it * 1000)) }
        val remaining = route?.remainingMeters?.let { GlanceText.distance(context, it) }
        val duration = route?.remainingSeconds?.let { GlanceText.duration(context, it) }
        val song = glance.song?.takeIf { glance.connected && it.isNotBlank() }
        if (large) {
            val turnVisibility = if (turn == null) View.GONE else View.VISIBLE
            views.setViewVisibility(R.id.widget_turn, turnVisibility)
            views.setViewVisibility(R.id.widget_guiding_badge, turnVisibility)
            views.setImageViewResource(R.id.widget_illustration, if (turn == null) R.drawable.widget_large_car else R.drawable.widget_large_map)
            views.setViewVisibility(R.id.widget_road, if (road.isBlank()) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_idle_title, if (turn == null) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.widget_idle_title, road)

            val destination = route?.destination?.trim()?.takeIf { it.isNotEmpty() && !it.equals(road.trim(), ignoreCase = true) }
            views.setViewVisibility(R.id.widget_destination, if (destination == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.widget_destination, destination?.let { context.getString(R.string.home_nav_destination_prefix, it) })
            val metrics = listOf(
                Triple(R.id.widget_trip_arrival, R.id.widget_trip_arrival_value, arrival),
                Triple(R.id.widget_trip_distance, R.id.widget_trip_distance_value, remaining),
                Triple(R.id.widget_trip_time, R.id.widget_trip_time_value, duration),
            )
            views.setViewVisibility(R.id.widget_trip, if (metrics.any { it.third != null }) View.VISIBLE else View.GONE)
            for ((column, value, text) in metrics) {
                views.setViewVisibility(column, if (text == null) View.GONE else View.VISIBLE)
                views.setTextViewText(value, text)
            }

            views.setViewVisibility(R.id.widget_media, if (song == null) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_entry, if (song == null && turn == null) View.VISIBLE else View.GONE)
            val playback = if (glance.playing) R.string.home_glance_playing else R.string.home_glance_paused
            views.setTextViewText(R.id.widget_playback_state, context.getString(playback))
            val entry = if (glance.connected) R.string.open_carplay else R.string.widget_open_coplay
            views.setTextViewText(R.id.widget_entry, context.getString(entry))
            views.setTextViewText(R.id.widget_footer_title, song)
            views.setImageViewResource(R.id.widget_footer_icon, if (glance.playing) R.drawable.ic_cp_music else R.drawable.ic_cp_pause)
        } else {
            val eta = listOfNotNull(arrival, remaining, duration).joinToString(" · ")
            views.setTextViewText(R.id.widget_eta, eta)
            views.setViewVisibility(R.id.widget_eta, if (eta.isEmpty()) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.widget_song, song?.let { (if (glance.playing) "♪ " else "❚❚ ") + it }.orEmpty())
            views.setViewVisibility(R.id.widget_song, if (song == null) View.GONE else View.VISIBLE)
        }
        return views
    }

    /** Apple's RouteGuidanceManeuverType, grouped as CoPlay's cluster outputs group it. */
    fun arrow(type: Int, drivingSide: Int): Int = when (type) {
        1, 20 -> R.drawable.ic_maneuver_left
        2, 21 -> R.drawable.ic_maneuver_right
        47 -> R.drawable.ic_maneuver_sharp_left
        48 -> R.drawable.ic_maneuver_sharp_right
        13, 22, 49, 52 -> R.drawable.ic_maneuver_slight_left
        14, 23, 50, 53 -> R.drawable.ic_maneuver_slight_right
        4, 18, 19, 26 -> if (drivingSide == 1) R.drawable.ic_maneuver_u_turn_right else R.drawable.ic_maneuver_u_turn_left
        6, 7, in 28..46 -> R.drawable.ic_maneuver_roundabout
        10, 12, 24, 25, 27 -> R.drawable.ic_maneuver_destination
        else -> R.drawable.ic_maneuver_straight
    }
}
