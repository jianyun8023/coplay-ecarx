package run.jianyun.coplay.hud

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context

object EcarxOutputSettings {
    private const val PREFS = PreferenceFiles.SETTINGS
    private const val KEY_ENABLED = "dim_navigation_enabled"
    const val CLUSTER_MAP_MODE = "cluster_map_mode"
    private const val KEY_PRESENTATION_RELEASE_PENDING = "dim_presentation_release_pending"
    private const val KEY_MIRROR_MAIN = "dim_mirror_main_screen"
    private const val KEY_MEDIA = "dim_media_enabled"
    private const val KEY_ARRIVAL_STRIP = "cluster_arrival_strip"
    const val KEY_LANE_VISION_FALLBACK = "lane_vision_fallback_enabled"
    const val KEY_CLUSTER_LANE_PREVIEW = "cluster_lane_vision_preview"
    private const val KEY_CLUSTER_JUNCTION_IMAGE = "cluster_junction_image_enabled"

    const val PRESENTATION_PACKAGE = ""

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun laneVisionFallbackEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LANE_VISION_FALLBACK, false)

    fun clusterLanePreviewEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CLUSTER_LANE_PREVIEW, false)

    fun setClusterLanePreviewEnabled(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean(KEY_CLUSTER_LANE_PREVIEW, enabled).commit())
    }

    fun clusterJunctionImageEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CLUSTER_JUNCTION_IMAGE, false)

    fun setClusterJunctionImageEnabled(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean(KEY_CLUSTER_JUNCTION_IMAGE, enabled).commit())
    }

    fun laneVisionCaptureEnabled(context: Context): Boolean =
        laneVisionFallbackEnabled(context) || clusterLanePreviewEnabled(context)

    fun setLaneVisionFallbackEnabled(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean(KEY_LANE_VISION_FALLBACK, enabled).commit()) {
            "Could not persist the lane vision fallback setting"
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean(KEY_ENABLED, enabled).commit()) {
            "Could not persist the ECARX navigation output setting"
        }
    }

    enum class MapMode { OFF, GUIDANCE, ALWAYS }

    fun mapMode(context: Context): MapMode {
        val stored = prefs(context).getString(CLUSTER_MAP_MODE, null)
        return MapMode.entries.firstOrNull { it.name == stored } ?: MapMode.GUIDANCE
    }

    fun setMapMode(context: Context, mode: MapMode) {
        check(prefs(context).edit().putString(CLUSTER_MAP_MODE, mode.name).commit()) {
            "Could not persist the cluster map mode"
        }
    }

    fun autoShowMap(context: Context): Boolean = mapMode(context) != MapMode.OFF

    fun cruiseMap(context: Context): Boolean = mapMode(context) == MapMode.ALWAYS

    fun mirrorMainScreen(context: Context): Boolean = prefs(context).getBoolean(KEY_MIRROR_MAIN, false)

    fun setMirrorMainScreen(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean(KEY_MIRROR_MAIN, enabled).commit()) {
            "Could not persist the ECARX full-screen mirror setting"
        }
    }

    internal fun presentationReleasePending(context: Context): Boolean =
        context.getSharedPreferences(PreferenceFiles.RUNTIME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PRESENTATION_RELEASE_PENDING, false)

    internal fun setPresentationReleasePending(context: Context, pending: Boolean) {
        if (presentationReleasePending(context) == pending) return
        check(context.getSharedPreferences(PreferenceFiles.RUNTIME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PRESENTATION_RELEASE_PENDING, pending).commit()) {
            "Could not persist the ECARX projection release state"
        }
    }

    fun turnArrowExperimental(context: Context): Boolean = true

    fun mediaEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_MEDIA, true)

    fun setMediaEnabled(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean(KEY_MEDIA, enabled).commit()) {
            "Could not persist the ECARX media output setting"
        }
    }

    fun navigationProjection(context: Context): Boolean = false

    fun mediaProjection(context: Context): Boolean = true

    fun naviCardEvent(context: Context): Boolean = false

    fun presentationPackage(context: Context): String = PRESENTATION_PACKAGE

    fun arrivalStrip(context: Context): Boolean = prefs(context).getBoolean(KEY_ARRIVAL_STRIP, true)

    fun setArrivalStrip(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean(KEY_ARRIVAL_STRIP, enabled).commit()) {
            "Could not persist the ECARX cluster arrival strip setting"
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
