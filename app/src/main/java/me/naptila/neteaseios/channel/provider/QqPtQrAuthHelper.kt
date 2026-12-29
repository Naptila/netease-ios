package me.naptila.neteaseios.channel.provider

import me.naptila.neteaseios.channel.QrStartResult
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.channel.net.HttpRawResp
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal object QqPtQrAuthHelper {
    private const val QQ_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private val SRC_VAR_REGEX = Regex("""var\s+src\s*=\s*["']([^"']+)["']""")
    private val PTUI_VER_REGEX = Regex("""ptui_version\s*=\s*encodeURIComponent\(["']([^"']+)["']\)""")
    private val PTUI_QRCODE_CB_REGEX = Regex("""ptui_qrcode_CB\s*\(\s*(\{[\s\S]*?\})\s*\)""")
    private val PTUI_CB_REGEX = Regex("""ptuiCB\s*\(([\s\S]*?)\)\s*;?""")
    private val PTUI_CB_ARG_REGEX = Regex("""'((?:\\.|[^'\\])*)'|"((?:\\.|[^"\\])*)"""")
    private val HEX_ESCAPE_REGEX = Regex("""\\x([0-9a-fA-F]{2})""")
    private val UNI_ESCAPE_REGEX = Regex("""\\u([0-9a-fA-F]{4})""")
    private val CODE_CALLBACK_REGEX =
        Regex("""(?:auth|https?)://[^\s"'<>]*tauth\.qq\.com[^\s"'<>]*[?&]code=[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val TOKEN_CALLBACK_REGEX =
        Regex("""(?:auth|https?)://[^\s"'<>]*tauth\.qq\.com[^\s"'<>]*[?#&]access_token=[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val PROXY_HTM_REGEX =
        Regex("""https?://imgcache\.qq\.com/open/connect/widget/mobile/login/proxy\.htm#[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val SCHEME_PREFIX_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""")
    private val ORIGIN_REGEX = Regex("""^(https?://[^/?#]+)""", RegexOption.IGNORE_CASE)
    private val CONNECT_HOME_REGEX = Regex("""^https?://connect\.qq\.com(?:/|$|\?)""", RegexOption.IGNORE_CASE)
    private val HTML_REDIRECT_PATTERNS = listOf(
        Regex("""(?:window\.|top\.|self\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
        Regex("""(?:window\.|top\.|self\.)?location\.replace\s*\(\s*["']([^"']+)["']\s*\)""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]+url\s*=\s*([^"'>\s]+)""", RegexOption.IGNORE_CASE),
    )
    private val FORM_AUTHORIZE_REGEX =
        Regex("""<form[^>]+action\s*=\s*["']([^"']*authorize[^"']*)["'][^>]*>([\s\S]*?)</form>""", RegexOption.IGNORE_CASE)
    private val INPUT_TAG_REGEX = Regex("""<input[^>]+>""", RegexOption.IGNORE_CASE)
    private val INPUT_NAME_REGEX = Regex("""name\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val INPUT_VALUE_REGEX = Regex("""value\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)

    sealed interface OAuthFlowResult {
        data class Code(
            val code: String,
            val pf: String,
            val pfKey: String,
        ) : OAuthFlowResult

        data class Implicit(
            val accessToken: String,
            val openid: String,
            val payToken: String,
            val expiresIn: Long,
        ) : OAuthFlowResult
    }

    sealed interface PollOutcome {
        data object Pending : PollOutcome
        data object Scanned : PollOutcome
        data class Expired(val message: String) : PollOutcome
        data class Error(val message: String) : PollOutcome
        data class Authorized(
            val oauth: OAuthFlowResult,
            val callbackNick: String,
        ) : PollOutcome
    }

    private data class PendingQqQr(
        val clientId: String,
        val responseType: String,
        val qrsig: String,
        val cookies: MutableMap<String, String>,
        val xloginUrl: String,
        val xloginQs: String,
        val mAuthUrl: String,
        val jsVer: String,
    )

    private val pendingSessions = ConcurrentHashMap<String, PendingQqQr>()

    private fun hash33(str: String): Int {
        var e = 0
        for (ch in str) {
            e = e + (e shl 5) + ch.code
        }
        return e and 0x7FFFFFFF
    }

    private fun gtk(skey: String): Int {
        var h = 5381
        for (ch in skey) {
            h = h + (h shl 5) + ch.code
        }
        return h and 0x7FFFFFFF
    }

    private fun decodeJsEscapes(str: String): String {
        val hexDecoded = HEX_ESCAPE_REGEX.replace(str) { m ->
            m.groupValues[1].toInt(16).toChar().toString()
        }
        val uniDecoded = UNI_ESCAPE_REGEX.replace(hexDecoded) { m ->
            m.groupValues[1].toInt(16).toChar().toString()
        }
        return uniDecoded.replace("\\/", "/")
    }

    private fun extractSetCookies(resp: HttpRawResp): List<String> =
        resp.headers.entries
            .firstOrNull { it.key.equals("set-cookie", ignoreCase = true) }
            ?.value
            .orEmpty()

    private fun mergeNonEmptyCookies(
        jar: Map<String, String>,
        resp: HttpRawResp,
    ): MutableMap<String, String> {
        val out = LinkedHashMap(jar)
        for (header in extractSetCookies(resp)) {
            val first = header.substringBefore(';')
            val eq = first.indexOf('=')
            if (eq <= 0) continue
            val name = first.substring(0, eq).trim()
            val value = first.substring(eq + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                out[name] = value
            }
        }
        return out
    }

    private fun parsePtuiCb(text: String): List<String>? {
        val match = PTUI_CB_REGEX.find(text) ?: return null
        val args = ArrayList<String>()
        for (hit in PTUI_CB_ARG_REGEX.findAll(match.groupValues[1])) {
            val raw = if (hit.groups[1] != null) hit.groupValues[1] else hit.groupValues[2]
            args.add(decodeJsEscapes(raw))
        }
        return args
    }

    private fun resolveRelativeUrl(baseUrl: String, loc: String): String {
        val target = loc.trim()
        if (target.isEmpty()) return ""
        if (SCHEME_PREFIX_REGEX.containsMatchIn(target)) return target
        val origin = ORIGIN_REGEX.find(baseUrl)?.groupValues?.getOrNull(1) ?: return target
        if (target.startsWith("//")) {
            return (if (origin.startsWith("https:", ignoreCase = true)) "https:" else "http:") + target
        }
        if (target.startsWith("/")) return origin + target
        val dir = baseUrl.substringBefore('?').substringBefore('#').substringBeforeLast('/') + "/"
        return dir + target
    }

    private fun extractHtmlRedirectUrl(body: String, baseUrl: String): String {
        val decoded = decodeJsEscapes(body).replace("&amp;", "&")
        for (pattern in HTML_REDIRECT_PATTERNS) {
            val raw = pattern.find(decoded)?.groupValues?.getOrNull(1).orEmpty()
            if (raw.isNotEmpty()) {
                val resolved = resolveRelativeUrl(baseUrl, raw)
                if (resolved.isNotEmpty() && resolved != baseUrl) return resolved
            }
        }
        return ""
    }

    private fun extractOAuthResult(text: String): OAuthFlowResult? {
        if (text.isBlank()) return null
        val s = decodeJsEscapes(text).replace("&amp;", "&")

        CODE_CALLBACK_REGEX.find(s)?.value?.let { url ->
            val q = ChannelHttp.parseQuery(url.substringAfter('?', "").substringBefore('#'))
            val code = q["code"].orEmpty().trim()
            if (code.isNotEmpty()) {
                return OAuthFlowResult.Code(
                    code = code,
                    pf = q["pf"].orEmpty(),
                    pfKey = q["pfkey"].orEmpty(),
                )
            }
        }

        TOKEN_CALLBACK_REGEX.find(s)?.value?.let { url ->
            val qMap = ChannelHttp.parseQuery(url.substringAfter('?', "").substringBefore('#'))
            val fMap = ChannelHttp.parseQuery(url.substringAfter('#', ""))
            val at = fMap["access_token"].orEmpty().ifBlank { qMap["access_token"].orEmpty() }.trim()
            if (at.isNotEmpty()) {
                val openid = fMap["openid"].orEmpty().ifBlank { qMap["openid"].orEmpty() }.trim()
                val payToken = fMap["pay_token"].orEmpty().ifBlank { qMap["pay_token"].orEmpty() }
                val expiresIn = (fMap["expires_in"] ?: qMap["expires_in"])?.toLongOrNull() ?: 7200L
                return OAuthFlowResult.Implicit(
                    accessToken = at,
                    openid = openid,
                    payToken = payToken,
                    expiresIn = expiresIn,
                )
            }
        }

        PROXY_HTM_REGEX.find(s)?.value?.let { url ->
            val frag = ChannelHttp.parseQuery(url.substringAfter('#', ""))
            val at = frag["access_token"].orEmpty().trim()
            if (at.isNotEmpty()) {
                return OAuthFlowResult.Implicit(
                    accessToken = at,
                    openid = frag["openid"].orEmpty().trim(),
                    payToken = frag["pay_token"].orEmpty(),
                    expiresIn = frag["expires_in"]?.toLongOrNull() ?: 7200L,
                )
            }
        }

        return null
    }

    private fun resolveOAuthFromRedirect(
        sigUrl: String,
        initCookies: Map<String, String>,
        pending: PendingQqQr,
    ): OAuthFlowResult? {
        var jar: MutableMap<String, String> = LinkedHashMap(initCookies)
        var curUrl = sigUrl.trim()
        var prevUrl = pending.xloginUrl.ifBlank { "https://xui.ptlogin2.qq.com/" }

        for (hop in 0 until 6) {
            if (curUrl.isBlank()) break
            extractOAuthResult(curUrl)?.let { return it }
            if (!curUrl.startsWith("http://", ignoreCase = true) &&
                !curUrl.startsWith("https://", ignoreCase = true)
            ) {
                break
            }
            if ((!jar["p_skey"].isNullOrBlank() || !jar["skey"].isNullOrBlank()) &&
                CONNECT_HOME_REGEX.containsMatchIn(curUrl)
            ) {
                break
            }

            val resp = runCatching {
                ChannelHttp.requestRaw(
                    urlStr = curUrl,
                    method = "GET",
                    headers = mapOf(
                        "User-Agent" to QQ_UA,
                        "Referer" to prevUrl,
                        "Cookie" to ChannelHttp.serializeCookies(jar),
                    ),
                    followRedirects = false,
                )
            }.getOrElse { err ->
                if (!jar["p_skey"].isNullOrBlank() || !jar["skey"].isNullOrBlank()) break
                throw err
            }
            jar = mergeNonEmptyCookies(jar, resp)

            val loc = resp.firstHeader("location").orEmpty()
            if (loc.isNotBlank()) {
                val resolvedLoc = resolveRelativeUrl(curUrl, loc)
                extractOAuthResult(resolvedLoc)?.let { return it }
                prevUrl = curUrl
                curUrl = resolvedLoc
                continue
            }

            val body = String(resp.bodyBytes, StandardCharsets.UTF_8)
            extractOAuthResult(body)?.let { return it }

            val nextUrl = extractHtmlRedirectUrl(body, curUrl)
            if (nextUrl.isNotBlank()) {
                extractOAuthResult(nextUrl)?.let { return it }
                prevUrl = curUrl
                curUrl = nextUrl
                continue
            }

            val formMatch = FORM_AUTHORIZE_REGEX.find(body)
            if (formMatch != null) {
                val actionUrl = resolveRelativeUrl(curUrl, formMatch.groupValues[1].replace("&amp;", "&"))
                val fields = LinkedHashMap<String, String>()
                for (inp in INPUT_TAG_REGEX.findAll(formMatch.groupValues[2])) {
                    val tag = inp.value
                    val name = INPUT_NAME_REGEX.find(tag)?.groupValues?.getOrNull(1).orEmpty()
                    val value = INPUT_VALUE_REGEX.find(tag)?.groupValues?.getOrNull(1).orEmpty()
                    if (name.isNotEmpty()) fields[name] = value
                }
                val keyForGtk = jar["p_skey"].orEmpty().ifBlank { jar["skey"].orEmpty() }
                if (fields["g_tk"].isNullOrBlank() && keyForGtk.isNotBlank()) {
                    fields["g_tk"] = gtk(keyForGtk).toString()
                }
                val postResp = ChannelHttp.requestRaw(
                    urlStr = actionUrl,
                    method = "POST",
                    headers = mapOf(
                        "User-Agent" to QQ_UA,
                        "Content-Type" to "application/x-www-form-urlencoded",
                        "Referer" to curUrl,
                        "Cookie" to ChannelHttp.serializeCookies(jar),
                    ),
                    body = ChannelHttp.encodeForm(fields).toByteArray(StandardCharsets.UTF_8),
                    followRedirects = false,
                )
                jar = mergeNonEmptyCookies(jar, postResp)
                val pLoc = postResp.firstHeader("location").orEmpty()
                val pBody = String(postResp.bodyBytes, StandardCharsets.UTF_8)
                extractOAuthResult(pLoc)?.let { return it }
                extractOAuthResult(pBody)?.let { return it }
                if (pLoc.startsWith("http://", ignoreCase = true) ||
                    pLoc.startsWith("https://", ignoreCase = true)
                ) {
                    prevUrl = actionUrl
                    curUrl = pLoc
                    continue
                }
            }
            break
        }

        val keyForGtk = jar["p_skey"].orEmpty().ifBlank { jar["skey"].orEmpty() }
        if (keyForGtk.isNotBlank()) {
            val postBody = ChannelHttp.encodeForm(
                linkedMapOf(
                    "response_type" to pending.responseType,
                    "client_id" to pending.clientId,
                    "redirect_uri" to "auth://tauth.qq.com/",
                    "scope" to "all",
                    "state" to "",
                    "switch" to "",
                    "from_ptlogin" to "1",
                    "src" to "1",
                    "update_auth" to "1",
                    "g_tk" to gtk(keyForGtk).toString(),
                    "auth_time" to System.currentTimeMillis().toString(),
                    "ui" to UUID.randomUUID().toString(),
                ),
            )
            val postResp = ChannelHttp.requestRaw(
                urlStr = "https://graph.qq.com/oauth2.0/authorize",
                method = "POST",
                headers = mapOf(
                    "User-Agent" to QQ_UA,
                    "Content-Type" to "application/x-www-form-urlencoded",
                    "Referer" to pending.mAuthUrl.ifBlank { "https://openmobile.qq.com/" },
                    "Cookie" to ChannelHttp.serializeCookies(jar),
                ),
                body = postBody.toByteArray(StandardCharsets.UTF_8),
                followRedirects = false,
            )
            val fLoc = postResp.firstHeader("location").orEmpty()
            val fBody = String(postResp.bodyBytes, StandardCharsets.UTF_8)
            extractOAuthResult(fLoc)?.let { return it }
            extractOAuthResult(fBody)?.let { return it }
        }
        return null
    }

    fun startQr(
        sessionKey: String,
        clientId: String,
        responseType: String,
        webFallbackUrl: String,
    ): QrStartResult {
        val aid = clientId.trim()
        require(aid.isNotEmpty()) { "缺少 QQ AppID 配置" }
        val mAuthUrl = "https://openmobile.qq.com/oauth2.0/m_authorize" +
            "?client_id=${ChannelHttp.quoteStrict(aid)}&scope=all" +
            "&redirect_uri=auth://tauth.qq.com/&style=qr&response_type=$responseType"

        val r1 = ChannelHttp.requestRaw(
            urlStr = mAuthUrl,
            method = "GET",
            headers = mapOf("User-Agent" to QQ_UA),
            followRedirects = false,
        )
        var cookies = mergeNonEmptyCookies(emptyMap(), r1)
        val loc1 = r1.firstHeader("location").orEmpty()
        val body1 = String(r1.bodyBytes, StandardCharsets.UTF_8)
        val xloginUrl = when {
            loc1.contains("xlogin") -> resolveRelativeUrl(mAuthUrl, loc1)
            else -> SRC_VAR_REGEX.find(body1)?.groupValues?.getOrNull(1)?.let { decodeJsEscapes(it) }.orEmpty()
        }
        if (xloginUrl.isBlank() || !xloginUrl.contains('?')) {
            throw IllegalStateException("QQ 授权页初始化失败")
        }
        val xloginQs = xloginUrl.substringAfter('?')

        val r2 = ChannelHttp.requestRaw(
            urlStr = xloginUrl,
            method = "GET",
            headers = mapOf(
                "User-Agent" to QQ_UA,
                "Referer" to mAuthUrl,
                "Cookie" to ChannelHttp.serializeCookies(cookies),
            ),
            followRedirects = false,
        )
        cookies = mergeNonEmptyCookies(cookies, r2)
        val body2 = String(r2.bodyBytes, StandardCharsets.UTF_8)
        val jsVer = PTUI_VER_REGEX.find(body2)?.groupValues?.getOrNull(1).orEmpty()

        val qrShowUrl = "https://ssl.ptlogin2.qq.com/ptqrshow?s=8&e=0&appid=716027609&type=1" +
            "&t=${Math.random()}&u1=http%3A%2F%2Fconnect.qq.com&daid=381" +
            "&pt_3rd_aid=${ChannelHttp.quoteStrict(aid)}"
        val r3 = ChannelHttp.requestRaw(
            urlStr = qrShowUrl,
            method = "GET",
            headers = mapOf(
                "User-Agent" to QQ_UA,
                "Referer" to xloginUrl,
                "Cookie" to ChannelHttp.serializeCookies(cookies),
            ),
            followRedirects = false,
        )
        cookies = mergeNonEmptyCookies(cookies, r3)
        val body3 = String(r3.bodyBytes, StandardCharsets.UTF_8)
        val cbJsonStr = PTUI_QRCODE_CB_REGEX.find(body3)?.groupValues?.getOrNull(1)
        val qrUrl = cbJsonStr?.let { runCatching { JSONObject(it).optString("qrcode") }.getOrNull() }.orEmpty().trim()
        val qrsig = cookies["qrsig"].orEmpty()
        if (qrUrl.isBlank() || qrsig.isBlank()) {
            throw IllegalStateException("获取 QQ 二维码失败")
        }

        pendingSessions[sessionKey] = PendingQqQr(
            clientId = aid,
            responseType = responseType,
            qrsig = qrsig,
            cookies = cookies,
            xloginUrl = xloginUrl,
            xloginQs = xloginQs,
            mAuthUrl = mAuthUrl,
            jsVer = jsVer,
        )

        return QrStartResult(
            qrText = qrUrl,
            webUrl = webFallbackUrl,
            appAuthUrl = "wtloginmqq://ptlogin/qlogin?qrcode=${ChannelHttp.quoteStrict(qrUrl)}" +
                "&schemacallback=${ChannelHttp.quoteStrict("neteaseios://")}",
            appAuthLabel = "QQ 一键授权",
            tip = "请使用 QQ 扫码，或点下方「QQ 一键授权」拉起本机 QQ，确认后切回本页即可",
        )
    }

    fun pollQr(sessionKey: String): PollOutcome {
        val pending = pendingSessions[sessionKey]
            ?: return PollOutcome.Expired("二维码会话已过期，请刷新二维码")

        val openLoginData = "${pending.xloginQs}&pt_flex=1"
        val pollUrl = buildString {
            append("https://ssl.ptlogin2.qq.com/ptqrlogin?u1=http%3A%2F%2Fconnect.qq.com")
            append("&from_ui=1&type=1&ptlang=2052")
            append("&ptqrtoken=").append(hash33(pending.qrsig))
            append("&daid=381&aid=716027609")
            append("&pt_3rd_aid=").append(ChannelHttp.quoteStrict(pending.clientId))
            append("&pt_openlogin_data=").append(ChannelHttp.quoteStrict(openLoginData))
            append("&device=2&ptopt=1&pt_uistyle=35")
            if (pending.jsVer.isNotBlank()) {
                append("&jsver=").append(ChannelHttp.quoteStrict(pending.jsVer))
            }
            append("&r=").append(Math.random())
        }

        val resp = ChannelHttp.requestRaw(
            urlStr = pollUrl,
            method = "GET",
            headers = mapOf(
                "User-Agent" to QQ_UA,
                "Referer" to pending.xloginUrl.ifBlank { "https://xui.ptlogin2.qq.com/" },
                "Cookie" to ChannelHttp.serializeCookies(pending.cookies),
            ),
            followRedirects = false,
        )
        val cookies = mergeNonEmptyCookies(pending.cookies, resp)
        val body = String(resp.bodyBytes, StandardCharsets.UTF_8)
        val cb = parsePtuiCb(body) ?: return PollOutcome.Pending
        val code = cb.getOrNull(0).orEmpty()
        when (code) {
            "66" -> return PollOutcome.Pending
            "67" -> return PollOutcome.Scanned
            "65", "68" -> {
                pendingSessions.remove(sessionKey)
                return PollOutcome.Expired(cb.getOrNull(4).orEmpty().ifBlank { "二维码已失效，请重新获取" })
            }
            "0" -> Unit
            else -> {
                pendingSessions.remove(sessionKey)
                return PollOutcome.Error(cb.getOrNull(4).orEmpty().ifBlank { "QQ 扫码失败 (code=$code)" })
            }
        }

        val sigUrl = cb.getOrNull(2).orEmpty()
        val cbNick = cb.getOrNull(5).orEmpty().trim()
        val oauth = resolveOAuthFromRedirect(sigUrl, cookies, pending)
        pendingSessions.remove(sessionKey)
        if (oauth == null) {
            return PollOutcome.Error("QQ 授权回调解析失败，请重试")
        }
        return PollOutcome.Authorized(oauth = oauth, callbackNick = cbNick)
    }

    fun cancelQr(sessionKey: String) {
        pendingSessions.remove(sessionKey)
    }
}
