package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.proxy.ProxyLog
import org.json.JSONObject
import java.util.UUID

internal object AppleChannelProvider {
    private const val UPSTREAM_ORIGIN = "https://service.mkey.163.com"
    private const val IOS_CV = "i5.19.2"
    private const val IOS_APP_CHANNEL = "app_store"
    private const val OPT_FIELDS =
        "nickname,avatar,realname_status,realname_verify_status,mobile_bind_status," +
            "mask_related_mobile,related_login_status,detect_is_new_user"

    data class AppleDeviceState(
        val deviceId: String,
        val udid: String,
    )

    private fun normalizeShortGameId(gameId: String): String {
        val trimmed = gameId.trim()
        val dash = trimmed.lastIndexOf('-')
        return if (dash >= 0 && dash + 1 < trimmed.length) trimmed.substring(dash + 1) else trimmed
    }

    fun ensureDevice(context: Context, gameKey: String, gameId: String, jfGameId: String): AppleDeviceState {
        val saved = ChannelStore.loadDeviceJson(context, gameKey, "apple")
        val savedDevId = saved.optString("deviceId")
        val savedUdid = saved.optString("udid")
        if (savedDevId.isNotBlank() && savedUdid.isNotBlank()) {
            return AppleDeviceState(deviceId = savedDevId, udid = savedUdid)
        }

        val udid = UUID.randomUUID().toString().uppercase()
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
        val deviceId = devObj.optString("id")
        if (deviceId.isBlank()) {
            throw IllegalStateException("初始化设备返回空 device_id")
        }
        ChannelStore.saveDeviceJson(
            context,
            gameKey,
            "apple",
            JSONObject().apply {
                put("deviceId", deviceId)
                put("udid", udid)
            },
        )
        return AppleDeviceState(deviceId = deviceId, udid = udid)
    }

    fun buildWebLoginUrl(gameId: String, jfGameId: String, deviceId: String): String {
        val params = linkedMapOf(
            "cv" to IOS_CV,
            "gv" to "1.0.0",
            "sv" to "18.0",
            "app_channel" to IOS_APP_CHANNEL,
            "app_mode" to "2",
            "game_id" to gameId,
            "jf_game_id" to jfGameId,
            "device_id" to deviceId,
            "sc" to "0",
            "opt_fields" to OPT_FIELDS,
        )
        return "$UPSTREAM_ORIGIN/mpay/api/users/login/apple/auth?${ChannelHttp.encodeForm(params)}"
    }

    fun completeWebLogin(
        context: Context,
        gameKey: String,
        gameId: String,
        jfGameId: String,
        device: AppleDeviceState,
        rawUserJson: String,
    ): String {
        val root = JSONObject(rawUserJson.trim())
        val user = root.optJSONObject("user") ?: root
        val uid = user.optString("id").trim()
        val token = user.optString("token").trim()
        if (uid.isBlank() || token.isBlank()) {
            throw IllegalStateException("Apple 授权返回缺少账号或会话凭据")
        }
        val nick = user.optString("nickname").trim()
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
            put("realnameStatus", user.optInt("realname_status", 1))
            put("realnameVerifyStatus", user.optInt("realname_verify_status", 2))
            put("mobileBindStatus", user.optInt("mobile_bind_status", 0))
            put("relatedLoginStatus", user.optInt("related_login_status", 0))
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.APPLE, cred)
        return nick
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.APPLE) ?: return null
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

        // Refresh / validate MPay session before injecting into game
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
                ProxyLog.add("[Apple] 会话已失效 (HTTP ${refreshOutcome.statusCode})，请重新登录 Apple ID")
                return null
            }
            if (refreshOutcome.statusCode in 200..299) {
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
                    ChannelStore.saveCredJson(context, gameKey, ChannelType.APPLE, cred)
                    diag = "refreshed"
                }
            }
        }

        return ChannelSession(
            channel = ChannelType.APPLE,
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
