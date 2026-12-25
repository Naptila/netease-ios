package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import android.os.Build
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

internal object KuaishouChannelProvider {
    private const val OAUTH_AUTHORIZE_URL = "https://open.kuaishou.com/oauth2/authorize"
    private const val GAME_API_HOST = "https://game-channel.gamed.kuaishou.com"
    private const val PATH_GAME_LOGIN = "/game/login?platform=ks"
    private const val PATH_REFRESH_TOKEN = "/game/refresh_token"
    private const val PATH_USER_INFO = "/game/user_info"

    private const val DEFAULT_ALLIN_SDK_VERSION = "1.22.0"
    private const val DEFAULT_KWAI_SDK_VERSION = "1.5.0.465-full"
    private const val DEFAULT_SDK_VERSION = "1.5.0.465"
    private const val DEFAULT_APP_CHANNEL = "kuaishou_new"
    private const val DEFAULT_SCOPE = "user_info"

    private data class KuaishouUserInfo(
        val nick: String,
        val certificated: Boolean,
        val adult: Boolean,
    ) {
        val realnameType: Int
            get() = when {
                !certificated -> 2
                adult -> 0
                else -> 1
            }
    }

    private data class KuaishouLoginResult(
        val gameId: String,
        val gameToken: String,
        val refreshToken: String,
        val userInfo: KuaishouUserInfo?,
    )

    private fun ensureDevice(context: Context, gameKey: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "kuaishou_new")
        if (prev.optString("did").isNotBlank() && prev.optString("udid").isNotBlank()) {
            return prev
        }
        val dev = JSONObject().apply {
            put("did", "ANDROID_${ChannelCrypto.randomHex(16)}")
            put("udid", UUID.randomUUID().toString())
        }
        ChannelStore.saveDeviceJson(context, gameKey, "kuaishou_new", dev)
        return dev
    }

    fun callbackPrefix(config: ChannelConfig): String {
        val pkg = config.get("package_name").trim()
        return "$pkg://login/result"
    }

    fun isCallbackUrl(config: ChannelConfig, url: String): Boolean {
        val prefix = callbackPrefix(config)
        if (prefix.startsWith("://")) return false
        return url.trim().startsWith(prefix, ignoreCase = true)
    }

    fun buildLoginUrl(config: ChannelConfig): String {
        val appId = config.get("app_id").trim()
        require(appId.isNotBlank()) { "缺少快手 App ID" }
        val redirectUri = callbackPrefix(config)
        require(!redirectUri.startsWith("://")) { "缺少快手渠道包名" }
        return Uri.parse(OAUTH_AUTHORIZE_URL)
            .buildUpon()
            .appendQueryParameter("app_id", appId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("state", "1234")
            .appendQueryParameter("scope", DEFAULT_SCOPE)
            .appendQueryParameter("redirect_uri", redirectUri)
            .build()
            .toString()
    }

    fun handleCallback(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        callbackUrl: String,
    ): String {
        val uri = Uri.parse(callbackUrl)
        val code = uri.getQueryParameter("code").orEmpty().trim()
        if (code.isBlank()) {
            val errMsg = uri.getQueryParameter("error_description")
                ?: uri.getQueryParameter("error")
                ?: "快手授权失败：未获取到授权码"
            error(errMsg)
        }

        val appId = config.get("app_id").trim()
        val pkg = config.get("package_name").trim()
        require(appId.isNotBlank() && pkg.isNotBlank()) { "缺少快手渠道参数" }

        val dev = ensureDevice(context, gameKey)
        val loginRes = exchangeOauthCode(config, dev, code)

        val userInfo = loginRes.userInfo ?: runCatching {
            queryUserInfo(config, dev, loginRes.gameId, loginRes.gameToken)
        }.getOrNull() ?: KuaishouUserInfo(nick = "", certificated = true, adult = true)

        val nick = userInfo.nick.ifBlank { loginRes.gameId }
        val prev = ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.KUAISHOU, loginRes.gameId)
        val cred = JSONObject().apply {
            put("gameId", loginRes.gameId)
            put("gameToken", loginRes.gameToken)
            put("refreshToken", loginRes.refreshToken.ifBlank { prev?.optString("refreshToken").orEmpty() })
            put("nick", nick)
            put("certificated", userInfo.certificated)
            put("adult", userInfo.adult)
            put("realnameType", userInfo.realnameType)
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.KUAISHOU, cred)
        return nick
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.KUAISHOU) ?: return null
        val appId = config.get("app_id").trim()
        val pkg = config.get("package_name").trim()
        if (appId.isBlank() || pkg.isBlank()) return null

        val dev = ensureDevice(context, gameKey)
        var gameId = cred.optString("gameId").trim()
        var gameToken = cred.optString("gameToken").trim()
        var refreshToken = cred.optString("refreshToken").trim()
        var nick = cred.optString("nick").trim()
        var realnameType = cred.optInt("realnameType", 0)
        var diag = "kuaishou_cached"

        if (gameId.isBlank() || gameToken.isBlank()) return null

        if (refreshToken.isNotBlank()) {
            val refreshed = runCatching {
                refreshGameToken(config, dev, refreshToken, gameId)
            }.getOrNull()
            if (refreshed != null) {
                gameId = refreshed.gameId.ifBlank { gameId }
                gameToken = refreshed.gameToken
                if (refreshed.refreshToken.isNotBlank()) {
                    refreshToken = refreshed.refreshToken
                }
                val u = refreshed.userInfo
                if (u != null) {
                    if (u.nick.isNotBlank()) nick = u.nick
                    realnameType = u.realnameType
                    cred.put("certificated", u.certificated)
                    cred.put("adult", u.adult)
                    cred.put("realnameType", realnameType)
                }
                cred.put("gameId", gameId)
                cred.put("gameToken", gameToken)
                cred.put("refreshToken", refreshToken)
                if (nick.isNotBlank()) cred.put("nick", nick)
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.KUAISHOU, cred)
                diag = "kuaishou_refreshed"
            }
        }

        val realnameJson = JSONObject().put("realname_type", realnameType).toString()
        val loginChannel = config.effectiveLoginChannel()
        val appChannel = config.get("app_channel", DEFAULT_APP_CHANNEL)
        val sdkVersion = config.sdkVersion.ifBlank { DEFAULT_SDK_VERSION }

        return ChannelSession(
            channel = ChannelType.KUAISHOU,
            loginChannel = loginChannel,
            appChannel = appChannel,
            sdkVersion = sdkVersion,
            uid = gameId,
            session = gameToken,
            udid = dev.optString("udid"),
            nick = nick.ifBlank { gameId },
            extraSauth = mapOf("realname" to realnameJson),
            diag = diag,
        )
    }

    private fun buildHeaders(
        config: ChannelConfig,
        dev: JSONObject,
        contentType: String? = null,
        gameToken: String? = null,
        gameId: String? = null,
    ): Map<String, String> {
        val appId = config.get("app_id").trim()
        val pkg = config.get("package_name").trim()
        val did = dev.optString("did")
        val model = runCatching {
            URLEncoder.encode(Build.MODEL.orEmpty().ifBlank { "Android" }, "UTF-8")
        }.getOrDefault("Android")
        val rom = runCatching {
            URLEncoder.encode(Build.DISPLAY.orEmpty().ifBlank { "Android" }, "UTF-8")
        }.getOrDefault("Android")

        val cookieParts = ArrayList<String>(5).apply {
            add("app_id=$appId")
            if (did.isNotBlank()) add("did=$did")
            add("language=zh-CN")
            if (!gameToken.isNullOrBlank()) add("game_token=$gameToken")
            if (!gameId.isNullOrBlank()) add("game_id=$gameId")
        }

        val headers = LinkedHashMap<String, String>()
        if (!contentType.isNullOrBlank()) {
            headers["Content-Type"] = contentType
        }
        headers["Cookie"] = cookieParts.joinToString("; ")
        headers["device-id"] = did
        headers["kanas-device-id"] = did
        headers["os"] = "ANDROID_PHONE"
        headers["os-version"] = Build.VERSION.RELEASE.orEmpty().ifBlank { "14" }
        headers["device-model"] = model
        headers["device-rom"] = rom
        headers["network-type"] = "WIFI"
        headers["sdk-version"] = DEFAULT_ALLIN_SDK_VERSION
        headers["kwai-sdk-version"] = DEFAULT_KWAI_SDK_VERSION
        headers["app-version"] = config.get("version_name", "1.0.0")
        headers["app-version-code"] = config.get("version_code", "100")
        headers["packageName"] = pkg
        headers["channel"] = "ks"
        headers["user-agent"] = "game-cloud-sdk"
        headers["sdk-branch"] = "fixLoginRiskControl"
        headers["locale"] = "zh_CN"
        headers["context-app-id"] = appId
        return headers
    }

    private fun exchangeOauthCode(
        config: ChannelConfig,
        dev: JSONObject,
        code: String,
    ): KuaishouLoginResult {
        val body = JSONObject().put("code", code).toString()
        val resp = ChannelHttp.request(
            urlStr = "$GAME_API_HOST$PATH_GAME_LOGIN",
            method = "POST",
            headers = buildHeaders(config, dev, contentType = "application/json; charset=utf-8"),
            body = body,
        )
        if (resp.statusCode != 200) {
            error("快手登录接口异常 (HTTP ${resp.statusCode})")
        }
        val json = JSONObject(resp.body)
        val result = json.optInt("result", -1)
        if (result != 1) {
            val msg = json.optString("error_msg").ifBlank {
                if (result == 100201116) "该快手账号已被封禁" else "快手登录失败 (code=$result)"
            }
            error(msg)
        }
        val gameId = json.optString("game_id").trim()
        val gameToken = json.optString("game_token").trim()
        if (gameId.isBlank() || gameToken.isBlank()) {
            error("快手登录未返回有效凭据")
        }
        return KuaishouLoginResult(
            gameId = gameId,
            gameToken = gameToken,
            refreshToken = json.optString("refresh_token").trim(),
            userInfo = parseUserInfo(json.optJSONObject("user_info")),
        )
    }

    private fun refreshGameToken(
        config: ChannelConfig,
        dev: JSONObject,
        refreshToken: String,
        gameId: String,
    ): KuaishouLoginResult {
        val form = ChannelHttp.encodeForm(
            linkedMapOf(
                "refresh_token" to refreshToken,
                "game_id" to gameId,
            ),
        )
        val resp = ChannelHttp.request(
            urlStr = "$GAME_API_HOST$PATH_REFRESH_TOKEN",
            method = "POST",
            headers = buildHeaders(config, dev, contentType = "application/x-www-form-urlencoded"),
            body = form,
        )
        if (resp.statusCode != 200) {
            error("快手续期异常 (HTTP ${resp.statusCode})")
        }
        val json = JSONObject(resp.body)
        val result = json.optInt("result", -1)
        if (result != 1) {
            error("快手续期失败 (code=$result)")
        }
        val newToken = json.optString("game_token").trim()
        if (newToken.isBlank()) {
            error("快手续期未返回有效 token")
        }
        return KuaishouLoginResult(
            gameId = json.optString("game_id").trim().ifBlank { gameId },
            gameToken = newToken,
            refreshToken = json.optString("refresh_token").trim(),
            userInfo = parseUserInfo(json.optJSONObject("user_info")),
        )
    }

    private fun queryUserInfo(
        config: ChannelConfig,
        dev: JSONObject,
        gameId: String,
        gameToken: String,
    ): KuaishouUserInfo? {
        val url = "$GAME_API_HOST$PATH_USER_INFO?game_id=${ChannelHttp.quoteStrict(gameId)}"
        val resp = ChannelHttp.request(
            urlStr = url,
            method = "GET",
            headers = buildHeaders(config, dev, gameToken = gameToken, gameId = gameId),
        )
        if (resp.statusCode != 200) return null
        val json = JSONObject(resp.body)
        if (json.optInt("result", -1) != 1) return null
        return parseUserInfo(json)
    }

    private fun parseUserInfo(obj: JSONObject?): KuaishouUserInfo? {
        if (obj == null) return null
        val nick = obj.optString("user_name").trim()
        val hasRealnameFields = obj.has("certificated") || obj.has("adult")
        if (nick.isBlank() && !hasRealnameFields) return null
        return KuaishouUserInfo(
            nick = nick,
            certificated = obj.optBoolean("certificated", true),
            adult = obj.optBoolean("adult", true),
        )
    }
}
