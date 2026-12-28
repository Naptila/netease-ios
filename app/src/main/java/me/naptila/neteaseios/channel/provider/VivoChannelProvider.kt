package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelSubAccount
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.QrPollResult
import me.naptila.neteaseios.channel.QrStartResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

internal object VivoChannelProvider {
    const val LOGIN_URL =
        "https://passport.vivo.com.cn/#/login?client_id=67&redirect_uri=https%3A%2F%2Fjoint.vivo.com.cn%2Fgame-subaccount-login%3Ffrom%3Dlogin"
    const val CALLBACK_PREFIX = "https://joint.vivo.com.cn/game-subaccount-login"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/105.0.0.0 Safari/537.36 Edg/105.0.1343.27"
    private const val GET_BASE_URL = "https://joint.vivo.com.cn/h5/union/get"
    private const val USE_URL = "https://joint.vivo.com.cn/h5/union/use"

    private const val PASSPORT_BASE_URL = "https://passport.vivo.com.cn"
    private const val PASSPORT_AUTH_URL =
        "https://passport.vivo.com.cn/v3/web/login/authorize?client_id=67&redirect_uri=https%3A%2F%2Fjoint.vivo.com.cn%2Fgame-subaccount-login%3Ffrom%3Dlogin"
    private const val QR_RSA_SPKI =
        "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAgF21fulwAZs3l6ru8M2f" +
            "LPDO9Y4+0zOF0Dblz7nOmrGYGDIpcPwegNYLvpQrcFq2YjfCzVF+n1xd+k8hiYxd" +
            "wggp9oiB9UCN4MLr+qOZXtWKxBJDQAOn3w+tu0SwGwKsONI+CDGtF5l5yfjAunTY" +
            "wLduc3aqZjPmo2UXbGdGqrGbxPS5lY3/kZykce+i+txO7vYfJevHYyg5eaOGfpjN" +
            "8/666L60mv+Xpqd272c3VcbjbYW5ZJCljhZnHR+cPeAyn6P5encb0afQhoyz0LnA" +
            "RiRP51C9Nv4avG/RbGgD2o4asbaEXJ6zPgDxRE4e34EkhGM46XcmmJeQSA54LSJ4" +
            "3QIDAQAB"
    private const val QR_AES_IV_STR = "16-Bytes--String"

    private data class SubFetchResult(
        val data: JSONObject?,
        val cookies: MutableMap<String, String>,
        val code: Int? = null,
        val msg: String = "",
        val httpStatus: Int = 0,
    )

    private data class PendingVivoQr(
        val scanCodeNum: String,
        @Volatile var stage: String = "scan",
        @Volatile var cookies: MutableMap<String, String> = LinkedHashMap(),
        @Volatile var nickName: String = "",
        @Volatile var openId: String = "",
    )

    private val pendingQr = ConcurrentHashMap<String, PendingVivoQr>()

    private fun sleepQuietly(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }

    private fun fetchSubAccounts(
        gamePackage: String,
        cookies: Map<String, String>,
    ): SubFetchResult {
        val url = "$GET_BASE_URL?gamePackage=${ChannelHttp.quoteStrict(gamePackage)}"
        val resp = ChannelHttp.request(
            urlStr = url,
            method = "GET",
            headers = mapOf(
                "Cookie" to ChannelHttp.serializeCookies(cookies),
                "User-Agent" to USER_AGENT,
            ),
        )
        val merged = ChannelHttp.mergeSetCookies(cookies, resp.setCookies)
        val json = runCatching { JSONObject(resp.body) }.getOrNull()
        val code = if (json != null && json.has("code")) json.optInt("code", -1) else null
        val data = if (code == 0) json?.optJSONObject("data") else null
        return SubFetchResult(
            data = data,
            cookies = merged,
            code = code,
            msg = json?.optString("msg").orEmpty(),
            httpStatus = resp.statusCode,
        )
    }

    private fun fetchSubAccountsWithRetry(
        gamePackage: String,
        cookies: Map<String, String>,
    ): SubFetchResult {
        var curCookies: MutableMap<String, String> = LinkedHashMap(cookies)
        var last = SubFetchResult(data = null, cookies = curCookies)
        for (attempt in 0 until 2) {
            if (attempt > 0) sleepQuietly(500L)
            val res = runCatching { fetchSubAccounts(gamePackage, curCookies) }.getOrElse { err ->
                SubFetchResult(
                    data = null,
                    cookies = curCookies,
                    msg = err.message.orEmpty(),
                )
            }
            curCookies = res.cookies
            val subs = res.data?.optJSONArray("subAccounts")
            if (res.data != null && subs != null && subs.length() > 0) {
                return res
            }
            last = res
        }
        return last
    }

    private fun useSubAccount(
        gamePackage: String,
        cookies: Map<String, String>,
        subOpenId: String,
    ): Pair<String, MutableMap<String, String>> {
        val resp = ChannelHttp.request(
            urlStr = USE_URL,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "Cookie" to ChannelHttp.serializeCookies(cookies),
                "User-Agent" to USER_AGENT,
            ),
            body = ChannelHttp.encodeForm(
                mapOf(
                    "noLoading" to "true",
                    "subOpenId" to subOpenId,
                    "gamePackage" to gamePackage,
                ),
            ),
        )
        val merged = ChannelHttp.mergeSetCookies(cookies, resp.setCookies)
        val json = runCatching { JSONObject(resp.body) }.getOrNull()
        val token = if (json?.optInt("code", -1) == 0) json.optString("data") else ""
        return token to merged
    }

    private fun useSubAccountWithRetry(
        gamePackage: String,
        cookies: Map<String, String>,
        subOpenId: String,
    ): Pair<String, MutableMap<String, String>> {
        val (firstToken, firstCookies) = runCatching {
            useSubAccount(gamePackage, cookies, subOpenId)
        }.getOrElse { "" to LinkedHashMap(cookies) }
        if (firstToken.isNotBlank()) return firstToken to firstCookies
        sleepQuietly(300L)
        return runCatching {
            useSubAccount(gamePackage, firstCookies, subOpenId)
        }.getOrElse { "" to firstCookies }
    }

    // ── QR Login (Passport SafePost) ────────────────────────────────────

    private fun passportSafePost(
        path: String,
        params: Map<String, String>,
        cookies: Map<String, String>,
    ): Pair<JSONObject, MutableMap<String, String>> {
        val ts = System.currentTimeMillis()
        val full = LinkedHashMap<String, String>(params.size + 8)
        full.putAll(params)
        full["countryCode"] = "CN"
        full["deviceType"] = "pc"
        full["timeStamp"] = ts.toString()
        full["nounce"] = ChannelCrypto.md5Hex("$ts${ChannelCrypto.randomInt(1000)}")
        full["locale"] = "zh_CN"
        full["authcookie"] = "1"
        full["e"] = "3"
        full["msminv"] = "26060500"

        val aesKeyStr = ChannelCrypto.randomHex(16)
        val aesKey = aesKeyStr.toByteArray(StandardCharsets.UTF_8)
        val aesIv = QR_AES_IV_STR.toByteArray(StandardCharsets.UTF_8)
        val plainBytes = ChannelHttp.encodeForm(full).toByteArray(StandardCharsets.UTF_8)
        val encData = ChannelCrypto.bytesToHex(ChannelCrypto.aes128CbcEncrypt(plainBytes, aesKey, aesIv))
        val encKey = Base64.encodeToString(
            ChannelCrypto.rsaPkcs1v15Encrypt(aesKey, QR_RSA_SPKI),
            Base64.NO_WRAP,
        )
        val body = ChannelHttp.encodeForm(
            linkedMapOf(
                "encData" to encData,
                "encKey" to encKey,
                "encVer" to "1_1_2",
            ),
        )
        val headers = linkedMapOf(
            "Content-Type" to "application/x-www-form-urlencoded",
            "Origin" to PASSPORT_BASE_URL,
            "Referer" to "$PASSPORT_BASE_URL/",
            "X-Requested-With" to "XMLHttpRequest",
            "User-Agent" to USER_AGENT,
        )
        val cookieStr = ChannelHttp.serializeCookies(cookies)
        if (cookieStr.isNotBlank()) headers["Cookie"] = cookieStr

        val resp = ChannelHttp.request("$PASSPORT_BASE_URL$path", "POST", headers, body)
        val mergedCookies = ChannelHttp.mergeSetCookies(cookies, resp.setCookies)
        val raw = resp.body.trim()
        val data = when {
            raw.startsWith("enc:") -> {
                val dec = ChannelCrypto.aes128CbcDecrypt(
                    ChannelCrypto.hexToBytes(raw.substring(4)),
                    aesKey,
                    aesIv,
                )
                JSONObject(String(dec, StandardCharsets.UTF_8))
            }
            raw.startsWith("{") -> JSONObject(raw)
            else -> JSONObject()
        }
        return data to mergedCookies
    }

    fun startQr(gameKey: String, config: ChannelConfig): QrStartResult {
        require(config.get("package_name").isNotBlank()) { "当前游戏缺少 VIVO 包名配置" }
        val (d, cookies) = passportSafePost(
            path = "/pass/QRCode/login/generateQRCode",
            params = mapOf("QRCodeScene" to "pcLogin"),
            cookies = emptyMap(),
        )
        val code = d.optInt("code", -1)
        val scanCodeNum = d.optJSONObject("data")?.optString("scanCodeNum").orEmpty().trim()
        if (code != 0 || scanCodeNum.isBlank()) {
            val msg = d.optString("msg").ifBlank { "code=$code" }
            throw IllegalStateException("VIVO 二维码获取失败：$msg")
        }
        pendingQr[gameKey] = PendingVivoQr(
            scanCodeNum = scanCodeNum,
            stage = "scan",
            cookies = cookies,
        )
        return QrStartResult(
            qrText = scanCodeNum,
            webUrl = LOGIN_URL,
            tip = "请打开“设置”>“vivo账号”扫码登录，或点下方「网页登录」",
        )
    }

    fun pollQr(context: Context, gameKey: String, config: ChannelConfig): QrPollResult {
        val pending = pendingQr[gameKey]
            ?: return QrPollResult.Expired("二维码会话已过期，请刷新二维码")
        val gamePackage = config.get("package_name")
        if (gamePackage.isBlank()) {
            pendingQr.remove(gameKey)
            return QrPollResult.Error("当前游戏缺少 VIVO 包名配置")
        }

        if (pending.stage != "confirm") {
            val (d, cookies) = passportSafePost(
                path = "/pass/QRCode/login/checkQRCodeState",
                params = mapOf("scanCodeNum" to pending.scanCodeNum),
                cookies = pending.cookies,
            )
            pending.cookies = cookies
            val code = d.optInt("code", -1)
            return when (code) {
                15015 -> QrPollResult.Pending("等待扫码确认…")
                15016 -> {
                    pendingQr.remove(gameKey)
                    QrPollResult.Expired("二维码已过期，请重新生成")
                }
                0 -> {
                    pending.stage = "confirm"
                    val dataObj = d.optJSONObject("data")
                    dataObj?.optString("nickName")?.takeIf { it.isNotBlank() }?.let { pending.nickName = it }
                    dataObj?.optString("openid")?.takeIf { it.isNotBlank() }?.let { pending.openId = it }
                    QrPollResult.Scanned("已扫码，请在手机端确认登录…")
                }
                else -> {
                    pendingQr.remove(gameKey)
                    QrPollResult.Error("VIVO 扫码状态查询失败：${d.optString("msg").ifBlank { "code=$code" }}")
                }
            }
        }

        val (cd, cookiesAfterConfirm) = passportSafePost(
            path = "/pass/QRCode/login/checkUserConfirm",
            params = mapOf(
                "scanCodeNum" to pending.scanCodeNum,
                "rememberMe" to "true",
                "clientId" to "67",
            ),
            cookies = pending.cookies,
        )
        var cookies = cookiesAfterConfirm
        val cCode = cd.optInt("code", -1)
        if (cCode == 15021) {
            pending.cookies = cookies
            return QrPollResult.Scanned("已扫码，请在手机端确认登录…")
        }
        if (cCode == 15016 || cCode == 15022) {
            pendingQr.remove(gameKey)
            return QrPollResult.Expired(
                if (cCode == 15022) "已在手机端取消登录，请重新生成二维码" else "二维码已过期，请重新生成",
            )
        }
        if (cCode != 0) {
            pendingQr.remove(gameKey)
            return QrPollResult.Error("VIVO 扫码确认失败：${cd.optString("msg").ifBlank { "code=$cCode" }}")
        }

        var authOpenId = pending.openId.ifBlank {
            cd.optJSONObject("data")?.optString("openid").orEmpty()
        }
        var info = fetchSubAccounts(gamePackage, cookies)
        cookies = info.cookies
        val hasSubs = info.data?.optJSONArray("subAccounts")?.let { it.length() > 0 } == true
        if (!hasSubs) {
            runCatching {
                val ar = ChannelHttp.requestRaw(
                    urlStr = PASSPORT_AUTH_URL,
                    method = "GET",
                    headers = mapOf(
                        "Referer" to "$PASSPORT_BASE_URL/",
                        "User-Agent" to USER_AGENT,
                        "Cookie" to ChannelHttp.serializeCookies(cookies),
                    ),
                    followRedirects = false,
                )
                val arSetCookies = ar.headers.entries
                    .firstOrNull { it.key.equals("set-cookie", ignoreCase = true) }
                    ?.value
                    .orEmpty()
                cookies = ChannelHttp.mergeSetCookies(cookies, arSetCookies)
                val loc = ar.firstHeader("location").orEmpty()
                if (loc.contains("openid=")) {
                    val q = ChannelHttp.parseQuery(loc.substringAfter('?', ""))
                    q["openid"]?.takeIf { it.isNotBlank() }?.let { authOpenId = it }
                }
                if (loc.startsWith("http://", ignoreCase = true) || loc.startsWith("https://", ignoreCase = true)) {
                    val cb = runCatching {
                        ChannelHttp.request(
                            urlStr = loc,
                            method = "GET",
                            headers = mapOf(
                                "Referer" to "$PASSPORT_BASE_URL/",
                                "User-Agent" to USER_AGENT,
                                "Cookie" to ChannelHttp.serializeCookies(cookies),
                            ),
                        )
                    }.getOrNull()
                    if (cb != null) {
                        cookies = ChannelHttp.mergeSetCookies(cookies, cb.setCookies)
                    }
                }
            }
            info = fetchSubAccountsWithRetry(gamePackage, cookies)
            cookies = info.cookies
        }

        val data = info.data
        val rawSubs = data?.optJSONArray("subAccounts")
        if (data == null || rawSubs == null || rawSubs.length() == 0) {
            pendingQr.remove(gameKey)
            val detail = buildString {
                if (info.code != null) append("code=${info.code}")
                if (info.msg.isNotBlank()) {
                    if (isNotEmpty()) append(" ")
                    append(info.msg)
                }
            }.ifBlank { "请确认游戏包名参数正确" }
            return QrPollResult.Error("VIVO 扫码成功但拉取小号失败 ($detail)")
        }

        val nick = saveFetchedAccount(
            context = context,
            gameKey = gameKey,
            gamePackage = gamePackage,
            data = data,
            fallbackOpenId = authOpenId,
            fallbackNick = pending.nickName,
            initialCookies = cookies,
        )
        pendingQr.remove(gameKey)
        return QrPollResult.Success(nick)
    }

    fun cancelQr(gameKey: String) {
        pendingQr.remove(gameKey)
    }

    // ── WebView Callback Login ──────────────────────────────────────────

    fun handleCallback(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        callbackUrl: String,
        cookieHeader: String?,
    ): String {
        val uri = Uri.parse(callbackUrl)
        val openidParam = uri.getQueryParameter("openid").orEmpty()
        val initialCookies = ChannelHttp.parseCookieString(cookieHeader)
        // Fetch callback URL once so any Set-Cookie from joint.vivo.com.cn is merged
        val cbResp = runCatching {
            ChannelHttp.request(
                urlStr = callbackUrl,
                method = "GET",
                headers = buildMap {
                    put("User-Agent", USER_AGENT)
                    if (initialCookies.isNotEmpty()) put("Cookie", ChannelHttp.serializeCookies(initialCookies))
                },
            )
        }.getOrNull()
        var cookies = if (cbResp != null) {
            ChannelHttp.mergeSetCookies(initialCookies, cbResp.setCookies)
        } else {
            initialCookies
        }

        val gamePackage = config.get("package_name")
        val info = fetchSubAccountsWithRetry(gamePackage, cookies)
        cookies = info.cookies
        val data = info.data
            ?: throw IllegalStateException("VIVO 登录成功但拉取小号列表失败，请确认游戏包名参数正确")
        return saveFetchedAccount(
            context = context,
            gameKey = gameKey,
            gamePackage = gamePackage,
            data = data,
            fallbackOpenId = openidParam,
            fallbackNick = "",
            initialCookies = cookies,
        )
    }

    private fun saveFetchedAccount(
        context: Context,
        gameKey: String,
        gamePackage: String,
        data: JSONObject,
        fallbackOpenId: String,
        fallbackNick: String,
        initialCookies: MutableMap<String, String>,
    ): String {
        val rawSubs = data.optJSONArray("subAccounts") ?: JSONArray()
        val subs = ArrayList<ChannelSubAccount>()
        for (i in 0 until rawSubs.length()) {
            val item = rawSubs.optJSONObject(i) ?: continue
            val subId = item.optString("subOpenId")
            if (subId.isNotBlank()) {
                subs.add(ChannelSubAccount(subId, item.optString("nickName", "默认帐号")))
            }
        }
        if (subs.isEmpty()) {
            throw IllegalStateException("未找到可用的 VIVO 小号")
        }

        val resolvedOpenId = data.optString("openId").ifBlank { fallbackOpenId }
        val prev = ChannelStore.loadCredJsonForAccount(
            context,
            gameKey,
            ChannelType.VIVO,
            resolvedOpenId.ifBlank { subs.first().id },
        )
        val prevSubId = prev?.optString("subOpenId").orEmpty()
        val chosen = subs.firstOrNull { it.id == prevSubId } ?: subs.first()
        val (openToken, cookies) = useSubAccountWithRetry(gamePackage, initialCookies, chosen.id)

        val subsJson = JSONArray().apply {
            for (s in subs) {
                put(JSONObject().put("subOpenId", s.id).put("nickName", s.label))
            }
        }
        val mainNick = data.optString("nickName")
            .ifBlank { fallbackNick }
            .ifBlank { resolvedOpenId }
        val displayNick = if (mainNick.isNotBlank()) "$mainNick-${chosen.label}" else chosen.label
        val cred = JSONObject().apply {
            put("openId", resolvedOpenId)
            put("mainNick", mainNick)
            put("nick", displayNick)
            put("subOpenId", chosen.id)
            put("openToken", openToken)
            put("subAccounts", subsJson)
            put("cookies", ChannelHttp.cookiesToJson(cookies))
            put("udid", prev?.optString("udid").orEmpty().ifBlank { ChannelCrypto.randomHex(32) })
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.VIVO, cred)
        return displayNick
    }

    fun selectSubAccount(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        subOpenId: String,
    ): Boolean {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.VIVO) ?: return false
        val cookies = ChannelHttp.jsonToCookies(cred.optJSONObject("cookies"))
        val (openToken, merged) = useSubAccount(config.get("package_name"), cookies, subOpenId)
        if (openToken.isBlank()) return false

        val subs = cred.optJSONArray("subAccounts")
        var subNick = subOpenId
        if (subs != null) {
            for (i in 0 until subs.length()) {
                val obj = subs.optJSONObject(i) ?: continue
                if (obj.optString("subOpenId") == subOpenId) {
                    subNick = obj.optString("nickName", subOpenId)
                    break
                }
            }
        }
        val mainNick = cred.optString("mainNick").ifBlank { cred.optString("nick").substringBefore('-') }
        cred.put("subOpenId", subOpenId)
        cred.put("openToken", openToken)
        cred.put("nick", "$mainNick-$subNick")
        cred.put("cookies", ChannelHttp.cookiesToJson(merged))
        cred.put("updatedAt", System.currentTimeMillis())
        ChannelStore.saveCredJson(context, gameKey, ChannelType.VIVO, cred)
        return true
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        forceRefresh: Boolean = false,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.VIVO) ?: return null
        val subOpenId = cred.optString("subOpenId")
        var cookies = ChannelHttp.jsonToCookies(cred.optJSONObject("cookies"))
        if (subOpenId.isBlank() || cookies.isEmpty()) return null

        val gamePackage = config.get("package_name")
        if (forceRefresh && gamePackage.isNotBlank()) {
            runCatching {
                val res = fetchSubAccounts(gamePackage, cookies)
                cookies = res.cookies
                val data = res.data
                if (data != null) {
                    val rawSubs = data.optJSONArray("subAccounts")
                    if (rawSubs != null && rawSubs.length() > 0) {
                        val subsJson = JSONArray()
                        var activeSubLabel = ""
                        for (i in 0 until rawSubs.length()) {
                            val item = rawSubs.optJSONObject(i) ?: continue
                            val id = item.optString("subOpenId")
                            if (id.isNotBlank()) {
                                val label = item.optString("nickName", "默认帐号")
                                subsJson.put(JSONObject().put("subOpenId", id).put("nickName", label))
                                if (id == subOpenId) activeSubLabel = label
                            }
                        }
                        if (subsJson.length() > 0) {
                            cred.put("subAccounts", subsJson)
                            val mainNick = data.optString("nickName")
                                .ifBlank { cred.optString("mainNick") }
                            if (mainNick.isNotBlank()) {
                                cred.put("mainNick", mainNick)
                                if (activeSubLabel.isNotBlank()) {
                                    cred.put("nick", "$mainNick-$activeSubLabel")
                                }
                            }
                        }
                    }
                }
            }
        }

        var openToken = cred.optString("openToken")
        var diag = "cached"
        runCatching {
            val (refreshedToken, merged) = useSubAccount(gamePackage, cookies, subOpenId)
            if (refreshedToken.isNotBlank()) {
                openToken = refreshedToken
                cred.put("openToken", openToken)
                cred.put("cookies", ChannelHttp.cookiesToJson(merged))
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.VIVO, cred)
                diag = "use_ok"
            }
        }
        if (openToken.isBlank()) return null

        val udid = cred.optString("udid").ifBlank { ChannelCrypto.randomHex(32) }
        return ChannelSession(
            channel = ChannelType.VIVO,
            loginChannel = ChannelType.VIVO.loginChannel,
            appChannel = ChannelType.VIVO.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = subOpenId,
            session = openToken,
            udid = udid,
            nick = cred.optString("nick").ifBlank { subOpenId },
            diag = diag,
        )
    }
}
