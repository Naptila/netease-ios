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

internal object MyAppWeChatChannelProvider {
    private const val SIG_MAGIC = "5C2F##3[6\$^(68#%#D3E96;]35q#FB46"

    private data class PendingMyApp(
        val uuid: String,
        val ts: String,
        val sig: String,
    )

    private val pending = ConcurrentHashMap<String, PendingMyApp>()

    private fun ysdkSig(ts: String): String = ChannelCrypto.md5Hex(ts + SIG_MAGIC)

    fun startQr(gameKey: String, config: ChannelConfig): QrStartResult {
        val wxAppId = config.get("wx_app_id")
        val ts = System.currentTimeMillis().toString()
        val sig = ysdkSig(ts)
        val r1 = ChannelHttp.request(
            "https://ysdk.qq.com/auth/wx_scan_code_login?" + ChannelHttp.encodeForm(
                mapOf(
                    "noncestr" to "netease-all-$ts",
                    "scope" to "snsapi_userinfo,snsapi_friend,snsapi_message",
                    "wx_appid" to wxAppId,
                    "loginplatform" to "2",
                    "sig" to sig,
                    "appid" to wxAppId,
                    "timestamp" to ts,
                ),
            ),
            "GET",
        )
        val j1 = JSONObject(r1.body)
        if (r1.statusCode != 200 || j1.optInt("ret", -1) != 0) {
            throw IllegalStateException("微信扫码初始化失败 (ret=${j1.optInt("ret", -1)})")
        }
        val qrParams = LinkedHashMap<String, String>()
        val keys = j1.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "msg" || k == "ret") continue
            qrParams[k] = j1.optString(k)
        }
        val r2 = ChannelHttp.request(
            "https://open.weixin.qq.com/connect/sdk/qrconnect?${ChannelHttp.encodeForm(qrParams)}",
            "GET",
        )
        val j2 = JSONObject(r2.body)
        val qrB64 = j2.optJSONObject("qrcode")?.optString("qrcodebase64").orEmpty()
        val uuid = j2.optString("uuid")
        if (qrB64.isBlank() || uuid.isBlank()) {
            throw IllegalStateException("获取微信二维码失败")
        }
        pending[gameKey] = PendingMyApp(uuid, ts, sig)
        return QrStartResult(
            qrImageBase64 = qrB64,
            tip = "请使用另一台设备的微信扫码并确认（应用宝微信渠道）",
        )
    }

    fun pollQr(context: Context, gameKey: String, config: ChannelConfig): QrPollResult {
        val p = pending[gameKey] ?: return QrPollResult.Expired("请先生成二维码")
        val resp = ChannelHttp.request(
            urlStr = "https://long.open.weixin.qq.com/connect/l/qrconnect?f=json&uuid=${ChannelHttp.quoteStrict(p.uuid)}",
            method = "GET",
            readTimeoutMs = 25_000,
        )
        val poll = runCatching { JSONObject(resp.body) }.getOrDefault(JSONObject())
        val errCode = poll.optString("wx_errcode")
        if (errCode == "403") {
            pending.remove(gameKey)
            return QrPollResult.Error("用户已取消微信授权")
        }
        if (errCode == "402") {
            pending.remove(gameKey)
            return QrPollResult.Expired("微信二维码已过期，请重新生成")
        }
        val wxCode = poll.optString("wx_code")
        if (wxCode.isBlank()) {
            return if (errCode == "404") {
                QrPollResult.Scanned("已扫码，请在微信上确认登录...")
            } else {
                QrPollResult.Pending("等待微信扫码确认...")
            }
        }

        val wxAppId = config.get("wx_app_id")
        val r3 = ChannelHttp.request(
            "https://ysdk.qq.com/auth/wx_verify_code?" + ChannelHttp.encodeForm(
                mapOf(
                    "channel" to "00000000",
                    "code" to wxCode,
                    "offerid" to config.get("offer_id"),
                    "platform" to "desktop_m_wechat",
                    "client_hope_switch" to "1",
                    "wx_appid" to wxAppId,
                    "version" to config.sdkVersion,
                    "sig" to p.sig,
                    "anti_hope_switch" to "1",
                    "appid" to wxAppId,
                    "timestamp" to p.ts,
                ),
            ),
            "GET",
        )
        val v = JSONObject(r3.body)
        val openid = v.optString("openid")
        val atk = v.optString("atk")
        if (r3.statusCode != 200 || v.optInt("ret", -1) != 0 || openid.isBlank() || atk.isBlank()) {
            return QrPollResult.Error("微信校验失败 (ret=${v.optInt("ret", -1)})")
        }

        var nick = openid.take(10)
        runCatching {
            val uResp = ChannelHttp.request(
                "https://api.weixin.qq.com/sns/userinfo?access_token=${ChannelHttp.quoteStrict(atk)}&openid=${ChannelHttp.quoteStrict(openid)}",
                "GET",
            )
            val uJson = JSONObject(uResp.body)
            val n = uJson.optString("nickname")
            if (n.isNotBlank()) nick = n
        }
        val prev = ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.MYAPP, openid)
        val cred = JSONObject().apply {
            put("openid", openid)
            put("atk", atk)
            put("rtk", v.optString("rtk"))
            put("atkExpire", v.optLong("atk_expire", 7200L))
            put("issuedAt", System.currentTimeMillis() / 1000L)
            put("pf", v.optString("pf"))
            put("pfKey", v.optString("pfKey"))
            put("nick", nick)
            put("udid", prev?.optString("udid").orEmpty().ifBlank { ChannelCrypto.randomHex(32) })
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.MYAPP, cred)
        pending.remove(gameKey)
        return QrPollResult.Success(nick)
    }

    fun cancelQr(gameKey: String) {
        pending.remove(gameKey)
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        forceRefresh: Boolean = false,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.MYAPP) ?: return null
        var openid = cred.optString("openid")
        var atk = cred.optString("atk")
        var rtk = cred.optString("rtk")
        if (openid.isBlank() || atk.isBlank()) return null

        val now = System.currentTimeMillis() / 1000L
        val valid = cred.optLong("issuedAt", 0L) + cred.optLong("atkExpire", 7200L) > now + 120L
        var diag = "cached"
        if ((forceRefresh || !valid) && rtk.isNotBlank()) {
            val refreshed = runCatching {
                val resp = ChannelHttp.request(
                    "https://api.weixin.qq.com/sns/oauth2/refresh_token?" + ChannelHttp.encodeForm(
                        mapOf(
                            "appid" to config.get("wx_app_id"),
                            "grant_type" to "refresh_token",
                            "refresh_token" to rtk,
                        ),
                    ),
                    "GET",
                )
                JSONObject(resp.body)
            }.getOrNull()
            if (refreshed != null) {
                if (refreshed.optString("access_token").isNotBlank() &&
                    refreshed.optString("refresh_token").isNotBlank() &&
                    !refreshed.has("errcode")
                ) {
                    atk = refreshed.optString("access_token")
                    rtk = refreshed.optString("refresh_token")
                    refreshed.optString("openid").takeIf { it.isNotBlank() }?.let { openid = it }
                    cred.put("openid", openid)
                    cred.put("atk", atk)
                    cred.put("rtk", rtk)
                    cred.put("atkExpire", refreshed.optLong("expires_in", 7200L))
                    cred.put("issuedAt", now)
                    cred.put("updatedAt", System.currentTimeMillis())
                    ChannelStore.saveCredJson(context, gameKey, ChannelType.MYAPP, cred)
                    diag = "rt_ok"
                } else if (refreshed.has("errcode") && (forceRefresh || !valid)) {
                    return null
                }
            }
        }

        val extraData = JSONObject().apply {
            put("login_type", 8)
            put("session_id", "hy_gameid")
            put("session_type", "wc_actoken")
            put("openid", openid)
            put("openkey", atk)
            put("pf", cred.optString("pf"))
            put("pfkey", cred.optString("pfKey"))
            put("zoneid", "1")
        }.toString()

        return ChannelSession(
            channel = ChannelType.MYAPP,
            loginChannel = ChannelType.MYAPP.loginChannel,
            appChannel = ChannelType.MYAPP.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = openid,
            session = atk,
            udid = cred.optString("udid").ifBlank { ChannelCrypto.randomHex(32) },
            nick = cred.optString("nick").ifBlank { openid },
            extraSauth = mapOf(
                "get_access_token" to "1",
                "extra_data" to extraData,
                "realname" to ChannelSession.REALNAME_ADULT_JSON,
            ),
            diag = diag,
        )
    }
}
