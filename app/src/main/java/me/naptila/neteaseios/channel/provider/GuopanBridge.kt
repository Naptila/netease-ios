package me.naptila.neteaseios.channel.provider

import android.util.Base64
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

internal object GuopanBridge {
    private const val GP_THIRD_LOGIN_URL = "https://partner.guopan.cn/gamesdk/thirdlogin/"
    private const val GP_UPLOAD_CERT_URL = "https://partner.guopan.cn/gamesdk/playerRealIdReport/"
    private const val GP_BRIDGE_SDK_VERSION = "4.0.2"
    private const val GP_CHANNEL_ID = "100"
    private const val GP_CMD_3RD_LOGIN = 1001
    private const val GP_CMD_UPLOAD_CERT = 1202

    data class ThirdLoginResult(
        val gpUin: String,
        val gpToken: String,
        val gpUserName: String,
        val gpZuid: String = "",
    )

    private fun postEncrypted(
        urlStr: String,
        gpAppKey: String,
        func: JSONObject,
        dev: JSONObject,
    ): JSONObject {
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
            urlStr = urlStr,
            method = "POST",
            headers = mapOf("Accept-Encoding" to "identity"),
            body = encoded,
            connectTimeoutMs = 20_000,
            readTimeoutMs = 20_000,
        )
        if (httpResp.statusCode != 200) {
            throw IOException("联运请求失败 (HTTP ${httpResp.statusCode})")
        }
        val rawResp = httpResp.bodyBytes
        if (rawResp.size <= 1) {
            error("联运服务返回空响应")
        }
        val decoded = Base64.decode(rawResp, Base64.DEFAULT)
        val decrypted = ChannelCrypto.xxteaDecrypt(decoded, keyBytes)
            ?: error("联运服务响应解密失败")
        return JSONObject(String(decrypted, StandardCharsets.UTF_8))
    }

    fun thirdLogin(
        gpAppId: String,
        gpAppKey: String,
        gpPid: Int,
        thirdUin: String,
        thirdUserName: String,
        thirdLoginKey: String,
        versionName: String,
        versionCode: Int,
        dev: JSONObject,
        channelLabel: String = "联运",
    ): ThirdLoginResult {
        val thirdReq = JSONObject().apply {
            put("game_ver_name", versionName)
            put("game_ver_code", versionCode)
            put("3rd_pid", gpPid)
            put("3rd_uin", thirdUin)
            put("3rd_username", thirdUserName)
            put("3rd_loginkey", thirdLoginKey)
        }
        val func = JSONObject().apply {
            put("cmd", GP_CMD_3RD_LOGIN)
            put("3rd_login_req", thirdReq)
        }
        val root = postEncrypted(
            urlStr = "$GP_THIRD_LOGIN_URL$gpAppId",
            gpAppKey = gpAppKey,
            func = func,
            dev = dev,
        )
        val funcRes = root.optJSONObject("function_res")
            ?: error("联运登录响应缺少 function_res")
        val result = funcRes.optInt("result", -1)
        if (result != 0) {
            error("${channelLabel}联运登录校验失败 (code=$result)")
        }
        val loginRes = funcRes.optJSONObject("3rd_login_res")
            ?: error("联运登录响应缺少 3rd_login_res")
        val gpUin = loginRes.optString("gp_3rd_uin").trim()
        val gpToken = loginRes.optString("gp_3rd_loginkey").trim()
            .ifBlank { loginRes.optString("gp_3rd_loginKey").trim() }
        val gpUserName = loginRes.optString("gp_3rd_username").trim()
        val gpZuid = loginRes.optString("gp_3rd_zuid").trim()
        if (gpUin.isBlank() || gpToken.isBlank()) {
            error("联运登录未返回有效凭据")
        }
        return ThirdLoginResult(
            gpUin = gpUin,
            gpToken = gpToken,
            gpUserName = gpUserName,
            gpZuid = gpZuid,
        )
    }

    fun uploadPlayerCertInfo(
        gpAppId: String,
        gpAppKey: String,
        gpPid: Int,
        gpUin: String,
        gpZuid: String,
        hasCertified: Boolean,
        age: Int,
        dev: JSONObject,
    ): Boolean {
        val certJson = JSONObject().apply {
            put("age", age)
            put("oversea", false)
            put("id_type", 0)
            put("id", "")
            put("verify_status", if (hasCertified) 1 else 0)
            put("birthday", "")
        }
        val reportReq = JSONObject().apply {
            put("partner_id", gpPid)
            put("appid", gpAppId)
            put("game_uin", gpUin)
            put("zuid", gpZuid)
            put("player_real_info", certJson)
        }
        val func = JSONObject().apply {
            put("cmd", GP_CMD_UPLOAD_CERT)
            put("player_report_req", reportReq)
        }
        val root = postEncrypted(
            urlStr = "$GP_UPLOAD_CERT_URL${gpPid}_$gpAppId",
            gpAppKey = gpAppKey,
            func = func,
            dev = dev,
        )
        return root.optJSONObject("function_res")?.optInt("result", -1) == 200
    }
}
