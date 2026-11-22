package run.jianyun.coplay.backup

import android.content.Context
import run.jianyun.coplay.BootStartupPreferences
import run.jianyun.coplay.CarPlayPicture
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.EcarxOutputSettings.MapMode
import run.jianyun.coplay.storage.PreferenceFiles
import org.json.JSONObject

data class SettingsImportOutcome(val applied: Int, val skipped: Int, val invalid: Boolean)

/** Versioned, typed allowlist for the user settings exchanged by QR backup. */
object SettingsBackupCodec {
    const val FORMAT = "coplay-settings"
    const val VERSION = 1
    private const val LEGACY_FORMAT = "diplay-settings"

    private val booleanKeys = setOf(
        "advanced_audio_channel_mapping", "audio_focus_auto_yield", "audio_focus_enabled",
        "auto_start_on_boot", "call_at_call_rate", "call_echo_cancellation", "call_voice_filter",
        "car_bluetooth_audio", "center_map_auto_hide", "center_map_follows_dashboard", "center_map_overlay",
        "disable_media_key_audio_focus", "direct_video_output", "fps_counter", "hevc_enabled",
        "hide_bottom_bar", "hide_top_bar", "launcher_bubble", "location_reporting_enabled",
        "low_latency_decoder", "main_buffered_audio", "main_display_disable_safe_area", "native_wired_data_path",
        "navigation_prompt_audio_focus", "navigation_usage_route_migrated", "right_hand_drive",
        "safe_area_draw_outside", "speech_without_8_16_khz", "temporary_system_bars",
        "wifi_direct_scan_pause", "wireless_enabled", "usb_auto_takeover", "auto_connect",
        "connect_on_phone_bluetooth", "auto_enable", "config_write", "ecarx", "wheel_siri_enabled",
        "hy_artwork_broadcast", "cluster_arrival_strip", "dim_navigation_enabled", "dim_media_enabled",
        "dim_mirror_main_screen", "cluster_speedometer_enabled", "cluster_speedometer_album_color",
    )
    private val integerKeys = setOf(
        "ambient_delay_seconds", "ambient_lux_threshold", "black_corner_radius_dp", "cluster_map_scale_percent",
        "cluster_marker_horizontal_step", "cluster_marker_vertical_step", "cluster_marker_x_percent",
        "cluster_marker_y_percent", "cluster_small_window_card_opacity_percent", "cluster_small_window_card_size",
        "cluster_small_window_card_theme", "cluster_small_window_card_x", "cluster_small_window_card_y",
        "cluster_small_window_marker_x", "cluster_small_window_marker_x_percent", "cluster_small_window_marker_y",
        "cluster_small_window_marker_y_percent", "cluster_small_window_mode", "cluster_turn_card_opacity_percent",
        "cluster_turn_card_overlay_size_percent", "cluster_turn_card_overlay_x_percent", "cluster_turn_card_overlay_y_percent",
        "cluster_turn_card_theme", "display_fps", "display_scale_percent", "display_scale_tenths", "launcher_bubble_size",
        "manual_hotspot_channel", "media_audio_channel", "media_buffer_ms", "navigation_audio_attenuation_db",
        "navigation_audio_channel", "navigation_stream_type", "settings_gesture_fingers", "ui_scale_percent",
        "wifi_p2p_preferred_channel", "wired_media_buffer_ms", "voice_key_press", "hy_siri_key",
        "carplay_night_start_minute", "carplay_night_end_minute", "cluster_speedometer_x", "cluster_speedometer_y",
        "cluster_speedometer_size", "cluster_speedometer_opacity",
    ) + CarPlayPicture.keys
    private val textKeys = setOf(
        "app_appearance", "cluster_content", "cluster_turn_card_overlay_position", "cluster_turn_card_overlay_size",
        "manual_hotspot_band", "manual_hotspot_security", "wireless_hotspot_mode", "carplay_night_mode",
        "default_connection_mode", "oem_label", "home_vehicle_metrics",
    )
    private val allowedKeys = booleanKeys + integerKeys + textKeys + EcarxOutputSettings.CLUSTER_MAP_MODE
    private val legacyGroups = setOf("diplay_airplay", "diplay", "carplay_picture", "diplay_car_hotspot",
        "diplay_media_session", "diplay_ecarx_outputs_v2")
    private val legacyMapKeys = setOf("cluster_map_enabled", "dim_auto_show_map_on_guidance", "dim_cruise_map")

    fun export(context: Context, appVersion: String): ByteArray {
        val settings = JSONObject()
        val prefs = context.getSharedPreferences(PreferenceFiles.SETTINGS, Context.MODE_PRIVATE)
        for ((key, value) in prefs.all) {
            if (key in allowedKeys) settings.put(key, value)
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("app", appVersion)
            .put("exportedAt", System.currentTimeMillis())
            .put("settings", JSONObject().put(PreferenceFiles.SETTINGS, settings))
            .toString(2).toByteArray(Charsets.UTF_8)
    }

    fun import(context: Context, document: ByteArray): SettingsImportOutcome {
        val root = runCatching { JSONObject(document.toString(Charsets.UTF_8)) }.getOrNull()
            ?: return SettingsImportOutcome(0, 0, invalid = true)
        val legacy = root.optString("format") == LEGACY_FORMAT
        val files = root.optJSONObject("settings")
        if ((!legacy && root.optString("format") != FORMAT) || root.opt("version") != VERSION || files == null) {
            return SettingsImportOutcome(0, 0, invalid = true)
        }

        val editor = context.getSharedPreferences(PreferenceFiles.SETTINGS, Context.MODE_PRIVATE).edit()
        val oldMap = mutableMapOf<String, Boolean>()
        var bootEnabled: Boolean? = null
        var applied = 0
        var skipped = 0
        for (name in files.keys()) {
            val file = files.optJSONObject(name)
            if (file == null || if (legacy) name !in legacyGroups else name != PreferenceFiles.SETTINGS) {
                skipped += file?.length() ?: 1
                continue
            }
            for (key in file.keys()) {
                val value = file.opt(key)
                when {
                    legacy && key in legacyMapKeys && value is Boolean -> oldMap[key] = value
                    key in booleanKeys && value is Boolean -> {
                        editor.putBoolean(key, value)
                        if (key == "auto_start_on_boot") bootEnabled = value
                    }
                    key in integerKeys && value is Number && value.toDouble() == value.toInt().toDouble() ->
                        editor.putInt(key, value.toInt())
                    key in textKeys && value is String -> editor.putString(key, value)
                    !legacy && key == EcarxOutputSettings.CLUSTER_MAP_MODE && value is String && MapMode.entries.any { it.name == value } ->
                        editor.putString(key, value)
                    else -> {
                        skipped++
                        continue
                    }
                }
                applied++
            }
        }
        if (oldMap.isNotEmpty()) {
            val mode = when {
                oldMap["dim_cruise_map"] == true -> MapMode.ALWAYS
                oldMap["dim_auto_show_map_on_guidance"] ?: (oldMap["cluster_map_enabled"] == true) -> MapMode.GUIDANCE
                else -> MapMode.OFF
            }
            editor.putString(EcarxOutputSettings.CLUSTER_MAP_MODE, mode.name)
        }
        editor.apply()
        bootEnabled?.let { BootStartupPreferences.saveAutoStartOnBoot(context, it) }
        return SettingsImportOutcome(applied, skipped, invalid = false)
    }
}
