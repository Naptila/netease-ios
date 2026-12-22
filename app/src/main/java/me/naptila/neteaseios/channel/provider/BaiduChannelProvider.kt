package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

internal object BaiduChannelProvider {
    const val LOGIN_URL =
        "https://wappass.baidu.com/passport/?login&tpl=gamesdk&u=https%3A%2F%2Fwww.baidu.com%2F"

    private const val BD_CALL_URL = "https://mg.baidu.com/member-union/game/call"
    private const val BD_GETUINFO_URL = "https://passport.baidu.com/v2/sapi/center/getuinfo"
    private const val GP_THIRD_LOGIN_URL = "https://partner.guopan.cn/gamesdk/thirdlogin/"

    private const val DEFAULT_BD_RSA_MOD =
        "897BC3F618C3E9E17EB4FA64F8BD67AAB94314297B57BF1A2081606F0040C728" +
            "5BCF1C47F5F344C36D0FE2B2320DCF595EDA59703BC3649DFBE0F53FED341885"
    private const val DEFAULT_SAPI_APP_ID = "1"
    private const val DEFAULT_SAPI_APP_KEY = "23273d35ebb6c1bc21c693bf693ad402"
    private const val DEFAULT_SAPI_TPL = "gamesdk"
    private const val BD_SDK_VERSION = "1.9.0.5"
    private const val BD_SAPI_VERSION = "9.6.4.12"
    private const val GP_BRIDGE_SDK_VERSION = "4.0.2"
    private const val GP_CHANNEL_ID = "100"
    private const val GP_CMD_3RD_LOGIN = 1001

    private data class BdHandshakeSession(
        val callUrl: String,
        val sessionIdBytes: ByteArray,
        val aesKey: ByteArray,
        val sapiAppId: String,
        val sapiAppKey: String,
        val sapiTpl: String,
    )

    private data class SapiUserInfo(
        val userId: String,
        val userName: String,
        val displayName: String,
    )

    private data class BdGameLoginResult(
        val bdUid: String,
        val accessToken: String,
        val userName: String,
        val displayName: String,
        val accountId: String,
        val autoLoginSign: String,
    )

    private data class GpThirdLoginResult(
        val gpUin: String,
        val gpToken: String,
        val gpUserName: String,
    )

    private fun ensureDevice(context: Context, gameKey: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "baidu")
        if (prev.optString("udid").isNotBlank() &&
            prev.optString("imei").isNotBlank() &&
            prev.optString("cuid").isNotBlank()
        ) {
            return prev
        }
        val dev = JSONObject().apply {
            put("udid", UUID.randomUUID().toString())
            put("imei", "86${ChannelCrypto.randomDigits(13)}")
            put("cuid", ChannelCrypto.randomHex(32).uppercase(Locale.US))
            put("model", "ALN-AL00")
            put("brand", "huawei")
        }
        ChannelStore.saveDeviceJson(context, gameKey, "baidu", dev)
        return dev
    }

    fun completeWebLogin(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        bduss: String,
        ptoken: String = "",
    ): String {
        val cleanBduss = bduss.trim()
        require(cleanBduss.isNotBlank()) { "未捕获到百度登录态 (BDUSS)" }

        val bdAppId = config.get("bd_app_id").trim().toLongOrNull()
            ?: error("缺少百度 App ID")
        val bdAppKey = config.get("bd_app_key").trim()
        require(bdAppKey.isNotBlank()) { "缺少百度 App Key" }
        val gpAppId = config.get("gp_app_id").trim()
        val gpAppKey = config.get("gp_app_key").trim()
        val gpPid = config.getInt("gp_pid")
        require(gpAppId.isNotBlank() && gpAppKey.length == 16 && gpPid > 0) {
            "缺少百度渠道联运参数"
        }
        val verName = config.get("version_name", "2026.1105.2156")
        val verCode = config.getInt("version_code", 263092156)

        val dev = ensureDevice(context, gameKey)
        val hs = bdHandshake(bdAppId, bdAppKey, verName, verCode, dev)
        val sapiInfo = fetchSapiUserInfo(cleanBduss, ptoken.trim(), hs, dev)
        val loginUserName = sapiInfo.userName.ifBlank { sapiInfo.displayName }.ifBlank { sapiInfo.userId }
        val bdLogin = bdLoginWithBduss(
            bdAppId = bdAppId,
            hs = hs,
            bduss = cleanBduss,
            userName = loginUserName,
            baiduUid = sapiInfo.userId,
        )
        val gpLogin = gpThirdLogin(
            gpAppId = gpAppId,
            gpAppKey = gpAppKey,
            gpPid = gpPid,
            bdUid = bdLogin.bdUid,
            bdAccessToken = bdLogin.accessToken,
            versionName = verName,
            versionCode = verCode,
            dev = dev,
        )

        val nick = sapiInfo.displayName
            .ifBlank { bdLogin.displayName }
            .ifBlank { sapiInfo.userName }
            .ifBlank { bdLogin.userName }
            .ifBlank { gpLogin.gpUin }

        // Keep multi-account credentials isolated per account ID
        ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.BAIDU, gpLogin.gpUin)
        val cred = JSONObject().apply {
            put("gpUin", gpLogin.gpUin)
            put("gpToken", gpLogin.gpToken)
            put("gpUserName", gpLogin.gpUserName)
            put("bdUid", bdLogin.bdUid)
            put("bdAccessToken", bdLogin.accessToken)
            put("bdAccountId", bdLogin.accountId)
            put("bdAutoLoginSign", bdLogin.autoLoginSign)
            put("baiduUid", sapiInfo.userId)
            put("baiduUserName", loginUserName)
            put("bduss", cleanBduss)
            if (ptoken.isNotBlank()) put("ptoken", ptoken.trim())
            put("nick", nick)
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.BAIDU, cred)
        return nick
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.BAIDU) ?: return null
        val bdAppId = config.get("bd_app_id").trim().toLongOrNull() ?: return null
        val bdAppKey = config.get("bd_app_key").trim()
        val gpAppId = config.get("gp_app_id").trim()
        val gpAppKey = config.get("gp_app_key").trim()
        val gpPid = config.getInt("gp_pid")
        if (bdAppKey.isBlank() || gpAppId.isBlank() || gpAppKey.length != 16 || gpPid <= 0) {
            return null
        }
        val verName = config.get("version_name", "2026.1105.2156")
        val verCode = config.getInt("version_code", 263092156)
        val dev = ensureDevice(context, gameKey)

        var gpUin = cred.optString("gpUin")
        var gpToken = cred.optString("gpToken")
        var nick = cred.optString("nick")
        var diag = "bd_cached"

        val bdAccountId = cred.optString("bdAccountId")
        val bdAutoLoginSign = cred.optString("bdAutoLoginSign")
        val baiduUserName = cred.optString("baiduUserName")
        val baiduUid = cred.optString("baiduUid")
        val bduss = cred.optString("bduss")

        val refreshedBd: BdGameLoginResult? = runCatching {
            val hs = bdHandshake(bdAppId, bdAppKey, verName, verCode, dev)
            val fromAuto = if (bdAccountId.isNotBlank() && bdAutoLoginSign.isNotBlank()) {
                runCatching {
                    bdAutoLogin(
                        bdAppId = bdAppId,
                        hs = hs,
                        accountId = bdAccountId,
                        autoLoginSign = bdAutoLoginSign,
                        userName = baiduUserName,
                    )
                }.getOrNull()
            } else {
                null
            }
            if (fromAuto != null) {
                diag = "bd_auto_ok"
                fromAuto
            } else if (bduss.isNotBlank() && baiduUid.isNotBlank()) {
                val fromBduss = bdLoginWithBduss(
                    bdAppId = bdAppId,
                    hs = hs,
                    bduss = bduss,
                    userName = baiduUserName.ifBlank { baiduUid },
                    baiduUid = baiduUid,
                )
                diag = "bd_bduss_ok"
                fromBduss
            } else {
                null
            }
        }.getOrNull()

        if (refreshedBd != null) {
            val gpRes = runCatching {
                gpThirdLogin(
                    gpAppId = gpAppId,
                    gpAppKey = gpAppKey,
                    gpPid = gpPid,
                    bdUid = refreshedBd.bdUid,
                    bdAccessToken = refreshedBd.accessToken,
                    versionName = verName,
                    versionCode = verCode,
                    dev = dev,
                )
            }.getOrNull()
            if (gpRes != null) {
                gpUin = gpRes.gpUin
                gpToken = gpRes.gpToken
                if (nick.isBlank()) {
                    nick = refreshedBd.displayName.ifBlank { refreshedBd.userName }.ifBlank { gpUin }
                }
                cred.put("gpUin", gpUin)
                cred.put("gpToken", gpToken)
                cred.put("gpUserName", gpRes.gpUserName)
                cred.put("bdUid", refreshedBd.bdUid)
                cred.put("bdAccessToken", refreshedBd.accessToken)
                cred.put("bdAccountId", refreshedBd.accountId)
                cred.put("bdAutoLoginSign", refreshedBd.autoLoginSign)
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.BAIDU, cred)
            }
        }

        if (gpUin.isBlank() || gpToken.isBlank()) return null

        return ChannelSession(
            channel = ChannelType.BAIDU,
            loginChannel = ChannelType.BAIDU.loginChannel,
            appChannel = ChannelType.BAIDU.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = gpUin,
            session = gpToken,
            udid = dev.optString("udid"),
            nick = nick.ifBlank { gpUin },
            extraSauth = mapOf(
                "realname" to ChannelSession.REALNAME_ADULT_JSON,
            ),
            diag = diag,
        )
    }

    // ── Stage 1: Baidu Passport getuinfo ────────────────────────────────

    private fun fetchSapiUserInfo(
        bduss: String,
        ptoken: String,
        hs: BdHandshakeSession,
        dev: JSONObject,
    ): SapiUserInfo {
        val cuid = dev.optString("cuid")
        val params = LinkedHashMap<String, String>()
        params["appid"] = hs.sapiAppId
        params["bduss"] = bduss
        params["client"] = "android"
        params["clientfrom"] = "native"
        params["clientid"] = cuid
        params["cuid"] = cuid
        if (ptoken.isNotBlank()) {
            params["ptoken"] = ptoken
        }
        params["sdk_version"] = BD_SAPI_VERSION
        params["sdkversion"] = BD_SAPI_VERSION
        params["tpl"] = hs.sapiTpl
        params["sig"] = calculateSapiSig(params, hs.sapiAppKey)

        val form = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val resp = ChannelHttp.request(
            urlStr = BD_GETUINFO_URL,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "User-Agent" to "Sapi_${BD_SAPI_VERSION}_Android",
            ),
            body = form,
        )
        if (resp.statusCode != 200) {
            error("读取百度账号信息失败 (HTTP ${resp.statusCode})")
        }
        val root = JSONObject(resp.body)
        val errno = root.optInt("errno", -1)
        if (errno != 0) {
            val errmsg = root.optString("errmsg").ifBlank { "errno=$errno" }
            error("百度登录态校验失败: $errmsg")
        }
        val userId = root.opt("userid")?.toString().orEmpty().trim()
        val userName = root.optString("username").trim()
        val displayName = root.optString("displayname").trim()
        if (userId.isBlank() || userId == "0") {
            error("百度账号未返回有效 userid")
        }
        return SapiUserInfo(userId = userId, userName = userName, displayName = displayName)
    }

    private fun calculateSapiSig(params: Map<String, String>, signKey: String): String {
        val keys = params.keys.filter { it != "sig" }.sorted()
        val sb = StringBuilder()
        for (k in keys) {
            val v = params[k]
            if (!v.isNullOrEmpty()) {
                sb.append(k)
                sb.append('=')
                sb.append(URLEncoder.encode(v, "UTF-8"))
                sb.append('&')
            }
        }
        sb.append("sign_key=")
        sb.append(signKey)
        return ChannelCrypto.md5Hex(sb.toString())
    }

    // ── Stage 2: Baidu GameSDK (mg.baidu.com/member-union/game/call) ────

    private fun bdHandshake(
        bdAppId: Long,
        bdAppKey: String,
        versionName: String,
        versionCode: Int,
        dev: JSONObject,
    ): BdHandshakeSession {
        var callUrl = BD_CALL_URL
        var rsaModHex = DEFAULT_BD_RSA_MOD
        var redirected = false
        var lastError = "百度游戏初始化失败"

        for (attempt in 0 until 3) {
            val aesKey = ChannelCrypto.generateAes128Key()
            val signHex = ChannelCrypto.bytesToHex(ChannelCrypto.rsaPkcs1v15EncryptModExp(aesKey, rsaModHex))
            val emptyEnc = ChannelCrypto.bytesToHex(ChannelCrypto.aes128CbcEncrypt(ByteArray(0), aesKey))
            val appKeyEnc = ChannelCrypto.bytesToHex(
                ChannelCrypto.aes128CbcEncrypt(bdAppKey.toByteArray(StandardCharsets.UTF_8), aesKey),
            )
            val bodyJson = JSONObject().apply {
                put("Sign", signHex)
                put("AppKey", appKeyEnc)
                put("IMSI", emptyEnc)
                put("IMEI", emptyEnc)
                put("AdId", emptyEnc)
                put("MAC1", emptyEnc)
                put("MAC", emptyEnc)
                put("ICCID", emptyEnc)
                put("MCC", emptyEnc)
                put("MNC", emptyEnc)
                put("CUID_ENCRYPT", emptyEnc)
                put("AccountTypePrefer", "0")
                put("AppVersionName", versionName)
                put("AppVersionCode", versionCode.toString())
            }

            val respJson = bdRpc(
                urlStr = callUrl,
                act = 1,
                et = 0,
                bdAppId = bdAppId,
                sessionIdBytes = null,
                aesKey = aesKey,
                payloadJson = bodyJson,
                dev = dev,
            )
            val resultCode = respJson.optString("ResultCode").toIntOrNull() ?: -1
            if (resultCode == 1004 && !redirected) {
                val backUrl = respJson.optString("SdkSysBackCallUrl").trim()
                if (backUrl.startsWith("https://") || backUrl.startsWith("http://")) {
                    callUrl = backUrl
                    redirected = true
                    continue
                }
            }
            if (resultCode == 1002) {
                val newPubKey = respJson.optString("PubKey").trim()
                if (newPubKey.isNotBlank()) {
                    rsaModHex = newPubKey
                    continue
                }
            }
            if (resultCode != 0) {
                lastError = respJson.optString("Result").ifBlank { "百度游戏初始化失败 ($resultCode)" }
                continue
            }

            val sessionId = respJson.optString("SessionId").trim()
            val sessionBytes = sessionId.toByteArray(StandardCharsets.UTF_8)
            if (sessionBytes.size != 32) {
                error("百度游戏返回 SessionId 无效")
            }
            val sdkBaidu = respJson.optJSONObject("SdkConfig")?.optJSONObject("sdk_baidu")
            val sapiAppId = sdkBaidu?.optString("appid").orEmpty().ifBlank { DEFAULT_SAPI_APP_ID }
            val sapiAppKey = sdkBaidu?.optString("appkey").orEmpty().ifBlank { DEFAULT_SAPI_APP_KEY }
            val sapiTpl = sdkBaidu?.optString("tpl").orEmpty().ifBlank { DEFAULT_SAPI_TPL }
            return BdHandshakeSession(
                callUrl = callUrl,
                sessionIdBytes = sessionBytes,
                aesKey = aesKey,
                sapiAppId = sapiAppId,
                sapiAppKey = sapiAppKey,
                sapiTpl = sapiTpl,
            )
        }
        error(lastError)
    }

    private fun bdLoginWithBduss(
        bdAppId: Long,
        hs: BdHandshakeSession,
        bduss: String,
        userName: String,
        baiduUid: String,
    ): BdGameLoginResult {
        val bodyJson = JSONObject().apply {
            put("BDUSS", bduss)
            put("UserName", userName)
            put("Uid", baiduUid)
        }
        val respJson = bdRpc(
            urlStr = hs.callUrl,
            act = 2,
            et = 4,
            bdAppId = bdAppId,
            sessionIdBytes = hs.sessionIdBytes,
            aesKey = hs.aesKey,
            payloadJson = bodyJson,
            dev = null,
        )
        return parseBdGameLoginResponse(respJson, fallbackUserName = userName)
    }

    private fun bdAutoLogin(
        bdAppId: Long,
        hs: BdHandshakeSession,
        accountId: String,
        autoLoginSign: String,
        userName: String,
    ): BdGameLoginResult {
        val bodyJson = JSONObject().apply {
            put("AccountIDType", "0")
            put("AccountIDValue", accountId)
            put("AutoLoginSign", autoLoginSign)
            put("UserName", userName)
        }
        val respJson = bdRpc(
            urlStr = hs.callUrl,
            act = 46,
            et = 4,
            bdAppId = bdAppId,
            sessionIdBytes = hs.sessionIdBytes,
            aesKey = hs.aesKey,
            payloadJson = bodyJson,
            dev = null,
        )
        return parseBdGameLoginResponse(respJson, fallbackUserName = userName)
    }

    private fun parseBdGameLoginResponse(
        respJson: JSONObject,
        fallbackUserName: String,
    ): BdGameLoginResult {
        val resultCode = respJson.optString("ResultCode").toIntOrNull() ?: -1
        if (resultCode != 0) {
            val msg = respJson.optString("Result").ifBlank { "百度游戏登录失败 ($resultCode)" }
            error(msg)
        }
        val uid = respJson.optString("Uid").trim()
        val accessToken = respJson.optString("AccessToken").trim()
        val accountId = respJson.optString("AccountID").trim()
        val autoLoginSign = respJson.optString("AutoLoginSign").trim()
        if (uid.isBlank() || accessToken.isBlank()) {
            error("百度游戏未返回有效登录凭据")
        }
        return BdGameLoginResult(
            bdUid = uid,
            accessToken = accessToken,
            userName = respJson.optString("UserName").trim().ifBlank { fallbackUserName },
            displayName = respJson.optString("DisplayName").trim(),
            accountId = accountId,
            autoLoginSign = autoLoginSign,
        )
    }

    @Throws(IOException::class)
    private fun bdRpc(
        urlStr: String,
        act: Short,
        et: Int,
        bdAppId: Long,
        sessionIdBytes: ByteArray?,
        aesKey: ByteArray,
        payloadJson: JSONObject,
        dev: JSONObject?,
    ): JSONObject {
        val plainBytes = payloadJson.toString().toByteArray(StandardCharsets.UTF_8)
        val bodyPayload = when (et) {
            0 -> plainBytes
            4 -> ChannelCrypto.aes128CbcEncrypt(plainBytes, aesKey)
            else -> error("Unsupported Baidu et=$et")
        }
        val header = ByteArray(64)
        if (sessionIdBytes != null && sessionIdBytes.size == 32) {
            System.arraycopy(sessionIdBytes, 0, header, 0, 32)
        }
        putLe16(header, 32, 3)
        header[34] = et.toByte()
        putLe16(header, 35, act)
        val randOff = ChannelCrypto.randomInt(29)
        header[37] = randOff.toByte()
        val md5 = ChannelCrypto.md5Hex(bodyPayload)
        val chk = md5.substring(randOff, randOff + 4).toByteArray(StandardCharsets.UTF_8)
        System.arraycopy(chk, 0, header, 38, 4)
        putLe64(header, 42, bdAppId)

        val packet = ByteArray(header.size + bodyPayload.size)
        System.arraycopy(header, 0, packet, 0, header.size)
        System.arraycopy(bodyPayload, 0, packet, header.size, bodyPayload.size)

        val model = dev?.optString("model").orEmpty().ifBlank { "ALN-AL00" }
        val httpResp = ChannelHttp.requestRaw(
            urlStr = urlStr,
            method = "POST",
            headers = mapOf(
                "accept" to "*/*",
                "Accept-Encoding" to "identity",
                "ACCEPT-LANGUAGE" to "zh-cn",
                "ACCEPT-CHARSET" to "UTF-8",
                "Content-Type" to "application/octet-stream",
                "Platform" to "2",
                "SDKVersion" to BD_SDK_VERSION,
                "FWVersion" to "12",
                "PhoneType" to Uri.encode(model),
                "Resolution" to "1080x2400",
                "Network" to "1",
                "Jailbreak" to "0",
                "ChannelID" to "60000",
            ),
            body = packet,
            connectTimeoutMs = 15_000,
            readTimeoutMs = 15_000,
            followRedirects = false,
        )
        if (httpResp.statusCode !in 200..299) {
            throw IOException("百度游戏服务 HTTP ${httpResp.statusCode} (ACT=$act)")
        }
        val rawResp = httpResp.bodyBytes

        if (rawResp.isEmpty()) {
            throw IOException("百度游戏服务返回空响应 (ACT=$act)")
        }
        val decoded = Base64.decode(rawResp, Base64.DEFAULT)
        if (decoded.size < 32) {
            throw IOException("百度游戏服务响应长度异常 (ACT=$act)")
        }
        val respErr = readLe32(decoded, 3)
        if (respErr != 0) {
            throw IOException("百度游戏会话异常 (code=$respErr, ACT=$act)")
        }
        if (decoded.size == 32) {
            return JSONObject().put("ResultCode", "0")
        }
        val respEt = decoded[0].toInt() and 0xFF
        val dataSlice = decoded.copyOfRange(32, decoded.size)
        val plainResp = when (respEt) {
            0 -> dataSlice
            1 -> ChannelHttp.gunzip(dataSlice)
            4 -> ChannelCrypto.aes128CbcDecrypt(dataSlice, aesKey)
            else -> throw IOException("不支持的百度响应加密类型 et=$respEt")
        }
        return JSONObject(String(plainResp, StandardCharsets.UTF_8))
    }

    // ── Stage 3: Guopan Hudie Partner Bridge (partner.guopan.cn) ────────

    private fun gpThirdLogin(
        gpAppId: String,
        gpAppKey: String,
        gpPid: Int,
        bdUid: String,
        bdAccessToken: String,
        versionName: String,
        versionCode: Int,
        dev: JSONObject,
    ): GpThirdLoginResult {
        val imei = dev.optString("imei")
        val brand = dev.optString("brand", "huawei").lowercase(Locale.ROOT)
        val model = dev.optString("model", "ALN-AL00").lowercase(Locale.ROOT)
        val deviceInfo = JSONObject().apply {
            put("os", "android")
            put("sys_ver_name", "12")
            put("sys_ver_code", 31)
            put("imei", imei)
            put("imsi", "")
            put("uuid", imei)
            put("net_type", "wifi")
            put("brand", brand)
            put("manufacturer", brand)
            put("model", model)
        }
        val productInfo = JSONObject().apply {
            put("product", "sdk")
            put("channel", GP_CHANNEL_ID)
            put("product_version", GP_BRIDGE_SDK_VERSION)
        }
        val thirdReq = JSONObject().apply {
            put("game_ver_name", versionName)
            put("game_ver_code", versionCode)
            put("3rd_pid", gpPid)
            put("3rd_uin", bdUid)
            put("3rd_username", bdUid)
            put("3rd_loginkey", bdAccessToken)
        }
        val func = JSONObject().apply {
            put("cmd", GP_CMD_3RD_LOGIN)
            put("3rd_login_req", thirdReq)
        }
        val envelope = JSONObject().apply {
            put("deviceInfo", deviceInfo)
            put("productInfo", productInfo)
            put("function", func)
        }

        val keyBytes = gpAppKey.toByteArray(StandardCharsets.UTF_8)
        val plainBytes = envelope.toString().toByteArray(StandardCharsets.UTF_8)
        val encrypted = ChannelCrypto.xxteaEncrypt(plainBytes, keyBytes)
        val encoded = Base64.encode(encrypted, Base64.DEFAULT)

        val httpResp = ChannelHttp.requestRaw(
            urlStr = "$GP_THIRD_LOGIN_URL$gpAppId",
            method = "POST",
            headers = mapOf("Accept-Encoding" to "identity"),
            body = encoded,
            connectTimeoutMs = 20_000,
            readTimeoutMs = 20_000,
        )
        if (httpResp.statusCode != 200) {
            throw IOException("联运登录交换失败 (HTTP ${httpResp.statusCode})")
        }
        val rawResp = httpResp.bodyBytes

        if (rawResp.size <= 1) {
            error("联运登录返回空响应")
        }
        val decoded = Base64.decode(rawResp, Base64.DEFAULT)
        val decrypted = ChannelCrypto.xxteaDecrypt(decoded, keyBytes)
            ?: error("联运登录响应解密失败")
        val root = JSONObject(String(decrypted, StandardCharsets.UTF_8))
        val funcRes = root.optJSONObject("function_res")
            ?: error("联运登录响应缺少 function_res")
        val result = funcRes.optInt("result", -1)
        if (result != 0) {
            error("百度联运登录校验失败 (code=$result)")
        }
        val loginRes = funcRes.optJSONObject("3rd_login_res")
            ?: error("联运登录响应缺少 3rd_login_res")
        val gpUin = loginRes.optString("gp_3rd_uin").trim()
        val gpToken = loginRes.optString("gp_3rd_loginkey").trim()
            .ifBlank { loginRes.optString("gp_3rd_loginKey").trim() }
        val gpUserName = loginRes.optString("gp_3rd_username").trim()
        if (gpUin.isBlank() || gpToken.isBlank()) {
            error("联运登录未返回有效凭据")
        }
        return GpThirdLoginResult(gpUin = gpUin, gpToken = gpToken, gpUserName = gpUserName)
    }

    // ── Little-Endian Binary Helpers ────────────────────────────────────

    private fun putLe16(buf: ByteArray, off: Int, value: Short) {
        val v = value.toInt()
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun putLe64(buf: ByteArray, off: Int, value: Long) {
        for (i in 0 until 8) {
            buf[off + i] = ((value ushr (i * 8)) and 0xFFL).toByte()
        }
    }

    private fun readLe32(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)
}
