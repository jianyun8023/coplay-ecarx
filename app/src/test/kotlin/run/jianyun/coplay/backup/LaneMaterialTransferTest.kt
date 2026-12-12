// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.backup

import run.jianyun.coplay.LaneMaterialStore
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LaneMaterialTransferTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun qrOnlyServesSelectedEventsAndOnlyClearsAfterDownloadAndExplicitPost() {
        val store = LaneMaterialStore(folder.root, reserve = 0)
        val image = ByteArray(3 * 1024 * 1024) { it.toByte() }
        store.save("v15-trip", "20261212_manual", sequenceOf("0.png" to image, "event.txt" to "sample".toByteArray()))
        var released = 0L
        val transfer = LaneMaterialTransfer(store, store.snapshot()) { released = it }
        store.save("v16-trip", "20261213_loss", sequenceOf("0.png" to byteArrayOf(7)))
        val server = SettingsBackupServer("samples".toByteArray(), laneTransfer = transfer)
        val url = server.start()!!.url("127.0.0.1")
        fun connect(path: String, body: String? = null): HttpURLConnection =
            (URL(url + path).openConnection() as HttpURLConnection).apply {
                readTimeout = 5000
                if (body != null) {
                    doOutput = true
                    outputStream.use { it.write(body.toByteArray()) }
                }
            }
        fun code(path: String, body: String? = null): Int {
            val request = connect(path, body)
            return request.responseCode.also { request.disconnect() }
        }
        try {
            assertEquals(200, code(""))
            assertEquals(404, code("../invalid/download"))
            assertEquals(404, code("report"))
            assertEquals(404, code("export"))
            assertEquals(404, code("import", "data"))
            assertEquals(404, code("clear"))
            assertEquals(409, code("clear", "saved"))
            val download = connect("download")
            assertEquals("application/zip", download.contentType)
            assertTrue(download.getHeaderField("Content-Disposition").contains("attachment"))
            ZipInputStream(download.inputStream).use {
                assertEquals("v15-trip/20261212_manual/0.png", it.nextEntry.name)
                assertArrayEquals(image, it.readBytes())
                assertEquals("v15-trip/20261212_manual/event.txt", it.nextEntry.name)
                assertEquals("sample", it.readBytes().decodeToString())
                assertNull(it.nextEntry)
            }
            assertEquals("SENT", connect("status").inputStream.use { it.readBytes().decodeToString() })
            assertEquals(404, code("clear", "other"))
            assertEquals(404, code("../invalid/clear", "saved"))
            assertEquals(2, store.snapshot().size)
            assertEquals(200, code("clear", "saved"))
            assertEquals(image.size + 6L, released)
            assertEquals("v16-trip", store.snapshot().single().trip)
            assertEquals(409, code("clear", "saved"))
            assertEquals(404, code("download"))
        } finally {
            server.stop()
        }
    }

    @Test fun failedTransferKeepsFilesAndAllowsRetry() {
        val store = LaneMaterialStore(folder.root, reserve = 0)
        store.save("v15", "20261212_loss", sequenceOf("0.png" to ByteArray(1024)))
        val transfer = LaneMaterialTransfer(store, store.snapshot())
        assertTrue(transfer.begin())
        assertFalse(transfer.confirmSaved())
        assertFalse(transfer.begin())
        assertThrows(IOException::class.java) {
            transfer.send(object : OutputStream() {
                override fun write(b: Int) = throw IOException("connection lost")
            })
        }
        assertEquals(LaneMaterialTransfer.State.FAILED, transfer.state)
        assertFalse(transfer.confirmSaved())
        assertTrue(transfer.begin())
        transfer.send(ByteArrayOutputStream())
        assertEquals(1, store.snapshot().size)
        assertTrue(transfer.confirmSaved())
        assertTrue(store.snapshot().isEmpty())
    }
}
