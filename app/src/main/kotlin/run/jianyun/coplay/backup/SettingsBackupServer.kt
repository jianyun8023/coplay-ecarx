package run.jianyun.coplay.backup

import run.jianyun.coplay.airplay.RtspMessage
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class SettingsBackupEndpoint(val port: Int, val token: String, val code: String = "") {
    fun url(address: String) = "http://$address:$port/b/$token/"

    fun typedAddress(address: String) = "$address:$port"
}

internal class SettingsBackupServer(
    private val page: ByteArray,
    private val export: (() -> ByteArray)? = null,
    private val `import`: ((ByteArray) -> SettingsImportOutcome)? = null,
    private val report: (() -> ByteArray)? = null,
    private val codePage: ByteArray? = null,
    private val laneTransfer: LaneMaterialTransfer? = null,
) {
    private var server: ServerSocket? = null
    private var thread: Thread? = null
    private var connections: ExecutorService? = null
    private val openSockets: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())
    private val answering = Any()
    private var token: String = ""
    private var code: String = ""
    @Volatile private var wrongCodes = 0
    @Volatile private var closed = true
    @Volatile var landing = ""
    val codeEntryOpen: Boolean get() = codePage != null && wrongCodes < MAX_WRONG_CODES
    var onCodeEntryClosed: (() -> Unit)? = null
    var onImported: ((SettingsImportOutcome) -> Unit)? = null
    var onIdle: (() -> Unit)? = null
    var idleTimeoutMillis = IDLE_TIMEOUT_MILLIS
    var typedPort = TYPED_PORT

    private fun listen(port: Int): ServerSocket? {
        val socket = ServerSocket()
        return try {
            socket.apply {
                reuseAddress = true
                soTimeout = minOf(idleTimeoutMillis, ACCEPT_POLL_MILLIS)
                bind(InetSocketAddress(port), BACKLOG)
            }
        } catch (_: Exception) {
            runCatching { socket.close() }
            null
        }
    }

    fun start(): SettingsBackupEndpoint? {
        val bound = (if (codePage != null) listen(typedPort) else null) ?: listen(0) ?: return null
        val random = ByteArray(8)
        SecureRandom().nextBytes(random)
        token = random.joinToString("") { "%02x".format(Locale.ROOT, it) }
        code = SecureRandom().nextInt(CODE_SPACE).toString().padStart(CODE_DIGITS, '0')
        wrongCodes = 0
        server = bound
        connections = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30L, TimeUnit.SECONDS, SynchronousQueue()) { task ->
            Thread(task, "settings-backup-connection").apply { isDaemon = true }
        }
        closed = false
        thread = Thread({ loop() }, "settings-backup").apply { isDaemon = true; start() }
        return SettingsBackupEndpoint(bound.localPort, token, if (codePage != null) code else "")
    }

    fun stop() {
        closed = true
        runCatching { server?.close() }
        server = null
        val accepting = thread
        thread = null
        connections?.shutdown()
        connections = null
        for (socket in openSockets) runCatching { socket.close() }
        if (accepting != null && accepting !== Thread.currentThread()) {
            runCatching { accepting.join(2L * ACCEPT_POLL_MILLIS) }
        }
    }

    private fun loop() {
        var lastConnection = System.nanoTime()
        while (!closed) {
            val socket = try {
                server?.accept()
            } catch (_: SocketTimeoutException) {
                if (closed) break
                if (laneTransfer != null) lastConnection = maxOf(lastConnection, laneTransfer.lastProgressNanos)
                if (System.nanoTime() - lastConnection < TimeUnit.MILLISECONDS.toNanos(idleTimeoutMillis.toLong())) continue
                stop()
                onIdle?.invoke()
                null
            } catch (_: Exception) {
                null
            } ?: break
            lastConnection = System.nanoTime()
            try {
                connections?.execute { handle(socket) } ?: socket.close()
            } catch (_: RejectedExecutionException) {
                runCatching { socket.close() }
            }
        }
    }

    private fun handle(socket: Socket) {
        openSockets.add(socket)
        if (closed) runCatching { socket.close() }
        try {
            serve(socket)
        } finally {
            openSockets.remove(socket)
        }
    }

    private fun serve(socket: Socket) {
        socket.use {
            runCatching {
                it.soTimeout = 10_000
                it.tcpNoDelay = true
                val request = readRequest(it.getInputStream()) ?: return
                if (laneTransfer != null && request.method == "GET" &&
                    request.path.substringBefore('?') == "/b/$token/download" && laneTransfer.begin()) {
                    laneTransfer.send(it.getOutputStream())
                    return
                }
                val (status, headers, body) = synchronized(answering) {
                    runCatching { respond(request) }.getOrElse { failed() }
                }
                it.getOutputStream().apply {
                    write(
                        RtspMessage.buildResponse(
                            request,
                            RtspMessage.Response(
                                protocol = "HTTP/1.1",
                                status = status,
                                headers = headers + ("Connection" to "close"),
                                body = body,
                            ),
                        ),
                    )
                    flush()
                }
            }
        }
    }

    private fun readRequest(input: InputStream): RtspMessage.Request? {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (buffer.size() <= MAX_REQUEST) {
            val read = try { input.read(chunk) } catch (_: SocketTimeoutException) { break }
            if (read <= 0) break
            if (buffer.size() == 0 && chunk[0] == TLS_HANDSHAKE) return null
            buffer.write(chunk, 0, read)
            val parsed = RtspMessage.parseMessages(buffer.toByteArray())
            if (parsed.messages.isNotEmpty()) return parsed.messages.first()
        }
        return null
    }

    private fun respond(request: RtspMessage.Request): Triple<Int, Map<String, String>, ByteArray> {
        val path = request.path.substringBefore('?')
        if (codePage != null && path == "/" && request.method == "GET") {
            return Triple(200, mapOf("Content-Type" to "text/html; charset=utf-8", "Cache-Control" to "no-store"), codePage)
        }
        if (codePage != null && path == "/code" && request.method == "POST") return checkCode(request.body)
        val prefix = "/b/$token"
        val authorized = path == prefix || path.startsWith("$prefix/")
        if (!authorized) return notFound()
        val route = path.removePrefix("$prefix/").trimEnd('/')
        return when {
            route.isEmpty() && request.method == "GET" ->
                Triple(200, mapOf("Content-Type" to "text/html; charset=utf-8", "Cache-Control" to "no-store"), page)
            laneTransfer != null -> {
                val headers = mapOf("Content-Type" to "text/plain", "Cache-Control" to "no-store")
                when {
                    route == "status" && request.method == "GET" ->
                        Triple(200, headers, laneTransfer.state.name.toByteArray())
                    route == "clear" && request.method == "POST" && request.body.decodeToString() == "saved" ->
                        Triple(if (laneTransfer.confirmSaved()) 200 else 409, headers, laneTransfer.state.name.toByteArray())
                    else -> notFound()
                }
            }
            route == "export" && request.method == "GET" && export != null -> Triple(
                200,
                mapOf(
                    "Content-Type" to "application/json",
                    "Content-Disposition" to "attachment; filename=\"$EXPORT_FILE\"",
                    "Cache-Control" to "no-store",
                ),
                export(),
            )
            route == "report" && request.method == "GET" && report != null -> Triple(
                200,
                mapOf(
                    "Content-Type" to "text/plain; charset=utf-8",
                    "Content-Disposition" to "attachment; filename=\"$REPORT_FILE\"",
                    "Cache-Control" to "no-store",
                ),
                report(),
            )
            route == "import" && request.method == "POST" && `import` != null -> {
                val outcome = `import`(request.body)
                onImported?.invoke(outcome)
                Triple(
                    200,
                    mapOf("Content-Type" to "application/json", "Cache-Control" to "no-store"),
                    "{\"applied\":${outcome.applied},\"skipped\":${outcome.skipped},\"invalid\":${outcome.invalid}}"
                        .toByteArray(Charsets.UTF_8),
                )
            }
            else -> notFound()
        }
    }

    private fun checkCode(body: ByteArray): Triple<Int, Map<String, String>, ByteArray> {
        val headers = mapOf("Content-Type" to "application/json", "Cache-Control" to "no-store")
        fun answer(status: Int, json: String) = Triple(status, headers, json.toByteArray(Charsets.UTF_8))
        if (wrongCodes >= MAX_WRONG_CODES) return answer(403, "{\"locked\":true}")
        val typed = String(body, 0, minOf(body.size, MAX_TYPED_BYTES), Charsets.UTF_8).filter { it in '0'..'9' }
        if (typed.length == CODE_DIGITS && tokenMatches(code, typed)) return answer(200, "{\"path\":\"/b/$token/$landing\"}")
        wrongCodes++
        if (wrongCodes < MAX_WRONG_CODES) return answer(403, "{\"left\":${MAX_WRONG_CODES - wrongCodes}}")
        onCodeEntryClosed?.invoke()
        return answer(403, "{\"locked\":true}")
    }

    private fun failed() = Triple(500, mapOf("Content-Type" to "text/plain", "Cache-Control" to "no-store"),
        "The head unit could not prepare this. Try again.".toByteArray(Charsets.UTF_8))

    private fun notFound() = Triple(404, mapOf("Content-Type" to "text/plain", "Cache-Control" to "no-store"), "Not found".toByteArray(Charsets.UTF_8))

    companion object {
        private const val BACKLOG = 4
        private const val MAX_CONNECTIONS = 16
        const val IDLE_TIMEOUT_MILLIS = 10 * 60_000
        private const val ACCEPT_POLL_MILLIS = 250
        private const val MAX_REQUEST = 2 shl 20
        const val EXPORT_FILE = "coplay-settings.json"
        const val REPORT_FILE = "coplay-report.txt"
        const val CODE_DIGITS = 6
        private const val CODE_SPACE = 1_000_000
        const val MAX_WRONG_CODES = 5
        private const val MAX_TYPED_BYTES = 64
        private const val TLS_HANDSHAKE: Byte = 0x16
        const val TYPED_PORT = 8888

        fun addressCandidates(preferredPrefix: String? = null): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().asSequence()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .flatMap { iface -> iface.inetAddresses.toList().asSequence().map { iface to it } }
                .filter { (_, address) ->
                    address is Inet4Address && !address.isLoopbackAddress && !address.isLinkLocalAddress
                }
                .mapNotNull { (iface, address) ->
                    (address as Inet4Address).hostAddress?.let { rank(iface.name, preferredPrefix) to it }
                }
                .sortedBy { it.first }
                .map { it.second }
                .distinct()
                .toList()
        }.getOrDefault(emptyList())

        internal fun rank(name: String, preferredPrefix: String?): Int = when {
            preferredPrefix != null && name.startsWith(preferredPrefix) -> 0
            name.startsWith("ap") || name.startsWith("swlan") -> 1
            name.startsWith("wlan") -> 2
            else -> 3
        }

        fun tokenMatches(expected: String, provided: String): Boolean =
            MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), provided.toByteArray(Charsets.UTF_8))
    }
}
