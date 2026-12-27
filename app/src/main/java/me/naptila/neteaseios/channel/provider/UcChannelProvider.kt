package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.SmsAccountChoice
import me.naptila.neteaseios.channel.SmsLoginResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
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
    private val hostMap = mapOf(
        "unifiedAccount.sendSmsCode" to "sdk-account.9game.cn",
        "unifiedAccount.loginBySmsCode" to "sdk-account.9game.cn",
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
        val host = hostMap[service] ?: DEFAULT_HOST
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

    fun sendSms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
        countryCode: String = "86",
    ): Result<Unit> = runCatching {
        val m = mobile.trim()
        val cc = countryCode.trim().ifBlank { "86" }
        require(m.isNotEmpty()) { "请输入手机号" }
        val dev = initConfig(context, gameKey, config, force = false)
        val reqData = JSONObject().put("mobile", m).put("countryCode", cc)
        val res = callApi(config, dev, "unifiedAccount.sendSmsCode", reqData)
        val st = res.optJSONObject("state")
        if (st?.optInt("code", -1) == 1) return@runCatching
        if (dev.optString("si").isNotBlank()) {
            dev.put("rsaVer", INIT_RSA_VER)
            dev.put("rsaPubKeyB64", INIT_RSA_PUB_KEY_B64)
            dev.put("si", "")
            val reinit = initConfig(context, gameKey, config, force = true)
            val retry = callApi(config, reinit, "unifiedAccount.sendSmsCode", reqData)
            val st2 = retry.optJSONObject("state")
            if (st2?.optInt("code", -1) == 1) return@runCatching
            error(st2?.optString("msg").orEmpty().ifBlank { "发送失败 (code=${st2?.optInt("code", -1)})" })
        }
        error(st?.optString("msg").orEmpty().ifBlank { "发送失败 (code=${st?.optInt("code", -1)})" })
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
    ): SmsLoginResult = runCatching {
        val m = mobile.trim()
        val code = smsCode.trim()
        val cc = countryCode.trim().ifBlank { "86" }
        if (m.isEmpty() || code.isEmpty()) {
            return SmsLoginResult.Error("请输入手机号和验证码")
        }
        val dev = initConfig(context, gameKey, config, force = false)
        val reqData = JSONObject().apply {
            put("mobile", m)
            put("countryCode", cc)
            put("smsCode", code)
            put("loginType", 1)
            if (!serviceTicket.isNullOrBlank()) put("serviceTicket", serviceTicket)
            if (!accountId.isNullOrBlank()) put("accountId", accountId)
        }
        val res = callApi(config, dev, "unifiedAccount.loginBySmsCode", reqData)
        val st = res.optJSONObject("state")
        val sc = st?.optInt("code", -1) ?: -1
        if (sc == 214) {
            val d = res.optJSONObject("data") ?: JSONObject()
            val rawList = d.optJSONArray("accountList")
            val accounts = ArrayList<SmsAccountChoice>()
            if (rawList != null) {
                for (i in 0 until rawList.length()) {
                    val a = rawList.optJSONObject(i) ?: continue
                    val aid = a.optString("accountId")
                    if (aid.isBlank()) continue
                    val desc = a.optString("description").trim()
                    val rem = a.optString("accountRemark").trim()
                    val label = when {
                        desc.isNotEmpty() && rem.isNotEmpty() -> "$desc ($rem)"
                        desc.isNotEmpty() -> desc
                        rem.isNotEmpty() -> rem
                        else -> "账号 ${i + 1}"
                    }
                    accounts.add(SmsAccountChoice(aid, label))
                }
            }
            return SmsLoginResult.NeedSelectAccount(
                mobile = d.optString("mobile").ifBlank { m },
                sessionToken = d.optString("serviceTicket"),
                accounts = accounts,
            )
        }
        if (sc == 1) {
            val d = res.optJSONObject("data") ?: JSONObject()
            val sid = d.optString("sid").trim()
            val aid = d.optString("accountId").ifBlank { d.optString("ucid") }.trim()
            if (sid.isBlank() || aid.isBlank()) {
                return SmsLoginResult.Error("九游未返回有效 sid 或 accountId")
            }
            val timeout = d.optLong("timeout", 86400L)
            val nick = d.optString("nickName")
                .ifBlank { d.optString("userName") }
                .ifBlank { d.optString("mobile") }
                .ifBlank { aid }
            val cred = JSONObject().apply {
                put("sid", sid)
                put("accountId", aid)
                put("refreshToken", d.optString("refreshToken"))
                put("sidExpireTime", System.currentTimeMillis() / 1000L + timeout)
                put("nick", nick)
                put("updatedAt", System.currentTimeMillis())
            }
            ChannelStore.saveCredJson(context, gameKey, ChannelType.UC, cred)
            return SmsLoginResult.Success(nick)
        }
        SmsLoginResult.Error(st?.optString("msg").orEmpty().ifBlank { "登录失败 (code=$sc)" })
    }.getOrElse { err ->
        SmsLoginResult.Error(err.message ?: "请求异常")
    }

    private fun refreshLoginWithRetry(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        sid: String,
        refreshToken: String,
    ): JSONObject {
        val reqData = JSONObject().put("sid", sid).put("refreshToken", refreshToken)
        val dev = initConfig(context, gameKey, config, force = false)
        val first = runCatching { callApi(config, dev, "ucid.user.refreshLogin", reqData) }.getOrNull()
        val firstState = first?.optJSONObject("state")
        if (firstState?.optInt("code", -1) == 1) {
            return first
        }
        // Retry once after re-initializing RSA key & si (handles expired device session `si`)
        if (dev.optString("si").isNotBlank()) {
            dev.put("rsaVer", INIT_RSA_VER)
            dev.put("rsaPubKeyB64", INIT_RSA_PUB_KEY_B64)
            dev.put("si", "")
            val reinit = initConfig(context, gameKey, config, force = true)
            return callApi(config, reinit, "ucid.user.refreshLogin", reqData)
        }
        return first ?: callApi(config, dev, "ucid.user.refreshLogin", reqData)
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        forceRefresh: Boolean = false,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.UC) ?: return null
        var sid = cred.optString("sid")
        var aid = cred.optString("accountId")
        val refreshToken = cred.optString("refreshToken")
        if (sid.isBlank() && refreshToken.isBlank()) return null

        val now = System.currentTimeMillis() / 1000L
        val expireTime = cred.optLong("sidExpireTime", 0L)
        val isExpiredLocally = expireTime > 0L && now >= expireTime
        val needRefresh = forceRefresh || sid.isBlank() || aid.isBlank() || (expireTime > 0L && now >= expireTime - 300L)
        var diag = "cached"
        if (needRefresh && refreshToken.isNotBlank() && sid.isNotBlank()) {
            val res = runCatching {
                refreshLoginWithRetry(context, gameKey, config, sid, refreshToken)
            }.getOrNull()
            if (res != null) {
                val st = res.optJSONObject("state")
                val d = res.optJSONObject("data")
                if (st?.optInt("code", -1) == 1 && d != null && d.optString("sid").isNotBlank()) {
                    sid = d.optString("sid")
                    d.optString("accountId").ifBlank { d.optString("ucid") }.takeIf { it.isNotBlank() }?.let { aid = it }
                    d.optString("refreshToken").takeIf { it.isNotBlank() }?.let { cred.put("refreshToken", it) }
                    cred.put("sid", sid)
                    cred.put("accountId", aid)
                    cred.put("sidExpireTime", now + d.optLong("timeout", 86400L))
                    cred.put("updatedAt", System.currentTimeMillis())
                    ChannelStore.saveCredJson(context, gameKey, ChannelType.UC, cred)
                    diag = "rt_ok"
                } else if (forceRefresh || isExpiredLocally) {
                    return null
                }
            } else if (forceRefresh) {
                return null
            }
        } else if (forceRefresh) {
            return null
        }
        if (sid.isBlank() || aid.isBlank()) return null
        val dev = ensureDevice(context, gameKey)
        return ChannelSession(
            channel = ChannelType.UC,
            loginChannel = ChannelType.UC.loginChannel,
            appChannel = ChannelType.UC.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = aid,
            session = sid,
            udid = dev.optString("csid"),
            nick = cred.optString("nick").ifBlank { aid },
            extraSauth = mapOf(
                "get_access_token" to "1",
                "realname" to ChannelSession.REALNAME_ADULT_JSON,
            ),
            diag = diag,
        )
    }
}
