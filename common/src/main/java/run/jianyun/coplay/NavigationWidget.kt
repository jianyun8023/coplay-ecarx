package run.jianyun.coplay

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Bundle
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
import run.jianyun.coplay.ui.components.maneuverIcon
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
        NavigationWidgetUpdater.update(context, manager, ids, javaClass, CarPlayGlance.snapshot())
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        NavigationWidgetUpdater.attach(context)
        manager.updateAppWidget(id, NavigationWidgetUpdater.views(context, CarPlayGlance.snapshot(), javaClass, options))
    }
}

class LargeNavigationWidget : NavigationWidget()

// DCY11 pairs providers whose component names differ only in their last three characters.
// Preserve the original full-height component so existing placements also gain the resize handle.
class LargeNavigationWidget1x1 : NavigationWidget()

/** Follows [CarPlayGlance] and redraws every placed widget, at most once a second. */
internal object NavigationWidgetUpdater {
    private const val MIN_INTERVAL_MILLIS = 1_000L
    private val providers = listOf(NavigationWidget::class.java, LargeNavigationWidget::class.java,
        LargeNavigationWidget1x1::class.java)

    private val worker = Handler(HandlerThread("coplay-widget").apply { start() }.looper)
    @Volatile private var context: Context? = null
    private var lastRender = 0L // worker thread
    private var pending = false // worker thread
    private val render = Runnable {
        pending = false
        lastRender = SystemClock.elapsedRealtime()
        val app = context ?: return@Runnable
        val manager = AppWidgetManager.getInstance(app)
        val placed = providers.mapNotNull { provider ->
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(app, provider)) }.getOrNull()
            if (ids == null || ids.isEmpty()) null else provider to ids
        }
        if (placed.isEmpty()) return@Runnable
        val glance = CarPlayGlance.snapshot()
        for ((provider, ids) in placed) {
            runCatching { update(app, manager, ids, provider, glance) }
        }
        // Route state has expiry deadlines. Keep checking while an instruction is visible,
        // including when the iPhone stops sending updates without ending the session.
        if (glance.connected && glance.maneuverType != null) schedule()
    }

    fun attach(appContext: Context) {
        if (context != null) return
        context = appContext.applicationContext
        appContext.applicationContext.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) { worker.post(::schedule) }
            override fun onLowMemory() = Unit
        })
        CarPlayGlance.listener = { worker.post(::schedule) }
        worker.post(::schedule)
    }

    fun refresh(context: Context) {
        attach(context)
        worker.post(::schedule)
    }

    fun update(context: Context, manager: AppWidgetManager, ids: IntArray,
        provider: Class<out NavigationWidget>, glance: CarPlayGlance.Snapshot) {
        for (id in ids) {
            manager.updateAppWidget(id, views(context, glance, provider, manager.getAppWidgetOptions(id)))
        }
    }

    private fun schedule() {
        if (pending) return
        pending = true
        val wait = (lastRender + MIN_INTERVAL_MILLIS - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        worker.postDelayed(render, wait)
    }

    fun views(context: Context, glance: CarPlayGlance.Snapshot, provider: Class<out NavigationWidget>,
        options: Bundle = Bundle.EMPTY): RemoteViews {
        val cockpit = provider != NavigationWidget::class.java
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val width = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val height = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        // DCY11 sends 610 × 415 or 610 × 830 dp on resize, retaining the original provider and ID.
        val half = if (width > 0 && height > 0) height < width else provider == LargeNavigationWidget1x1::class.java
        val factory = cockpit && AirPlayPersistence.factoryWidgetStyle(context)
        val layout = when {
            !cockpit -> R.layout.widget_navigation
            factory && half -> R.layout.widget_navigation_factory_half
            factory -> R.layout.widget_navigation_factory
            half -> R.layout.widget_navigation_half
            else -> R.layout.widget_navigation_large
        }
        val views = RemoteViews(context.packageName, layout)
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
        val reading = if (cockpit && turn != null) {
            val (number, unit) = splitMetricNumberAndUnit(distance)
            SpannableString(distance).apply {
                if (unit != null) setSpan(RelativeSizeSpan(0.48f), number.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else distance
        views.setTextViewText(R.id.widget_distance, reading)
        val arrow = turn?.let { maneuverIcon(it, glance.drivingSide) } ?: R.drawable.ic_dp_navigation
        views.setImageViewResource(R.id.widget_arrow, arrow)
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
        if (cockpit) {
            views.setViewVisibility(R.id.widget_guiding_badge, if (turn == null) View.GONE else View.VISIBLE)
            val destination = route?.destination?.trim()?.takeIf { it.isNotEmpty() && !it.equals(road.trim(), ignoreCase = true) }
            views.setViewVisibility(R.id.widget_destination, if (destination == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.widget_destination, destination?.let { context.getString(R.string.home_nav_destination_prefix, it) })
            val illustration = when {
                turn == null -> R.drawable.widget_large_car
                factory -> R.drawable.widget_factory_map
                else -> R.drawable.widget_large_map
            }
            views.setImageViewResource(R.id.widget_illustration, illustration)
        }
        if (cockpit && half) {
            views.setViewVisibility(R.id.widget_arrow, if (turn == null) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_distance, if (turn == null) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_road, if (road.isBlank()) View.GONE else View.VISIBLE)
            val summary = listOfNotNull(arrival, remaining, duration).joinToString(" · ")
            views.setTextViewText(R.id.widget_eta, summary)
            views.setViewVisibility(R.id.widget_eta, if (summary.isEmpty()) View.GONE else View.VISIBLE)
            val playback = if (glance.playing) R.string.home_glance_playing else R.string.home_glance_paused
            val media = song?.let { context.getString(playback) + " · " + it }
            views.setTextViewText(R.id.widget_footer_title, media)
            views.setViewVisibility(R.id.widget_footer_title, if (song == null) View.GONE else View.VISIBLE)
        } else if (cockpit) {
            val turnVisibility = if (turn == null) View.GONE else View.VISIBLE
            views.setViewVisibility(R.id.widget_turn, turnVisibility)
            views.setViewVisibility(R.id.widget_road, if (road.isBlank()) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_idle_title, if (turn == null) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.widget_idle_title, road)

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
        if (factory) {
            // Use the same transparent gutters, square face and shadow as the adjacent factory card.
            // RemoteViews resolves the on-device artwork in the launcher's current day/night configuration.
            val pkg = "ecarx.naviservice"
            val name = if (half) "widget_bg_1x1" else "widget_bg_2x1"
            val face = try {
                context.packageManager.getResourcesForApplication(pkg).getIdentifier(name, "drawable", pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                0
            }
            if (face != 0) views.setImageViewIcon(R.id.widget_factory_face, Icon.createWithResource(pkg, face))
            else views.setImageViewResource(R.id.widget_factory_face, R.drawable.widget_factory_fallback)
        }
        return views
    }
}
