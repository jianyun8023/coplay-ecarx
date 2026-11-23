package run.jianyun.coplay.media

import org.junit.Assert.*
import org.junit.Test

class DecoderConfigurationPolicyContractTest {
    @Test fun api28SoftwareFallbackNeedsAnActualHardwareCreateFailure() {
        val policy = DecoderConfigurationPolicy(60, vendorRefused = false)
        val software = "OMX.google.avc.decoder"
        policy.begin(60, software, 28)
        assertNull(policy.next(software)?.codecName)
        policy.hardwareCreateFailed = true
        assertEquals(software, policy.next(software)?.codecName)
        assertEquals(1, policy.result(true))
        assertNull(policy.next(software))
        policy.begin(60, software, 28)
        assertFalse(policy.hardwareCreateFailed)
        while (true) {
            val attempt = policy.next(software) ?: break
            assertNull(attempt.codecName)
            assertEquals(0, policy.result(false))
        }
        policy.begin(60, software, 29)
        var last: DecoderAttempt? = null
        while (true) { val attempt = policy.next(software) ?: break; last = attempt }
        assertEquals(software, last?.codecName)
    }

    @Test fun privateParameterFailurePersistsWhileActualConfiguredFactsClearOnRelease() {
        val policy = DecoderConfigurationPolicy(60, vendorRefused = false)
        val qti = videoCodecNameFlags("OMX.qcom.video.decoder.avc")
        assertEquals(2, policy.formatFlags(true, true, 28, false, qti))
        policy.noteParameters(vendor = true)
        assertTrue(policy.declineVendor())
        assertFalse(policy.declineVendor())
        assertEquals(0, policy.formatFlags(true, true, 28, false, qti))
        policy.finish(60)
        assertTrue(policy.dropsRateAfterFailure(codecFailure = true))
        policy.firstFrame()
        assertFalse(policy.dropsRateAfterFailure(codecFailure = true))
        policy.finishedAttempt()
        assertTrue(policy.dropsRateAfterFailure(codecFailure = true))
        policy.released()
        assertEquals(0, policy.configuredRate)
        assertFalse(policy.configuredVendorLowLatency)
        assertTrue(policy.vendorLowLatencyRefused)
        assertEquals(60, policy.operatingRate)
        assertEquals(60, policy.dropRate())
        assertEquals(0, policy.operatingRate)
    }

    @Test fun hardwareProbeBacksOffAndResetsAfterItRecovers() {
        val policy = DecoderConfigurationPolicy(30, vendorRefused = false)
        for (expected in listOf(4_000L, 8_000L, 16_000L, 30_000L, 30_000L)) {
            policy.advanceProbeInterval()
            assertEquals(expected, policy.probeIntervalMillis)
        }
        assertFalse(policy.probesHardware(hardware = true, software = false, preferred = false, sameHardware = true))
        assertEquals(2_000L, policy.probeIntervalMillis)
    }
}
