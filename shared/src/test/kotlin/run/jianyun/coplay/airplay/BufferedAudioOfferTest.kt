package run.jianyun.coplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferedAudioOfferTest {
    private val config = AirPlayConfig(
        deviceName = "test",
        deviceId = "02:00:00:00:00:02",
        btMac = "02:00:00:00:00:02",
        sourceVersion = "366.0",
        main = AirPlayDisplayConfig(widthPixels = 1280, heightPixels = 720),
    )

    @Test
    fun theOfferIsMadeOnlyWhenEnabled() {
        val off = AirPlayInfoPlist.build(config)
        assertFalse(off.containsKey("mainBufferedInfo"))
        assertFalse((off["audioFormats"] as List<*>).any { (it as Map<*, *>)["type"] == 103 })
        assertFalse(MAIN_BUFFERED_FEATURE in setupEnabledFeatures(config, listOf("mainBuffered", "iAPChannel")))

        val on = config.copy(mainBufferedAudio = true)
        val info = AirPlayInfoPlist.build(on)
        assertEquals(emptyMap<String, Any?>(), info["mainBufferedInfo"])
        val entry = (info["audioFormats"] as List<*>).single { (it as Map<*, *>)["type"] == 103 } as Map<*, *>
        assertEquals("media", entry["audioType"])
        assertEquals(0x800000, entry["audioOutputFormats"])
        assertTrue(MAIN_BUFFERED_FEATURE in setupEnabledFeatures(on, listOf("mainBuffered", "iAPChannel")))
        assertFalse(MAIN_BUFFERED_FEATURE in setupEnabledFeatures(on, listOf("iAPChannel")))
    }

    @Test
    fun disablingAudioOutputAlsoDisablesBufferedSetupNegotiation() {
        val muted = config.copy(mainBufferedAudio = true, disableAudioOutput = true)
        assertFalse(AirPlayInfoPlist.build(muted).containsKey("mainBufferedInfo"))
        assertFalse(MAIN_BUFFERED_FEATURE in setupEnabledFeatures(muted, listOf(MAIN_BUFFERED_FEATURE)))
    }
}
