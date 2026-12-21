// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.annotation.SuppressLint
import java.io.File
import java.io.IOException

@SuppressLint("UsableSpace")
internal class LaneMaterialStore(
    private val root: File,
    private val limit: Long = MAX_BYTES,
    private val reserve: Long = 1024L * 1024 * 1024,
    private val available: () -> Long = { root.usableSpace },
) {
    class LowSpace : IOException("Insufficient space for lane samples")

    class Event(val trip: String, val directory: File, val files: List<File>) {
        val name: String = directory.name
        val bytes = files.sumOf { it.length() }
        val manual = name.endsWith("-manual")
    }

    private val pending = File(root, ".writing")

    @Synchronized
    fun snapshot(): List<Event> {
        if (pending.exists() && !pending.deleteRecursively()) throw IOException("Unfinished lane sample")
        if (!root.exists()) return emptyList()
        val trips = root.listFiles() ?: throw IOException("Cannot read lane samples")
        return trips.filter(File::isDirectory).flatMap { trip ->
            val events = trip.listFiles() ?: throw IOException("Cannot read lane trip")
            events.filter(File::isDirectory).map { dir ->
                val files = dir.listFiles() ?: throw IOException("Cannot read lane event")
                Event(trip.name, dir, files.sortedBy(File::getName))
            }
        }.sortedBy { it.name }
    }

    @Synchronized
    fun save(trip: String, event: String, parts: Sequence<Pair<String, ByteArray>>): Int {
        val existing = snapshot().sortedBy { it.manual }
        var total = 0L
        var retained = existing.sumOf { it.bytes }
        var removed = 0
        if (!pending.mkdirs()) throw IOException("Cannot create lane samples")
        try {
            for ((name, bytes) in parts) {
                total += bytes.size
                if (total > limit || available() < reserve + bytes.size) throw LowSpace()
                if (retained + total > limit) {
                    while (retained > minOf(limit * 7 / 8, limit - total) && removed < existing.size) {
                        val oldest = existing[removed++]
                        remove(oldest)
                        retained -= oldest.bytes
                    }
                }
                File(pending, name).writeBytes(bytes)
            }
            val tripDirectory = File(root, trip)
            tripDirectory.mkdirs()
            if (!pending.renameTo(File(tripDirectory, event))) throw IOException("Cannot finish lane event")
        } finally {
            if (pending.exists()) pending.deleteRecursively()
        }
        return removed
    }

    @Synchronized
    fun clear(events: List<Event>): Long {
        for (event in events) remove(event)
        return events.sumOf { it.bytes }
    }

    private fun remove(event: Event) {
        val dir = event.directory
        if (dir.exists() && !dir.deleteRecursively()) throw IOException("Cannot remove lane event")
        dir.parentFile?.delete()
    }

    companion object {
        const val MAX_BYTES = 256L * 1024 * 1024
    }
}
