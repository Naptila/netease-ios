package me.naptila.neteaseios.proxy

import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream

internal data class ProxyHttpRequest(
    val method: String,
    val target: String,
    val path: String,
    val query: String,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    val isFormPost: Boolean
        get() = method.equals("POST", ignoreCase = true) &&
            body.isNotEmpty() &&
            header("content-type").orEmpty()
                .contains("application/x-www-form-urlencoded", ignoreCase = true)

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    fun queryParam(key: String): String? = ProxyHttpTransport.getQueryParam(query, key)

    fun formBodyString(): String =
        if (isFormPost) String(body, StandardCharsets.UTF_8) else ""

    fun param(key: String): String? =
        (if (isFormPost) ProxyHttpTransport.getQueryParam(formBodyString(), key) else null)
            ?: queryParam(key)
}

internal data class ProxyHttpResponse(
    val statusCode: Int,
    val contentType: String,
    val body: ByteArray,
    val location: String? = null,
) {
    fun withBody(
        newBody: ByteArray,
        newContentType: String = contentType,
    ): ProxyHttpResponse = copy(contentType = newContentType, body = newBody)

    companion object {
        private const val JSON_CONTENT_TYPE = "application/json; charset=utf-8"

        fun json(statusCode: Int, json: String): ProxyHttpResponse = ProxyHttpResponse(
            statusCode = statusCode,
            contentType = JSON_CONTENT_TYPE,
            body = json.toByteArray(StandardCharsets.UTF_8),
        )

        fun bytes(
            statusCode: Int,
            contentType: String,
            body: ByteArray,
            location: String? = null,
        ): ProxyHttpResponse = ProxyHttpResponse(
            statusCode = statusCode,
            contentType = contentType,
            body = body,
            location = location,
        )
    }
}

internal class MutableForwardRequest(
    var target: String,
    var body: ByteArray,
    var rewriteNote: String = "",
) {
    fun replaceParams(
        request: ProxyHttpRequest,
        params: Map<String, String>,
        onlyExistingQuery: Boolean = false,
    ) {
        if (request.isFormPost) {
            var bodyStr = String(body, StandardCharsets.UTF_8)
            for ((k, v) in params) {
                bodyStr = ProxyHttpTransport.replaceFormParam(bodyStr, k, v)
            }
            body = bodyStr.toByteArray(StandardCharsets.UTF_8)
        }
        for ((k, v) in params) {
            val shouldUpdateQuery = if (onlyExistingQuery) {
                !request.isFormPost || request.queryParam(k) != null
            } else {
                !request.isFormPost || request.query.isNotEmpty()
            }
            if (shouldUpdateQuery) {
                target = ProxyHttpTransport.replaceQueryParam(target, k, v)
            }
        }
    }
}

internal fun interface PathMatcher {
    fun matches(path: String): Boolean

    companion object {
        fun of(pattern: String): PathMatcher = when {
            pattern == "*" -> PathMatcher { true }
            pattern.startsWith("*") -> {
                val suffix = pattern.removePrefix("*")
                PathMatcher { it.endsWith(suffix) }
            }
            pattern.endsWith("*") -> {
                val prefix = pattern.removeSuffix("*")
                PathMatcher { it.startsWith(prefix) }
            }
            else -> PathMatcher { it == pattern }
        }

        fun of(regex: Regex): PathMatcher = PathMatcher { regex.matches(it) }
    }
}

internal class ProxyRouter<Ctx> private constructor(
    private val intercepts: List<InterceptRule<Ctx>>,
    private val requestRewriters: List<RequestRewriteRule<Ctx>>,
    private val responseRewriters: List<ResponseRewriteRule<Ctx>>,
) {
    private data class InterceptRule<Ctx>(
        val method: String?,
        val matcher: PathMatcher,
        val guard: ((Ctx) -> Boolean)?,
        val handler: (Ctx, ProxyHttpRequest) -> ProxyHttpResponse?,
    )

    private data class RequestRewriteRule<Ctx>(
        val method: String?,
        val matcher: PathMatcher,
        val handler: (Ctx, ProxyHttpRequest, MutableForwardRequest) -> Unit,
    )

    private data class ResponseRewriteRule<Ctx>(
        val method: String?,
        val matcher: PathMatcher,
        val handler: (Ctx, ProxyHttpRequest, ProxyHttpResponse) -> ProxyHttpResponse?,
    )

    fun matchIntercept(ctx: Ctx, request: ProxyHttpRequest): ProxyHttpResponse? {
        for (rule in intercepts) {
            if (rule.method != null && !rule.method.equals(request.method, ignoreCase = true)) continue
            if (rule.guard != null && !rule.guard.invoke(ctx)) continue
            if (!rule.matcher.matches(request.path)) continue
            val resp = rule.handler(ctx, request)
            if (resp != null) return resp
        }
        return null
    }

    fun rewriteBeforeForward(ctx: Ctx, request: ProxyHttpRequest): MutableForwardRequest {
        val forward = MutableForwardRequest(target = request.target, body = request.body)
        for (rule in requestRewriters) {
            if (rule.method != null && !rule.method.equals(request.method, ignoreCase = true)) continue
            if (!rule.matcher.matches(request.path)) continue
            rule.handler(ctx, request, forward)
            break
        }
        return forward
    }

    fun rewriteAfterForward(
        ctx: Ctx,
        request: ProxyHttpRequest,
        response: ProxyHttpResponse,
    ): ProxyHttpResponse {
        for (rule in responseRewriters) {
            if (rule.method != null && !rule.method.equals(request.method, ignoreCase = true)) continue
            if (!rule.matcher.matches(request.path)) continue
            val patched = rule.handler(ctx, request, response)
            if (patched != null) return patched
        }
        return response
    }

    class Builder<Ctx> {
        private val intercepts = ArrayList<InterceptRule<Ctx>>()
        private val requestRewriters = ArrayList<RequestRewriteRule<Ctx>>()
        private val responseRewriters = ArrayList<ResponseRewriteRule<Ctx>>()
        private var currentGuard: ((Ctx) -> Boolean)? = null

        fun get(pattern: String, handler: (Ctx, ProxyHttpRequest) -> ProxyHttpResponse?) {
            route(pattern, method = "GET", handler = handler)
        }

        fun post(pattern: String, handler: (Ctx, ProxyHttpRequest) -> ProxyHttpResponse?) {
            route(pattern, method = "POST", handler = handler)
        }

        fun route(
            pattern: String,
            method: String? = null,
            handler: (Ctx, ProxyHttpRequest) -> ProxyHttpResponse?,
        ) {
            intercepts.add(InterceptRule(method, PathMatcher.of(pattern), currentGuard, handler))
        }

        fun group(guard: (Ctx) -> Boolean, block: Builder<Ctx>.() -> Unit) {
            val prev = currentGuard
            currentGuard = if (prev == null) guard else { ctx -> prev(ctx) && guard(ctx) }
            try {
                block()
            } finally {
                currentGuard = prev
            }
        }

        fun beforeForward(
            pattern: String,
            method: String? = null,
            handler: (Ctx, ProxyHttpRequest, MutableForwardRequest) -> Unit,
        ) {
            requestRewriters.add(RequestRewriteRule(method, PathMatcher.of(pattern), handler))
        }

        fun beforeForward(
            regex: Regex,
            method: String? = null,
            handler: (Ctx, ProxyHttpRequest, MutableForwardRequest) -> Unit,
        ) {
            requestRewriters.add(RequestRewriteRule(method, PathMatcher.of(regex), handler))
        }

        fun afterForward(
            pattern: String,
            method: String? = null,
            handler: (Ctx, ProxyHttpRequest, ProxyHttpResponse) -> ProxyHttpResponse?,
        ) {
            responseRewriters.add(ResponseRewriteRule(method, PathMatcher.of(pattern), handler))
        }

        fun afterForward(
            regex: Regex,
            method: String? = null,
            handler: (Ctx, ProxyHttpRequest, ProxyHttpResponse) -> ProxyHttpResponse?,
        ) {
            responseRewriters.add(ResponseRewriteRule(method, PathMatcher.of(regex), handler))
        }

        fun build(): ProxyRouter<Ctx> = ProxyRouter(
            intercepts = intercepts.toList(),
            requestRewriters = requestRewriters.toList(),
            responseRewriters = responseRewriters.toList(),
        )
    }
}

internal fun <Ctx> proxyRouter(block: ProxyRouter.Builder<Ctx>.() -> Unit): ProxyRouter<Ctx> =
    ProxyRouter.Builder<Ctx>().apply(block).build()

internal object ProxyHttpTransport {
    private const val MAX_HEADER_LINE_BYTES = 8 * 1024
    private const val MAX_REQ_BODY_BYTES = 512 * 1024

    sealed interface ReadOutcome {
        data object Eof : ReadOutcome
        data object BadRequest : ReadOutcome
        data class Ok(val request: ProxyHttpRequest) : ReadOutcome
    }

    @Throws(IOException::class)
    fun readRequest(input: InputStream): ReadOutcome {
        val requestLine = readLine(input) ?: return ReadOutcome.Eof
        if (requestLine.isEmpty()) return ReadOutcome.Eof
        val parts = requestLine.split(' ')
        if (parts.size < 2) return ReadOutcome.BadRequest

        val method = parts[0].uppercase(Locale.US)
        var target = parts[1]
        if (target.startsWith("http://") || target.startsWith("https://")) {
            val u = URL(target)
            target = u.path + if (u.query != null) "?${u.query}" else ""
        }

        val headers = LinkedHashMap<String, String>()
        var contentLength = 0
        var chunked = false
        var headerCount = 0
        while (headerCount < 128) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            headerCount++
            val colon = line.indexOf(':')
            if (colon > 0) {
                val k = line.substring(0, colon).trim()
                val v = line.substring(colon + 1).trim()
                headers[k] = v
                if (k.equals("content-length", ignoreCase = true)) {
                    contentLength = v.toIntOrNull()?.coerceAtMost(MAX_REQ_BODY_BYTES) ?: 0
                } else if (k.equals("transfer-encoding", ignoreCase = true) &&
                    v.lowercase(Locale.US).contains("chunked")
                ) {
                    chunked = true
                }
            }
        }

        val reqBody = when {
            chunked -> readChunked(input)
            contentLength > 0 -> readExact(input, contentLength)
            else -> ByteArray(0)
        }

        val qIdx = target.indexOf('?')
        val path = if (qIdx >= 0) target.substring(0, qIdx) else target
        val query = if (qIdx >= 0) target.substring(qIdx + 1) else ""

        return ReadOutcome.Ok(
            ProxyHttpRequest(
                method = method,
                target = target,
                path = path,
                query = query,
                headers = headers,
                body = reqBody,
            ),
        )
    }

    @Throws(IOException::class)
    fun forwardToUpstream(
        upstreamOrigin: String,
        method: String,
        target: String,
        headers: Map<String, String>,
        reqBody: ByteArray,
    ): ProxyHttpResponse {
        val conn = URL(upstreamOrigin + target).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = false
            conn.requestMethod = method
            for ((k, v) in headers) {
                if (k.equals("host", ignoreCase = true) ||
                    k.equals("connection", ignoreCase = true) ||
                    k.equals("content-length", ignoreCase = true) ||
                    k.equals("accept-encoding", ignoreCase = true) ||
                    k.equals("transfer-encoding", ignoreCase = true)
                ) {
                    continue
                }
                conn.setRequestProperty(k, v)
            }
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (method == "POST" || method == "PUT") {
                conn.doOutput = true
                conn.outputStream.use { os -> os.write(reqBody) }
            }
            val code = conn.responseCode
            val raw = if (code >= 400) conn.errorStream else conn.inputStream
            val body = if (raw != null) {
                val enc = conn.contentEncoding.orEmpty().lowercase(Locale.US)
                val stream = if (enc.contains("gzip")) GZIPInputStream(raw) else raw
                stream.use { input ->
                    val bos = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        bos.write(buf, 0, n)
                    }
                    bos.toByteArray()
                }
            } else {
                ByteArray(0)
            }
            ProxyHttpResponse(
                statusCode = code,
                contentType = sanitizeContentType(conn.contentType),
                body = body,
                location = conn.getHeaderField("Location"),
            )
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    fun writeResponse(out: OutputStream, response: ProxyHttpResponse) {
        val reason = when (response.statusCode) {
            200 -> "OK"
            201 -> "Created"
            301 -> "Moved Permanently"
            302 -> "Found"
            400 -> "Bad Request"
            else -> "Error"
        }
        val cleanLocation = response.location?.replace("\r", "")?.replace("\n", "")?.trim().orEmpty()
        val locationHeader = if (cleanLocation.isNotEmpty()) "Location: $cleanLocation\r\n" else ""
        val header = "HTTP/1.1 ${response.statusCode} $reason\r\n" +
            locationHeader +
            "Content-Type: ${sanitizeContentType(response.contentType)}\r\n" +
            "Content-Length: ${response.body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val headerBytes = header.toByteArray(StandardCharsets.US_ASCII)
        val packet = ByteArray(headerBytes.size + response.body.size)
        System.arraycopy(headerBytes, 0, packet, 0, headerBytes.size)
        System.arraycopy(response.body, 0, packet, headerBytes.size, response.body.size)
        out.write(packet)
        out.flush()
    }

    fun sanitizeContentType(ct: String?): String {
        val clean = ct?.replace("\r", "")?.replace("\n", "")?.trim().orEmpty()
        return clean.ifEmpty { "application/json; charset=utf-8" }
    }

    fun replaceFormParam(rawParams: String, key: String, value: String): String {
        val encodedValue = Uri.encode(value)
        val parts = if (rawParams.isEmpty()) mutableListOf() else rawParams.split('&').toMutableList()
        var replaced = false
        for (i in parts.indices) {
            val eq = parts[i].indexOf('=')
            val k = if (eq >= 0) parts[i].substring(0, eq) else parts[i]
            if (k == key) {
                parts[i] = "$key=$encodedValue"
                replaced = true
            }
        }
        if (!replaced) {
            parts.add("$key=$encodedValue")
        }
        return parts.joinToString("&")
    }

    fun replaceQueryParam(target: String, key: String, value: String): String {
        val qIdx = target.indexOf('?')
        if (qIdx < 0) return "$target?$key=${Uri.encode(value)}"
        val base = target.substring(0, qIdx)
        val rawQuery = target.substring(qIdx + 1)
        return "$base?${replaceFormParam(rawQuery, key, value)}"
    }

    fun getQueryParam(query: String, key: String): String? {
        if (query.isBlank()) return null
        return Uri.parse("http://localhost/?$query").getQueryParameter(key)
    }

    private fun readLine(input: InputStream): String? {
        val bos = ByteArrayOutputStream()
        var b: Int
        var count = 0
        while (true) {
            b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) {
                bos.write(b)
                if (++count > MAX_HEADER_LINE_BYTES) break
            }
        }
        if (b == -1 && bos.size() == 0) return null
        return String(bos.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun readExact(input: InputStream, len: Int): ByteArray {
        val out = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(out, off, len - off)
            if (n == -1) break
            off += n
        }
        return if (off == len) out else out.copyOf(off)
    }

    private fun readChunked(input: InputStream): ByteArray {
        val bos = ByteArrayOutputStream()
        while (bos.size() < MAX_REQ_BODY_BYTES) {
            val sizeLine = readLine(input) ?: break
            val sizeHex = sizeLine.substringBefore(';').trim()
            val size = sizeHex.toIntOrNull(16) ?: break
            if (size <= 0) {
                readLine(input)
                break
            }
            val safeSize = size.coerceAtMost(MAX_REQ_BODY_BYTES - bos.size())
            bos.write(readExact(input, safeSize))
            readLine(input)
        }
        return bos.toByteArray()
    }
}
