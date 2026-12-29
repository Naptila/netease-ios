package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.QrPollResult
import me.naptila.neteaseios.channel.QrStartResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.proxy.ProxyLog
import org.json.JSONObject
import java.util.UUID

internal object QQChannelProvider {
    private const val UPSTREAM_ORIGIN = "https://service.mkey.163.com"
    private const val IOS_CV = "i5.19.2"
    private const val IOS_APP_CHANNEL = "app_store"
    private const val OPT_FIELDS =
        "nickname,avatar,realname_status,realname_verify_status,mobile_bind_status," +
            "mask_related_mobile,related_login_status,detect_is_new_user"

    data class IosQqDeviceState(
        val deviceId: String,
        val udid: String,
    )

    private fun normalizeShortGameId(gameId: String): String {
        val trimmed = gameId.trim()
        val dash = trimmed.lastIndexOf('-')
        return if (dash >= 0 && dash + 1 < trimmed.length) trimmed.substring(dash + 1) else trimmed
    }

    fun buildLoginUrl(config: ChannelConfig): String {
        val qqAppId = config.get("qq_app_id").trim()
        return "https://openmobile.qq.com/oauth2.0/m_authorize" +
            "?client_id=${ChannelHttp.quoteStrict(qqAppId)}&scope=all" +
            "&redirect_uri=auth://tauth.qq.com/&style=qr&response_type=token"
    }

    private fun qrSessionKey(gameKey: String): String = "ios_qq:$gameKey"

    fun startQr(gameKey: String, config: ChannelConfig): QrStartResult =
        QqPtQrAuthHelper.startQr(
            sessionKey = qrSessionKey(gameKey),
            clientId = config.get("qq_app_id"),
            responseType = "token",
            webFallbackUrl = buildLoginUrl(config),
        )

    fun pollQr(context: Context, gameKey: String, config: ChannelConfig): QrPollResult =
        when (val outcome = QqPtQrAuthHelper.pollQr(qrSessionKey(gameKey))) {
            QqPtQrAuthHelper.PollOutcome.Pending -> QrPollResult.Pending("等待 QQ 授权确认…")
            QqPtQrAuthHelper.PollOutcome.Scanned -> QrPollResult.Scanned("已扫码，请在 QQ 内确认登录…")
            is QqPtQrAuthHelper.PollOutcome.Expired -> QrPollResult.Expired(outcome.message)
            is QqPtQrAuthHelper.PollOutcome.Error -> QrPollResult.Error(outcome.message)
            is QqPtQrAuthHelper.PollOutcome.Authorized -> {
                when (val oauth = outcome.oauth) {
                    is QqPtQrAuthHelper.OAuthFlowResult.Implicit -> {
                        val nick = completeOAuthToken(
                            context = context,
                            gameKey = gameKey,
                            config = config,
                            accessToken = oauth.accessToken,
                            openidHint = oauth.openid,
                        )
                        QrPollResult.Success(nick.ifBlank { outcome.callbackNick })
                    }
                    is QqPtQrAuthHelper.OAuthFlowResult.Code -> {
                        QrPollResult.Error("QQ 返回了非预期授权码模式，请改用网页登录")
                    }
                }
            }
        }

    fun cancelQr(gameKey: String) {
        QqPtQrAuthHelper.cancelQr(qrSessionKey(gameKey))
    }

    private fun ensureDevice(
        context: Context,
        gameKey: String,
        gameId: String,
        jfGameId: String,
    ): IosQqDeviceState {
        val saved = ChannelStore.loadDeviceJson(context, gameKey, "ios_qq")
        val savedDevId = saved.optString("deviceId").trim()
        val savedUdid = saved.optString("udid").trim()
        val savedGameId = saved.optString("gameId").trim()
        if (savedDevId.isNotBlank() && savedUdid.isNotBlank() &&
            (savedGameId.isBlank() || savedGameId == gameId)
        ) {
            return IosQqDeviceState(deviceId = savedDevId, udid = savedUdid)
        }

        val udid = savedUdid.ifBlank { UUID.randomUUID().toString().uppercase() }
        val mac = ChannelCrypto.randomHex(16)
        val uniqueId = ChannelCrypto.randomHex(16)
        val params = linkedMapOf(
            "cv" to IOS_CV,
            "gv" to "1.0.0",
            "sv" to "18.0",
            "app_channel" to IOS_APP_CHANNEL,
            "app_mode" to "2",
            "game_id" to gameId,
            "jf_game_id" to jfGameId,
            "sc" to "0",
            "mac" to mac,
            "init_urs_device" to "0",
            "unique_id" to uniqueId,
            "device_name" to "iPhone",
            "device_type" to "iPhone15,2",
            "device_model" to "iPhone15,2",
            "resolution" to "1179*2556",
            "system_name" to "iOS",
            "system_version" to "18.0",
            "udid" to udid,
        )
        val resp = ChannelHttp.request(
            urlStr = "$UPSTREAM_ORIGIN/mpay/games/${Uri.encode(gameId)}/devices",
            method = "POST",
            body = ChannelHttp.encodeForm(params),
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "User-Agent" to "NeteaseMobileGame/$IOS_CV",
            ),
        )
        if (resp.statusCode !in 200..299) {
            throw IllegalStateException("初始化网易设备标识失败 (HTTP ${resp.statusCode})")
        }
        val devObj = JSONObject(resp.body).optJSONObject("device")
            ?: throw IllegalStateException("初始化设备响应缺少 device 字段")
        val deviceId = devObj.optString("id").trim()
        if (deviceId.isBlank()) {
            throw IllegalStateException("初始化设备返回空 device_id")
        }
        ChannelStore.saveDeviceJson(
            context,
            gameKey,
            "ios_qq",
            JSONObject().apply {
                put("deviceId", deviceId)
                put("udid", udid)
                put("gameId", gameId)
            },
        )
        return IosQqDeviceState(deviceId = deviceId, udid = udid)
    }

    private fun fetchOpenId(accessToken: String): String {
        val resp = ChannelHttp.request(
            urlStr = "https://graph.qq.com/oauth2.0/me?access_token=${ChannelHttp.quoteStrict(accessToken)}",
            method = "GET",
        )
        if (resp.statusCode !in 200..299) {
            throw IllegalStateException("获取 QQ OpenID 失败 (HTTP ${resp.statusCode})")
        }
        val body = resp.body.trim()
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        if (start < 0 || end <= start) {
            throw IllegalStateException("QQ OpenID 响应格式异常")
        }
        val obj = JSONObject(body.substring(start, end + 1))
        if (obj.has("error")) {
            val desc = obj.optString("error_description").ifBlank { obj.optString("error") }
            throw IllegalStateException("QQ 授权校验失败: $desc")
        }
        val openid = obj.optString("openid").trim()
        if (openid.isBlank()) {
            throw IllegalStateException("QQ 未返回有效 openid")
        }
        return openid
    }

    private fun fetchQqNickname(qqAppId: String, openid: String, accessToken: String): String =
        runCatching {
            val resp = ChannelHttp.request(
                urlStr = "https://graph.qq.com/user/get_user_info" +
                    "?access_token=${ChannelHttp.quoteStrict(accessToken)}" +
                    "&oauth_consumer_key=${ChannelHttp.quoteStrict(qqAppId)}" +
                    "&openid=${ChannelHttp.quoteStrict(openid)}",
                method = "GET",
            )
            JSONObject(resp.body).optString("nickname").trim()
        }.getOrDefault("")

    private fun loginMpayQq(
        gameId: String,
        jfGameId: String,
        deviceId: String,
        openid: String,
        accessToken: String,
    ): JSONObject {
        val un = ChannelCrypto.md5Hex(openid)
        val params = linkedMapOf(
            "cv" to IOS_CV,
            "gv" to "1.0.0",
            "sv" to "18.0",
            "app_channel" to IOS_APP_CHANNEL,
            "app_mode" to "2",
            "game_id" to gameId,
            "jf_game_id" to jfGameId,
            "device_id" to deviceId,
            "ext_user_id" to openid,
            "ext_access_token" to accessToken,
            "opt_fields" to OPT_FIELDS,
            "sc" to "0",
        )
        val resp = ChannelHttp.request(
            urlStr = "$UPSTREAM_ORIGIN/mpay/api/users/login/qq?un=${ChannelHttp.quoteStrict(un)}",
            method = "POST",
            body = ChannelHttp.encodeForm(params),
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "User-Agent" to "NeteaseMobileGame/$IOS_CV",
            ),
        )
        val root = runCatching { JSONObject(resp.body.trim()) }.getOrNull()
        if (resp.statusCode !in 200..299 || root == null) {
            val code = root?.optInt("code", resp.statusCode) ?: resp.statusCode
            val reason = root?.optString("reason").orEmpty().ifBlank { "HTTP ${resp.statusCode}" }
            throw IllegalStateException("iOS QQ 登录失败: $reason (code=$code)")
        }
        val user = root.optJSONObject("user")
            ?: throw IllegalStateException("iOS QQ 登录响应缺少 user 字段")
        val uid = user.optString("id").trim()
        val token = user.optString("token").trim()
        if (uid.isBlank() || token.isBlank()) {
            throw IllegalStateException("iOS QQ 登录返回缺少账号或会话凭据")
        }
        return user
    }

    fun completeOAuthToken(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        accessToken: String,
        openidHint: String = "",
    ): String {
        val atk = accessToken.trim()
        if (atk.isBlank()) {
            throw IllegalStateException("QQ 授权未返回 access_token")
        }
        val qqAppId = config.get("qq_app_id").trim()
        if (qqAppId.isBlank()) {
            throw IllegalStateException("缺少 iOS QQ AppID 配置")
        }
        val gameId = config.get("game_id").trim().ifBlank { gameKey }
        val jfGameId = config.get("jf_game_id").trim().ifBlank { normalizeShortGameId(gameId) }

        val openid = openidHint.trim().ifBlank { fetchOpenId(atk) }
        val device = ensureDevice(context, gameKey, gameId, jfGameId)
        val user = loginMpayQq(gameId, jfGameId, device.deviceId, openid, atk)

        val uid = user.optString("id").trim()
        val token = user.optString("token").trim()
        val qqNick = fetchQqNickname(qqAppId, openid, atk)
        val nick = user.optString("nickname").trim()
            .ifBlank { qqNick }
            .ifBlank { user.optString("display_username").trim() }
            .ifBlank { user.optString("client_username").trim() }
            .ifBlank { uid }

        val cred = JSONObject().apply {
            put("uid", uid)
            put("token", token)
            put("nick", nick)
            put("deviceId", device.deviceId)
            put("udid", device.udid)
            put("gameId", gameId)
            put("jfGameId", jfGameId)
            put("qqOpenId", openid)
            put("qqAccessToken", atk)
            put("realnameStatus", user.optInt("realname_status", 1))
            put("realnameVerifyStatus", user.optInt("realname_verify_status", 2))
            put("mobileBindStatus", user.optInt("mobile_bind_status", 0))
            put("relatedLoginStatus", user.optInt("related_login_status", 0))
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.IOS_QQ, cred)
        return nick
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.IOS_QQ) ?: return null
        val uid = cred.optString("uid").trim()
        var token = cred.optString("token").trim()
        val deviceId = cred.optString("deviceId").trim()
        val udid = cred.optString("udid").trim()
        if (uid.isBlank() || token.isBlank() || deviceId.isBlank()) {
            return null
        }

        val gameId = cred.optString("gameId").trim()
            .ifBlank { config.get("game_id").ifBlank { gameKey } }
        val jfGameId = cred.optString("jfGameId").trim()
            .ifBlank { config.get("jf_game_id").ifBlank { normalizeShortGameId(gameId) } }
        var nick = cred.optString("nick").trim().ifBlank { uid }
        var realnameStatus = cred.optInt("realnameStatus", 1)
        var realnameVerifyStatus = cred.optInt("realnameVerifyStatus", 2)
        var mobileBindStatus = cred.optInt("mobileBindStatus", 0)
        var relatedLoginStatus = cred.optInt("relatedLoginStatus", 0)

        val refreshParams = linkedMapOf(
            "token" to token,
            "verify_status" to "0",
            "login_for" to "1",
            "opt_fields" to OPT_FIELDS,
            "cv" to IOS_CV,
            "gv" to "1.0.0",
            "sv" to "18.0",
            "app_channel" to IOS_APP_CHANNEL,
            "app_mode" to "2",
            "jf_game_id" to jfGameId,
            "sc" to "0",
        )
        val refreshUrl = "$UPSTREAM_ORIGIN/mpay/games/${Uri.encode(gameId)}/devices/${Uri.encode(deviceId)}" +
            "/users/${Uri.encode(uid)}?${ChannelHttp.encodeForm(refreshParams)}"
        val refreshOutcome = runCatching {
            ChannelHttp.request(
                urlStr = refreshUrl,
                method = "GET",
                headers = mapOf("User-Agent" to "NeteaseMobileGame/$IOS_CV"),
            )
        }.getOrNull()

        var diag = "cached"
        if (refreshOutcome != null) {
            if (refreshOutcome.statusCode == 401 || refreshOutcome.statusCode == 403) {
                // Attempt silent re-auth with stored QQ access token before marking expired
                val savedOpenId = cred.optString("qqOpenId").trim()
                val savedAtk = cred.optString("qqAccessToken").trim()
                val reloginUser = if (savedOpenId.isNotBlank() && savedAtk.isNotBlank()) {
                    runCatching {
                        loginMpayQq(gameId, jfGameId, deviceId, savedOpenId, savedAtk)
                    }.getOrNull()
                } else {
                    null
                }
                if (reloginUser == null) {
                    ProxyLog.add("[iOS QQ] 会话已失效 (HTTP ${refreshOutcome.statusCode})，请重新登录 iOS QQ")
                    return null
                }
                val newToken = reloginUser.optString("token").trim()
                if (newToken.isBlank()) {
                    ProxyLog.add("[iOS QQ] 会话续签返回空凭据，请重新登录 iOS QQ")
                    return null
                }
                token = newToken
                val refreshedNick = reloginUser.optString("nickname").trim()
                    .ifBlank { reloginUser.optString("display_username").trim() }
                    .ifBlank { reloginUser.optString("client_username").trim() }
                if (refreshedNick.isNotBlank()) {
                    nick = refreshedNick
                }
                realnameStatus = reloginUser.optInt("realname_status", realnameStatus)
                realnameVerifyStatus = reloginUser.optInt("realname_verify_status", realnameVerifyStatus)
                mobileBindStatus = reloginUser.optInt("mobile_bind_status", mobileBindStatus)
                relatedLoginStatus = reloginUser.optInt("related_login_status", relatedLoginStatus)
                cred.put("token", token)
                cred.put("nick", nick)
                cred.put("realnameStatus", realnameStatus)
                cred.put("realnameVerifyStatus", realnameVerifyStatus)
                cred.put("mobileBindStatus", mobileBindStatus)
                cred.put("relatedLoginStatus", relatedLoginStatus)
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.IOS_QQ, cred)
                diag = "reauth_qq"
            } else if (refreshOutcome.statusCode in 200..299) {
                val userObj = runCatching { JSONObject(refreshOutcome.body).optJSONObject("user") }.getOrNull()
                if (userObj != null) {
                    val refreshedToken = userObj.optString("token").trim()
                    if (refreshedToken.isNotBlank()) {
                        token = refreshedToken
                    }
                    val refreshedNick = userObj.optString("nickname").trim()
                        .ifBlank { userObj.optString("display_username").trim() }
                        .ifBlank { userObj.optString("client_username").trim() }
                    if (refreshedNick.isNotBlank()) {
                        nick = refreshedNick
                    }
                    realnameStatus = userObj.optInt("realname_status", realnameStatus)
                    realnameVerifyStatus = userObj.optInt("realname_verify_status", realnameVerifyStatus)
                    mobileBindStatus = userObj.optInt("mobile_bind_status", mobileBindStatus)
                    relatedLoginStatus = userObj.optInt("related_login_status", relatedLoginStatus)
                    cred.put("token", token)
                    cred.put("nick", nick)
                    cred.put("realnameStatus", realnameStatus)
                    cred.put("realnameVerifyStatus", realnameVerifyStatus)
                    cred.put("mobileBindStatus", mobileBindStatus)
                    cred.put("relatedLoginStatus", relatedLoginStatus)
                    cred.put("updatedAt", System.currentTimeMillis())
                    ChannelStore.saveCredJson(context, gameKey, ChannelType.IOS_QQ, cred)
                    diag = "refreshed"
                }
            }
        }

        return ChannelSession(
            channel = ChannelType.IOS_QQ,
            loginChannel = "netease",
            appChannel = IOS_APP_CHANNEL,
            sdkVersion = "5.19.2",
            uid = uid,
            session = token,
            udid = udid.ifBlank { deviceId },
            nick = nick,
            extraSauth = mapOf(
                "realname_status" to realnameStatus.toString(),
                "realname_verify_status" to realnameVerifyStatus.toString(),
                "mobile_bind_status" to mobileBindStatus.toString(),
                "related_login_status" to relatedLoginStatus.toString(),
            ),
            diag = diag,
        )
    }
}
