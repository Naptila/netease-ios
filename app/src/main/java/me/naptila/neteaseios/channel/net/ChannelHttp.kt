package me.naptila.neteaseios.channel.net

import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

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
    private val secureRandom = SecureRandom()
    private val hexChars = "0123456789abcdef".toCharArray()

    @Throws(IOException::class)
    fun requestRaw(
        urlStr: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 20_000,
    ): HttpRawResp {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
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
            HttpRawResp(statusCode = code, bodyBytes = bytes, headers = hdrs)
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
    ): HttpResp {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.requestMethod = method
            for ((k, v) in headers) {
                conn.setRequestProperty(k, v)
            }
            if (headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
                conn.setRequestProperty("Accept-Encoding", "gzip")
            }
            if (body != null && (method == "POST" || method == "PUT")) {
                conn.doOutput = true
                conn.outputStream.use { os ->
                    os.write(body.toByteArray(StandardCharsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val rawStream = if (code >= 400) conn.errorStream else conn.inputStream
            val respBody = if (rawStream != null) {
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
                    bos.toString(StandardCharsets.UTF_8.name())
                }
            } else {
                ""
            }
            val setCookies = ArrayList<String>()
            val headerFields = conn.headerFields
            for ((k, values) in headerFields) {
                if (k != null && k.equals("Set-Cookie", ignoreCase = true) && values != null) {
                    setCookies.addAll(values)
                }
            }
            HttpResp(statusCode = code, body = respBody, setCookies = setCookies)
        } finally {
            conn.disconnect()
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
                sb.append(hexChars[(c ushr 4) and 0x0F].uppercaseChar())
                sb.append(hexChars[c and 0x0F].uppercaseChar())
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
        val startTag = "<$tag>"
        val endTag = "</$tag>"
        val s = xml.indexOf(startTag)
        if (s < 0) return ""
        val e = xml.indexOf(endTag, s + startTag.length)
        if (e < 0) return ""
        return xml.substring(s + startTag.length, e).trim()
    }

    fun escapeXml(input: String): String =
        input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    fun md5Hex(input: String): String = digestHex("MD5", input.toByteArray(StandardCharsets.UTF_8))

    fun sha256Hex(input: String): String = digestHex("SHA-256", input.toByteArray(StandardCharsets.UTF_8))

    private fun digestHex(algo: String, bytes: ByteArray): String {
        val digest = MessageDigest.getInstance(algo).digest(bytes)
        return bytesToHex(digest)
    }

    fun hmacSha256Base64(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        return Base64.encodeToString(mac.doFinal(data.toByteArray(StandardCharsets.UTF_8)), Base64.NO_WRAP)
    }

    fun aes128CbcEncrypt(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    fun aes128CbcDecrypt(cipherBytes: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(cipherBytes)
    }

    fun rsaPkcs1v15Encrypt(data: ByteArray, spkiBase64: String): ByteArray {
        val der = Base64.decode(spkiBase64, Base64.DEFAULT)
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        return cipher.doFinal(data)
    }

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { secureRandom.nextBytes(it) }

    fun randomHex(charsCount: Int): String {
        val bytes = randomBytes((charsCount + 1) / 2)
        return bytesToHex(bytes).take(charsCount)
    }

    fun randomDigits(count: Int): String {
        val sb = StringBuilder(count)
        repeat(count) {
            sb.append(secureRandom.nextInt(10))
        }
        return sb.toString()
    }

    fun bytesToHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }
}
