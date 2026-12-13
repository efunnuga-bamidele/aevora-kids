package org.novrin.kids.sync

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

data class HttpRequest(val method: String, val url: String, val headers: Map<String, String>, val body: String? = null)

data class HttpResponse(val code: Int, val body: String)

/** Sends one request. Throws [IOException] when the network fails (no response). Fakes replace it in tests. */
fun interface HttpClient {
    @Throws(IOException::class)
    fun send(request: HttpRequest): HttpResponse
}

/** Device clock, epoch milliseconds. */
fun interface Clock {
    fun nowMillis(): Long
}

/** [HttpClient] on [HttpURLConnection]: no extra dependency. [open] makes the connection (e.g. on one Network). */
class UrlConnectionHttp(
    private val timeoutMillis: Int = 20_000,
    private val open: (URL) -> URLConnection = { it.openConnection() },
) : HttpClient {
    override fun send(request: HttpRequest): HttpResponse {
        val conn = open(URL(request.url)) as HttpURLConnection
        try {
            conn.requestMethod = request.method
            conn.connectTimeout = timeoutMillis
            conn.readTimeout = timeoutMillis
            conn.useCaches = false
            request.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (request.body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            return HttpResponse(code, body)
        } finally {
            conn.disconnect()
        }
    }
}
