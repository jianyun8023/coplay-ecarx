package run.jianyun.coplay.feature

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date
import java.util.Locale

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

    @Test fun reportFileNameHasExpectedShape() {
        val name = CoPlayFormatters.reportFileName(Date(0L), Locale.US)
        assertTrue("got $name", Regex("""CoPlay-\d{8}-\d{6}-\d{3}\.txt""").matches(name))
    }
}
