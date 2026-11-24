// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

object RtspMessage {
    init {
        NativeMedia.requireAvailable()
    }

    data class Request(
        val method: String,
        val path: String,
        val protocol: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    data class Response(
        val protocol: String? = null,
        val status: Int? = null,
        val statusText: String? = null,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
    )

    data class Parsed(val messages: List<Request>, val rest: ByteArray)

    fun parseMessages(buffer: ByteArray): Parsed = NativeRtsp.parse(buffer)

    fun buildResponse(request: Request, response: Response): ByteArray {
        val cseq = request.headers["cseq"]
        val fields = buildList {
            for ((name, value) in response.headers) {
                add(name)
                add(value)
            }
        }
        return NativeRtsp.response(
            response.protocol ?: request.protocol,
            response.status ?: 200,
            response.statusText,
            cseq,
            fields.toTypedArray(),
            response.body,
        )
    }
}
