// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LaneMaterialStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun metadataAndPendingImageCountAgainstTheSameBudget() {
        val store = LaneMaterialStore(folder.root, limit = 256, reserve = 0)
        for (index in 1..8) store.save("v15", "000$index-loss", sequenceOf("0.png" to ByteArray(32)))
        assertEquals(256L, store.snapshot().sumOf { it.bytes })
        val parts = sequence {
            yield("event.txt" to ByteArray(2))
            assertEquals(224L, File(folder.root, "v15").walk().filter { it.isFile }.sumOf { it.length() })
            assertEquals(2L, File(folder.root, ".writing/event.txt").length())
            yield("0.png" to ByteArray(31))
        }
        assertEquals(2, store.save("v16", "0009-loss", parts))
        val saved = store.snapshot()
        assertEquals("0003-loss", saved.first().name)
        assertEquals(225L, saved.sumOf { it.bytes })
    }

    @Test fun wholeEventsRotateAcrossBuildsAndRestartsWithManualSamplesLast() {
        assertEquals(256L * 1024 * 1024, LaneMaterialStore.MAX_BYTES)
        val store = LaneMaterialStore(folder.root, limit = 100, reserve = 0)
        store.save("v14", "0001-manual", sequenceOf("0.png" to ByteArray(10)))
        store.save("v14", "0002-loss", sequenceOf("0.png" to ByteArray(5), "event.txt" to ByteArray(5)))
        store.save("v15", "0003-loss", sequenceOf("0.png" to ByteArray(10)))
        store.save("v15", "0004-loss", sequenceOf("0.png" to ByteArray(70)))
        val restarted = LaneMaterialStore(folder.root, limit = 100, reserve = 0)
        assertEquals(2, restarted.save("v16", "0005-loss", sequenceOf("0.png" to ByteArray(1))))
        val events = restarted.snapshot()
        assertEquals(listOf("0001-manual", "0004-loss", "0005-loss"), events.map { it.name })
        assertEquals(81L, events.sumOf { it.bytes })
        assertEquals(3, restarted.save("v16", "0006-manual", sequenceOf("0.png" to ByteArray(99))))
        assertEquals("0006-manual", restarted.snapshot().single().name)
    }

    @Test fun lowSpaceAndInterruptedWritesLeaveNoPartialEvent() {
        var space = 120L
        val store = LaneMaterialStore(folder.root, limit = 40, reserve = 100) { space }
        store.save("v15", "0001-manual", sequenceOf("0.png" to ByteArray(12)))
        val interrupted = sequence {
            yield("event.txt" to ByteArray(2))
            space = 102
            yield("0.png" to ByteArray(3))
        }
        assertThrows(LaneMaterialStore.LowSpace::class.java) { store.save("v15", "0002-loss", interrupted) }
        assertFalse(File(folder.root, ".writing").exists())
        assertEquals("0001-manual", store.snapshot().single().name)
        val stale = File(folder.root, ".writing").apply { mkdirs() }
        File(stale, "0.png").writeBytes(ByteArray(4))
        assertEquals(12L, store.snapshot().single().bytes)
        assertFalse(stale.exists())
        space = 500
        assertThrows(IOException::class.java) { store.save("v15", "0003-loss", sequenceOf("0.png" to ByteArray(41))) }
        assertEquals("0001-manual", store.snapshot().single().name)
    }
}
