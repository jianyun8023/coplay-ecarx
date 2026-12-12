package run.jianyun.coplay.backup

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import run.jianyun.coplay.AirPlayPersistence
import run.jianyun.coplay.BootReceiver
import run.jianyun.coplay.BootStartupPreferences
import run.jianyun.coplay.DefaultConnectionMode
import run.jianyun.coplay.CoPlayPreferences
import run.jianyun.coplay.CarPlayDock
import run.jianyun.coplay.MediaSessionSettings
import run.jianyun.coplay.MusicPauseSettings
import run.jianyun.coplay.MusicPauseTrigger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SettingsBackupCodecTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Test
    fun exportIncludesPortableSettingsAndOmitsPrivateAndUnknownValues() {
        AirPlayPersistence.saveNavigationPromptAudioFocus(context, true)
        prefs("coplay_settings").edit()
            .putInt("display_fps", 60)
            .putInt("black_corner_radius_dp", 24)
            .putBoolean("native_wired_data_path", false)
            .putString("identity_private", "secret")
            .putString("manual_hotspot_passphrase", "wifi-pass")
            .putStringSet("pairing_ids", setOf("pair-1"))
            .putString("pairing.0F7A", "a1b2")
            .putString("manual_hotspot_ssid", "car-ap")
            .putString("mfi_target", "REMOTE")
            .putString("cluster_map_mode", "ALWAYS")
            .putBoolean("auto_enable", true)
            .putInt("brightness", 80)
            .putString("stray", "x")
            .putString("app_open_action", "wireless")
            .putString("page", "settings")
            .putString("phone_name", "iphone-of-owner")
            .apply()
        val document = JSONObject(String(SettingsBackupCodec.export(context, "0.2.17")))
        assertEquals(SettingsBackupCodec.FORMAT, document.getString("format"))
        assertEquals(SettingsBackupCodec.VERSION, document.getInt("version"))
        val airplay = document.getJSONObject("settings").getJSONObject("coplay_settings")
        assertEquals(60, airplay.getInt("display_fps"))
        assertEquals(24, airplay.getInt("black_corner_radius_dp"))
        assertEquals("ALWAYS", airplay.getString("cluster_map_mode"))
        assertTrue(airplay.getBoolean("navigation_prompt_audio_focus"))
        assertTrue(airplay.getBoolean("auto_enable"))
        assertEquals("wireless", airplay.getString("app_open_action"))
        assertEquals(80, airplay.getInt("brightness"))
        for (key in listOf("native_wired_data_path", "manual_hotspot_ssid", "pairing.0F7A", "mfi_target",
            "identity_private", "manual_hotspot_passphrase", "pairing_ids", "page", "phone_name", "stray")) {
            assertFalse(key, airplay.has(key))
        }
        assertEquals(setOf("coplay_settings"), document.getJSONObject("settings").keys().asSequence().toSet())
    }

    @Test
    fun importAppliesKnownKeysAndSkipsUnknownOrForbidden() {
        val document = """
            {"format": "coplay-settings", "version": 1, "settings": {
              "coplay_settings": {"display_fps": 48, "brand_new_key": 7, "native_wired_data_path": false, "manual_hotspot_passphrase": "x",
                "pairing.attacker": "00ff", "app_open_action": "wireless", "page": "about", "brightness": 66}
            }}
        """.trimIndent()
        val outcome = SettingsBackupCodec.import(context, document.toByteArray())
        assertEquals(false, outcome.invalid)
        assertEquals(3, outcome.applied)
        assertEquals(5, outcome.skipped)
        assertEquals(48, prefs("coplay_settings").getInt("display_fps", 0))
        assertFalse(prefs("coplay_settings").contains("manual_hotspot_passphrase"))
        assertFalse(prefs("coplay_settings").contains("pairing.attacker"))
        assertFalse(prefs("coplay_settings").contains("brand_new_key"))
        assertFalse(prefs("coplay_settings").contains("native_wired_data_path"))
        assertEquals(DefaultConnectionMode.WIRELESS, CoPlayPreferences.defaultConnectionMode(context))
        assertFalse(prefs("coplay_settings").contains("page"))
        assertEquals(66, prefs("coplay_settings").getInt("brightness", 0))
    }

    @Test
    fun aFreshUnitGetsBackTheResolutionAndTheNewerSettings() {
        AirPlayPersistence.saveDisplayScalePercent(context, 85)
        AirPlayPersistence.saveAmbientDelaySeconds(context, 10)
        AirPlayPersistence.saveNavigationAudioAttenuationDb(context, -8)
        AirPlayPersistence.saveCallSpeakerphone(context, true)
        AirPlayPersistence.saveCallAtCallRate(context, true)
        AirPlayPersistence.saveNavigationPromptAudioFocus(context, true)
        AirPlayPersistence.saveLauncherBubble(context, true)
        AirPlayPersistence.saveLauncherBubbleSize(context, 16)
        val document = SettingsBackupCodec.export(context, "0.2.21")
        prefs("coplay_settings").edit().clear().commit()

        assertFalse(SettingsBackupCodec.import(context, document).invalid)

        assertEquals(85, AirPlayPersistence.loadDisplayScalePercent(context))
        assertEquals(10, AirPlayPersistence.loadAmbientDelaySeconds(context))
        assertEquals(-8, AirPlayPersistence.loadNavigationAudioAttenuationDb(context))
        assertFalse(AirPlayPersistence.loadCallSpeakerphone(context))
        assertTrue(AirPlayPersistence.loadCallAtCallRate(context))
        assertTrue(AirPlayPersistence.loadNavigationPromptAudioFocus(context))
        assertTrue(AirPlayPersistence.loadLauncherBubble(context))
        assertEquals(16, AirPlayPersistence.loadLauncherBubbleSize(context))
    }

    @Test
    fun importedPictureAndHotspotSettingsIgnoreOtherGroups() {
        val document = """
            {"format": "coplay-settings", "version": 1, "settings": {
              "coplay_settings": {"brightness": 10, "contrast": 120, "saturation": 90, "warmth": -5,
                "auto_enable": true, "config_write": true, "planted_key": true},
              "coplay_identity": {"display_fps": 12}
            }}
        """.trimIndent()
        val outcome = SettingsBackupCodec.import(context, document.toByteArray())
        assertEquals(6, outcome.applied)
        assertEquals(2, outcome.skipped)
        assertEquals(10, prefs("coplay_settings").getInt("brightness", 0))
        assertEquals(120, prefs("coplay_settings").getInt("contrast", 0))
        assertEquals(90, prefs("coplay_settings").getInt("saturation", 0))
        assertEquals(-5, prefs("coplay_settings").getInt("warmth", 0))
        assertTrue(prefs("coplay_settings").getBoolean("auto_enable", false))
        assertTrue(prefs("coplay_settings").getBoolean("config_write", false))
        assertFalse(prefs("coplay_settings").contains("planted_key"))
        assertFalse(prefs("coplay_settings").contains("display_fps"))
        assertTrue(prefs("coplay_identity").all.isEmpty())
    }

    @Test
    fun wrongTypesAreSkippedBeforeTheyReachPictureAndHotspotSettings() {
        val settings = prefs("coplay_settings")
        for (value in listOf("\"x\"", "1.5", "99999999999", "true", "1")) {
            val fields = when (value) {
                "true" -> setOf("brightness")
                "1" -> setOf("auto_enable", "config_write")
                else -> setOf("brightness", "auto_enable", "config_write")
            }
            val body = fields.joinToString { "\"$it\":$value" }
            val document = """{"format":"coplay-settings","version":1,"settings":{"coplay_settings":{$body}}}"""
            val outcome = SettingsBackupCodec.import(context, document.toByteArray())
            assertEquals(body, SettingsImportOutcome(0, fields.size, false), outcome)
            for (key in fields) assertFalse(body, settings.contains(key))
        }
    }

    @Test
    fun malformedForeignAndUnsupportedBackupsLeaveBothStoresUntouched() {
        val boot = context.createDeviceProtectedStorageContext().getSharedPreferences("coplay_boot", Context.MODE_PRIVATE)
        val settings = prefs("coplay_settings")
        settings.edit().putInt("display_fps", 60).commit()
        boot.edit().putBoolean("auto_start_on_boot", true).commit()
        val values = """{"coplay_settings":{"display_fps":30,"auto_start_on_boot":false}}"""
        val invalid = listOf(
            "not json", "{}",
            """{"format":"other","version":1,"settings":$values}""",
            """{"format":"coplay-settings","settings":$values}""",
            """{"format":"coplay-settings","version":1}""",
        ) + listOf(-1, 0, 99).map { """{"format":"coplay-settings","version":$it,"settings":$values}""" }

        for (document in invalid) {
            val outcome = SettingsBackupCodec.import(context, document.toByteArray())
            assertEquals(document, SettingsImportOutcome(0, 0, invalid = true), outcome)
            assertEquals(document, 60, settings.getInt("display_fps", 0))
            assertTrue(document, boot.getBoolean("auto_start_on_boot", false))
        }
    }

    @Test
    fun importMatchesTypesAgainstStoredValues() {
        prefs("coplay_settings").edit().putInt("display_fps", 60).putBoolean("hevc_enabled", false).apply()
        val document = """
            {"format": "coplay-settings", "version": 1, "settings": {
              "coplay_settings": {"display_fps": "48", "hevc_enabled": true, "display_scale_percent": 85}
            }}
        """.trimIndent()
        val outcome = SettingsBackupCodec.import(context, document.toByteArray())
        assertEquals(2, outcome.applied)
        assertEquals(1, outcome.skipped)
        assertEquals(60, prefs("coplay_settings").getInt("display_fps", 0))
        assertEquals(true, prefs("coplay_settings").getBoolean("hevc_enabled", true))
        assertEquals(85, prefs("coplay_settings").getInt("display_scale_percent", 0))
    }

    @Test
    fun importRejectsOutOfRangeOrFractionalNumbers() {
        prefs("coplay_settings").edit()
            .putInt("display_scale_percent", 85)
            .putInt("display_width_physical_mm", 100)
            .putInt("display_fps", 60)
            .apply()
        val document = """
            {"format": "coplay-settings", "version": 1, "settings": {
              "coplay_settings": {"display_scale_percent": 1.5, "display_width_physical_mm": 1e300, "display_fps": 3000000000}
            }}
        """.trimIndent()
        val outcome = SettingsBackupCodec.import(context, document.toByteArray())
        assertEquals(0, outcome.applied)
        assertEquals(3, outcome.skipped)
        assertEquals(85, prefs("coplay_settings").getInt("display_scale_percent", 0))
        assertEquals(100, prefs("coplay_settings").getInt("display_width_physical_mm", 0))
        assertEquals(60, prefs("coplay_settings").getInt("display_fps", 0))
    }

    @Test
    fun exportImportRoundTripRestoresValues() {
        prefs("coplay_settings").edit()
            .putInt("display_fps", 60)
            .putBoolean("temporary_system_bars", true)
            .putBoolean("hevc_enabled", true)
            .putString("manual_hotspot_ssid", "car-ap")
            .putBoolean("auto_enable", true)
            .apply()
        val document = SettingsBackupCodec.export(context, "0.2.17")
        prefs("coplay_settings").edit()
            .putInt("display_fps", 30)
            .putBoolean("temporary_system_bars", false)
            .putBoolean("hevc_enabled", false)
            .putString("manual_hotspot_ssid", "changed")
            .putBoolean("auto_enable", false)
            .apply()
        val outcome = SettingsBackupCodec.import(context, document)
        assertEquals(false, outcome.invalid)
        val airplay = prefs("coplay_settings")
        assertEquals(60, airplay.getInt("display_fps", 0))
        assertTrue(airplay.getBoolean("temporary_system_bars", false))
        assertEquals(true, airplay.getBoolean("hevc_enabled", false))
        assertEquals("changed", airplay.getString("manual_hotspot_ssid", ""))
        assertEquals(true, prefs("coplay_settings").getBoolean("auto_enable", false))
        assertFalse(airplay.contains("identity_private"))
    }

    @Test
    fun portableDisplayAndAudioChoicesRoundTripOnAFreshInstall() {
        AirPlayPersistence.saveWidthPhysicalMm(context, 240)
        CarPlayDock.save(context, CarPlayDock.BOTTOM)
        AirPlayPersistence.saveNavigationFollowsIphone(context, true)
        MusicPauseTrigger.entries.forEach { MusicPauseSettings.setEnabled(context, it, true) }

        val backup = SettingsBackupCodec.export(context, "1")
        prefs("coplay_settings").edit().clear().apply()
        assertEquals(SettingsImportOutcome(5, 0, false), SettingsBackupCodec.import(context, backup))
        assertEquals(240, AirPlayPersistence.loadWidthPhysicalMm(context))
        assertEquals(CarPlayDock.BOTTOM, CarPlayDock.load(context))
        assertTrue(AirPlayPersistence.loadNavigationFollowsIphone(context))
        MusicPauseTrigger.entries.forEach { assertTrue(MusicPauseSettings.enabled(context, it)) }
    }

    @Test
    fun onlyCurrentMapAndStartupChoicesTravel() {
        val prefs = prefs("coplay_settings")
        prefs.edit().putBoolean("center_map_follows_dashboard", false).putBoolean("auto_connect", true).apply()
        AirPlayPersistence.saveCenterMapOverlay(context, true)
        CoPlayPreferences.saveDefaultConnectionMode(context, DefaultConnectionMode.USB)
        val backup = SettingsBackupCodec.export(context, "1")
        val settings = JSONObject(String(backup)).getJSONObject("settings").getJSONObject("coplay_settings")
        assertEquals(setOf("center_map_overlay", "app_open_action"), settings.keys().asSequence().toSet())
        prefs.edit().clear().apply()
        assertEquals(SettingsImportOutcome(2, 0, false), SettingsBackupCodec.import(context, backup))
        assertTrue(AirPlayPersistence.loadCenterMapOverlay(context))
        assertEquals(DefaultConnectionMode.USB, CoPlayPreferences.defaultConnectionMode(context))
    }

    @Test
    fun hyArtworkBroadcastSwitchRoundTrips() {
        for (enabled in listOf(true, false)) {
            MediaSessionSettings.setHyArtworkBroadcast(context, enabled)
            val backup = SettingsBackupCodec.export(context, "1.0.0")
            MediaSessionSettings.setHyArtworkBroadcast(context, !enabled)
            SettingsBackupCodec.import(context, backup)
            assertEquals(enabled, MediaSessionSettings.hyArtworkBroadcast(context))
        }
    }

    @Test
    fun mapModeIsImportedAndBootIsMirrored() {
        val document = """
            {"format":"coplay-settings","version":1,"settings":{
                "coplay_settings":{"cluster_map_mode":"ALWAYS","auto_start_on_boot":false,"identity_private":"secret"}
            }}
        """.trimIndent().toByteArray()
        val result = SettingsBackupCodec.import(context, document)
        assertFalse(result.invalid)
        assertEquals(2, result.applied)
        assertEquals(1, result.skipped)
        assertEquals("ALWAYS", prefs("coplay_settings").getString("cluster_map_mode", null))
        assertFalse(prefs("coplay_identity").contains("identity_private"))
        val boot = context.createDeviceProtectedStorageContext().getSharedPreferences("coplay_boot", Context.MODE_PRIVATE)
        assertEquals(mapOf("auto_start_on_boot" to false), boot.all)
    }

    @Test fun importingAutomaticStartupRepairsTheReceiverAndKeepsItWhenTurnedOff() {
        val receiver = ComponentName(context, BootReceiver::class.java)
        context.packageManager.setComponentEnabledSetting(receiver,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        for (enabled in listOf(true, false)) {
            val document = """
                {"format":"coplay-settings","version":1,"settings":{
                    "coplay_settings":{"auto_start_on_boot":$enabled}
                }}
            """.trimIndent().toByteArray()
            assertEquals(SettingsImportOutcome(1, 0, false), SettingsBackupCodec.import(context, document))
            assertEquals(enabled, AirPlayPersistence.loadAutoStartOnBoot(context))
            assertEquals(enabled, BootStartupPreferences.loadAutoStartOnBoot(context))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                context.packageManager.getComponentEnabledSetting(receiver))
        }
    }

    @Test fun importingStartupReportsARejectedChangeAsSkippedAndStillImportsOtherSettings() {
        AirPlayPersistence.saveAutoStartOnBoot(context, false)
        val manager = mock(PackageManager::class.java)
        val receiver = ComponentName(context, BootReceiver::class.java)
        doThrow(SecurityException("ROM rejected state change")).`when`(manager).setComponentEnabledSetting(
            receiver, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
        )
        val restricted = object : ContextWrapper(context) {
            override fun getPackageManager() = manager
        }
        val document = """
            {"format":"coplay-settings","version":1,"settings":{
                "coplay_settings":{"auto_start_on_boot":true,"display_fps":30}
            }}
        """.trimIndent().toByteArray()
        assertEquals(SettingsImportOutcome(1, 1, false), SettingsBackupCodec.import(restricted, document))
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(context))
        assertFalse(BootStartupPreferences.loadAutoStartOnBoot(context))
        assertEquals(30, prefs("coplay_settings").getInt("display_fps", 0))
    }
}
