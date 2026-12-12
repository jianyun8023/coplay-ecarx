package run.jianyun.coplay.update

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateClientTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var server: HttpServer
    private lateinit var root: String

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        root = "http://${server.address.hostString}:${server.address.port}"
        server.start()
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    @Test
    fun fetchTextReadsTheResponseFromTheSelectedNetwork() {
        val body = "[{\"tag_name\": \"v137\"}]"
        server.createContext("/selected-network") { exchange ->
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        val actual = UpdateClient.fetchText("$root/releases", "application/vnd.github+json", "CoPlay/test") { url ->
            assertEquals("/releases", url.path)
            java.net.URL("$root/selected-network").openConnection()
        }
        assertEquals(body, actual)
    }

    @Test
    fun fetchTextFailsOnHttpErrors() {
        server.createContext("/releases") { exchange ->
            exchange.sendResponseHeaders(403, -1)
            exchange.close()
        }
        val error = assertThrows(IOException::class.java) {
            UpdateClient.fetchText("$root/releases", null, "CoPlay/test")
        }
        assertTrue(error.message.orEmpty().contains("403"))
    }

    @Test
    fun downloadWritesTheFileAndReportsProgress() {
        val payload = ByteArray(200 * 1024) { (it % 251).toByte() }
        server.createContext("/apk") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        val destination = File(temporaryFolder.root, "update/CoPlay.apk")
        val reports = mutableListOf<Pair<Long, Long?>>()
        UpdateClient.download("$root/apk", destination) { written, total -> reports.add(written to total) }
        assertArrayEquals(payload, destination.readBytes())
        assertEquals(payload.size.toLong(), reports.last().first)
        assertEquals(payload.size.toLong(), reports.last().second)
    }

    @Test
    fun failedDownloadsLeaveNoPartialFile() {
        server.createContext("/apk") { exchange ->
            exchange.sendResponseHeaders(200, 1024L)
            exchange.responseBody.use { it.write(ByteArray(16)) }
            exchange.close()
        }
        val destination = File(temporaryFolder.root, "update/CoPlay.apk")
        assertThrows(IOException::class.java) { UpdateClient.download("$root/apk", destination) { _, _ -> } }
        assertFalse(destination.exists())
    }

    @Test
    fun oversizedDownloadsFailWithOrWithoutAContentLengthAndLeaveNoFile() {
        val chunk = ByteArray(1024 * 1024)
        for ((path, length) in listOf("/big" to 70L * chunk.size, "/chunked" to 0L)) {
            server.createContext(path) { exchange ->
                exchange.sendResponseHeaders(200, length)
                exchange.responseBody.use { out -> repeat(70) { out.write(chunk) } }
            }
            val destination = File(temporaryFolder.root, "update/CoPlay.apk")
            val error = assertThrows(path, IOException::class.java) {
                UpdateClient.download("$root$path", destination) { _, _ -> }
            }
            assertTrue("$path failed with $error", error.message.orEmpty().contains("too large"))
            assertFalse(path, destination.exists())
        }
    }
}
