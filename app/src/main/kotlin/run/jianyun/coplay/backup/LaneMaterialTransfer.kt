// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.backup

import run.jianyun.coplay.LaneMaterialStore
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class LaneMaterialTransfer(
    private val store: LaneMaterialStore,
    val events: List<LaneMaterialStore.Event>,
    private val onCleared: (Long) -> Unit = {},
) {
    enum class State { READY, SENDING, FAILED, SENT, CLEARED }

    @Volatile var state = State.READY
        private set
    @Volatile var lastProgressNanos = System.nanoTime()
        private set

    @Synchronized
    fun begin(): Boolean {
        if (events.isEmpty() || state == State.SENDING || state == State.CLEARED) return false
        state = State.SENDING
        return true
    }

    fun send(output: OutputStream) {
        val filename = "CoPlay-lanes-${events.first().name.substringBefore('_')}.zip"
        var completed = false
        try {
            output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\n" +
                "Content-Disposition: attachment; filename=\"$filename\"\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
            ZipOutputStream(output.buffered(64 * 1024)).use { zip ->
                zip.setLevel(0)
                for (event in events) for (file in event.files) {
                    zip.putNextEntry(ZipEntry("${event.trip}/${event.name}/${file.name}").apply { time = file.lastModified() })
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    lastProgressNanos = System.nanoTime()
                }
            }
            completed = true
        } finally {
            state = if (completed) State.SENT else State.FAILED
        }
    }

    @Synchronized
    fun confirmSaved(): Boolean {
        if (state != State.SENT) return false
        val removed = store.clear(events)
        state = State.CLEARED
        onCleared(removed)
        return true
    }
}
