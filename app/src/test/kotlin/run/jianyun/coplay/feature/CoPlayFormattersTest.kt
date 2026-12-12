package run.jianyun.coplay.feature

import org.junit.Assert.assertEquals
import org.junit.Test
import run.jianyun.coplay.BuildConfig

class CoPlayFormattersTest {
    @Test fun gearLetterMapsCodes() {
        assertEquals("P", CoPlayFormatters.gearLetter(1))
        assertEquals("R", CoPlayFormatters.gearLetter(2))
        assertEquals("N", CoPlayFormatters.gearLetter(3))
        assertEquals("D", CoPlayFormatters.gearLetter(4))
        assertEquals("D", CoPlayFormatters.gearLetter(99))
    }

    @Test fun channelLabelIsDecimal() {
        assertEquals("7", CoPlayFormatters.channelLabel(7))
    }

    @Test fun reportFileNameUsesTheBuildNumberAndUtcTime() {
        assertEquals("CoPlay-v${BuildConfig.VERSION_CODE}-19700101T000000.005Z.txt", CoPlayFormatters.reportFileName(5L))
    }
}
