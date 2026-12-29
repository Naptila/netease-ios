package me.naptila.neteaseios.channel.provider

import android.content.Context
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.ChannelVerifyResult
import me.naptila.neteaseios.channel.QrPollResult
import me.naptila.neteaseios.channel.QrStartResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
import java.io.IOException

internal object MyAppQqChannelProvider {
    private const val SIG_MAGIC = "5C2F##3[6\$^(68#%#D3E96;]35q#FB46"
    private const val QQ_CODE_KEY = "yyb@cloud_game:CQ8FA#"

    fun buildLoginUrl(config: ChannelConfig): String {
        val qqAppId = config.get("offer_id")
        return "https://openmobile.qq.com/oauth2.0/m_authorize" +
            "?client_id=${ChannelHttp.quoteStrict(qqAppId)}&scope=all" +
            "&redirect_uri=auth://tauth.qq.com/&style=qr&response_type=code"
    }

    private fun qrSessionKey(gameKey: String): String = "myapp_qq:$gameKey"

    fun startQr(gameKey: String, config: ChannelConfig): QrStartResult =
        QqPtQrAuthHelper.startQr(
            sessionKey = qrSessionKey(gameKey),
            clientId = config.get("offer_id"),
            responseType = "code",
            webFallbackUrl = buildLoginUrl(config),
        )

    fun pollQr(context: Context, gameKey: String, config: ChannelConfig): QrPollResult =
        when (val outcome = QqPtQrAuthHelper.pollQr(qrSessionKey(gameKey))) {
            QqPtQrAuthHelper.PollOutcome.Pending -> QrPollResult.Pending("等待 QQ 授权确认…")
            QqPtQrAuthHelper.PollOutcome.Scanned -> QrPollResult.Scanned("已扫码，请在 QQ 内确认登录…")
            is QqPtQrAuthHelper.PollOutcome.Expired -> QrPollResult.Expired(outcome.message)
            is QqPtQrAuthHelper.PollOutcome.Error -> QrPollResult.Error(outcome.message)
            is QqPtQrAuthHelper.PollOutcome.Authorized -> {
                val nick = when (val oauth = outcome.oauth) {
                    is QqPtQrAuthHelper.OAuthFlowResult.Code -> handleCodeCallback(
                        context = context,
                        gameKey = gameKey,
                        config = config,
                        code = oauth.code,
                        pf = oauth.pf,
                        pfKey = oauth.pfKey,
                    )
                    is QqPtQrAuthHelper.OAuthFlowResult.Implicit -> handleImplicitCallback(
                        context = context,
                        gameKey = gameKey,
                        config = config,
                        accessToken = oauth.accessToken,
                        openid = oauth.openid,
                        payToken = oauth.payToken,
                        expiresIn = oauth.expiresIn,
                    )
                }
                QrPollResult.Success(nick.ifBlank { outcome.callbackNick })
            }
        }

    fun cancelQr(gameKey: String) {
        QqPtQrAuthHelper.cancelQr(qrSessionKey(gameKey))
    }

    fun handleCodeCallback(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        code: String,
        pf: String,
        pfKey: String,
    ): String {
        val qqAppId = config.get("offer_id")
        val timestamp = (System.currentTimeMillis() / 1000L).toString()
        val body = JSONObject().apply {
            put("appID", qqAppId)
            put("loginCode", code)
        }.toString()
        val signStr = "POST\n/cmd/QQCodeLogin\njson\nysdk\n$timestamp\n$body"
        val digest = ChannelCrypto.hmacSha256Base64(QQ_CODE_KEY, signStr)
        val resp = ChannelHttp.request(
            urlStr = "https://ysdk.qq.com/cmd/QQCodeLogin?",
            method = "POST",
            headers = mapOf(
                "Content-Type" to "json",
                "Auth-Secret-ID" to "ysdk",
                "Auth-Secret-Digest" to digest,
                "Auth-Request-Time" to timestamp,
            ),
            body = body,
        )
        val json = JSONObject(resp.body)
        if (json.optInt("code", -1) != 0) {
            throw IllegalStateException("QQ 授权码交换失败 (code=${json.optInt("code", -1)})")
        }
        val data = json.optJSONObject("data") ?: throw IllegalStateException("QQ 授权返回缺少 data")
        if (data.optInt("ret", -1) != 0) {
            throw IllegalStateException("QQ 登录校验失败 (ret=${data.optInt("ret", -1)})")
        }
        val openid = data.optString("openID")
        val atk = data.optString("accessToken")
        val expiresIn = data.optLong("expiresIn", 5184000L)
        return saveQqSession(context, gameKey, qqAppId, openid, atk, data.optString("refreshToken"), expiresIn, pf, pfKey)
    }

    fun handleImplicitCallback(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        accessToken: String,
        openid: String,
        payToken: String,
        expiresIn: Long,
    ): String {
        val qqAppId = config.get("offer_id")
        val ts = System.currentTimeMillis().toString()
        val sig = ChannelCrypto.md5Hex(ts + SIG_MAGIC)
        val query = ChannelHttp.encodeForm(
            mapOf(
                "channel" to "00000000",
                "offerid" to qqAppId,
                "atk" to accessToken,
                "ptk" to payToken,
                "openid" to openid,
                "loginType" to "0",
                "loginplatform" to "0",
                "platform" to "desktop_m_qq",
                "isCheckATK" to "1",
                "isCheckPTK" to "1",
                "version" to config.sdkVersion,
                "sig" to sig,
                "timestamp" to ts,
                "appid" to qqAppId,
                "client_hope_switch" to "1",
                "anti_hope_switch" to "1",
                "visitor_switch" to "-1",
                "regChannel" to "",
            ),
        )
        val resp = ChannelHttp.request("https://ysdk.qq.com/auth/qq_verify_login?$query", "GET")
        val json = JSONObject(resp.body)
        if (resp.statusCode != 200 || json.optInt("ret", -1) != 0) {
            throw IllegalStateException("QQ YSDK 验证失败 (ret=${json.optInt("ret", -1)})")
        }
        val finalAtk = json.optString("atk").ifBlank { accessToken }
        val finalOpenId = json.optString("openid").ifBlank { openid }
        val finalExpire = json.optLong("atk_expire", expiresIn).takeIf { it > 0 } ?: 7200L
        return saveQqSession(
            context,
            gameKey,
            qqAppId,
            finalOpenId,
            finalAtk,
            json.optString("rtk"),
            finalExpire,
            json.optString("pf"),
            json.optString("pfKey"),
        )
    }

    private fun saveQqSession(
        context: Context,
        gameKey: String,
        qqAppId: String,
        openid: String,
        atk: String,
        rtk: String,
        atkExpire: Long,
        pf: String,
        pfKey: String,
    ): String {
        if (openid.isBlank() || atk.isBlank()) {
            throw IllegalStateException("QQ 未返回有效 openid 或 token")
        }
        var nick = openid.take(10)
        runCatching {
            val uResp = ChannelHttp.request(
                "https://graph.qq.com/user/get_user_info?access_token=${ChannelHttp.quoteStrict(atk)}&oauth_consumer_key=${ChannelHttp.quoteStrict(qqAppId)}&openid=${ChannelHttp.quoteStrict(openid)}",
                "GET",
            )
            val uJson = JSONObject(uResp.body)
            val n = uJson.optString("nickname")
            if (n.isNotBlank()) nick = n
        }
        val prev = ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.MYAPP_QQ, openid)
        val cred = JSONObject().apply {
            put("openid", openid)
            put("atk", atk)
            put("rtk", rtk)
            put("atkExpire", atkExpire)
            put("issuedAt", System.currentTimeMillis() / 1000L)
            put("pf", pf)
            put("pfKey", pfKey)
            put("nick", nick)
            put("udid", prev?.optString("udid").orEmpty().ifBlank { ChannelCrypto.randomHex(32) })
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.MYAPP_QQ, cred)
        return nick
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.MYAPP_QQ) ?: return null
        val openid = cred.optString("openid")
        val atk = cred.optString("atk")
        if (openid.isBlank() || atk.isBlank()) return null

        val extraData = JSONObject().apply {
            put("login_type", 2)
            put("session_id", "openid")
            put("session_type", "kp_actoken")
            put("openid", openid)
            put("openkey", atk)
            put("pf", cred.optString("pf"))
            put("pfkey", cred.optString("pfKey"))
            put("zoneid", "1")
        }.toString()

        return ChannelSession(
            channel = ChannelType.MYAPP_QQ,
            loginChannel = ChannelType.MYAPP_QQ.loginChannel,
            appChannel = ChannelType.MYAPP_QQ.loginChannel,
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
            diag = "qq_ok",
        )
    }

    fun verifySession(context: Context, gameKey: String, config: ChannelConfig): ChannelVerifyResult {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.MYAPP_QQ)
            ?: return ChannelVerifyResult.Expired("未找到 QQ 登录凭据，请重新登录")
        val openid = cred.optString("openid")
        val atk = cred.optString("atk")
        val qqAppId = config.get("offer_id")
        if (openid.isBlank() || atk.isBlank() || qqAppId.isBlank()) {
            return ChannelVerifyResult.Expired("QQ 登录凭据不完整，请重新登录")
        }
        return try {
            val resp = ChannelHttp.request(
                "https://graph.qq.com/user/get_user_info" +
                    "?access_token=${ChannelHttp.quoteStrict(atk)}" +
                    "&oauth_consumer_key=${ChannelHttp.quoteStrict(qqAppId)}" +
                    "&openid=${ChannelHttp.quoteStrict(openid)}",
                "GET",
            )
            val json = runCatching { JSONObject(resp.body) }.getOrNull()
            if (resp.statusCode in 200..299 && json != null && json.optInt("ret", -1) == 0) {
                val nick = json.optString("nickname").ifBlank { cred.optString("nick").ifBlank { openid } }
                cred.put("nick", nick)
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.MYAPP_QQ, cred)
                ChannelVerifyResult.Valid(nick)
            } else {
                ChannelVerifyResult.Expired("QQ 授权已过期或失效，请重新登录")
            }
        } catch (_: IOException) {
            ChannelVerifyResult.NetworkError("网络连接异常，请检查网络后重试")
        } catch (_: Exception) {
            ChannelVerifyResult.Expired("QQ 授权校验失败，请重新登录")
        }
    }
}
