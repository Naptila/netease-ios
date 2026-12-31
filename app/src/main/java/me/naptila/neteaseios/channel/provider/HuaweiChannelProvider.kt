package me.naptila.neteaseios.channel.provider

import android.content.Context
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.QrPollResult
import me.naptila.neteaseios.channel.QrStartResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.channel.net.HttpResp
import me.naptila.neteaseios.proxy.ProxyDebugFlags
import me.naptila.neteaseios.proxy.ProxyLog
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal object HuaweiChannelProvider {
    private const val QR_HOST = "https://id1.cloud.huawei.com"
    private const val AS_HOST = "https://setting1.hicloud.com"
    private const val OAUTH_HOST = "https://oauth-login.platform.hicloud.com"
    private const val GAME_API = "https://jgw-drcn.jos.dbankcloud.cn/gameservice/api/gbClientApi"
    private const val VER = "53000"
    private const val UA = "com.huawei.hwid/5.3.0.312 (Linux; Android 12; SM-G9910) RestClient/5.3.0.312"

    private data class PendingHuawei(
        val qrToken: String = "",
        val qrCode: String = "",
        var cookies: MutableMap<String, String> = LinkedHashMap(),
        val done: Boolean = false,
        val nick: String = "",
        val completedAt: Long = 0L,
    )

    private val pending = ConcurrentHashMap<String, PendingHuawei>()

    private fun ctrId(): String = "${System.currentTimeMillis()}${ChannelCrypto.randomDigits(19)}"

    private fun ensureDevice(context: Context, gameKey: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "huawei")
        if (prev.optString("device_uuid").isNotBlank()) return prev
        val dev = JSONObject().apply {
            put("device_uuid", UUID.randomUUID().toString())
            put("deviceId", ChannelCrypto.randomHex(64))
            put("deviceIdType", 4)
            put("brand", "HUAWEI")
            put("manufacturer", "HUAWEI")
            put("phoneType", "ALN-AL00")
            put("androidVersion", "12")
        }
        ChannelStore.saveDeviceJson(context, gameKey, "huawei", dev)
        return dev
    }

    private fun hwPost(
        url: String,
        body: String,
        contentType: String,
        jar: Map<String, String>,
        readTimeoutMs: Int = 20_000,
    ): Pair<HttpResp, MutableMap<String, String>> {
        val headers = LinkedHashMap<String, String>().apply {
            put("Content-Type", contentType)
            put("Authorization", System.currentTimeMillis().toString())
            put("User-Agent", UA)
            val ck = ChannelHttp.serializeCookies(jar)
            if (ck.isNotBlank()) put("Cookie", ck)
        }
        val resp = ChannelHttp.request(
            urlStr = "$url&ctrID=${ctrId()}",
            method = "POST",
            headers = headers,
            body = body,
            readTimeoutMs = readTimeoutMs,
        )
        val merged = ChannelHttp.mergeSetCookies(jar, resp.setCookies)
        return resp to merged
    }

    fun startQr(context: Context, gameKey: String): QrStartResult {
        ensureDevice(context, gameKey)
        val url = "$QR_HOST/DimensionalCode/getqrInfo?Version=$VER&cVersion=HwID_5.3.0.312&blackScreen=0&appBrand=HUAWEI"
        val body = "version=53000&appID=com.huawei.hwid&loginChannel=7000700&reqClientType=701&confirmFlag=1&lang=zh_CN"
        val (resp, cookies) = hwPost(url, body, "application/x-www-form-urlencoded; charset=UTF-8", emptyMap())
        val data = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val qrToken = data.optString("qrToken")
        val content = data.optString("content")
        if (qrToken.isBlank() || content.isBlank()) {
            throw IllegalStateException("华为二维码获取失败 (HTTP ${resp.statusCode})")
        }
        pending[gameKey] = PendingHuawei(
            qrToken = qrToken,
            qrCode = data.optString("qrCode"),
            cookies = cookies,
        )
        return QrStartResult(
            qrText = content,
            webUrl = content,
            tip = "请使用手机扫码登录，或点下方「网页登录」",
        )
    }

    fun pollQr(context: Context, gameKey: String): QrPollResult {
        val p = pending[gameKey] ?: return QrPollResult.Expired("请先生成二维码")
        if (p.done && System.currentTimeMillis() - p.completedAt < 60_000L) {
            return QrPollResult.Success(p.nick)
        }
        if (p.qrToken.isBlank()) {
            pending.remove(gameKey)
            return QrPollResult.Expired("请先生成二维码")
        }
        val url = "$QR_HOST/DimensionalCode/async?Version=$VER&cVersion=HwID_5.3.0.312&blackScreen=0&appBrand=HUAWEI"
        val (resp, cookies) = try {
            hwPost(
                url = url,
                body = "qrToken=${ChannelHttp.quoteStrict(p.qrToken)}",
                contentType = "application/x-www-form-urlencoded; charset=UTF-8",
                jar = p.cookies,
                readTimeoutMs = 25_000,
            )
        } catch (_: SocketTimeoutException) {
            return QrPollResult.Pending("等待扫码或网页确认…")
        }
        p.cookies = cookies
        val scan = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val rc = if (scan.has("resultCode")) {
            scan.opt("resultCode")?.toString().orEmpty().ifBlank { "0" }
        } else {
            "0"
        }
        if (rc == "103000201") {
            pending.remove(gameKey)
            return QrPollResult.Expired("二维码已过期，请重新生成")
        }
        val userId = scan.optString("userID")
        if (userId.isBlank()) {
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                val keys = scan.keys().asSequence().toList().joinToString(",")
                val dbgRc = rc.ifBlank { scan.optString("errorCode") }
                ProxyLog.add("[DBG][华为] async HTTP ${resp.statusCode} pending (rc=$dbgRc, keys=[$keys])")
            }
            return if (rc == "103000202") {
                QrPollResult.Scanned("已扫码，请在手机端确认…")
            } else {
                QrPollResult.Pending("等待扫码或网页确认…")
            }
        }
        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
            ProxyLog.add("[DBG][华为] async 已拿到授权，开始 loginByQrCode (site=${scan.optString("siteID", "1")}, acctType=${scan.optString("accountType", "0")})")
        }

        val dev = ensureDevice(context, gameKey)
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><LoginByQrCodeReq>")
            append("<version>").append(VER).append("</version>")
            append("<accountType>").append(ChannelHttp.escapeXml(scan.optString("accountType", "0"))).append("</accountType>")
            append("<userAccount>").append(ChannelHttp.escapeXml(scan.optString("userAccount"))).append("</userAccount>")
            append("<userID>").append(ChannelHttp.escapeXml(userId)).append("</userID>")
            append("<qrCode>").append(ChannelHttp.escapeXml(p.qrCode)).append("</qrCode>")
            append("<qrSiteID>").append(ChannelHttp.escapeXml(scan.optString("siteID", "1"))).append("</qrSiteID>")
            append("<code>").append(ChannelHttp.escapeXml(scan.optString("code"))).append("</code>")
            append("<appID>com.huawei.hwid</appID>")
            append("<reqClientType>7</reqClientType><loginChannel>7000000</loginChannel>")
            append("<osVersion>12</osVersion><plmn></plmn>")
            append("<uuid>").append(ChannelHttp.escapeXml(dev.optString("device_uuid"))).append("</uuid>")
            append("<languageCode>zh_CN</languageCode><deviceSecure>0</deviceSecure>")
            append("<mainAcctLogin>1</mainAcctLogin><clientID></clientID><riskToken></riskToken>")
            append("<deviceInfo><deviceID>").append(ChannelHttp.escapeXml(dev.optString("device_uuid"))).append("</deviceID>")
            append("<deviceType>6</deviceType><terminalType>Android</terminalType></deviceInfo>")
            append("<loginType>1</loginType></LoginByQrCodeReq>")
        }
        val exUrl = "$AS_HOST/AccountServer/IDM/loginByQrCode?Version=$VER&cVersion=HwID_5.3.0.312&blackScreen=0&appBrand=HUAWEI"
        val (exResp, _) = hwPost(exUrl, xml, "text/html; charset=UTF-8", p.cookies)
        val st = ChannelHttp.parseXmlTag(exResp.body, "serviceToken")
        if (st.isBlank()) {
            val errCode = ChannelHttp.parseXmlTag(exResp.body, "errorCode")
            val errDesc = ChannelHttp.parseXmlTag(exResp.body, "errorDesc")
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                ProxyLog.add("[DBG][华为] loginByQrCode 失败: HTTP ${exResp.statusCode} errCode=$errCode errDesc=$errDesc")
            }
            return QrPollResult.Error("华为换取 serviceToken 失败" + if (errCode.isNotBlank()) " ($errCode)" else "")
        }
        val nick = ChannelHttp.parseXmlTag(exResp.body, "nickName")
            .ifBlank { scan.optString("userAccount").ifBlank { userId } }

        val cred = JSONObject().apply {
            put("serviceToken", st)
            put("userId", userId)
            put("nick", nick)
            put("accessToken", "")
            put("expiredTime", 0L)
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.HUAWEI, cred)
        pending[gameKey] = PendingHuawei(done = true, nick = nick, completedAt = System.currentTimeMillis())
        return QrPollResult.Success(nick)
    }

    fun cancelQr(gameKey: String) {
        pending.remove(gameKey)
    }

    private fun ensureGameAccessToken(
        config: ChannelConfig,
        cred: JSONObject,
        dev: JSONObject,
        needOpenId: Boolean = false,
        forceRefresh: Boolean = false,
    ): String {
        val now = System.currentTimeMillis() / 1000L
        val existing = cred.optString("accessToken")
        val expiredTime = cred.optLong("expiredTime", 0L)
        if (!forceRefresh && existing.isNotBlank() && expiredTime > now + 60L && (!needOpenId || cred.optString("openId").isNotBlank())) {
            return existing
        }
        val st = cred.optString("serviceToken")
        if (st.length < 20) return ""
        val pkg = config.get("package_name")
        val appId = config.get("app_id")
        val transformed = st.substring(0, 20) + ChannelCrypto.sha256Hex("$st:$pkg")
        val url = "$OAUTH_HOST/oauth2/v3/silent_token?client_id=$appId&sdkVersion=61400300&ctrID=${ctrId()}"
        val body = ChannelHttp.encodeForm(
            mapOf(
                "grant_type" to "service_token",
                "service_token" to transformed,
                "scope" to "openid",
                "device_type" to "6",
                "package_name" to pkg,
                "siteId" to "1",
                "device_id" to dev.optString("device_uuid"),
                "need_code" to "true",
                "client_id" to appId,
            ),
        )
        val resp = ChannelHttp.request(
            urlStr = url,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "Authorization" to System.currentTimeMillis().toString(),
                "User-Agent" to UA,
            ),
            body = body,
        )
        val data = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val at = data.optString("access_token")
        if (at.isBlank() || data.has("error")) return ""
        val ttl = data.optLong("expire_in", data.optLong("expires_in", 3600L))
        cred.put("accessToken", at)
        val openId = data.optString("open_id")
        if (openId.isNotBlank()) {
            cred.put("openId", openId)
        }
        cred.put("expiredTime", now + ttl)
        return at
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        forceRefresh: Boolean = false,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.HUAWEI) ?: return null
        if (cred.optString("serviceToken").isBlank()) return null
        val dev = ensureDevice(context, gameKey)

        if (config.getBoolean("openid_auth")) {
            val at = ensureGameAccessToken(config, cred, dev, needOpenId = true, forceRefresh = forceRefresh)
            ChannelStore.saveCredJson(context, gameKey, ChannelType.HUAWEI, cred)
            val openId = cred.optString("openId")
            if (at.isBlank() || openId.isBlank()) return null
            val sdkInfo = JSONObject().apply {
                put("openid", openId)
                put("accessToken", at)
                put("transtition_version", 2)
            }
            val extraData = JSONObject().apply {
                put("playerLevel", "0")
                put("sdk_info", sdkInfo)
            }.toString()
            return ChannelSession(
                channel = ChannelType.HUAWEI,
                loginChannel = ChannelType.HUAWEI.loginChannel,
                appChannel = ChannelType.HUAWEI.loginChannel,
                sdkVersion = config.sdkVersion,
                uid = openId,
                session = at,
                udid = dev.optString("device_uuid"),
                nick = cred.optString("nick").ifBlank { openId },
                extraSauth = mapOf(
                    "anonymous" to "",
                    "get_access_token" to "1",
                    "extra_data" to extraData,
                    "timestamp" to "",
                    "realname" to ChannelSession.REALNAME_DURATION_JSON,
                ),
                diag = "hw_openid_ok",
            )
        }

        var authData: JSONObject? = null
        for (attempt in 0 until 2) {
            val at = ensureGameAccessToken(config, cred, dev, forceRefresh = forceRefresh && attempt == 0)
            if (at.isBlank()) return null
            val appId = config.get("app_id")
            val bodyParams = linkedMapOf(
                "hmsSdkVersionCode" to "60100302",
                "hmsSdkVersionName" to "6.1.0.302",
                "hmsApkVersionName" to "6.14.0.302",
                "hmsApkVersionCode" to "61400302",
                "kitver" to "61400300",
                "thirdAppVersion" to "1.5.99",
                "clientPackage" to "com.huawei.gamebox",
                "locale" to "zh_CN",
                "timeZone" to "Asia/Shanghai",
                "serviceType" to "47",
                "odm" to "0",
                "countryCode" to "CN",
                "deviceId" to dev.optString("deviceId"),
                "deviceIdType" to dev.optInt("deviceIdType", 4).toString(),
                "brand" to dev.optString("brand", "HUAWEI"),
                "manufacturer" to dev.optString("manufacturer", "HUAWEI"),
                "phoneType" to dev.optString("phoneType", "ALN-AL00"),
                "androidVersion" to dev.optString("androidVersion", "12"),
                "method" to "client.hms.gs.getGameAuthSign",
                "appId" to appId,
                "cpId" to config.get("cp_id"),
                "gamePackage" to config.get("package_name"),
                "idType" to "2",
                "gamePopTime" to "0",
                "extraBody" to "json=${JSONObject().put("appId", appId)}",
                "accessToken" to at,
            )
            val resp = ChannelHttp.request(
                urlStr = GAME_API,
                method = "POST",
                headers = mapOf(
                    "Content-Type" to "application/x-www-form-urlencoded",
                    "User-Agent" to "com.huawei.hms.game/6.14.0.300 (Linux; Android 12; ${dev.optString("phoneType", "ALN-AL00")}) RestClient/7.0.6.300",
                ),
                body = ChannelHttp.encodeForm(bodyParams),
            )
            val d = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
            if (d.optString("rtnCode") == "0" && d.optString("playerId").isNotBlank() &&
                d.optString("gameAuthSign").isNotBlank() && d.optString("ts").isNotBlank()
            ) {
                authData = d
                break
            }
            if (d.optString("rtnCode") == "2") {
                cred.put("accessToken", "")
                cred.put("expiredTime", 0L)
            } else {
                break
            }
        }

        ChannelStore.saveCredJson(context, gameKey, ChannelType.HUAWEI, cred)
        val ok = authData ?: return null
        val playerLevel = if (ok.has("playerLevel") && !ok.isNull("playerLevel")) {
            ok.opt("playerLevel")?.toString().orEmpty().ifBlank { "1" }
        } else {
            "1"
        }
        val useExtraSdkInfo = config.getBoolean("extra_sdk_info")
        val extraData = if (useExtraSdkInfo) {
            val sdkInfo = JSONObject().apply {
                put("transtition_version", 1)
                put("openId", ok.optString("openId"))
                put("accessToken", cred.optString("accessToken"))
            }
            JSONObject().apply {
                put("playerLevel", playerLevel)
                put("sdk_info", sdkInfo)
            }.toString()
        } else {
            playerLevel
        }
        return ChannelSession(
            channel = ChannelType.HUAWEI,
            loginChannel = ChannelType.HUAWEI.loginChannel,
            appChannel = ChannelType.HUAWEI.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = ok.optString("playerId"),
            session = ok.optString("gameAuthSign"),
            udid = dev.optString("device_uuid"),
            nick = cred.optString("nick").ifBlank { ok.optString("playerId") },
            extraSauth = mapOf(
                "anonymous" to "",
                "get_access_token" to if (useExtraSdkInfo) "1" else "0",
                "extra_data" to extraData,
                "timestamp" to ok.optString("ts"),
                "realname" to ChannelSession.REALNAME_DURATION_JSON,
            ),
            diag = "hw_sign_ok",
        )
    }
}
