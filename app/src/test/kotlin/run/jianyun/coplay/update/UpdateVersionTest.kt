package run.jianyun.coplay.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateVersionTest {
    @Test
    fun tagIsTheVersionCode() {
        assertEquals(134L, UpdateVersion.parse("v134"))
        assertEquals(134L, UpdateVersion.parse("134"))
    }

    @Test
    fun onlyStrictlyHigherBuildsAreUpdates() {
        for ((tag, expected) in listOf("v134" to false, "v136" to false, "v137" to true)) {
            assertEquals(tag, expected, UpdateVersion.isNewer(tag, 136))
        }
    }

    @Test
    fun upstreamAndFreeFormTagsAreNeverAnUpdate() {
        assertNull(UpdateVersion.parse("v0.2.22"))
        assertNull(UpdateVersion.parse("v137-beta"))
        assertFalse(UpdateVersion.isNewer("v0.2.22", 1))
        assertFalse(UpdateVersion.isNewer("public-preview", 1))
    }
}
