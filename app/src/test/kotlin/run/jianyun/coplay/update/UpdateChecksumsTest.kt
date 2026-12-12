package run.jianyun.coplay.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateChecksumsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val empty = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    @Test
    fun parsesOnlyCompleteChecksumEntries() {
        val lines = "$abc  CoPlay.apk\n\nnot-a-checksum-line\nshort  name.txt\n$empty  SHA256SUMS.txt\n"
        assertEquals(mapOf("CoPlay.apk" to abc, "SHA256SUMS.txt" to empty), UpdateChecksums.parse(lines))
    }

    @Test
    fun hashesFileContentsStreamed() {
        val file = temporaryFolder.newFile("payload.bin")
        file.writeBytes("abc".toByteArray())
        assertEquals(abc, UpdateChecksums.sha256Hex(file))
    }

    @Test
    fun requiresTheNamedEntryAndMatchesDigestIgnoringCase() {
        val checksums = mapOf("CoPlay.apk" to abc.uppercase())
        assertTrue(UpdateChecksums.matches(checksums, "CoPlay.apk", abc))
        assertFalse("different file", UpdateChecksums.matches(checksums, "other.apk", abc))
        assertFalse("different digest", UpdateChecksums.matches(checksums, "CoPlay.apk", empty))
    }
}
