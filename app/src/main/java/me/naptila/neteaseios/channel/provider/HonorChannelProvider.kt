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
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal object HonorChannelProvider {
    private const val ACCOUNT_APP_ID = "com.hihonor.id"
    private const val ACCOUNT_VER = "9.0.2.351"
    private const val IFACE_VER = "60101"
    private const val GAME_CENTER_API = "https://gamecenter-api-drcn.hispace.hihonorcloud.com"
    private const val APK_VER = 20014303
    private const val APK_VER_NAME = "2.0.14.301"
    private const val CORE_VER = 80014303
    private const val AREA_ID = "1"
    private const val CH_ID = "HONOR_01"
    private const val AMS_PKG = "com.hihonor.gameassistant.gameservice"

    private val sites = mapOf(
        "1" to listOf("hnid-drcn.cloud.hihonor.com", "hnid-drcn.platform.hihonorcloud.com", "login.platform.hihonorcloud.com"),
        "5" to listOf("hnid-dra.cloud.hihonor.com", "hnid-dra.platform.hihonorcloud.com", "hnoauth-login-dra.cloud.hihonor.com"),
        "7" to listOf("hnid-dre.cloud.hihonor.com", "hnid-dre.platform.hihonorcloud.com", "hnoauth-login-dre.cloud.hihonor.com"),
        "8" to listOf("hnid-drru.cloud.hihonor.com", "hnid-drru.platform.hihonorcloud.com", "hnoauth-login-drru.cloud.hihonor.com"),
    )

    private data class PendingHonor(
        val qrToken: String = "",
        val qrCode: String = "",
        val qrSiteId: String = "1",
        var cookies: MutableMap<String, String> = LinkedHashMap(),
        val stage: String = "qr",
        val grantCred: JSONObject? = null,
        val grantAt: Long = 0L,
        val done: Boolean = false,
        val nick: String = "",
        val completedAt: Long = 0L,
    )

    private data class HonorGameSession(
        val unionToken: JSONObject,
        val displayName: String,
    )

    private data class OAuthCodeResult(
        val code: String,
        val error: String = "",
        val subError: String = "",
        val detail: String = "",
    )

    private val pending = ConcurrentHashMap<String, PendingHonor>()

    private fun ctrId(): String = "${System.currentTimeMillis()}${ChannelCrypto.randomDigits(19)}"

    private fun ensureDevice(context: Context, gameKey: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "honor")
        if (prev.optString("accountDeviceId").isNotBlank()) return prev
        val dev = JSONObject().apply {
            put("accountDeviceId", UUID.randomUUID().toString())
            put("deviceId", ChannelCrypto.randomHex(64))
            put("brand", "HONOR")
            put("manufacturer", "HONOR")
            put("phoneType", "PGT-AN10")
            put("androidVersion", "13")
        }
        ChannelStore.saveDeviceJson(context, gameKey, "honor", dev)
        return dev
    }

    private fun accountPost(
        site: String,
        svcIdx: Int,
        path: String,
        body: String,
        contentType: String,
        dev: JSONObject,
        jar: Map<String, String>,
        extraQuery: Map<String, String> = emptyMap(),
        gameHeaders: Map<String, String>? = null,
        readTimeoutMs: Int = 20_000,
    ): Pair<HttpResp, MutableMap<String, String>> {
        val hosts = sites[site] ?: sites["1"]!!
        val query = LinkedHashMap<String, String>().apply {
            put("Version", IFACE_VER)
            put("cVersion", "HiHonorID_$ACCOUNT_VER")
            put("blackScreen", "0")
            put("appBrand", "HONOR")
            put("ctrID", ctrId())
            putAll(extraQuery)
        }
        val headers = LinkedHashMap<String, String>().apply {
            put("Content-Type", contentType)
            put("x-apk-version", ACCOUNT_VER)
            put("PKG", ACCOUNT_APP_ID)
            put("UUID", dev.optString("accountDeviceId"))
            if (gameHeaders != null) {
                putAll(gameHeaders)
            } else {
                put("Authorization", System.currentTimeMillis().toString())
            }
            val ck = ChannelHttp.serializeCookies(jar)
            if (ck.isNotBlank()) put("Cookie", ck)
        }
        val url = "https://${hosts[svcIdx]}$path?${ChannelHttp.encodeForm(query)}"
        val resp = ChannelHttp.request(url, "POST", headers, body, readTimeoutMs = readTimeoutMs)
        return resp to ChannelHttp.mergeSetCookies(jar, resp.setCookies)
    }

    private fun terminalInfo(config: ChannelConfig, dev: JSONObject, openId: String, token: String): JSONObject =
        JSONObject().apply {
            put("openId", openId)
            put("accessToken", token)
            put("randomId", dev.optString("deviceId"))
            put("chId", CH_ID)
            put("pName", config.get("package_name"))
            put("apkVer", APK_VER)
            put("apkVerName", APK_VER_NAME)
            put("hman", dev.optString("brand", "HONOR"))
            put("htype", dev.optString("phoneType", "PGT-AN10"))
            put("osVer", dev.optString("androidVersion", "13"))
            put("language", "zh_CN")
        }

    private fun parseGameSession(data: JSONObject?): HonorGameSession? {
        if (data == null) return null
        if (data.has("errorCode") && !data.isNull("errorCode") && data.optString("errorCode") != "0") return null
        val wrap = data.optJSONObject("loginData") ?: data.optJSONObject("data") ?: return null
        if (wrap.has("errorCode") && !wrap.isNull("errorCode") && wrap.optString("errorCode") != "0") return null
        val ld = wrap.optJSONObject("data") ?: wrap
        val ut = ld.optJSONObject("unionToken") ?: return null
        if (ut.optString("openId").isBlank() || ut.optString("token").isBlank()) return null
        return HonorGameSession(ut, ld.optString("displayName"))
    }

    private fun exchangeOAuthCode(
        config: ChannelConfig,
        cred: JSONObject,
        dev: JSONObject,
        grantPermission: Boolean = false,
    ): OAuthCodeResult {
        val st = cred.optString("serviceToken")
        if (st.length < 20) return OAuthCodeResult(code = "", detail = "empty_st")
        val pkg = config.get("package_name")
        val appId = config.get("app_id")
        val siteId = cred.optString("siteId", "1").ifBlank { "1" }
        val transformed = st.substring(0, 20) + ChannelCrypto.sha256Hex("$st:$pkg")
        val form = linkedMapOf(
            "grant_type" to "service_token",
            "service_token" to transformed,
            "scope" to "openid",
            "device_type" to "6",
            "package_name" to pkg,
            "siteId" to siteId,
            "device_id" to dev.optString("accountDeviceId"),
            "need_code" to "true",
            "app_version" to "",
            "client_id" to appId,
        )
        if (grantPermission) {
            form["isPermissionGranted"] = "1"
        }
        val (resp, _) = accountPost(
            site = siteId,
            svcIdx = 2,
            path = "/oauth2/v3/silent_token",
            body = ChannelHttp.encodeForm(form),
            contentType = "application/x-www-form-urlencoded; charset=UTF-8",
            dev = dev,
            jar = emptyMap(),
            extraQuery = mapOf("client_id" to appId),
            gameHeaders = mapOf("PKG" to pkg, "APPID" to appId, "UID" to cred.optString("userId")),
        )
        val d = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val code = if (d.isNull("code")) "" else d.optString("code", "").trim()
        if (code.isNotBlank()) return OAuthCodeResult(code = code)
        val err = if (d.isNull("error")) "" else d.optString("error", "").trim()
        val subErr = if (d.isNull("sub_error")) "" else d.optString("sub_error", "").trim()
        val errDesc = if (d.isNull("error_description")) "" else d.optString("error_description", "").trim().take(60)
        val parts = ArrayList<String>()
        if (subErr.isNotBlank()) parts.add("sub=$subErr")
        if (err.isNotBlank()) parts.add("err=$err")
        if (errDesc.isNotBlank()) parts.add(errDesc)
        if (parts.isEmpty()) parts.add("http=${resp.statusCode}")
        return OAuthCodeResult(
            code = "",
            error = err,
            subError = subErr,
            detail = parts.joinToString(" "),
        )
    }

    private fun aggregateLogin(config: ChannelConfig, oauthCode: String, dev: JSONObject): HonorGameSession? {
        val body = JSONObject().apply {
            put("amsPackageName", AMS_PKG)
            put("appId", config.get("app_id"))
            put("oauthCode", oauthCode)
            put("realNameAuthMode", 0)
            put("scene", 0)
            put("trackingStr", "")
            put("tInfo", terminalInfo(config, dev, "", ""))
        }
        val resp = ChannelHttp.request(
            urlStr = "$GAME_CENTER_API/game/union/sdk/v1/aggregate/login",
            method = "POST",
            headers = mapOf(
                "apkVer" to APK_VER.toString(),
                "core-version" to CORE_VER.toString(),
                "Area-Id" to AREA_ID,
                "sdk-version" to CORE_VER.toString(),
                "x-uuid" to dev.optString("deviceId"),
                "Content-Type" to "application/json",
            ),
            body = body.toString(),
        )
        return parseGameSession(runCatching { JSONObject(resp.body) }.getOrNull())
    }

    private fun configLogin(config: ChannelConfig, openId: String, token: String, dev: JSONObject): HonorGameSession? {
        val body = JSONObject().apply {
            put("amsPackageName", AMS_PKG)
            put("appVersionCode", 0)
            put("realNameAuthMode", 0)
            put("scene", 0)
            put("trackingStr", "")
            put("tInfo", terminalInfo(config, dev, openId, token))
        }
        val resp = ChannelHttp.request(
            urlStr = "$GAME_CENTER_API/game/union/sdk/v1/aggregate/configLogin",
            method = "POST",
            headers = mapOf(
                "apkVer" to APK_VER.toString(),
                "core-version" to CORE_VER.toString(),
                "Area-Id" to AREA_ID,
                "sdk-version" to CORE_VER.toString(),
                "x-uuid" to dev.optString("deviceId"),
                "Content-Type" to "application/json",
            ),
            body = body.toString(),
        )
        return parseGameSession(runCatching { JSONObject(resp.body) }.getOrNull())
    }

    fun startQr(context: Context, gameKey: String): QrStartResult {
        val dev = ensureDevice(context, gameKey)
        val (resp, cookies) = accountPost(
            site = "1",
            svcIdx = 0,
            path = "/DimensionalCode/getqrInfo",
            body = ChannelHttp.encodeForm(
                mapOf(
                    "version" to IFACE_VER,
                    "appID" to ACCOUNT_APP_ID,
                    "loginChannel" to "7000700",
                    "reqClientType" to "701",
                    "confirmFlag" to "1",
                    "lang" to "zh_CN",
                ),
            ),
            contentType = "application/x-www-form-urlencoded; charset=UTF-8",
            dev = dev,
            jar = emptyMap(),
        )
        val info = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val content = info.optString("content")
        val qrToken = info.optString("qrToken")
        val query = ChannelHttp.parseQuery(content.substringAfter('?', ""))
        val qrCode = query["qRCode"].orEmpty().ifBlank { info.optString("qrCode") }
        val qrSiteId = query["qrSiteID"].orEmpty().ifBlank { "1" }
        if (content.isBlank() || qrToken.isBlank() || qrCode.isBlank()) {
            throw IllegalStateException("荣耀二维码获取失败")
        }
        pending[gameKey] = PendingHonor(qrToken, qrCode, qrSiteId, cookies)
        return QrStartResult(
            qrText = content,
            webUrl = content,
            tip = "请使用手机扫码登录，或点下方「网页登录」",
        )
    }

    fun pollQr(context: Context, gameKey: String, config: ChannelConfig): QrPollResult {
        val p = pending[gameKey] ?: return QrPollResult.Expired("请先生成二维码")
        if (p.done && System.currentTimeMillis() - p.completedAt < 60_000L) {
            return QrPollResult.Success(p.nick)
        }
        if (p.stage == "grant") {
            if (System.currentTimeMillis() - p.grantAt < 300_000L) {
                return QrPollResult.NeedGrant(
                    message = "该账号尚未授权此游戏",
                    tip = "请确认未登错账号或选错渠道（如华为服）",
                )
            }
            pending.remove(gameKey)
            return QrPollResult.Expired("授权已过期，请重新扫码")
        }
        if (p.qrToken.isBlank()) {
            pending.remove(gameKey)
            return QrPollResult.Expired("请先生成二维码")
        }
        val dev = ensureDevice(context, gameKey)
        val (resp, cookies) = try {
            accountPost(
                site = p.qrSiteId,
                svcIdx = 0,
                path = "/DimensionalCode/async",
                body = ChannelHttp.encodeForm(mapOf("qrToken" to p.qrToken)),
                contentType = "application/x-www-form-urlencoded; charset=UTF-8",
                dev = dev,
                jar = p.cookies,
                readTimeoutMs = 25_000,
            )
        } catch (_: SocketTimeoutException) {
            return QrPollResult.Pending("等待扫码或网页确认…")
        }
        p.cookies = cookies
        val scan = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val rc = if (scan.has("resultCode")) scan.opt("resultCode")?.toString().orEmpty().ifBlank { "0" } else "0"
        if (rc == "103000201") {
            pending.remove(gameKey)
            return QrPollResult.Expired("二维码已过期，请重新生成")
        }
        val scanUserId = scan.optString("userID")
        val scanCode = scan.optString("code")
        if (!(rc == "0" && scanUserId.isNotBlank() && scanCode.isNotBlank())) {
            return if (rc == "103000202") {
                QrPollResult.Scanned("已扫码，请在手机端确认…")
            } else {
                QrPollResult.Pending("等待扫码或网页确认…")
            }
        }

        val site = scan.optString("siteID", "1").ifBlank { "1" }
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><LoginByQrCodeReq>")
            append("<version>").append(IFACE_VER).append("</version>")
            append("<accountType>").append(ChannelHttp.escapeXml(scan.optString("accountType", "0"))).append("</accountType>")
            append("<userAccount>").append(ChannelHttp.escapeXml(scan.optString("userAccount"))).append("</userAccount>")
            append("<userID>").append(ChannelHttp.escapeXml(scanUserId)).append("</userID>")
            append("<qrCode>").append(ChannelHttp.escapeXml(p.qrCode)).append("</qrCode>")
            append("<qrSiteID>").append(ChannelHttp.escapeXml(p.qrSiteId)).append("</qrSiteID>")
            append("<code>").append(ChannelHttp.escapeXml(scanCode)).append("</code>")
            append("<appID>").append(ACCOUNT_APP_ID).append("</appID>")
            append("<reqClientType>7</reqClientType><loginChannel>7000000</loginChannel>")
            append("<osVersion>").append(ChannelHttp.escapeXml(dev.optString("androidVersion", "13"))).append("</osVersion><plmn></plmn>")
            append("<uuid>").append(ChannelHttp.escapeXml(dev.optString("accountDeviceId"))).append("</uuid>")
            append("<languageCode>zh_CN</languageCode><deviceSecure>0</deviceSecure>")
            append("<mainAcctLogin>1</mainAcctLogin><clientID></clientID>")
            append("<riskToken>").append(ChannelHttp.escapeXml(scan.optString("riskToken"))).append("</riskToken>")
            append("<deviceInfo><deviceID>").append(ChannelHttp.escapeXml(dev.optString("accountDeviceId"))).append("</deviceID>")
            append("<deviceType>6</deviceType><terminalType>Android</terminalType></deviceInfo>")
            append("<loginType>1</loginType></LoginByQrCodeReq>")
        }
        val (exResp, _) = accountPost(
            site = site,
            svcIdx = 1,
            path = "/AccountServer/IDM/loginByQrCode",
            body = xml,
            contentType = "text/html; charset=UTF-8",
            dev = dev,
            jar = p.cookies,
        )
        val st = ChannelHttp.parseXmlTag(exResp.body, "serviceToken")
        if (st.isBlank()) {
            return QrPollResult.Error("荣耀换取 serviceToken 失败")
        }
        val userId = ChannelHttp.parseXmlTag(exResp.body, "userID").ifBlank { scanUserId }
        var nick = ChannelHttp.parseXmlTag(exResp.body, "nickName")
            .ifBlank { scan.optString("userAccount").ifBlank { userId } }

        val cred = JSONObject().apply {
            put("serviceToken", st)
            put("siteId", site)
            put("userId", userId)
            put("nick", nick)
            put("updatedAt", System.currentTimeMillis())
        }
        val oauthRes = exchangeOAuthCode(config, cred, dev)
        if (oauthRes.code.isBlank()) {
            if (oauthRes.error == "1301") {
                pending[gameKey] = PendingHonor(
                    stage = "grant",
                    grantCred = cred,
                    grantAt = System.currentTimeMillis(),
                )
                return QrPollResult.NeedGrant(
                    message = "该账号尚未授权此游戏",
                    tip = "请确认未登错账号或选错渠道（如华为服）",
                )
            }
            pending.remove(gameKey)
            val suffix = if (oauthRes.detail.isNotBlank()) " (${oauthRes.detail})" else ""
            return QrPollResult.Error("荣耀获取游戏授权码失败$suffix")
        }
        val sessionData = aggregateLogin(config, oauthRes.code, dev)
            ?: run {
                pending.remove(gameKey)
                return QrPollResult.Error("荣耀游戏中心登录失败")
            }
        cred.put("unionToken", sessionData.unionToken)
        if (sessionData.displayName.isNotBlank()) {
            nick = sessionData.displayName
            cred.put("nick", nick)
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.HONOR, cred)
        pending[gameKey] = PendingHonor(done = true, nick = nick, completedAt = System.currentTimeMillis())
        return QrPollResult.Success(nick)
    }

    fun confirmGrant(context: Context, gameKey: String, config: ChannelConfig): QrPollResult {
        val p = pending[gameKey]
        val cred = p?.grantCred
        if (p == null || p.stage != "grant" || cred == null || System.currentTimeMillis() - p.grantAt > 300_000L) {
            pending.remove(gameKey)
            return QrPollResult.Expired("授权已过期，请重新扫码")
        }
        val dev = ensureDevice(context, gameKey)
        val oauthRes = exchangeOAuthCode(config, cred, dev, grantPermission = true)
        if (oauthRes.code.isBlank()) {
            pending.remove(gameKey)
            val suffix = if (oauthRes.detail.isNotBlank()) " (${oauthRes.detail})" else ""
            return QrPollResult.Error("荣耀授权失败$suffix")
        }
        val sessionData = aggregateLogin(config, oauthRes.code, dev)
            ?: run {
                pending.remove(gameKey)
                return QrPollResult.Error("荣耀游戏中心登录失败")
            }
        cred.put("unionToken", sessionData.unionToken)
        var nick = cred.optString("nick")
        if (sessionData.displayName.isNotBlank()) {
            nick = sessionData.displayName
            cred.put("nick", nick)
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.HONOR, cred)
        pending[gameKey] = PendingHonor(done = true, nick = nick, completedAt = System.currentTimeMillis())
        return QrPollResult.Success(nick)
    }

    fun cancelQr(gameKey: String) {
        pending.remove(gameKey)
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.HONOR) ?: return null
        val dev = ensureDevice(context, gameKey)
        var unionToken = cred.optJSONObject("unionToken")
        var nick = cred.optString("nick")
        var diag = "cached"

        var refreshed: HonorGameSession? = null
        if (unionToken != null && unionToken.optString("openId").isNotBlank() && unionToken.optString("token").isNotBlank()) {
            refreshed = runCatching {
                configLogin(config, unionToken.optString("openId"), unionToken.optString("token"), dev)
            }.getOrNull()
            if (refreshed != null) diag = "cfg_ok"
        }
        if (refreshed == null && cred.optString("serviceToken").isNotBlank()) {
            refreshed = runCatching {
                val oauthRes = exchangeOAuthCode(config, cred, dev)
                if (oauthRes.code.isNotBlank()) aggregateLogin(config, oauthRes.code, dev) else null
            }.getOrNull()
            if (refreshed != null) diag = "st_ok"
        }
        if (refreshed != null) {
            unionToken = refreshed.unionToken
            cred.put("unionToken", unionToken)
            if (refreshed.displayName.isNotBlank()) {
                nick = refreshed.displayName
                cred.put("nick", nick)
            }
            cred.put("updatedAt", System.currentTimeMillis())
            ChannelStore.saveCredJson(context, gameKey, ChannelType.HONOR, cred)
        }
        val ut = unionToken ?: return null
        val openId = ut.optString("openId")
        val token = ut.optString("token")
        if (openId.isBlank() || token.isBlank()) return null

        return ChannelSession(
            channel = ChannelType.HONOR,
            loginChannel = ChannelType.HONOR.loginChannel,
            appChannel = ChannelType.HONOR.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = openId,
            session = token,
            udid = dev.optString("accountDeviceId"),
            nick = nick.ifBlank { openId },
            extraSauth = mapOf(
                "get_access_token" to "1",
                "realname" to ChannelSession.REALNAME_DURATION_JSON,
            ),
            diag = diag,
        )
    }
}
