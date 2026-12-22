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
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal object BilibiliChannelProvider {
    private const val QR_GEN_URL = "https://wpg-api.biligame.com/api/pcg/qrcode/login/generate"
    private const val QR_POLL_URL = "https://wpg-api.biligame.com/api/pcg/qrcode/login/status/poll"
    private const val AUTO_LOGIN_URL = "https://wpg-api.biligame.com/api/pcg/auto.login"

    private val pendingTickets = ConcurrentHashMap<String, String>()

    private fun sign(params: Map<String, String>, appKey: String): String {
        val plain = params.keys.sorted()
            .filter { it != "sign" }
            .joinToString("") { params[it].orEmpty() }
        return ChannelCrypto.md5Hex(plain + appKey)
    }

    fun startQr(gameKey: String, config: ChannelConfig): QrStartResult {
        val params = LinkedHashMap<String, String>()
        params["game_id"] = config.get("bili_game_id")
        params["timestamp"] = (System.currentTimeMillis() / 1000L).toString()
        params["sign"] = sign(params, config.get("app_key"))

        val resp = ChannelHttp.request(
            urlStr = QR_GEN_URL,
            method = "POST",
            headers = mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            body = ChannelHttp.encodeForm(params),
        )
        val data = JSONObject(resp.body)
        val ticket = data.optString("ticket")
        if (data.optInt("code", -1) != 0 || ticket.isBlank()) {
            throw IllegalStateException("B站二维码生成失败 (code=${data.optInt("code", -1)})")
        }
        val redirectUrl = data.optString("redirect_url").ifBlank { "https://game.bilibili.com/sdk/scanH5/" }
        val gameBaseId = if (data.has("game_base_id") && !data.isNull("game_base_id")) {
            data.opt("game_base_id")?.toString().orEmpty()
        } else {
            ""
        }
        val sep = if (redirectUrl.contains('?')) '&' else '?'
        val qrContent = "${redirectUrl}${sep}ticket=${ChannelHttp.quoteStrict(ticket)}&fromNative=false&id=${ChannelHttp.quoteStrict(gameBaseId)}"
        pendingTickets[gameKey] = ticket
        return QrStartResult(
            qrText = qrContent,
            tip = "请使用哔哩哔哩 App 扫码并确认登录",
        )
    }

    fun pollQr(context: Context, gameKey: String, config: ChannelConfig): QrPollResult {
        val ticket = pendingTickets[gameKey] ?: return QrPollResult.Expired("请先生成二维码")
        val params = LinkedHashMap<String, String>()
        params["game_id"] = config.get("bili_game_id")
        params["is_gov_ver"] = "1"
        params["merchant_id"] = ""
        params["ticket"] = ticket
        params["timestamp"] = (System.currentTimeMillis() / 1000L).toString()
        params["zone_id"] = ""
        params["sign"] = sign(params, config.get("app_key"))

        val resp = ChannelHttp.request(
            urlStr = QR_POLL_URL,
            method = "POST",
            headers = mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            body = ChannelHttp.encodeForm(params),
        )
        val data = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val code = data.optInt("code", -1)
        val accessKey = data.optString("access_key")
        val uid = data.optString("uid")
        if (code == 0 && accessKey.isNotBlank() && uid.isNotBlank()) {
            pendingTickets.remove(gameKey)
            val nick = data.optString("uname").ifBlank { uid }
            val prev = ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.BILIBILI, uid)
            val cred = JSONObject().apply {
                put("uid", uid)
                put("accessKey", accessKey)
                put("nick", nick)
                put("expires", data.optLong("expires", System.currentTimeMillis() / 1000L + 30L * 86400L))
                put("udid", prev?.optString("udid").orEmpty().ifBlank { ChannelCrypto.randomHex(32) })
                put("updatedAt", System.currentTimeMillis())
            }
            ChannelStore.saveCredJson(context, gameKey, ChannelType.BILIBILI, cred)
            return QrPollResult.Success(nick)
        }
        return QrPollResult.Pending("等待哔哩哔哩 App 扫码确认...")
    }

    fun cancelQr(gameKey: String) {
        pendingTickets.remove(gameKey)
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.BILIBILI) ?: return null
        var uid = cred.optString("uid")
        var accessKey = cred.optString("accessKey")
        var nick = cred.optString("nick").ifBlank { uid }
        if (uid.isBlank() || accessKey.isBlank()) return null

        var diag = "cached"
        runCatching {
            val params = LinkedHashMap<String, String>()
            params["access_key"] = accessKey
            params["game_id"] = config.get("bili_game_id")
            params["is_gov_ver"] = "1"
            params["sign"] = sign(params, config.get("app_key"))
            val resp = ChannelHttp.request("$AUTO_LOGIN_URL?${ChannelHttp.encodeForm(params)}", "POST")
            val data = JSONObject(resp.body)
            if (data.optInt("code", -1) == 0 && data.optString("uid").isNotBlank()) {
                uid = data.optString("uid")
                data.optString("access_key").takeIf { it.isNotBlank() }?.let { accessKey = it }
                data.optString("uname").takeIf { it.isNotBlank() }?.let { nick = it }
                cred.put("uid", uid)
                cred.put("accessKey", accessKey)
                cred.put("nick", nick)
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.BILIBILI, cred)
                diag = "auto_ok"
            }
        }
        return ChannelSession(
            channel = ChannelType.BILIBILI,
            loginChannel = ChannelType.BILIBILI.loginChannel,
            appChannel = ChannelType.BILIBILI.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = uid,
            session = accessKey,
            udid = cred.optString("udid").ifBlank { ChannelCrypto.randomHex(32) },
            nick = nick,
            extraSauth = mapOf(
                "get_access_token" to "1",
                "realname" to ChannelSession.REALNAME_ADULT_JSON,
            ),
            diag = diag,
        )
    }
}
