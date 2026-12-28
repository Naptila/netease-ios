package me.naptila.neteaseios.channel.net

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream

internal data class HttpResp(
    val statusCode: Int,
    val body: String,
    val setCookies: List<String>,
)

internal data class HttpRawResp(
    val statusCode: Int,
    val bodyBytes: ByteArray,
    val headers: Map<String, List<String>>,
) {
    fun firstHeader(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

internal object ChannelHttp {
    private val hexChars = "0123456789ABCDEF".toCharArray()

    internal class IoRecorder {
        var httpResponses: Int = 0
            internal set
        var ioErrors: Int = 0
            internal set
        var lastErrorMessage: String = ""
            internal set
    }

    private val threadIoRecorder = ThreadLocal<IoRecorder?>()

    fun <T> withIoRecorder(block: (IoRecorder) -> T): T {
        val prev = threadIoRecorder.get()
        val recorder = IoRecorder()
        threadIoRecorder.set(recorder)
        return try {
            block(recorder)
        } finally {
            if (prev == null) threadIoRecorder.remove() else threadIoRecorder.set(prev)
        }
    }

    @Throws(IOException::class)
    fun requestRaw(
        urlStr: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 20_000,
        followRedirects: Boolean = true,
    ): HttpRawResp {
        val recorder = threadIoRecorder.get()
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = followRedirects
            conn.useCaches = false
            conn.requestMethod = method
            for ((k, v) in headers) {
                conn.setRequestProperty(k, v)
            }
            if (headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
                conn.setRequestProperty("Accept-Encoding", "gzip")
            }
            if (body != null && (method == "POST" || method == "PUT")) {
                conn.doOutput = true
                conn.outputStream.use { os -> os.write(body) }
            }
            val code = conn.responseCode
            val rawStream = if (code >= 400) conn.errorStream else conn.inputStream
            val bytes = if (rawStream != null) {
                val enc = conn.contentEncoding.orEmpty().lowercase(Locale.US)
                val stream = if (enc.contains("gzip")) GZIPInputStream(rawStream) else rawStream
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
            val hdrs = LinkedHashMap<String, List<String>>()
            for ((k, values) in conn.headerFields) {
                if (k != null && values != null) {
                    hdrs[k] = values
                }
            }
            if (recorder != null) {
                recorder.httpResponses++
            }
            HttpRawResp(statusCode = code, bodyBytes = bytes, headers = hdrs)
        } catch (e: IOException) {
            if (recorder != null) {
                recorder.ioErrors++
                recorder.lastErrorMessage = e.message.orEmpty()
            }
            throw e
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    fun request(
        urlStr: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 20_000,
        followRedirects: Boolean = true,
    ): HttpResp {
        val raw = requestRaw(
            urlStr = urlStr,
            method = method,
            headers = headers,
            body = body?.toByteArray(StandardCharsets.UTF_8),
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            followRedirects = followRedirects,
        )
        val setCookies = ArrayList<String>()
        for ((k, values) in raw.headers) {
            if (k.equals("Set-Cookie", ignoreCase = true)) {
                setCookies.addAll(values)
            }
        }
        return HttpResp(
            statusCode = raw.statusCode,
            body = String(raw.bodyBytes, StandardCharsets.UTF_8),
            setCookies = setCookies,
        )
    }

    @Throws(IOException::class)
    fun gunzip(bytes: ByteArray): ByteArray {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (true) {
                val n = gz.read(buf)
                if (n == -1) break
                bos.write(buf, 0, n)
            }
            return bos.toByteArray()
        }
    }

    fun quoteStrict(value: String): String {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val isUnreserved = (c in 'a'.code..'z'.code) ||
                (c in 'A'.code..'Z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (isUnreserved) {
                sb.append(c.toChar())
            } else {
                sb.append('%')
                sb.append(hexChars[(c ushr 4) and 0x0F])
                sb.append(hexChars[c and 0x0F])
            }
        }
        return sb.toString()
    }

    fun encodeForm(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) -> "${quoteStrict(k)}=${quoteStrict(v)}" }

    fun parseQuery(query: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        if (query.isBlank()) return result
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            val rawKey = if (eq >= 0) part.substring(0, eq) else part
            val rawVal = if (eq >= 0) part.substring(eq + 1) else ""
            val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey)
            val value = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
            result[key] = value
        }
        return result
    }

    fun parseCookieString(cookieStr: String?): MutableMap<String, String> {
        val map = LinkedHashMap<String, String>()
        if (cookieStr.isNullOrBlank()) return map
        for (part in cookieStr.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                map[trimmed.substring(0, eq).trim()] = trimmed.substring(eq + 1).trim()
            }
        }
        return map
    }

    fun mergeSetCookies(existing: Map<String, String>, setCookies: List<String>): MutableMap<String, String> {
        val merged = LinkedHashMap(existing)
        for (header in setCookies) {
            val firstPart = header.substringBefore(';').trim()
            val eq = firstPart.indexOf('=')
            if (eq > 0) {
                val name = firstPart.substring(0, eq).trim()
                val value = firstPart.substring(eq + 1).trim()
                if (name.isNotEmpty()) {
                    merged[name] = value
                }
            }
        }
        return merged
    }

    fun serializeCookies(cookies: Map<String, String>): String =
        cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }

    fun cookiesToJson(cookies: Map<String, String>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in cookies) {
            obj.put(k, v)
        }
        return obj
    }

    fun jsonToCookies(obj: JSONObject?): MutableMap<String, String> {
        val map = LinkedHashMap<String, String>()
        if (obj == null) return map
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optString(k, "")
        }
        return map
    }

    fun parseXmlTag(xml: String, tag: String): String {
        val pattern = Regex("<${Regex.escape(tag)}(?:\\s[^>]*)?>([\\s\\S]*?)</${Regex.escape(tag)}>", RegexOption.IGNORE_CASE)
        val match = pattern.find(xml) ?: return ""
        return match.groupValues[1]
            .trim()
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    fun escapeXml(input: String): String =
        input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
}
