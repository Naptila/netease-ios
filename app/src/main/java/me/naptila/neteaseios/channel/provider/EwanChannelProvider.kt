package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.SmsAccountChoice
import me.naptila.neteaseios.channel.SmsLoginResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.TimeZone
import java.util.UUID

internal object EwanChannelProvider {
    private val SUPER_API_HOSTS = listOf(
        "https://api.gzxianc.com",
        "https://api.gzxiancheng.com",
    )
    private const val SUPER_CV = "100801"
    private const val EWAN_INIT_URL = "https://duoinitsdk.ewan.cn/weplay"
    private const val EWAN_DEFAULT_LOGIN_URL = "https://loginsdk.ewan.cn/login"
    private const val EWAN_CV = "6620"
    private const val EWAN_PLUGIN_VC = "354"
    private const val DEFAULT_CHANNEL_ID = "1000"
    private const val DEFAULT_SUPER_PACKET_ID = "10001"
    private const val DEFAULT_APP_NAME = "Game"
    private const val DEFAULT_APP_VERSION = "1.0.0"
    private const val DEFAULT_VERSION_CODE = "100"
    private const val DEVICE_MODEL = "Pixel 6"
    private const val OS_VERSION = "13"
    private const val SDK_INT = 33
    private const val SCREEN_DENSITY = 420
    private const val SCREEN_WIDTH = 1080
    private const val SCREEN_HEIGHT = 1920
    private const val RUNTIME_TTL_MS = 10 * 60 * 1000L

    private data class SuperInitState(
        val host: String,
        val initId: String,
        val sessionKey: String,
        val ewanAppId: String,
        val ewanSignKey: String,
    )

    private data class EwanRuntime(
        val superInit: SuperInitState,
        val protocolKey: String,
        val loginUrl: String,
        val accountUrl: String,
    )

    private data class EwanUserData(
        val openId: String,
        val token: String,
        val username: String,
        val phone: String,
        val loginToken: String,
        val birthday: String,
        val isAuth: Boolean,
    )

    private data class SuperLoginData(
        val openId: String,
        val channelUid: String,
        val token: String,
        val sign: String,
        val signToken: String,
        val ts: String,
        val zoneId: String,
        val birthday: String,
        val isAuth: Boolean,
    )

    private data class CachedRuntime(
        val runtime: EwanRuntime,
        val signature: String,
        val createdAt: Long,
    )

    @Volatile
    private var cachedRuntime: CachedRuntime? = null

    // ── Device & Config Helpers ─────────────────────────────────────────

    private fun ensureDevice(context: Context, gameKey: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "ewan")
        if (prev.optString("did").isNotBlank()) {
            return prev
        }
        val did = ChannelCrypto.randomHex(16)
        val dev = JSONObject().apply {
            put("did", did)
            put("oaid", prev.optString("oaid"))
        }
        ChannelStore.saveDeviceJson(context, gameKey, "ewan", dev)
        return dev
    }

    private fun superAppId(config: ChannelConfig): String = config.get("super_app_id").trim()

    private fun superSignKey(config: ChannelConfig): String = config.get("super_sign_key").trim()

    private fun channelId(config: ChannelConfig): String =
        config.get("channel_id", DEFAULT_CHANNEL_ID).trim().ifBlank { DEFAULT_CHANNEL_ID }

    private fun superPacketId(config: ChannelConfig): String =
        config.get("super_packet_id", DEFAULT_SUPER_PACKET_ID).trim().ifBlank { DEFAULT_SUPER_PACKET_ID }

    private fun ewanPacketId(config: ChannelConfig): String =
        config.get("cw_packet_id").trim().ifBlank { superPacketId(config) }

    private fun ewanBaseParams(
        config: ChannelConfig,
        dev: JSONObject,
        ewanAppId: String,
        ewanPacket: String,
        superApp: String,
    ): LinkedHashMap<String, String> {
        val versionCode = config.get("version_code", DEFAULT_VERSION_CODE)
        return linkedMapOf(
            "pluginvc" to EWAN_PLUGIN_VC,
            "sdkmode" to "0",
            "hostvc" to versionCode,
            "hostsubvc" to "0",
            "curvc" to EWAN_CV,
            "cursubvc" to EWAN_PLUGIN_VC,
            "linkid" to "",
            "devicecode" to dev.optString("did"),
            "model" to DEVICE_MODEL,
            "mac" to "",
            "imei" to "",
            "imsi" to "",
            "oaid" to dev.optString("oaid"),
            "language" to "zh",
            "ewappdevicekey" to "",
            "appid" to ewanAppId,
            "packetid" to ewanPacket,
            "superappid" to superApp,
            "channel" to channelId(config),
            "fcm" to "0",
            "plat" to "1",
            "iosflag" to "0",
            "sdkflag" to "0",
            "companyType" to "0",
            "packagename" to config.get("package_name"),
            "appname" to config.get("app_name", DEFAULT_APP_NAME),
            "appversion" to config.get("version_name", DEFAULT_APP_VERSION),
            "appversioncode" to versionCode,
            "targetsdkversion" to SDK_INT.toString(),
            "sysversion" to OS_VERSION,
            "sdkversionid" to EWAN_CV,
            "apv" to "2",
        )
    }

    // ── ewsdk (AES-128-ECB) Transport ───────────────────────────────────

    private fun ewanEncrypt(plain: String, key: String): String {
        require(key.length == 16) { "一号玩家通信密钥长度异常" }
        val cipher = ChannelCrypto.aes128EcbEncrypt(
            plain.toByteArray(StandardCharsets.UTF_8),
            key.toByteArray(StandardCharsets.US_ASCII),
        )
        return ChannelCrypto.bytesToHex(cipher)
    }

    private fun ewanDecrypt(hex: String, key: String): String {
        require(key.length == 16) { "一号玩家通信密钥长度异常" }
        val cipher = ChannelCrypto.hexToBytes(hex.trim())
        val plain = String(
            ChannelCrypto.aes128EcbDecrypt(cipher, key.toByteArray(StandardCharsets.US_ASCII)),
            StandardCharsets.UTF_8,
        )
        return runCatching { URLDecoder.decode(plain, "UTF-8") }.getOrDefault(plain)
    }

    private fun ewanEncodeBody(params: Map<String, String>): String =
        params.keys.sorted().joinToString("&") { key ->
            val raw = params[key].orEmpty()
            val encoded = if (raw.isEmpty()) "" else URLEncoder.encode(raw, "UTF-8")
            "$key=$encoded"
        }

    private fun ewanRequest(
        url: String,
        params: Map<String, String>,
        key: String,
        ewanAppId: String,
        ewanPacket: String,
        dev: JSONObject,
    ): JSONObject {
        val body = ewanEncrypt(ewanEncodeBody(params), key)
        val headers = linkedMapOf(
            "Content-Type" to "application/x-www-form-urlencoded",
            "ai" to ewanAppId,
            "pi" to ewanPacket,
            "cv" to EWAN_CV,
            "pf" to "1",
            "di" to ewanEncrypt(dev.optString("did"), key),
            "oi" to ewanEncrypt(dev.optString("oaid"), key),
            "rdt" to "",
        )
        val resp = ChannelHttp.request(url, method = "POST", headers = headers, body = body)
        val raw = resp.body.trim()
        if (raw.isEmpty()) error("一号玩家服务返回空响应 (HTTP ${resp.statusCode})")
        val text = ewanDecrypt(raw, key)
        return runCatching { JSONObject(text) }.getOrElse { error("一号玩家响应解析失败") }
    }

    private fun formatEwanError(stage: String, json: JSONObject): String {
        val code = json.optInt("error", json.optInt("status", -1))
        val msg = json.optString("errorMsg")
        if (code == 11300) {
            return "$stage 触发风控滑块验证 (11300)，当前不支持在应用内自动完成"
        }
        return if (msg.isNotBlank()) "$stage：$msg" else "${stage}失败 (code=$code)"
    }

    private fun parseEwanUser(json: JSONObject, fallbackPhone: String): EwanUserData? {
        val openId = json.optString("openid")
        val token = json.optString("token")
        if (openId.isBlank() || token.isBlank()) return null
        return EwanUserData(
            openId = openId,
            token = token,
            username = json.optString("username"),
            phone = json.optString("phone").ifBlank { fallbackPhone },
            loginToken = json.optString("logintoken"),
            birthday = json.optString("birthday"),
            // Official UserParser.parseUserData: isAuth = (fatigue == 1)
            isAuth = json.optInt("fatigue", 0) == 1,
        )
    }

    private fun initEwan(
        config: ChannelConfig,
        dev: JSONObject,
        ewanAppId: String,
        ewanSignKey: String,
        ewanPacket: String,
        superApp: String,
    ): Triple<String, String, String> {
        val key = ChannelCrypto.md5Hex(ewanSignKey).substring(8, 24)
        val params = ewanBaseParams(config, dev, ewanAppId, ewanPacket, superApp).apply {
            put("protocol", "400008")
            put("sign", ChannelCrypto.md5Hex("$ewanAppId|$ewanSignKey"))
        }
        val url = "$EWAN_INIT_URL?requestid=$ewanAppId"
        val json = ewanRequest(url, params, key, ewanAppId, ewanPacket, dev)
        if (json.optInt("status", -1) != 200) {
            error(formatEwanError("初始化", json))
        }
        val protocolKey = json.optString("k").ifBlank { key }
        val loginUrl = json.optString("loginurl").ifBlank { EWAN_DEFAULT_LOGIN_URL }
        val accountUrl = json.optString("accounturl").ifBlank { loginUrl }
        return Triple(protocolKey, loginUrl, accountUrl)
    }

    // ── SuperSDK Transport ──────────────────────────────────────────────

    private fun newReqId(): String = "1" + ChannelCrypto.randomDigits(7)

    private fun superHeaders(
        superApp: String,
        channel: String,
        packet: String,
        token: String = "",
    ): LinkedHashMap<String, String> = linkedMapOf<String, String>().apply {
        put("ai", superApp)
        put("ci", channel)
        put("pi", packet)
        put("pf", "1")
        put("cv", SUPER_CV)
        if (token.isNotEmpty()) put("token", token)
    }

    private fun superQuery(
        config: ChannelConfig,
        dev: JSONObject,
        reqId: String,
        ts: String,
    ): LinkedHashMap<String, String> = linkedMapOf(
        "ts" to ts,
        "reqId" to reqId,
        "nonce" to reqId,
        "apiVersion" to "200",
        "bai" to config.get("bai", "1011198"),
        "bci" to config.get("bci", "31000"),
        "sst" to config.get("sst", "1"),
        "did" to dev.optString("did"),
        "dc" to dev.optString("did"),
    )

    private fun superSignPart(params: Map<String, String>): String =
        params.keys.sorted()
            .filter { params[it].orEmpty().isNotEmpty() }
            .joinToString("&") { key -> "$key=${params[key]}" }

    private fun superSign(
        signKey: String,
        sessionKey: String,
        headers: Map<String, String>,
        query: Map<String, String>,
        body: String,
    ): String = ChannelCrypto.md5Hex(
        "lyxpj^${superSignPart(headers)}@@${superSignPart(query)}@$body&$sessionKey$signKey",
    )

    private fun encodeQuery(params: Map<String, String>): String =
        params.keys.sorted()
            .filter { params[it].orEmpty().isNotEmpty() }
            .joinToString("&") { key ->
                "${ChannelHttp.quoteStrict(key)}=${ChannelHttp.quoteStrict(params[key].orEmpty())}"
            }

    private fun fetchSuperPublicKey(
        config: ChannelConfig,
        dev: JSONObject,
        headers: Map<String, String>,
    ): Pair<String, String> {
        var lastError: Throwable? = null
        for (host in SUPER_API_HOSTS) {
            val result = runCatching {
                val query = superQuery(config, dev, newReqId(), System.currentTimeMillis().toString())
                val url = "$host/api/public/info?${encodeQuery(query)}"
                val resp = ChannelHttp.request(url, method = "GET", headers = headers)
                val json = runCatching { JSONObject(resp.body) }.getOrElse {
                    error("一号玩家配置服务响应异常 (HTTP ${resp.statusCode})")
                }
                if (json.optInt("code", -1) != 0) {
                    error(json.optString("msg").ifBlank { "一号玩家配置获取失败 (code=${json.optInt("code", -1)})" })
                }
                val publicKey = json.optJSONObject("data")?.optString("publicKey").orEmpty()
                if (publicKey.isBlank()) error("一号玩家配置服务未返回公钥")
                host to publicKey
            }
            if (result.isSuccess) return result.getOrThrow()
            lastError = result.exceptionOrNull()
        }
        throw lastError ?: IllegalStateException("一号玩家配置服务不可用")
    }

    private fun initSuper(config: ChannelConfig, dev: JSONObject): SuperInitState {
        val superApp = superAppId(config)
        val signKey = superSignKey(config)
        require(superApp.isNotBlank()) { "缺少一号玩家 App ID" }
        require(signKey.isNotBlank()) { "缺少一号玩家 Sign Key" }

        val headers = superHeaders(superApp, channelId(config), superPacketId(config))
        val (host, publicKey) = fetchSuperPublicKey(config, dev, headers)
        val sessionKey = ChannelCrypto.md5Hex(UUID.randomUUID().toString())
        val encryptedKey = Base64.encodeToString(
            ChannelCrypto.rsaPkcs1v15Encrypt(
                sessionKey.toByteArray(StandardCharsets.UTF_8),
                publicKey,
            ),
            Base64.NO_WRAP,
        )
        val now = System.currentTimeMillis().toString()
        val body = JSONObject().apply {
            put("did", dev.optString("did"))
            put("dc", dev.optString("did"))
            put("nm", "wifi")
            put("sv", OS_VERSION)
            put("svc", SDK_INT)
            put("pm", DEVICE_MODEL)
            put("lang", "zh-CN")
            put("tz", TimeZone.getDefault().id)
            put("dn", DEVICE_MODEL)
            put("bts", now)
            put("mem", 0L)
            put("disk", 0L)
            put("sd", SCREEN_DENSITY)
            put("sw", SCREEN_WIDTH)
            put("sh", SCREEN_HEIGHT)
            put("pn", config.get("package_name"))
            put("as", "")
            put("appVersion", config.get("version_name", DEFAULT_APP_VERSION))
            put("appName", config.get("app_name", DEFAULT_APP_NAME))
            put("privacyVersion", 0)
            put("key", encryptedKey)
            put("iconDigest", "")
        }.toString()
        val query = superQuery(config, dev, newReqId(), now)
        query["sign"] = superSign(signKey, sessionKey, headers, query, body)
        val url = "$host/api/init?${encodeQuery(query)}"
        val resp = ChannelHttp.request(
            urlStr = url,
            method = "POST",
            headers = headers + mapOf("Content-Type" to "application/json;charset=utf-8"),
            body = body,
        )
        val json = runCatching { JSONObject(resp.body) }.getOrElse {
            error("一号玩家联运初始化响应异常 (HTTP ${resp.statusCode})")
        }
        if (json.optInt("code", -1) != 0) {
            error(json.optString("msg").ifBlank { "一号玩家联运初始化失败 (code=${json.optInt("code", -1)})" })
        }
        val data = json.optJSONObject("data") ?: error("一号玩家联运初始化缺少 data")
        val initId = data.optString("initId")
        if (initId.isBlank()) error("一号玩家联运初始化未返回 initId")
        val channel = data.optJSONObject("channel")
        val ewanApp = channel?.optString("appId").orEmpty().ifBlank { superApp }
        val ewanKey = channel?.optString("appKey").orEmpty().ifBlank { signKey }
        return SuperInitState(host, initId, sessionKey, ewanApp, ewanKey)
    }

    private fun buildSuperExtJson(user: EwanUserData): String = JSONObject().apply {
        put("username", user.username)
        put("timestamp", 0L)
        put("nickname", "")
        put("token", user.token)
        put("isAuth", user.isAuth)
        put("birthday", user.birthday)
        put("extStr", "")
    }.toString()

    private fun superLogin(
        config: ChannelConfig,
        dev: JSONObject,
        state: SuperInitState,
        channelUid: String,
        extJson: String,
        previousSuperToken: String = "",
    ): SuperLoginData {
        val superApp = superAppId(config)
        val signKey = superSignKey(config)
        val channel = channelId(config)
        val packet = superPacketId(config)
        val headers = superHeaders(superApp, channel, packet, token = previousSuperToken)
        val channelJson = JSONObject().apply {
            put("uid", channelUid)
            put("extJson", extJson)
        }
        val body = JSONObject().apply {
            put("appVersion", config.get("version_name", DEFAULT_APP_VERSION))
            put("channel", channelJson)
            put("sysVersion", OS_VERSION)
            put("phoneModel", DEVICE_MODEL)
            put("registrationId", "")
        }.toString()
        val query = superQuery(config, dev, newReqId(), System.currentTimeMillis().toString())
        query["initId"] = state.initId
        query["sign"] = superSign(signKey, state.sessionKey, headers, query, body)
        val url = "${state.host}/api/user/login?${encodeQuery(query)}"
        val resp = ChannelHttp.request(
            urlStr = url,
            method = "POST",
            headers = headers + mapOf("Content-Type" to "application/json;charset=utf-8"),
            body = body,
        )
        val json = runCatching { JSONObject(resp.body) }.getOrElse {
            error("一号玩家联运换票响应异常 (HTTP ${resp.statusCode})")
        }
        val code = json.optInt("code", -1)
        if (code != 0) {
            if (code == 11300) error("联运换票触发风控滑块验证 (11300)")
            error(json.optString("msg").ifBlank { "一号玩家联运换票失败 (code=$code)" })
        }
        val data = json.optJSONObject("data") ?: error("一号玩家联运换票缺少 data")
        val openId = data.optString("openId")
        val token = data.optString("token")
        val signToken = data.optString("signToken")
        if (openId.isBlank() || (signToken.isBlank() && token.isBlank())) {
            error("一号玩家未返回有效登录凭据")
        }
        val realName = data.optJSONObject("realName")
        val birthday = realName?.optString("birthday").orEmpty()
        val isAuth = birthday.isNotBlank()
        return SuperLoginData(
            openId = openId,
            channelUid = data.optString("channelUid").ifBlank { channelUid },
            token = token,
            sign = data.optString("sign"),
            signToken = data.optString("signToken"),
            ts = data.opt("ts")?.toString().orEmpty(),
            zoneId = data.optString("zoneId"),
            birthday = birthday,
            isAuth = isAuth,
        )
    }

    private fun initAll(config: ChannelConfig, dev: JSONObject): EwanRuntime {
        val superInit = initSuper(config, dev)
        val (protocolKey, loginUrl, accountUrl) = initEwan(
            config = config,
            dev = dev,
            ewanAppId = superInit.ewanAppId,
            ewanSignKey = superInit.ewanSignKey,
            ewanPacket = ewanPacketId(config),
            superApp = superAppId(config),
        )
        return EwanRuntime(superInit, protocolKey, loginUrl, accountUrl)
    }

    private fun runtimeFor(config: ChannelConfig, dev: JSONObject): EwanRuntime {
        val signature = listOf(
            superAppId(config),
            superSignKey(config),
            channelId(config),
            superPacketId(config),
            ewanPacketId(config),
            config.get("package_name"),
            dev.optString("did"),
        ).joinToString("|")
        val now = System.currentTimeMillis()
        cachedRuntime?.let { cached ->
            if (cached.signature == signature && now - cached.createdAt < RUNTIME_TTL_MS) {
                return cached.runtime
            }
        }
        val runtime = initAll(config, dev)
        cachedRuntime = CachedRuntime(runtime, signature, now)
        return runtime
    }

    // ── Public Flow ─────────────────────────────────────────────────────

    fun sendSms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
    ): Result<Unit> = runCatching {
        val phone = mobile.trim()
        require(phone.isNotEmpty()) { "请输入手机号" }
        val dev = ensureDevice(context, gameKey)
        val runtime = runtimeFor(config, dev)
        val packet = ewanPacketId(config)
        val params = ewanBaseParams(
            config = config,
            dev = dev,
            ewanAppId = runtime.superInit.ewanAppId,
            ewanPacket = packet,
            superApp = superAppId(config),
        ).apply {
            put("protocol", "100015")
            put("username", "")
            put("userid", "0")
            put("sessionid", "")
            put("phone", phone)
            put("type", "7") // Constant.code_type.PHONE_REGISTER_OR_LOGIN
        }
        // Protocol.getProtocolUrl(100015) routes to InitData.accounturl
        val json = ewanRequest(
            url = runtime.accountUrl,
            params = params,
            key = runtime.protocolKey,
            ewanAppId = runtime.superInit.ewanAppId,
            ewanPacket = packet,
            dev = dev,
        )
        if (json.optInt("status", -1) != 200) {
            error(formatEwanError("发送验证码", json))
        }
    }

    fun loginBySms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
        smsCode: String,
        multiAccountToken: String? = null,
    ): SmsLoginResult = runCatching {
        val phone = mobile.trim()
        val code = smsCode.trim()
        if (phone.isEmpty() || code.isEmpty()) {
            return SmsLoginResult.Error("请输入手机号和验证码")
        }
        val dev = ensureDevice(context, gameKey)
        val runtime = runtimeFor(config, dev)
        val packet = ewanPacketId(config)
        fun baseParams(): LinkedHashMap<String, String> = ewanBaseParams(
            config = config,
            dev = dev,
            ewanAppId = runtime.superInit.ewanAppId,
            ewanPacket = packet,
            superApp = superAppId(config),
        )
        fun callLogin(params: Map<String, String>): JSONObject = ewanRequest(
            url = runtime.loginUrl,
            params = params,
            key = runtime.protocolKey,
            ewanAppId = runtime.superInit.ewanAppId,
            ewanPacket = packet,
            dev = dev,
        )

        var selectedToken = multiAccountToken
        if (selectedToken == null) {
            val queryParams = baseParams().apply {
                put("protocol", "420012")
                put("phone", phone)
                put("querytype", "1")
                put("queryvalue", code)
                put("resolution", "$SCREEN_WIDTH*$SCREEN_HEIGHT")
                put("appserverid", "0")
                put("userpoint", "0")
            }
            val queryJson = callLogin(queryParams)
            if (queryJson.optInt("status", -1) != 200) {
                return SmsLoginResult.Error(formatEwanError("查询账号", queryJson))
            }
            val accounts = parseAccounts(queryJson)
            if (accounts.size > 1) {
                return SmsLoginResult.NeedSelectAccount(
                    mobile = phone,
                    sessionToken = "",
                    accounts = accounts,
                )
            }
            selectedToken = accounts.firstOrNull()?.id.orEmpty()
        }

        val loginParams = baseParams().apply {
            put("protocol", "420007")
            put("phone", phone)
            put("validatecode", code)
            put("resolution", "$SCREEN_WIDTH*$SCREEN_HEIGHT")
            put("appserverid", "0")
            put("userpoint", "0")
            put("multiAccountToken", selectedToken)
        }
        val loginJson = callLogin(loginParams)
        if (loginJson.optInt("status", -1) != 200) {
            return SmsLoginResult.Error(formatEwanError("短信登录", loginJson))
        }
        val user = parseEwanUser(loginJson, phone)
            ?: return SmsLoginResult.Error("一号玩家未返回有效账号凭据")
        val extJson = buildSuperExtJson(user)
        val superData = superLogin(config, dev, runtime.superInit, user.openId, extJson)
        val nick = user.username.ifBlank { superData.openId }
        val cred = JSONObject().apply {
            put("openId", superData.openId)
            put("channelUid", superData.channelUid)
            put("token", superData.token)
            put("sign", superData.sign)
            put("signToken", superData.signToken)
            put("ts", superData.ts)
            put("zoneId", superData.zoneId)
            put("extJson", extJson)
            put("ewanOpenId", user.openId)
            put("phone", user.phone)
            put("ewanLoginToken", user.loginToken)
            put("username", nick)
            put("isAuth", superData.isAuth)
            put("birthday", superData.birthday)
            put("nick", nick)
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.EWAN, cred)
        SmsLoginResult.Success(nick)
    }.getOrElse { err -> SmsLoginResult.Error(err.message ?: "请求异常") }

    private fun parseAccounts(json: JSONObject): List<SmsAccountChoice> {
        val arr = json.optJSONArray("userAccount") ?: return emptyList()
        val list = ArrayList<SmsAccountChoice>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val token = item.optString("multiAccountToken")
            if (token.isBlank()) continue
            val name = item.optString("userName").ifBlank { "账号 ${i + 1}" }
            list.add(SmsAccountChoice(id = token, label = name))
        }
        return list
    }

    private fun refreshEwanByToken(
        config: ChannelConfig,
        dev: JSONObject,
        runtime: EwanRuntime,
        phone: String,
        loginToken: String,
    ): EwanUserData? {
        if (phone.isBlank() || loginToken.isBlank()) return null
        val packet = ewanPacketId(config)
        val params = ewanBaseParams(
            config = config,
            dev = dev,
            ewanAppId = runtime.superInit.ewanAppId,
            ewanPacket = packet,
            superApp = superAppId(config),
        ).apply {
            put("protocol", "420004")
            put("phone", phone)
            put("logintoken", loginToken)
            put("resolution", "$SCREEN_WIDTH*$SCREEN_HEIGHT")
            put("appserverid", "0")
            put("userpoint", "0")
        }
        val json = ewanRequest(
            url = runtime.loginUrl,
            params = params,
            key = runtime.protocolKey,
            ewanAppId = runtime.superInit.ewanAppId,
            ewanPacket = packet,
            dev = dev,
        )
        if (json.optInt("status", -1) != 200) return null
        return parseEwanUser(json, phone)
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.EWAN) ?: return null
        if (cred.optString("openId").isBlank() ||
            (cred.optString("signToken").isBlank() && cred.optString("token").isBlank())
        ) {
            return null
        }
        val dev = ensureDevice(context, gameKey)
        var diag = "ewan_cached"
        val prevSuperToken = cred.optString("token")
        val storedChannelUid = cred.optString("channelUid").ifBlank { cred.optString("ewanOpenId") }
        val storedExtJson = cred.optString("extJson")
        val storedPhone = cred.optString("phone")
        val storedLoginToken = cred.optString("ewanLoginToken")

        runCatching {
            val runtime = initAll(config, dev)
            val refreshedUser = runCatching {
                refreshEwanByToken(config, dev, runtime, storedPhone, storedLoginToken)
            }.getOrNull()
            val channelUid = refreshedUser?.openId?.ifBlank { storedChannelUid } ?: storedChannelUid
            val extJson = refreshedUser?.let(::buildSuperExtJson) ?: storedExtJson
            if (channelUid.isNotBlank() && extJson.isNotBlank()) {
                val login = superLogin(
                    config = config,
                    dev = dev,
                    state = runtime.superInit,
                    channelUid = channelUid,
                    extJson = extJson,
                    previousSuperToken = prevSuperToken,
                )
                cred.put("openId", login.openId)
                cred.put("channelUid", login.channelUid)
                cred.put("token", login.token)
                cred.put("sign", login.sign)
                cred.put("signToken", login.signToken)
                cred.put("ts", login.ts)
                cred.put("zoneId", login.zoneId)
                cred.put("extJson", extJson)
                if (refreshedUser != null) {
                    cred.put("ewanOpenId", refreshedUser.openId)
                    if (refreshedUser.loginToken.isNotBlank()) {
                        cred.put("ewanLoginToken", refreshedUser.loginToken)
                    }
                    if (refreshedUser.username.isNotBlank()) {
                        cred.put("username", refreshedUser.username)
                        cred.put("nick", refreshedUser.username)
                    }
                }
                cred.put("isAuth", login.isAuth)
                cred.put("birthday", login.birthday)
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.EWAN, cred)
                diag = if (refreshedUser != null) "ewan_token_refresh_ok" else "ewan_super_refresh_ok"
            }
        }

        val uid = cred.optString("openId").ifBlank { storedChannelUid }
        // InnerUserData.getToken() returns field `ez` (`signToken`), while JSON `token` (`gt`) is
        // only used as SuperSDK's own HTTP header token (`InnerUserData.di()`).
        val sessionToken = cred.optString("signToken").ifBlank { cred.optString("token") }
        if (uid.isBlank() || sessionToken.isBlank()) return null
        val nick = cred.optString("nick").ifBlank { cred.optString("username") }.ifBlank { uid }
        val realname = JSONObject().apply {
            put("isAuthenticated", cred.optBoolean("isAuth", false))
            put("birthday", cred.optString("birthday"))
        }.toString()
        return ChannelSession(
            channel = ChannelType.EWAN,
            loginChannel = ChannelType.EWAN.loginChannel,
            appChannel = ChannelType.EWAN.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = uid,
            session = sessionToken,
            udid = dev.optString("did"),
            nick = nick,
            extraSauth = mapOf(
                "timestamp" to cred.optString("ts"),
                "extra_data" to cred.optString("sign"),
                "realname" to realname,
            ),
            diag = diag,
        )
    }
}
