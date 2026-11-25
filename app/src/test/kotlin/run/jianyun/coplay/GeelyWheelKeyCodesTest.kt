package run.jianyun.coplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeelyWheelKeyCodesTest {

    @Test fun androidMediaOnlySubscribesToVoiceWithEitherAudioRoute() {
        for (bluetooth in listOf(false, true)) {
            assertEquals(listOf(GeelyWheelKeyCodes.KEY_VOICE_ASSIST),
                GeelyWheelKeyCodes.registeredCodes(bluetooth, ecarxMedia = false).toList())
        }
    }

    @Test fun bluetoothAudioLeavesMediaKeysToTheHeadUnit() {
        assertEquals(
            listOf(GeelyWheelKeyCodes.KEY_VOICE_ASSIST),
            GeelyWheelKeyCodes.registeredCodes(bluetoothAudio = true, ecarxMedia = true).toList(),
        )
    }

    @Test fun withoutBluetoothAudioAllWheelKeysAreWired() {
        assertEquals(
            listOf(
                GeelyWheelKeyCodes.KEY_PLAY_PAUSE,
                GeelyWheelKeyCodes.KEY_NEXT,
                GeelyWheelKeyCodes.KEY_PREVIOUS,
                GeelyWheelKeyCodes.KEY_VOICE_ASSIST,
            ),
            GeelyWheelKeyCodes.registeredCodes(bluetoothAudio = false, ecarxMedia = true).toList(),
        )
    }
    @Test fun theSiriKeyIsAlwaysWired() {
        listOf(true, false).forEach { bluetooth ->
            assertTrue(
                "voice key must be registered when bluetoothAudio=$bluetooth",
                GeelyWheelKeyCodes.KEY_VOICE_ASSIST in
                    GeelyWheelKeyCodes.registeredCodes(bluetooth, ecarxMedia = true).toList(),
            )
        }
    }

    @Test fun mediaKeysAreOnlyWiredWithoutBluetoothAudio() {
        val mediaKeys = listOf(
            GeelyWheelKeyCodes.KEY_PLAY_PAUSE,
            GeelyWheelKeyCodes.KEY_NEXT,
            GeelyWheelKeyCodes.KEY_PREVIOUS,
        )
        mediaKeys.forEach { key ->
            assertFalse(
                "media key $key must not double-fire over the car's Bluetooth",
                key in GeelyWheelKeyCodes.registeredCodes(bluetoothAudio = true, ecarxMedia = true).toList(),
            )
            assertTrue(
                "media key $key must reach CarPlay when the car's Bluetooth is not used",
                key in GeelyWheelKeyCodes.registeredCodes(bluetoothAudio = false, ecarxMedia = true).toList(),
            )
        }
    }
}
