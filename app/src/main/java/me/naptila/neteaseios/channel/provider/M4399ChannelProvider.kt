package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object M4399ChannelProvider {
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36"
    const val CALLBACK_PREFIX = "https://m.4399api.com/openapi/oauth-callback.html"
    private const val OAUTH_API = "https://m.4399api.com/openapiv2/oauth.html"
    private const val REFRESH_API = "https://m.4399api.com/openapiv2/oauth-getinfobyrefresh.html"
    private const val CANAL = "4399com"

    private fun buildUdid(): String {
        val ts = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
        val prefix = ts + ChannelCrypto.md5Hex(ChannelCrypto.randomHex(32)) + "00"
        return prefix + ChannelCrypto.md5Hex("cn.m4399.uuid$prefix").take(14)
    }

    private fun ensureDevice(context: Context, gameKey: String, config: ChannelConfig, uid: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "m4399")
        val udid = prev.optString("UDID").ifBlank { buildUdid() }
        val dev = JSONObject().apply {
            put("DEVICE_IDENTIFIER", prev.optString("DEVICE_IDENTIFIER").ifBlank { "pc-idv-login" })
            put("PLATFORM_TYPE", "android")
            put("SDK_VERSION", config.sdkVersion)
            put("GAME_KEY", config.get("game_key", "114816"))
            put("GAME_VERSION", config.get("game_version", "1.0.0"))
            put("GAME_VERSION_CODE", config.getInt("game_version_code", 100))
            put("BID", config.get("package_name"))
            put("RUNTIME", "android")
            put("CANAL_IDENTIFIER", CANAL)
            put("UDID", udid)
            put("DEBUG", "false")
            put("VIP_INFO", "")
            put("TEAM", 0)
            put("UID", uid)
            put("SCREEN_RESOLUTION", "1080*1920")
            put("DEVICE_MODEL", "Pixel 7")
            put("SYSTEM_VERSION", "13")
            put("NETWORK_TYPE", "wifi")
        }
        if (prev.optString("UDID").isBlank()) {
            ChannelStore.saveDeviceJson(context, gameKey, "m4399", dev)
        }
        return dev
    }

    private fun post4399(url: String, device: JSONObject, extra: Map<String, String>): JSONObject {
        val body = "device=${ChannelHttp.quoteStrict(device.toString())}&${ChannelHttp.encodeForm(extra)}"
        val resp = ChannelHttp.request(
            urlStr = url,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
                "User-Agent" to USER_AGENT,
            ),
            body = body,
        )
        return runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
    }

    private fun isOk(data: JSONObject?): Boolean {
        if (data == null) return false
        val code = data.optString("code")
        val r = data.optJSONObject("result") ?: return false
        return (code == "100" || code == "200") && r.optString("uid").isNotBlank() && r.optString("state").isNotBlank()
    }

    fun requestLoginUrl(context: Context, gameKey: String, config: ChannelConfig): String {
        val dev = ensureDevice(context, gameKey, config, "")
        val res = post4399(OAUTH_API, dev, mapOf("top_bar" to "1"))
        val code = res.optString("code")
        val result = res.optJSONObject("result")
        val loginUrl = result?.optString("login_url").orEmpty()
            .ifBlank { result?.optString("login_url_backup").orEmpty() }
        if (code != "607" || loginUrl.isBlank()) {
            throw IllegalStateException("获取 4399 登录链接失败 (code=$code)")
        }
        return loginUrl
    }

    fun handleCallback(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        callbackUrl: String,
        cookieHeader: String?,
    ): String {
        val uri = Uri.parse(callbackUrl)
        val refreshToken = uri.getQueryParameter("refresh_token").orEmpty()
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = USER_AGENT
        if (!cookieHeader.isNullOrBlank()) {
            headers["Cookie"] = cookieHeader
        }
        val resp = ChannelHttp.request(urlStr = callbackUrl, method = "GET", headers = headers)
        val data = runCatching { JSONObject(resp.body) }.getOrNull()
        if (!isOk(data)) {
            val code = data?.optString("code") ?: "http_${resp.statusCode}"
            throw IllegalStateException("4399 回调换取凭据失败 (code=$code)")
        }
        val r = data!!.getJSONObject("result")
        val uid = r.optString("uid")
        val prev = ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.M4399, uid)
        val nick = r.optString("nick").ifBlank { r.optString("username") }.ifBlank { uid }
        val dev = ensureDevice(context, gameKey, config, uid)
        val cred = JSONObject().apply {
            put("uid", uid)
            put("state", r.optString("state"))
            put("accessToken", r.optString("access_token").ifBlank { prev?.optString("accessToken").orEmpty() })
            put("refreshToken", refreshToken.ifBlank { prev?.optString("refreshToken").orEmpty() })
            put("nick", nick)
            put("udid", dev.optString("UDID"))
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.M4399, cred)
        return nick
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
        val stored = ChannelStore.loadCredJson(context, gameKey, ChannelType.M4399) ?: return null
        var uid = stored.optString("uid")
        var state = stored.optString("state")
        if (uid.isBlank() || state.isBlank()) return null

        val refreshToken = stored.optString("refreshToken")
        var accessToken = stored.optString("accessToken")
        var nick = stored.optString("nick").ifBlank { uid }
        val dev = ensureDevice(context, gameKey, config, "")
        val udid = stored.optString("udid").ifBlank { dev.optString("UDID") }
        var diag = "cached"

        if (refreshToken.isNotBlank()) {
            runCatching {
                val r = post4399(
                    REFRESH_API,
                    ensureDevice(context, gameKey, config, uid),
                    mapOf("refresh_token" to refreshToken, "source" to "4399", "cloud_ext" to ""),
                )
                if (isOk(r)) {
                    val res = r.getJSONObject("result")
                    uid = res.optString("uid")
                    state = res.optString("state")
                    accessToken = res.optString("access_token").ifBlank { accessToken }
                    nick = res.optString("nick").ifBlank { nick }
                    diag = "rt_ok"
                }
            }
        }
        if (diag == "cached") {
            runCatching {
                val r = post4399(
                    OAUTH_API,
                    dev,
                    mapOf("state" to state, "source" to "4399", "refresh" to "1"),
                )
                if (isOk(r)) {
                    val res = r.getJSONObject("result")
                    uid = res.optString("uid")
                    state = res.optString("state")
                    diag = "state_ok"
                }
            }
        }

        val updated = JSONObject().apply {
            put("uid", uid)
            put("state", state)
            put("accessToken", accessToken)
            put("refreshToken", refreshToken)
            put("nick", nick)
            put("udid", udid)
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.M4399, updated)

        return ChannelSession(
            channel = ChannelType.M4399,
            loginChannel = ChannelType.M4399.loginChannel,
            appChannel = ChannelType.M4399.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = uid,
            session = state,
            udid = udid,
            nick = nick,
            extraSauth = mapOf(
                "get_access_token" to "1",
                "realname" to ChannelSession.REALNAME_ADULT_JSON,
            ),
            diag = diag,
        )
    }
}
