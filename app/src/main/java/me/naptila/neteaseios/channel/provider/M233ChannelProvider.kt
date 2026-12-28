package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.SmsCaptchaChallenge
import me.naptila.neteaseios.channel.SmsLoginResult
import me.naptila.neteaseios.channel.SmsSendResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.proxy.ProxyLog
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.math.round

internal object M233ChannelProvider {
    private const val APP_API_BASE_URL = "https://api.233lyly.com"
    private const val PATH_APP_SEND_SMS = "/auth/v1/sms/phone/login/with/length"
    private const val PATH_APP_PHONE_LOGIN = "/auth/v1/phone/login"
    private const val PATH_APP_TOKEN_RENEW = "/auth/v1/double/token/renew"
    private const val PATH_CAPTCHA_CREATE = "/verification/captcha/create"
    private const val PATH_CAPTCHA_VERIFY = "/verification/captcha/verify"
    private const val CAPTCHA_BIZ_CODE = "ly_login_1wd65k6j"
    private const val CAPTCHA_TYPE = "blockPuzzle"
    private const val APP_VERSION_CODE = "4918769"

    private const val SSO_BASE_URL = "https://sso.233lyly.com"
    private const val PATH_EMPOWER_CHECK = "/sso/sdk/empower/v2/check"
    private const val PATH_EMPOWER_TOKEN = "/sso/sdk/empower/v2/auth/token"

    private const val COMBINE_BASE_URL = "https://combine.233lyly.com/"
    private const val PATH_SSO_CHECK = "combine/auth/v2/account/sso/check"
    private const val PATH_ACCOUNT_CHECK = "combine/auth/v2/account/check"

    private const val DEFAULT_MPG_SDK_VERSION = "30222"
    private const val DEFAULT_CP_ID = "168061"
    private const val DEFAULT_DIRECT_LOGIN_CHANNEL = "233leyuan"
    private const val DEFAULT_DIRECT_APP_CHANNEL = "allysdk.233leyuan"
    private const val DEFAULT_VERSION_NAME = "1.0.0"
    private const val DEFAULT_VERSION_CODE = 100
    private const val ED_VERSION = "AO"

    private val PHONE_REGEX = Regex("^1\\d{10}$")

    private data class M233Account(
        val uuid: String,
        val combineToken: String,
        val sessionId: String,
        val nickname: String,
        val isRealName: Boolean,
        val age: Int,
    )

    private data class AppApiResponse(
        val code: Int,
        val message: String,
        val data: JSONObject?,
    )

    private data class DoubleTokenPair(
        val accessToken: String,
        val refreshToken: String,
        val accessTokenExpire: Long,
    )

    private fun ensureDevice(context: Context, gameKey: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "m233")
        if (prev.optString("udid").isNotBlank() &&
            prev.optString("imei").isNotBlank() &&
            prev.optString("onlyId").length >= 16
        ) {
            return prev
        }
        val dev = JSONObject().apply {
            put("udid", UUID.randomUUID().toString())
            put("imei", "86${ChannelCrypto.randomDigits(13)}")
            put("onlyId", ChannelCrypto.randomHex(16))
            put("model", "ALN-AL00")
            put("brand", "huawei")
        }
        ChannelStore.saveDeviceJson(context, gameKey, "m233", dev)
        return dev
    }

    // ── Main App SMS + BlockPuzzle Captcha Login ────────────────────────

    fun createCaptcha(context: Context, gameKey: String): Result<SmsCaptchaChallenge> = runCatching {
        val dev = ensureDevice(context, gameKey)
        val res = appRequest(
            dev = dev,
            path = PATH_CAPTCHA_CREATE,
            bodyObj = JSONObject()
                .put("bizCode", CAPTCHA_BIZ_CODE)
                .put("type", CAPTCHA_TYPE),
            encrypted = true,
        )
        if (res.code != 200 || res.data == null) {
            error(res.message.ifBlank { "获取滑块验证码失败 (code=${res.code})" })
        }
        val d = res.data
        val param = d.optJSONObject("param") ?: JSONObject()
        val image = d.optString("image").trim()
        val blockImage = param.optString("blockImage").trim()
        val token = d.optString("token").trim()
        if (image.isBlank() || blockImage.isBlank() || token.isBlank()) {
            error("滑块验证码数据不完整")
        }
        val (bgW, bgH) = parsePngDims(image)
        val (pieceW, pieceH) = parsePngDims(blockImage)
        SmsCaptchaChallenge(
            token = token,
            bgBase64 = image,
            pieceBase64 = blockImage,
            bgWidth = if (bgW > 0) bgW else 310,
            bgHeight = if (bgH > 0) bgH else 155,
            pieceWidth = if (pieceW > 0) pieceW else 47,
            pieceHeight = if (pieceH > 0) pieceH else 155,
        )
    }

    fun verifyCaptcha(
        context: Context,
        gameKey: String,
        token: String,
        x: Double,
    ): Result<String> = runCatching {
        val tk = token.trim()
        require(tk.isNotEmpty()) { "滑块验证凭证缺失" }
        require(x.isFinite() && x >= 0.0) { "滑块位置无效" }
        val dev = ensureDevice(context, gameKey)
        val rounded = round(x * 10.0) / 10.0
        val xStr = String.format(Locale.US, "%.1f", rounded)
        val res = appRequest(
            dev = dev,
            path = PATH_CAPTCHA_VERIFY,
            bodyObj = JSONObject()
                .put("token", tk)
                .put("points", """{"x":$xStr,"y":5.0}"""),
            encrypted = true,
        )
        if (res.code != 200 || res.data == null) {
            error(res.message.ifBlank { "滑块验证失败 (code=${res.code})" })
        }
        val vt = res.data.optString("verificationToken").trim()
        if (vt.isBlank()) error("滑块验证未返回凭证")
        vt
    }

    fun sendSms(
        context: Context,
        gameKey: String,
        mobile: String,
        verificationToken: String? = null,
    ): SmsSendResult = runCatching {
        val phone = mobile.trim()
        if (!PHONE_REGEX.matches(phone)) {
            return SmsSendResult.Error("请输入正确的 11 位手机号")
        }
        val dev = ensureDevice(context, gameKey)
        val body = JSONObject().put("phoneNumber", phone)
        val vt = verificationToken?.trim().orEmpty()
        if (vt.isNotEmpty()) {
            body.put("verificationToken", vt)
        }
        val res = appRequest(dev = dev, path = PATH_APP_SEND_SMS, bodyObj = body)
        if (res.code == 151000) {
            return SmsSendResult.NeedCaptcha(res.message.ifBlank { "请完成滑块验证" })
        }
        if (res.code != 200) {
            return SmsSendResult.Error("${res.message.ifBlank { "发送验证码失败" }} (code=${res.code})")
        }
        val d = res.data
        if (d == null || (d.has("success") && !d.optBoolean("success", true))) {
            return SmsSendResult.Error(res.message.ifBlank { "验证码发送失败" })
        }
        val len = if (d.optInt("length", 6) == 4) 4 else 6
        SmsSendResult.Sent(codeLength = len)
    }.getOrElse { err ->
        SmsSendResult.Error(err.message ?: "发送验证码失败")
    }

    fun loginBySms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
        smsCode: String,
    ): SmsLoginResult = runCatching {
        val phone = mobile.trim()
        val code = smsCode.trim()
        if (!PHONE_REGEX.matches(phone)) {
            return SmsLoginResult.Error("请输入正确的 11 位手机号")
        }
        if (code.isEmpty()) {
            return SmsLoginResult.Error("请输入短信验证码")
        }
        val appKey = config.get("app_key").trim()
        require(appKey.isNotBlank()) { "缺少 233 乐园 App Key" }

        val dev = ensureDevice(context, gameKey)
        val loginData = appPost(
            dev = dev,
            path = PATH_APP_PHONE_LOGIN,
            bodyObj = JSONObject()
                .put("phone", phone)
                .put("phoneCode", code)
                .put("enableDoubleToken", true),
        )
        val accessToken = loginData.optString("accessToken").trim()
        val refreshToken = loginData.optString("refreshToken").trim()
        val accessTokenExpire = loginData.optLong("accessTokenExpire", 0L)
        if (accessToken.isBlank()) {
            return SmsLoginResult.Error("233 乐园登录未返回 accessToken")
        }

        val account = refreshViaAppToken(config, dev, accessToken)
        val appNick = loginData.optJSONObject("myInfo")?.optString("nickname").orEmpty().trim()

        if (!config.hasGuopanBridgeParams()) {
            val nick = account.nickname.ifBlank { appNick }.ifBlank { account.uuid }
            ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.M233, account.uuid)
            val cred = JSONObject().apply {
                put("m233Uuid", account.uuid)
                put("m233CombineToken", account.combineToken)
                put("m233SessionId", account.sessionId)
                put("m233AccessToken", accessToken)
                put("m233RefreshToken", refreshToken)
                put("m233AccessTokenExpire", accessTokenExpire)
                put("m233Nickname", account.nickname)
                put("m233IsRealName", account.isRealName)
                put("m233Age", account.age)
                put("nick", nick)
                put("updatedAt", System.currentTimeMillis())
            }
            ChannelStore.saveCredJson(context, gameKey, ChannelType.M233, cred)
            return SmsLoginResult.Success(nick)
        }

        val gpAppId = config.get("gp_app_id").trim()
        val gpAppKey = config.get("gp_app_key").trim()
        val gpPid = config.getInt("gp_pid")
        val verName = config.get("version_name", DEFAULT_VERSION_NAME)
        val verCode = config.getInt("version_code", DEFAULT_VERSION_CODE)

        val userName = account.nickname.ifBlank { appNick }.ifBlank { account.uuid }
        val gpLogin = GuopanBridge.thirdLogin(
            gpAppId = gpAppId,
            gpAppKey = gpAppKey,
            gpPid = gpPid,
            thirdUin = account.uuid,
            thirdUserName = userName,
            thirdLoginKey = account.sessionId,
            versionName = verName,
            versionCode = verCode,
            dev = dev,
            channelLabel = "233 乐园",
        )
        if (account.isRealName) {
            runCatching {
                GuopanBridge.uploadPlayerCertInfo(
                    gpAppId = gpAppId,
                    gpAppKey = gpAppKey,
                    gpPid = gpPid,
                    gpUin = gpLogin.gpUin,
                    gpZuid = gpLogin.gpZuid,
                    hasCertified = true,
                    age = if (account.age > 0) account.age else 22,
                    dev = dev,
                )
            }
        }

        val nick = account.nickname.ifBlank { appNick }.ifBlank { gpLogin.gpUserName }.ifBlank { gpLogin.gpUin }
        ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.M233, gpLogin.gpUin)
        val cred = JSONObject().apply {
            put("gpUin", gpLogin.gpUin)
            put("gpToken", gpLogin.gpToken)
            put("gpUserName", gpLogin.gpUserName)
            put("gpZuid", gpLogin.gpZuid)
            put("m233Uuid", account.uuid)
            put("m233CombineToken", account.combineToken)
            put("m233SessionId", account.sessionId)
            put("m233AccessToken", accessToken)
            put("m233RefreshToken", refreshToken)
            put("m233AccessTokenExpire", accessTokenExpire)
            put("m233Nickname", account.nickname)
            put("m233IsRealName", account.isRealName)
            put("m233Age", account.age)
            put("nick", nick)
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.M233, cred)
        SmsLoginResult.Success(nick)
    }.getOrElse { err ->
        SmsLoginResult.Error(err.message ?: "233 乐园登录失败")
    }

    // ── Session Preparation & Multi-Tier Auto-Refresh ───────────────────

    private data class RefreshOutcome(
        val account: M233Account?,
        val diag: String,
    )

    private fun refreshM233AccountWithDoubleToken(
        config: ChannelConfig,
        dev: JSONObject,
        cred: JSONObject,
        defaultCachedDiag: String,
        combineOkDiag: String,
    ): RefreshOutcome {
        val uuid = cred.optString("m233Uuid").trim()
        val combineToken = cred.optString("m233CombineToken").trim()
        val sessionId = cred.optString("m233SessionId").trim()
        var appAccessToken = cred.optString("m233AccessToken").trim()
        var appRefreshToken = cred.optString("m233RefreshToken").trim()
        var appAccessExpire = cred.optLong("m233AccessTokenExpire", 0L)

        var refreshed: M233Account? = null
        var diag = defaultCachedDiag

        // Tier 1: combine account/check (combineToken -> fallback sessionId)
        if (uuid.isNotBlank() && (combineToken.isNotBlank() || sessionId.isNotBlank())) {
            val r = runCatching {
                refreshAccount(config, dev, uuid, combineToken, sessionId)
            }.onFailure { err ->
                ProxyLog.add("[233乐园] combine 续期失败，尝试主 App 双 Token 续期: ${err.message}")
            }.getOrNull()
            if (r != null) {
                refreshed = r
                diag = combineOkDiag
            }
        }

        // Tier 2: main-app double-token renew + sso/sdk/empower/v2 -> fresh combine session
        if (refreshed == null && (appAccessToken.isNotBlank() || appRefreshToken.isNotBlank())) {
            val nowMs = System.currentTimeMillis()
            val expMs = if (appAccessExpire in 1L until 1_000_000_000_000L) {
                appAccessExpire * 1000L
            } else {
                appAccessExpire
            }
            var renewed = false
            fun doRenew() {
                val pair = renewAppToken(dev, appAccessToken, appRefreshToken)
                appAccessToken = pair.accessToken
                appAccessExpire = pair.accessTokenExpire
                cred.put("m233AccessToken", appAccessToken)
                if (pair.refreshToken.isNotBlank()) {
                    appRefreshToken = pair.refreshToken
                    cred.put("m233RefreshToken", appRefreshToken)
                }
                cred.put("m233AccessTokenExpire", appAccessExpire)
                renewed = true
            }

            if (appRefreshToken.isNotBlank() &&
                (appAccessToken.isBlank() || (expMs > 0L && nowMs >= expMs - 300_000L))
            ) {
                runCatching { doRenew() }.onFailure { err ->
                    ProxyLog.add("[233乐园] 主 App refreshToken 续期失败: ${err.message}")
                }
            }

            if (appAccessToken.isNotBlank()) {
                val r = runCatching {
                    refreshViaAppToken(config, dev, appAccessToken)
                }.getOrNull()
                if (r != null) {
                    refreshed = r
                    diag = if (renewed) "m233_app_renew_ok" else "m233_app_token_ok"
                } else if (!renewed && appRefreshToken.isNotBlank()) {
                    val r2 = runCatching {
                        doRenew()
                        refreshViaAppToken(config, dev, appAccessToken)
                    }.onFailure { err ->
                        ProxyLog.add("[233乐园] 主 App 重试续期失败: ${err.message}")
                    }.getOrNull()
                    if (r2 != null) {
                        refreshed = r2
                        diag = "m233_app_renew_retry_ok"
                    }
                }
            }
        }

        return RefreshOutcome(account = refreshed, diag = diag)
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.M233) ?: return null
        val appKey = config.get("app_key").trim()
        if (appKey.isBlank()) return null

        val dev = ensureDevice(context, gameKey)
        if (!config.hasGuopanBridgeParams()) {
            return prepareDirectSession(context, gameKey, config, dev, cred)
        }

        val gpAppId = config.get("gp_app_id").trim()
        val gpAppKey = config.get("gp_app_key").trim()
        val gpPid = config.getInt("gp_pid")
        if (gpAppId.isBlank() || gpAppKey.length != 16 || gpPid <= 0) {
            return null
        }

        val verName = config.get("version_name", DEFAULT_VERSION_NAME)
        val verCode = config.getInt("version_code", DEFAULT_VERSION_CODE)

        var gpUin = cred.optString("gpUin")
        var gpToken = cred.optString("gpToken")
        var nick = cred.optString("nick")
        var diag = "m233_cached"

        val outcome = refreshM233AccountWithDoubleToken(
            config = config,
            dev = dev,
            cred = cred,
            defaultCachedDiag = "m233_cached",
            combineOkDiag = "m233_refresh_ok",
        )
        val refreshed = outcome.account
        if (refreshed != null) {
            val userName = refreshed.nickname.ifBlank { refreshed.uuid }
            val gpRes = runCatching {
                GuopanBridge.thirdLogin(
                    gpAppId = gpAppId,
                    gpAppKey = gpAppKey,
                    gpPid = gpPid,
                    thirdUin = refreshed.uuid,
                    thirdUserName = userName,
                    thirdLoginKey = refreshed.sessionId,
                    versionName = verName,
                    versionCode = verCode,
                    dev = dev,
                    channelLabel = "233 乐园",
                )
            }.getOrNull()
            if (gpRes != null) {
                if (refreshed.isRealName) {
                    runCatching {
                        GuopanBridge.uploadPlayerCertInfo(
                            gpAppId = gpAppId,
                            gpAppKey = gpAppKey,
                            gpPid = gpPid,
                            gpUin = gpRes.gpUin,
                            gpZuid = gpRes.gpZuid,
                            hasCertified = true,
                            age = if (refreshed.age > 0) refreshed.age else 22,
                            dev = dev,
                        )
                    }
                }
                gpUin = gpRes.gpUin
                gpToken = gpRes.gpToken
                if (refreshed.nickname.isNotBlank()) {
                    nick = refreshed.nickname
                } else if (nick.isBlank()) {
                    nick = gpRes.gpUserName.ifBlank { gpUin }
                }
                cred.put("gpUin", gpUin)
                cred.put("gpToken", gpToken)
                cred.put("gpUserName", gpRes.gpUserName)
                if (gpRes.gpZuid.isNotBlank()) {
                    cred.put("gpZuid", gpRes.gpZuid)
                }
                cred.put("m233Uuid", refreshed.uuid)
                if (refreshed.combineToken.isNotBlank()) {
                    cred.put("m233CombineToken", refreshed.combineToken)
                }
                cred.put("m233SessionId", refreshed.sessionId)
                if (refreshed.nickname.isNotBlank()) {
                    cred.put("m233Nickname", refreshed.nickname)
                }
                cred.put("m233IsRealName", refreshed.isRealName)
                cred.put("m233Age", refreshed.age)
                cred.put("nick", nick)
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.M233, cred)
                diag = outcome.diag
            }
        }

        if (gpUin.isBlank() || gpToken.isBlank()) return null

        val age = cred.optInt("m233Age", 0).let { if (it > 0) it else 22 }
        val realname = JSONObject()
            .put("realname_type", 0)
            .put("age", age)
            .toString()

        return ChannelSession(
            channel = ChannelType.M233,
            loginChannel = config.effectiveLoginChannel(),
            appChannel = config.get("app_channel").ifBlank { config.effectiveLoginChannel() },
            sdkVersion = config.sdkVersion,
            uid = gpUin,
            session = gpToken,
            udid = dev.optString("udid"),
            nick = nick.ifBlank { gpUin },
            extraSauth = mapOf(
                "realname" to realname,
            ),
            diag = diag,
        )
    }

    private fun prepareDirectSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        dev: JSONObject,
        cred: JSONObject,
    ): ChannelSession? {
        var uuid = cred.optString("m233Uuid")
        var sessionId = cred.optString("m233SessionId")
        var nick = cred.optString("nick")

        val outcome = refreshM233AccountWithDoubleToken(
            config = config,
            dev = dev,
            cred = cred,
            defaultCachedDiag = "m233_direct_cached",
            combineOkDiag = "m233_direct_refresh_ok",
        )
        val refreshed = outcome.account
        val diag = outcome.diag

        if (refreshed != null) {
            uuid = refreshed.uuid
            sessionId = refreshed.sessionId
            if (refreshed.nickname.isNotBlank()) {
                nick = refreshed.nickname
            } else if (nick.isBlank()) {
                nick = uuid
            }
            cred.put("m233Uuid", refreshed.uuid)
            if (refreshed.combineToken.isNotBlank()) {
                cred.put("m233CombineToken", refreshed.combineToken)
            }
            cred.put("m233SessionId", refreshed.sessionId)
            if (refreshed.nickname.isNotBlank()) {
                cred.put("m233Nickname", refreshed.nickname)
            }
            cred.put("m233IsRealName", refreshed.isRealName)
            cred.put("m233Age", refreshed.age)
            cred.put("nick", nick)
            cred.put("updatedAt", System.currentTimeMillis())
            ChannelStore.saveCredJson(context, gameKey, ChannelType.M233, cred)
        }

        if (uuid.isBlank() || sessionId.isBlank()) return null

        val age = cred.optInt("m233Age", 0).let { if (it > 0) it else 22 }
        val realname = JSONObject()
            .put("realname_type", 0)
            .put("age", age)
            .toString()
        val loginChannel = config.get("login_channel", DEFAULT_DIRECT_LOGIN_CHANNEL)
        val appChannel = config.get("app_channel", DEFAULT_DIRECT_APP_CHANNEL)

        return ChannelSession(
            channel = ChannelType.M233,
            loginChannel = loginChannel,
            appChannel = appChannel,
            sdkVersion = config.sdkVersion,
            uid = uuid,
            session = sessionId,
            udid = dev.optString("udid"),
            nick = nick.ifBlank { uuid },
            extraSauth = mapOf(
                "realname" to realname,
            ),
            diag = diag,
        )
    }

    // ── Crypto & Main App / SSO / Combine HTTP Helpers ──────────────────

    private fun encryptKey(onlyId: String): ByteArray {
        val sb = StringBuilder(16)
        var i = 0
        while (i < onlyId.length && sb.length < 16) {
            sb.append(onlyId[i])
            i += 2
        }
        while (sb.length < 16) sb.append('0')
        return sb.toString().toByteArray(StandardCharsets.US_ASCII)
    }

    private fun decryptKey(onlyId: String): ByteArray {
        val sb = StringBuilder(16)
        var i = 1
        while (i < onlyId.length && sb.length < 16) {
            sb.append(onlyId[i])
            i += 2
        }
        val rev = StringBuilder(sb.reverse().toString())
        while (rev.length < 16) rev.append('0')
        return rev.toString().toByteArray(StandardCharsets.US_ASCII)
    }

    private fun parsePngDims(b64: String): Pair<Int, Int> = runCatching {
        val b = Base64.decode(b64, Base64.DEFAULT)
        if (b.size >= 24 &&
            (b[0].toInt() and 0xFF) == 0x89 &&
            (b[1].toInt() and 0xFF) == 0x50 &&
            (b[2].toInt() and 0xFF) == 0x4E &&
            (b[3].toInt() and 0xFF) == 0x47
        ) {
            val w = ((b[16].toInt() and 0xFF) shl 24) or
                ((b[17].toInt() and 0xFF) shl 16) or
                ((b[18].toInt() and 0xFF) shl 8) or
                (b[19].toInt() and 0xFF)
            val h = ((b[20].toInt() and 0xFF) shl 24) or
                ((b[21].toInt() and 0xFF) shl 16) or
                ((b[22].toInt() and 0xFF) shl 8) or
                (b[23].toInt() and 0xFF)
            if (w > 0 && h > 0) return w to h
        }
        0 to 0
    }.getOrDefault(0 to 0)

    private fun appRequest(
        dev: JSONObject,
        path: String,
        bodyObj: JSONObject,
        encrypted: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap(),
    ): AppApiResponse {
        val onlyId = dev.optString("onlyId").trim()
        require(onlyId.isNotEmpty()) { "233 乐园设备标识缺失" }

        val headers = linkedMapOf(
            "uuid" to "",
            "onlyId" to onlyId,
            "appVersionCode" to APP_VERSION_CODE,
            "channelId" to "official",
            "apkChannelId" to "official",
            "iosAndroid" to "a",
            "selfPackageName" to "com.meta.box",
            "supportAbi" to "2",
            "appAbi" to "2",
            "deviceBrand" to dev.optString("brand", "huawei"),
            "deviceModel" to dev.optString("model", "ALN-AL00"),
            "systemVersion" to "13",
            "systemVersionCode" to "33",
            "Content-Type" to if (encrypted) "text/plain" else "application/json; charset=UTF-8",
            "Accept" to "application/json",
        )
        headers.putAll(extraHeaders)
        if (encrypted) {
            headers["Ed-Version"] = ED_VERSION
        }

        val bodyText = bodyObj.toString()
        val reqBody = if (encrypted) {
            Base64.encodeToString(
                ChannelCrypto.aes128EcbEncrypt(
                    bodyText.toByteArray(StandardCharsets.UTF_8),
                    encryptKey(onlyId),
                ),
                Base64.NO_WRAP,
            ).toByteArray(StandardCharsets.UTF_8)
        } else {
            bodyText.toByteArray(StandardCharsets.UTF_8)
        }

        val resp = ChannelHttp.requestRaw(
            urlStr = APP_API_BASE_URL + path,
            method = "POST",
            headers = headers,
            body = reqBody,
        )
        val rawText = String(resp.bodyBytes, StandardCharsets.UTF_8).trim()
        if (rawText.isEmpty()) {
            error("233 乐园主服务返回空响应 (HTTP ${resp.statusCode})")
        }
        val ct = resp.firstHeader("Content-Type").orEmpty().lowercase(Locale.US)
        val edVer = resp.firstHeader("Ed-Version").orEmpty().trim()
        val jsonText = if (edVer.equals(ED_VERSION, ignoreCase = true) ||
            ct.startsWith("text/plain") ||
            !rawText.startsWith("{")
        ) {
            runCatching {
                val cipher = Base64.decode(rawText, Base64.NO_WRAP)
                String(ChannelCrypto.aes128EcbDecrypt(cipher, decryptKey(onlyId)), StandardCharsets.UTF_8)
            }.getOrDefault(rawText)
        } else {
            rawText
        }
        val root = runCatching { JSONObject(jsonText) }.getOrElse {
            error("233 乐园主服务响应解析失败 (HTTP ${resp.statusCode})")
        }
        return AppApiResponse(
            code = root.optInt("code", -1),
            message = root.optString("message").trim(),
            data = root.optJSONObject("data"),
        )
    }

    private fun appPost(
        dev: JSONObject,
        path: String,
        bodyObj: JSONObject,
        encrypted: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject {
        val res = appRequest(dev, path, bodyObj, encrypted, extraHeaders)
        if (res.code != 200) {
            error("${res.message.ifBlank { "请求失败" }} (code=${res.code})")
        }
        return res.data ?: error("233 乐园主服务响应缺少 data")
    }

    private fun renewAppToken(
        dev: JSONObject,
        accessToken: String,
        refreshToken: String,
    ): DoubleTokenPair {
        val rt = refreshToken.trim()
        require(rt.isNotEmpty()) { "233 乐园缺少 refreshToken" }
        val data = appPost(
            dev = dev,
            path = PATH_APP_TOKEN_RENEW,
            bodyObj = JSONObject()
                .put("accessToken", accessToken.trim())
                .put("refreshToken", rt),
            extraHeaders = mapOf("isAuthorizable" to "false"),
        )
        val newAt = data.optString("accessToken").trim()
        val newRt = data.optString("refreshToken").trim()
        val expire = data.optLong("accessTokenExpire", 0L)
        if (newAt.isBlank()) error("233 乐园刷新 accessToken 失败")
        return DoubleTokenPair(
            accessToken = newAt,
            refreshToken = newRt,
            accessTokenExpire = expire,
        )
    }

    private fun refreshViaAppToken(
        config: ChannelConfig,
        dev: JSONObject,
        accessToken: String,
    ): M233Account {
        val appKey = config.get("app_key").trim()
        val pkg = config.get("package_name").trim()
        val at = accessToken.trim()
        require(appKey.isNotBlank() && pkg.isNotBlank() && at.isNotBlank()) {
            "233 乐园缺少主 App 授权凭据"
        }

        val checkResp = ChannelHttp.request(
            urlStr = SSO_BASE_URL + PATH_EMPOWER_CHECK,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/json",
                "Accept" to "application/json",
                "appKey" to appKey,
            ),
            body = JSONObject()
                .put("selfPkgName", pkg)
                .put("biz", "game")
                .toString(),
        )
        val checkRoot = runCatching { JSONObject(checkResp.body) }.getOrNull()
        val tempToken = checkRoot?.optJSONObject("data")?.optString("tempToken").orEmpty().trim()
        if (checkRoot == null || checkRoot.optInt("code", -1) != 200 || tempToken.isBlank()) {
            val msg = checkRoot?.optString("message").orEmpty().ifBlank { "HTTP ${checkResp.statusCode}" }
            error("233 乐园授权校验失败 ($msg)")
        }

        val tokResp = ChannelHttp.request(
            urlStr = SSO_BASE_URL + PATH_EMPOWER_TOKEN,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/json",
                "Accept" to "application/json",
                "appKey" to appKey,
            ),
            body = JSONObject()
                .put("tempToken", tempToken)
                .put("userAuthToken", at)
                .put("permissionList", JSONArray().put("user_info"))
                .toString(),
        )
        val tokRoot = runCatching { JSONObject(tokResp.body) }.getOrNull()
        val authToken = tokRoot?.optJSONObject("data")?.optString("authToken").orEmpty().trim()
        if (tokRoot == null || tokRoot.optInt("code", -1) != 200 || authToken.isBlank()) {
            val msg = tokRoot?.optString("message").orEmpty().ifBlank { "HTTP ${tokResp.statusCode}" }
            error("233 乐园换取授权码失败 ($msg)")
        }

        return exchangeSsoToken(config, dev, authToken)
    }

    private fun combinePost(
        config: ChannelConfig,
        dev: JSONObject,
        path: String,
        bodyObj: JSONObject,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject {
        val onlyId = dev.optString("onlyId")
        val headers = linkedMapOf(
            "appKey" to config.get("app_key").trim(),
            "cpId" to config.get("cp_id", DEFAULT_CP_ID).trim().ifBlank { DEFAULT_CP_ID },
            "gamePackageName" to config.get("package_name").trim(),
            "selfPackageName" to "com.meta.box",
            "appVersionCode" to "0",
            "gameVersionCode" to config.get("version_code", DEFAULT_VERSION_CODE.toString()),
            "sdkVersion" to config.get("mpg_sdk_version", DEFAULT_MPG_SDK_VERSION),
            "onlyId" to onlyId,
            "env" to "system",
            "metapaychannel" to "",
            "Content-Type" to "text/plain",
            "Ed-Version" to ED_VERSION,
        )
        headers.putAll(extraHeaders)

        val encryptedBody = Base64.encodeToString(
            ChannelCrypto.aes128EcbEncrypt(
                bodyObj.toString().toByteArray(StandardCharsets.UTF_8),
                encryptKey(onlyId),
            ),
            Base64.NO_WRAP,
        )
        val resp = ChannelHttp.requestRaw(
            urlStr = COMBINE_BASE_URL + path,
            method = "POST",
            headers = headers,
            body = encryptedBody.toByteArray(StandardCharsets.UTF_8),
        )
        val rawText = String(resp.bodyBytes, StandardCharsets.UTF_8).trim()
        if (rawText.isEmpty()) {
            error("233 乐园服务返回空响应 (HTTP ${resp.statusCode})")
        }
        val edVer = resp.firstHeader("Ed-Version").orEmpty().trim()
        val jsonText = if (edVer.equals(ED_VERSION, ignoreCase = true) || !rawText.startsWith("{")) {
            runCatching {
                val cipher = Base64.decode(rawText, Base64.NO_WRAP)
                String(ChannelCrypto.aes128EcbDecrypt(cipher, decryptKey(onlyId)), StandardCharsets.UTF_8)
            }.getOrDefault(rawText)
        } else {
            rawText
        }
        val root = runCatching { JSONObject(jsonText) }.getOrElse {
            error("233 乐园服务响应解析失败 (HTTP ${resp.statusCode})")
        }
        val code = root.optInt("code", -1)
        if (code != 200) {
            val msg = root.optString("message").ifBlank { "233 乐园校验失败 (code=$code)" }
            error(msg)
        }
        return root.optJSONObject("data") ?: error("233 乐园服务响应缺少 data")
    }

    private fun parseAccount(data: JSONObject, fallbackCombineToken: String = ""): M233Account {
        val myInfo = data.optJSONObject("myInfo")
        val uuid = myInfo?.optString("uuid").orEmpty().ifBlank { data.optString("uuid") }.trim()
        val sessionId = myInfo?.optString("sessionId").orEmpty().trim()
        val combineToken = data.optString("combineToken").trim().ifBlank { fallbackCombineToken }
        val nickname = myInfo?.optString("nickname").orEmpty().trim()
        val isRealName = myInfo?.optBoolean("bindIdCard", false) == true
        val age = myInfo?.optInt("age", 0) ?: 0
        if (uuid.isBlank() || sessionId.isBlank()) {
            error("233 乐园未返回有效会话凭据")
        }
        return M233Account(
            uuid = uuid,
            combineToken = combineToken,
            sessionId = sessionId,
            nickname = nickname,
            isRealName = isRealName,
            age = age,
        )
    }

    private fun exchangeSsoToken(
        config: ChannelConfig,
        dev: JSONObject,
        authToken: String,
    ): M233Account {
        val data = combinePost(
            config = config,
            dev = dev,
            path = PATH_SSO_CHECK,
            bodyObj = JSONObject().put("authToken", authToken),
        )
        return parseAccount(data)
    }

    private fun refreshAccount(
        config: ChannelConfig,
        dev: JSONObject,
        uuid: String,
        combineToken: String,
        sessionId: String,
    ): M233Account {
        if (combineToken.isNotBlank()) {
            val first = runCatching {
                combinePost(
                    config = config,
                    dev = dev,
                    path = PATH_ACCOUNT_CHECK,
                    bodyObj = JSONObject(),
                    extraHeaders = mapOf(
                        "uuid" to uuid,
                        "Authorization" to combineToken,
                    ),
                )
            }
            if (first.isSuccess) {
                return parseAccount(first.getOrThrow(), fallbackCombineToken = combineToken)
            }
            if (sessionId.isBlank()) {
                throw first.exceptionOrNull()!!
            }
        }
        if (sessionId.isNotBlank()) {
            val data = combinePost(
                config = config,
                dev = dev,
                path = PATH_ACCOUNT_CHECK,
                bodyObj = JSONObject(),
                extraHeaders = mapOf(
                    "uuid" to uuid,
                    "sessionId" to sessionId,
                ),
            )
            return parseAccount(data, fallbackCombineToken = combineToken)
        }
        error("233 乐园缺少续期凭据")
    }
}
