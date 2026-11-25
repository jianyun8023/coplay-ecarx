package run.jianyun.coplay

import run.jianyun.coplay.HevcSupport.Decoder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcSupportTest {
    private val software = Decoder("OMX.google.hevc.decoder", hardware = false)
    private val hardware = Decoder("OMX.qcom.video.decoder.hevc", hardware = true)

    @Test fun onlyASoftwareDecoderFallsBackToH264() {
        assertFalse(HevcSupport.usable(requested = true, decoders = listOf(software)))
    }

    @Test fun aHardwareDecoderKeepsHevc() {
        assertTrue(HevcSupport.usable(requested = true, decoders = listOf(hardware, software)))
    }

    @Test fun theSettingOffNeverAsksForHevc() {
        assertFalse(HevcSupport.usable(requested = false, decoders = listOf(hardware)))
    }
}
