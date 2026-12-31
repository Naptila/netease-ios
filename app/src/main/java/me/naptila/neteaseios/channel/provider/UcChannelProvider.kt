package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.SmsLoginResult
import me.naptila.neteaseios.channel.SmsSendResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.proxy.ProxyDebugFlags
import me.naptila.neteaseios.proxy.ProxyLog
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

internal object UcChannelProvider {
    private const val APP_ID = "17"
    private const val CLIENT_SDK_VER = "9.8.1.4"
    private const val INIT_RSA_VER = 1
    private const val INIT_RSA_PUB_KEY_B64 =
        "MFwwDQYJKoZIhvcNAQEBBQADSwAwSAJBAKjnX9Dkb4gVT2PbXg9QLPUS" +
            "moOQndKra4wfGwub16R/zjdqLJgDo6DisetD4diIw/1gjdSU+6nCEaiK" +
            "+5a9F/8CAwEAAQ=="
    private const val DEFAULT_HOST = "sdk.9game.cn"
    private const val ACCOUNT_HOST = "sdk-account.9game.cn"
    private const val RECHECK_CALLBACK_URL = "http://mikasa.ackerman/login/onRecheckSuccess"
    private val RECHECK_CALLBACK_REGEX =
        Regex("^https?://mikasa\\.ackerman/login/onRecheckSuccess(?:[?#].*)?$", RegexOption.IGNORE_CASE)
    private val REDIRECT_URI_PARAM_REGEX = Regex("([?&])redirect_uri=[^&#]*", RegexOption.IGNORE_CASE)
    private val hostMap = mapOf(
        "unifiedAccount.sendSmsCode" to ACCOUNT_HOST,
        "unifiedAccount.loginBySmsCode" to ACCOUNT_HOST,
    )

    private fun ensureDevice(context: Context, gameKey: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "uc")
        if (prev.optString("androidId").isNotBlank() && prev.optString("utdid").isNotBlank() && prev.optString("csid").isNotBlank()) {
            return prev
        }
        val dev = JSONObject().apply {
            put("androidId", prev.optString("androidId").ifBlank { ChannelCrypto.randomHex(16) })
            put("utdid", prev.optString("utdid").ifBlank { ChannelCrypto.randomHex(24) })
            put("csid", prev.optString("csid").ifBlank { UUID.randomUUID().toString() })
            put("firstInstallTime", prev.optLong("firstInstallTime", System.currentTimeMillis()))
            put("rsaVer", prev.optInt("rsaVer", INIT_RSA_VER))
            put("rsaPubKeyB64", prev.optString("rsaPubKeyB64").ifBlank { INIT_RSA_PUB_KEY_B64 })
            put("werewolf", prev.optString("werewolf"))
            put("si", prev.optString("si"))
        }
        ChannelStore.saveDeviceJson(context, gameKey, "uc", dev)
        return dev
    }

    private fun buildClientData(dev: JSONObject): JSONObject {
        fun md5Upper(s: String): String =
            ChannelCrypto.md5Hex(s.ifEmpty { "ffffffffffffffff" }).uppercase(Locale.US)
        val mikasa = md5Upper("")
        val sola = md5Upper("")
        val ackerman = md5Upper(dev.optString("androidId"))
        val kaisa = md5Upper(dev.optString("csid"))
        val uya = md5Upper(dev.optString("utdid"))
        val ex = listOf(
            "werewolf:${dev.optString("werewolf")}",
            "orient:L",
            "sola:$sola",
            "csid:${dev.optString("csid")}",
            "netType:-2",
            "bssid:02:00:00:00:00:00",
            "utdid:${dev.optString("utdid")}",
            "net_id:-1",
            "imsi:",
            "osId:${dev.optString("androidId")}",
            "resY:1080",
            "resX:1920",
            "ssid:<unknown ssid>",
            "mac:",
            "kaisa:$kaisa",
            "ackerman:$ackerman",
            "imei:",
            "mikasa:$mikasa",
            "model:Pixel 6",
            "mobi:",
            "net:wifi",
            "uya:$uya",
            "oaId:null",
        ).joinToString("|")
        return JSONObject().apply {
            put("ex", ex)
            put("fr", "API Level-33 - Google Pixel 6-13")
            put("os", "android")
            put("si", dev.optString("si"))
            put("ve", CLIENT_SDK_VER)
            put("mve", CLIENT_SDK_VER)
            put("appId", APP_ID)
            put("apiLevel", 33)
            put("ssid", "<unknown ssid>")
        }
    }

    private fun buildGameData(config: ChannelConfig, dev: JSONObject): JSONObject =
        JSONObject().apply {
            put("cpId", 0)
            put("gameId", config.getInt("uc_game_id", 0))
            put("channelId", "")
            put("serverId", 0)
            put("serverName", "")
            put("roleId", "")
            put("roleName", "")
            put("roleLevel", "")
            put("zoneId", "")
            put("zoneName", "")
            put("apkChannelId", "")
            put("versionCode", config.getInt("version_code", 100))
            put("versionName", config.get("version_name", "1.0.0"))
            put("brandId", "JY")
            put("firstInstallTime", dev.optLong("firstInstallTime", System.currentTimeMillis()))
            put("packType", "net")
            put("sign", "")
            put("runtimeType", "")
        }

    private fun callApi(config: ChannelConfig, dev: JSONObject, service: String, data: JSONObject): JSONObject {
        val pubB64 = dev.optString("rsaPubKeyB64").ifBlank { INIT_RSA_PUB_KEY_B64 }
        val aesKey = ChannelCrypto.randomBytes(16)
        val aesIv = ChannelCrypto.randomBytes(16)
        val body = JSONObject().apply {
            put("id", System.currentTimeMillis())
            put("service", service)
            put("data", data)
            put("game", buildGameData(config, dev))
            put("client", buildClientData(dev))
        }
        val plainBytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        val encPayload = JSONObject().apply {
            put("k", Base64.encodeToString(ChannelCrypto.rsaPkcs1v15Encrypt(aesKey, pubB64), Base64.NO_WRAP))
            put("i", Base64.encodeToString(ChannelCrypto.rsaPkcs1v15Encrypt(aesIv, pubB64), Base64.NO_WRAP))
            put("d", Base64.encodeToString(ChannelCrypto.aes128CbcEncrypt(plainBytes, aesKey, aesIv), Base64.NO_WRAP))
            put("v", dev.optInt("rsaVer", INIT_RSA_VER))
        }
        val host = hostMap[service]
            ?: if (service.startsWith("unifiedAccount.")) ACCOUNT_HOST else DEFAULT_HOST
        // UC SDK API requires plain HTTP (HTTPS resets connection)
        val url = "http://$host/ng/client/$service?ver=0&df=adat&os=android"
        val resp = ChannelHttp.request(
            urlStr = url,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "User-Agent" to "okhttp/\${project.version}",
                "Host" to host,
            ),
            body = encPayload.toString(),
        )
        val rawJson = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val code = rawJson.optInt("c", -1)
        val encD = rawJson.optString("d")
        if (encD.isBlank()) {
            return JSONObject().put("code", code).put("state", JSONObject())
        }
        val decBytes = ChannelCrypto.aes128CbcDecrypt(Base64.decode(encD, Base64.DEFAULT), aesKey, aesIv)
        val result = JSONObject(String(decBytes, StandardCharsets.UTF_8))
        result.put("code", code)
        return result
    }

    private fun initConfig(context: Context, gameKey: String, config: ChannelConfig, force: Boolean): JSONObject {
        val dev = ensureDevice(context, gameKey)
        if (!force && dev.optString("si").isNotBlank()) return dev
        runCatching {
            val skRes = callApi(config, dev, "system.getSecurityKey", JSONObject())
            val state = skRes.optJSONObject("state")
            val data = skRes.optJSONObject("data")
            if (state?.optInt("code", -1) == 1 && data != null) {
                val secKey = data.optString("securityKey")
                val bar = secKey.indexOf('|')
                if (bar > 0) {
                    val ver = secKey.substring(0, bar).toIntOrNull()
                    val b64 = secKey.substring(bar + 1)
                    if (ver != null && b64.isNotBlank()) {
                        // Validate key before saving
                        ChannelCrypto.rsaPkcs1v15Encrypt(ByteArray(16), b64)
                        dev.put("rsaVer", ver)
                        dev.put("rsaPubKeyB64", b64)
                    }
                }
                val wf = data.optString("device").ifBlank { data.optString("crcCode") }
                if (wf.isNotBlank()) dev.put("werewolf", wf)
            }
        }
        val siRes = callApi(config, dev, "si.apply", JSONObject())
        val siState = siRes.optJSONObject("state")
        val siData = siRes.optJSONObject("data")
        if (siState?.optInt("code", -1) == 1 && siData != null) {
            val si = siData.optString("si")
            if (si.isNotBlank()) dev.put("si", si)
        }
        ChannelStore.saveDeviceJson(context, gameKey, "uc", dev)
        return dev
    }

    private fun callApiWithSessionRetry(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        service: String,
        reqData: JSONObject,
    ): Pair<JSONObject, JSONObject> {
        val dev = initConfig(context, gameKey, config, force = false)
        val first = runCatching { callApi(config, dev, service, reqData) }.getOrNull()
        if (first?.optJSONObject("state")?.optInt("code", -1) == 1) {
            return first to dev
        }
        if (dev.optString("si").isNotBlank()) {
            dev.put("rsaVer", INIT_RSA_VER)
            dev.put("rsaPubKeyB64", INIT_RSA_PUB_KEY_B64)
            dev.put("si", "")
            val reinit = initConfig(context, gameKey, config, force = true)
            return callApi(config, reinit, service, reqData) to reinit
        }
        return (first ?: callApi(config, dev, service, reqData)) to dev
    }

    private fun JSONObject.optCleanString(key: String): String {
        if (isNull(key)) return ""
        val value = optString(key, "").trim()
        return if (value.equals("null", ignoreCase = true)) "" else value
    }

    // ── Sub-Account Helpers ─────────────────────────────────────────────

    private fun formatAidLabel(a: JSONObject?, idx: Int): String {
        if (a == null) return "小号 ${idx + 1}"
        val rem = a.optCleanString("accountRemark")
        val desc = a.optCleanString("description")
        val sub = a.optCleanString("subDescription")
        val alias = a.optCleanString("accountAlias")
        var rolePart = ""
        val roleInfoRaw = a.optCleanString("accountRoleInfo")
        if (roleInfoRaw.startsWith("{")) {
            runCatching {
                val ri = JSONObject(roleInfoRaw)
                val rParts = listOf(
                    ri.optCleanString("zoneName"),
                    ri.optCleanString("roleName"),
                    ri.optCleanString("roleLevel").takeIf { it.isNotEmpty() }?.let { "Lv.$it" }.orEmpty(),
                ).filter { it.isNotEmpty() }
                if (rParts.isNotEmpty()) rolePart = rParts.joinToString(" ")
            }
        }
        val parts = ArrayList<String>()
        for (p in listOf(rem, desc, sub, rolePart, alias)) {
            if (p.isNotEmpty() && p !in parts) parts.add(p)
        }
        if (parts.isEmpty()) {
            return a.optCleanString("accountId").ifBlank { "小号 ${idx + 1}" }
        }
        return parts.take(2).joinToString(" · ")
    }

    private fun normalizeAidList(rawList: List<JSONObject>): JSONArray {
        val out = JSONArray()
        val seen = HashSet<String>()
        for (a in rawList) {
            val id = a.optCleanString("accountId")
            if (id.isEmpty() || !seen.add(id)) continue
            out.put(
                JSONObject()
                    .put("subOpenId", id)
                    .put("nickName", formatAidLabel(a, out.length())),
            )
        }
        return out
    }

    private fun jsonArrayToObjects(arr: JSONArray?): MutableList<JSONObject> {
        val out = ArrayList<JSONObject>()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { out.add(it) }
        }
        return out
    }

    private fun findSubLabel(subAccounts: JSONArray?, accountId: String): String {
        if (subAccounts == null || accountId.isBlank()) return ""
        for (i in 0 until subAccounts.length()) {
            val item = subAccounts.optJSONObject(i) ?: continue
            if (item.optCleanString("subOpenId") == accountId) {
                return item.optCleanString("nickName")
            }
        }
        return ""
    }

    private fun fetchAllSubAccounts(
        config: ChannelConfig,
        dev: JSONObject,
        serviceTicket: String,
        initialList: JSONArray? = null,
        initialTotal: Int = 0,
    ): JSONArray {
        val st = serviceTicket.trim()
        val allRaw = jsonArrayToObjects(initialList)
        var total = initialTotal
        if (st.isEmpty() || st.equals("null", ignoreCase = true)) return normalizeAidList(allRaw)

        if (allRaw.isEmpty()) {
            runCatching {
                val r1 = callApi(
                    config,
                    dev,
                    "unifiedAccount.loginAccountSwitch",
                    JSONObject().put("serviceTicket", st),
                )
                val stCode = r1.optJSONObject("state")?.optInt("code", -1) ?: -1
                val stMsg = r1.optJSONObject("state")?.optCleanString("msg").orEmpty()
                if (stCode == 1) {
                    val d = r1.optJSONObject("data")
                    if (d != null) {
                        val list = jsonArrayToObjects(d.optJSONArray("accountList"))
                        allRaw.addAll(list)
                        total = d.optInt("totalCount", allRaw.size)
                        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                            ProxyLog.add("[DBG][UC] loginAccountSwitch ok: list=${list.size}, total=$total, dataKeys=${d.keys().asSequence().toList()}")
                        }
                    }
                } else if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                    ProxyLog.add("[DBG][UC] loginAccountSwitch fail: code=$stCode, msg=$stMsg, rawCode=${r1.optInt("code", -1)}")
                }
            }.onFailure { err ->
                if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                    ProxyLog.add("[DBG][UC] loginAccountSwitch ex: ${err.javaClass.simpleName}: ${err.message}")
                }
            }
        }
        if (allRaw.size <= 1) {
            runCatching {
                val rp1 = callApi(
                    config,
                    dev,
                    "unifiedAccount.pageQueryGameAccount",
                    JSONObject()
                        .put("serviceTicket", st)
                        .put("page", 1)
                        .put("size", 10),
                )
                val stCode = rp1.optJSONObject("state")?.optInt("code", -1) ?: -1
                val stMsg = rp1.optJSONObject("state")?.optCleanString("msg").orEmpty()
                if (stCode == 1) {
                    val d = rp1.optJSONObject("data")
                    if (d != null) {
                        val list = jsonArrayToObjects(d.optJSONArray("accountList"))
                        allRaw.addAll(list)
                        val tc = d.optInt("totalCount", 0)
                        if (tc > total) total = tc
                        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                            ProxyLog.add("[DBG][UC] pageQuery(1) ok: list=${list.size}, total=$tc, dataKeys=${d.keys().asSequence().toList()}")
                        }
                    }
                } else if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                    ProxyLog.add("[DBG][UC] pageQuery(1) fail: code=$stCode, msg=$stMsg, rawCode=${rp1.optInt("code", -1)}")
                }
            }.onFailure { err ->
                if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                    ProxyLog.add("[DBG][UC] pageQuery(1) ex: ${err.javaClass.simpleName}: ${err.message}")
                }
            }
        }
        var page = 2
        while (page <= 5 && ((total > allRaw.size) || (total == 0 && allRaw.size >= (page - 1) * 10))) {
            val rp = runCatching {
                callApi(
                    config,
                    dev,
                    "unifiedAccount.pageQueryGameAccount",
                    JSONObject()
                        .put("serviceTicket", st)
                        .put("page", page)
                        .put("size", 10),
                )
            }.getOrNull()
            if (rp?.optJSONObject("state")?.optInt("code", -1) != 1) break
            val d = rp.optJSONObject("data") ?: break
            val more = jsonArrayToObjects(d.optJSONArray("accountList"))
            val tc = d.optInt("totalCount", 0)
            if (tc > 0) total = tc
            if (more.isEmpty()) break
            allRaw.addAll(more)
            if (more.size < 10) break
            page++
        }
        return normalizeAidList(allRaw)
    }

    private fun buildLoginByServiceTicketReq(
        serviceTicket: String,
        accountId: String,
        refreshToken: String,
    ): JSONObject = JSONObject().apply {
        put("clusterCode", "")
        put("serviceTicket", serviceTicket)
        put("accountId", accountId)
        put("silent", false)
        if (refreshToken.isNotBlank()) put("refreshToken", refreshToken)
    }

    fun switchSubAccount(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        targetAccountId: String,
    ): Result<String> = runCatching {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.UC)
            ?: error("当前未登录九游账号")
        val sub = targetAccountId.trim()
        require(sub.isNotEmpty()) { "目标小号无效" }
        val savedSt = cred.optCleanString("serviceTicket")
        require(savedSt.isNotEmpty()) { "当前账号缺少长效票据，请重新短信登录一次以启用免短信切小号" }

        val req = buildLoginByServiceTicketReq(savedSt, sub, cred.optCleanString("refreshToken"))
        val (res, _) = callApiWithSessionRetry(
            context = context,
            gameKey = gameKey,
            config = config,
            service = "unifiedAccount.loginByServiceTicket",
            reqData = req,
        )
        val st = res.optJSONObject("state")
        val d = res.optJSONObject("data") ?: JSONObject()
        val newSid = d.optCleanString("sid")
        if (st?.optInt("code", -1) != 1 || newSid.isEmpty()) {
            error(st?.optCleanString("msg").orEmpty().ifBlank { "切小号失败 (code=${st?.optInt("code", -1)})" })
        }

        val now = System.currentTimeMillis() / 1000L
        val aid = d.optCleanString("accountId").ifBlank { d.optCleanString("ucid") }.ifBlank { sub }
        val subAccounts = cred.optJSONArray("subAccounts")
        val subLabel = findSubLabel(subAccounts, aid)
            .ifBlank { findSubLabel(subAccounts, sub) }
            .ifBlank {
                d.optJSONObject("accountInfo")?.let { formatAidLabel(it, 0) }.orEmpty()
            }
            .ifBlank { aid }
        val baseNick = cred.optCleanString("mobile")
            .ifBlank { d.optCleanString("mobile") }
            .ifBlank { cred.optCleanString("passportKey") }
        val nick = if (baseNick.isNotEmpty() && baseNick != subLabel) "$baseNick-$subLabel" else subLabel

        cred.put("sid", newSid)
        cred.put("accountId", aid)
        d.optCleanString("refreshToken").takeIf { it.isNotBlank() }?.let { cred.put("refreshToken", it) }
        d.optCleanString("serviceTicket").takeIf { it.isNotBlank() }?.let { cred.put("serviceTicket", it) }
        cred.put("sidExpireTime", now + d.optLong("timeout", 86400L))
        cred.put("nick", nick)
        cred.put("updatedAt", System.currentTimeMillis())
        ChannelStore.saveCredJson(context, gameKey, ChannelType.UC, cred)
        nick
    }

    // ── Security Recheck Helpers ────────────────────────────────────────

    private fun isRecheckCode(code: Int): Boolean = code == 112 || code == 113 || code == 213

    private fun appendRecheckRedirectUri(rawUrl: String): String {
        val u = rawUrl.trim()
        if (u.isEmpty()) return ""
        val enc = URLEncoder.encode(RECHECK_CALLBACK_URL, "UTF-8")
        if (REDIRECT_URI_PARAM_REGEX.containsMatchIn(u)) {
            return REDIRECT_URI_PARAM_REGEX.replace(u, "$1redirect_uri=$enc")
        }
        val hashIdx = u.indexOf('#')
        val base = if (hashIdx >= 0) u.substring(0, hashIdx) else u
        val hash = if (hashIdx >= 0) u.substring(hashIdx) else ""
        val sep = if (base.contains('?')) "&" else "?"
        return "$base${sep}redirect_uri=$enc$hash"
    }

    private fun extractRecheckUrl(res: JSONObject): String {
        val d = res.optJSONObject("data") ?: return ""
        val rawUrl = d.optCleanString("authUrl").ifBlank { d.optCleanString("auth_url") }
        return if (rawUrl.isNotBlank()) appendRecheckRedirectUri(rawUrl) else ""
    }

    fun isRecheckCallbackUrl(url: String?): Boolean {
        val u = url?.trim().orEmpty()
        return u.isNotEmpty() && RECHECK_CALLBACK_REGEX.matches(u)
    }

    fun extractRecheckAuthCode(callbackUrl: String): String {
        val normalized = callbackUrl.replace('#', '?')
        val uri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return ""
        for (key in listOf("auth_code", "authCode", "token", "st", "code")) {
            val v = uri.getQueryParameter(key)?.trim().orEmpty()
            if (v.isNotBlank()) return v
        }
        return ""
    }

    // ── SMS Login ───────────────────────────────────────────────────────

    fun sendSms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
        countryCode: String = "86",
        authCode: String? = null,
    ): SmsSendResult = runCatching {
        val m = mobile.trim()
        val cc = countryCode.trim().ifBlank { "86" }
        val ac = authCode?.trim().orEmpty()
        if (m.isEmpty()) return SmsSendResult.Error("请输入手机号")

        val dev = initConfig(context, gameKey, config, force = false)
        val reqData = JSONObject().apply {
            put("mobile", m)
            put("countryCode", cc)
            if (ac.isNotEmpty()) put("authCode", ac)
        }
        val first = callApi(config, dev, "unifiedAccount.sendSmsCode", reqData)
        val st1 = first.optJSONObject("state")
        val sc1 = st1?.optInt("code", -1) ?: -1
        if (sc1 == 1) return SmsSendResult.Sent()
        if (isRecheckCode(sc1)) {
            val authUrl = extractRecheckUrl(first)
            if (authUrl.isNotBlank()) {
                ProxyLog.add("[UC] 触发二次安全验证 (send_sms, code=$sc1)")
                return SmsSendResult.NeedRecheck(
                    authUrl = authUrl,
                    message = st1?.optCleanString("msg").orEmpty().ifBlank { "触发九游二次安全验证" },
                )
            }
            return SmsSendResult.Error("触发九游安全风控(code=$sc1)，未返回验证地址，请稍后重试")
        }

        if (dev.optString("si").isNotBlank() && ac.isEmpty()) {
            dev.put("rsaVer", INIT_RSA_VER)
            dev.put("rsaPubKeyB64", INIT_RSA_PUB_KEY_B64)
            dev.put("si", "")
            val reinit = initConfig(context, gameKey, config, force = true)
            val retry = callApi(config, reinit, "unifiedAccount.sendSmsCode", reqData)
            val st2 = retry.optJSONObject("state")
            val sc2 = st2?.optInt("code", -1) ?: -1
            if (sc2 == 1) return SmsSendResult.Sent()
            if (isRecheckCode(sc2)) {
                val authUrl = extractRecheckUrl(retry)
                if (authUrl.isNotBlank()) {
                    ProxyLog.add("[UC] 触发二次安全验证 (send_sms, code=$sc2)")
                    return SmsSendResult.NeedRecheck(
                        authUrl = authUrl,
                        message = st2?.optCleanString("msg").orEmpty().ifBlank { "触发九游二次安全验证" },
                    )
                }
                return SmsSendResult.Error("触发九游安全风控(code=$sc2)，未返回验证地址，请稍后重试")
            }
            return SmsSendResult.Error(st2?.optCleanString("msg").orEmpty().ifBlank { "发送失败 (code=$sc2)" })
        }

        SmsSendResult.Error(st1?.optCleanString("msg").orEmpty().ifBlank { "发送失败 (code=$sc1)" })
    }.getOrElse { err ->
        SmsSendResult.Error(err.message ?: "发送失败")
    }

    fun loginBySms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
        smsCode: String,
        countryCode: String = "86",
        serviceTicket: String? = null,
        accountId: String? = null,
        authCode: String? = null,
    ): SmsLoginResult = runCatching {
        val m = mobile.trim()
        val code = smsCode.trim()
        val cc = countryCode.trim().ifBlank { "86" }
        val ac = authCode?.trim().orEmpty()
        if (m.isEmpty() || code.isEmpty()) {
            return SmsLoginResult.Error("请输入手机号和验证码")
        }
        val dev = initConfig(context, gameKey, config, force = false)
        val reqData = JSONObject().apply {
            put("mobile", m)
            put("countryCode", cc)
            put("smsCode", code)
            put("loginType", 1)
            if (ac.isNotEmpty()) put("authCode", ac)
            if (!serviceTicket.isNullOrBlank()) put("serviceTicket", serviceTicket)
            if (!accountId.isNullOrBlank()) put("accountId", accountId)
        }
        var res = callApi(config, dev, "unifiedAccount.loginBySmsCode", reqData)
        var st = res.optJSONObject("state")
        var sc = st?.optInt("code", -1) ?: -1
        var preSubs = JSONArray()
        var st214 = ""
        var mob214 = m

        if (sc == 214) {
            val d214 = res.optJSONObject("data") ?: JSONObject()
            st214 = d214.optCleanString("serviceTicket")
            mob214 = d214.optCleanString("mobile").ifBlank { m }
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                val initLen = d214.optJSONArray("accountList")?.length() ?: -1
                ProxyLog.add("[DBG][UC] loginBySmsCode -> 214: hasSt=${st214.isNotBlank()}, initList=$initLen, total=${d214.optInt("totalCount", -1)}, keys=${d214.keys().asSequence().toList()}")
            }
            preSubs = fetchAllSubAccounts(
                config = config,
                dev = dev,
                serviceTicket = st214,
                initialList = d214.optJSONArray("accountList"),
                initialTotal = d214.optInt("totalCount", 0),
            )
            if (preSubs.length() == 0) {
                return SmsLoginResult.Error("未获取到可用的九游小号列表")
            }
            val prevCred = ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.UC, mob214)
                ?: ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.UC, m)
            val prevAid = prevCred?.optCleanString("accountId").orEmpty()
            var targetAid = preSubs.optJSONObject(0)?.optCleanString("subOpenId").orEmpty()
            if (prevAid.isNotBlank()) {
                for (i in 0 until preSubs.length()) {
                    val candidate = preSubs.optJSONObject(i)?.optCleanString("subOpenId").orEmpty()
                    if (candidate == prevAid) {
                        targetAid = candidate
                        break
                    }
                }
            }
            res = callApi(
                config,
                dev,
                "unifiedAccount.loginBySmsCode",
                JSONObject().apply {
                    put("mobile", m)
                    put("countryCode", cc)
                    put("smsCode", code)
                    put("loginType", 1)
                    put("serviceTicket", st214)
                    put("accountId", targetAid)
                },
            )
            st = res.optJSONObject("state")
            sc = st?.optInt("code", -1) ?: -1
        }

        if (sc == 1) {
            val d = res.optJSONObject("data") ?: JSONObject()
            val sid = d.optCleanString("sid")
            val aid = d.optCleanString("accountId").ifBlank { d.optCleanString("ucid") }
            if (sid.isBlank() || aid.isBlank()) {
                return SmsLoginResult.Error("九游未返回有效 sid 或 accountId")
            }
            val timeout = d.optLong("timeout", 86400L)
            val savedSt = d.optCleanString("serviceTicket").ifBlank { st214 }
            val mob = d.optCleanString("mobile").ifBlank { mob214 }.ifBlank { m }
            val passportKey = mob.ifBlank { d.optCleanString("localId") }.ifBlank { aid }

            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                ProxyLog.add("[DBG][UC] loginBySmsCode -> 1: hasSt=${savedSt.isNotBlank()}, stFrom214=${st214.isNotBlank()}, preSubs=${preSubs.length()}, dataKeys=${d.keys().asSequence().toList()}")
            }
            var subAccounts = if (savedSt.isNotBlank()) {
                fetchAllSubAccounts(config, dev, savedSt)
            } else {
                JSONArray()
            }
            if (preSubs.length() > subAccounts.length()) {
                subAccounts = preSubs
            }
            if (subAccounts.length() == 0) {
                val acctInfo = d.optJSONObject("accountInfo")
                if (acctInfo != null && acctInfo.optCleanString("accountId").isNotBlank()) {
                    subAccounts = normalizeAidList(listOf(acctInfo))
                }
            }
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                ProxyLog.add("[DBG][UC] loginBySms final subAccounts=${subAccounts.length()}, gameId=${config.getInt("uc_game_id", 0)}")
            }

            val subLabel = findSubLabel(subAccounts, aid)
                .ifBlank { d.optJSONObject("accountInfo")?.let { formatAidLabel(it, 0) }.orEmpty() }
            val baseNick = mob
                .ifBlank { d.optCleanString("nickName") }
                .ifBlank { d.optCleanString("userName") }
                .ifBlank { aid }
            val nick = if (subLabel.isNotEmpty() && subLabel != baseNick) "$baseNick-$subLabel" else baseNick

            val cred = JSONObject().apply {
                put("sid", sid)
                put("accountId", aid)
                put("passportKey", passportKey)
                put("mobile", mob)
                put("refreshToken", d.optCleanString("refreshToken"))
                put("serviceTicket", savedSt)
                put("subAccounts", subAccounts)
                put("sidExpireTime", System.currentTimeMillis() / 1000L + timeout)
                put("nick", nick)
                put("updatedAt", System.currentTimeMillis())
            }
            ChannelStore.saveCredJson(context, gameKey, ChannelType.UC, cred)
            return SmsLoginResult.Success(nick)
        }
        if (isRecheckCode(sc)) {
            val authUrl = extractRecheckUrl(res)
            if (authUrl.isNotBlank()) {
                ProxyLog.add("[UC] 触发二次安全验证 (login, code=$sc)")
                return SmsLoginResult.NeedRecheck(
                    authUrl = authUrl,
                    message = st?.optCleanString("msg").orEmpty().ifBlank { "触发九游二次安全验证" },
                )
            }
            return SmsLoginResult.Error("触发九游安全风控(code=$sc)，未返回验证地址，请稍后重试")
        }
        SmsLoginResult.Error(st?.optCleanString("msg").orEmpty().ifBlank { "登录失败 (code=$sc)" })
    }.getOrElse { err ->
        SmsLoginResult.Error(err.message ?: "请求异常")
    }

    // ── Session Preparation & Dual-Tier Renewal ─────────────────────────

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        forceRefresh: Boolean = false,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.UC) ?: return null
        var sid = cred.optCleanString("sid")
        var aid = cred.optCleanString("accountId")
        var refreshToken = cred.optCleanString("refreshToken")
        var serviceTicket = cred.optCleanString("serviceTicket")
        if (sid.isBlank() && refreshToken.isBlank() && serviceTicket.isBlank()) return null

        val now = System.currentTimeMillis() / 1000L
        val expireTime = cred.optLong("sidExpireTime", 0L)
        val isExpiredLocally = expireTime > 0L && now >= expireTime
        val needRefresh = forceRefresh || sid.isBlank() || aid.isBlank() || (expireTime > 0L && now >= expireTime - 300L)
        var diag = "cached"
        var refreshed = false
        var activeDev: JSONObject? = null

        if (needRefresh) {
            if (refreshToken.isNotBlank() && sid.isNotBlank()) {
                val outcome = runCatching {
                    callApiWithSessionRetry(
                        context = context,
                        gameKey = gameKey,
                        config = config,
                        service = "ucid.user.refreshLogin",
                        reqData = JSONObject().put("sid", sid).put("refreshToken", refreshToken),
                    )
                }.getOrNull()
                if (outcome != null) {
                    val (res, devUsed) = outcome
                    activeDev = devUsed
                    val st = res.optJSONObject("state")
                    val d = res.optJSONObject("data")
                    if (st?.optInt("code", -1) == 1 && d != null && d.optCleanString("sid").isNotBlank()) {
                        sid = d.optCleanString("sid")
                        d.optCleanString("accountId").ifBlank { d.optCleanString("ucid") }.takeIf { it.isNotBlank() }?.let { aid = it }
                        d.optCleanString("refreshToken").takeIf { it.isNotBlank() }?.let { refreshToken = it }
                        d.optCleanString("serviceTicket").takeIf { it.isNotBlank() }?.let { serviceTicket = it }
                        cred.put("sid", sid)
                        cred.put("accountId", aid)
                        cred.put("refreshToken", refreshToken)
                        if (serviceTicket.isNotBlank()) cred.put("serviceTicket", serviceTicket)
                        cred.put("sidExpireTime", now + d.optLong("timeout", 86400L))
                        cred.put("updatedAt", System.currentTimeMillis())
                        refreshed = true
                        diag = "rt_ok"
                    }
                }
            }
            if (!refreshed && serviceTicket.isNotBlank() && aid.isNotBlank()) {
                val outcome = runCatching {
                    callApiWithSessionRetry(
                        context = context,
                        gameKey = gameKey,
                        config = config,
                        service = "unifiedAccount.loginByServiceTicket",
                        reqData = buildLoginByServiceTicketReq(serviceTicket, aid, refreshToken),
                    )
                }.getOrNull()
                if (outcome != null) {
                    val (res, devUsed) = outcome
                    activeDev = devUsed
                    val st = res.optJSONObject("state")
                    val d = res.optJSONObject("data")
                    if (st?.optInt("code", -1) == 1 && d != null && d.optCleanString("sid").isNotBlank()) {
                        sid = d.optCleanString("sid")
                        d.optCleanString("accountId").ifBlank { d.optCleanString("ucid") }.takeIf { it.isNotBlank() }?.let { aid = it }
                        d.optCleanString("refreshToken").takeIf { it.isNotBlank() }?.let { refreshToken = it }
                        d.optCleanString("serviceTicket").takeIf { it.isNotBlank() }?.let { serviceTicket = it }
                        cred.put("sid", sid)
                        cred.put("accountId", aid)
                        cred.put("refreshToken", refreshToken)
                        if (serviceTicket.isNotBlank()) cred.put("serviceTicket", serviceTicket)
                        cred.put("sidExpireTime", now + d.optLong("timeout", 86400L))
                        cred.put("updatedAt", System.currentTimeMillis())
                        refreshed = true
                        diag = "st_ok"
                    }
                }
            }
            if (refreshed && forceRefresh) {
                if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                    ProxyLog.add("[DBG][UC] prepareSession(forceRefresh): diag=$diag, hasSt=${serviceTicket.isNotBlank()}, gameId=${config.getInt("uc_game_id", 0)}")
                }
                if (serviceTicket.isNotBlank()) {
                    runCatching {
                        val dev = activeDev ?: initConfig(context, gameKey, config, force = false)
                        val subs = fetchAllSubAccounts(config, dev, serviceTicket)
                        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                            ProxyLog.add("[DBG][UC] prepareSession(forceRefresh) fetched subs=${subs.length()}")
                        }
                        if (subs.length() > 0) {
                            cred.put("subAccounts", subs)
                            val subLabel = findSubLabel(subs, aid)
                            val baseNick = cred.optCleanString("mobile").ifBlank { cred.optCleanString("passportKey") }
                            if (subLabel.isNotBlank()) {
                                cred.put("nick", if (baseNick.isNotBlank() && baseNick != subLabel) "$baseNick-$subLabel" else subLabel)
                            }
                        }
                    }
                }
            }
            if (refreshed) {
                ChannelStore.saveCredJson(context, gameKey, ChannelType.UC, cred)
            } else if (forceRefresh || isExpiredLocally) {
                return null
            }
        }

        if (sid.isBlank() || aid.isBlank()) return null
        val dev = activeDev ?: ensureDevice(context, gameKey)
        return ChannelSession(
            channel = ChannelType.UC,
            loginChannel = config.get("login_channel", ChannelType.UC.loginChannel),
            appChannel = config.get("app_channel", ChannelType.UC.loginChannel),
            sdkVersion = config.sdkVersion,
            uid = aid,
            session = sid,
            udid = dev.optCleanString("utdid").ifBlank { dev.optCleanString("androidId") },
            nick = cred.optCleanString("nick").ifBlank { aid },
            extraSauth = mapOf("realname" to ChannelSession.REALNAME_ADULT_JSON),
            diag = diag,
        )
    }
}
