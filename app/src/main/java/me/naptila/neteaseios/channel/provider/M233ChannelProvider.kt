package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

internal object M233ChannelProvider {
    private const val AUTH_PAGE_URL = "https://app-external.233she.cn/proxy/authorization"
    const val CALLBACK_PREFIX = "m233://authorization/result"

    private const val COMBINE_BASE_URL = "https://combine.233lyly.com/"
    private const val PATH_SSO_CHECK = "combine/auth/v2/account/sso/check"
    private const val PATH_ACCOUNT_CHECK = "combine/auth/v2/account/check"

    private const val DEFAULT_MPG_SDK_VERSION = "30218"
    private const val DEFAULT_CP_ID = "1240"
    private const val DEFAULT_DIRECT_LOGIN_CHANNEL = "233leyuan"
    private const val DEFAULT_DIRECT_APP_CHANNEL = "allysdk.233leyuan"
    private const val DEFAULT_VERSION_NAME = "1.0.0"
    private const val DEFAULT_VERSION_CODE = 100
    private const val ED_VERSION = "AO"

    private data class M233Account(
        val uuid: String,
        val combineToken: String,
        val sessionId: String,
        val nickname: String,
        val isRealName: Boolean,
        val age: Int,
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

    fun buildLoginUrl(config: ChannelConfig): String {
        val appKey = config.get("app_key").trim()
        val pkg = config.get("package_name").trim()
        // Matches official MPG AuthorizeWebActivity: URLEncoder.encode passed into appendQueryParameter
        val encodedRedirect = URLEncoder.encode(CALLBACK_PREFIX, "UTF-8")
        return Uri.parse(AUTH_PAGE_URL)
            .buildUpon()
            .appendQueryParameter("appKey", appKey)
            .appendQueryParameter("packageName", pkg)
            .appendQueryParameter("biz", "game")
            .appendQueryParameter("redirectUrl", encodedRedirect)
            .appendQueryParameter("orientation", "vertical")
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
        val authToken = uri.getQueryParameter("token").orEmpty().trim()
        val errCode = uri.getQueryParameter("errCode")?.toIntOrNull()
        val errMsg = uri.getQueryParameter("errMsg").orEmpty().trim()
        if (authToken.isBlank()) {
            val msg = when {
                errMsg.isNotBlank() -> errMsg
                errCode == -4 || errCode == -3 -> "已取消 233 乐园授权"
                else -> "233 乐园授权失败 (code=$errCode)"
            }
            error(msg)
        }

        val appKey = config.get("app_key").trim()
        require(appKey.isNotBlank()) { "缺少 233 乐园 App Key" }

        val dev = ensureDevice(context, gameKey)
        val account = exchangeSsoToken(config, dev, authToken)

        if (!config.hasGuopanBridgeParams()) {
            val nick = account.nickname.ifBlank { account.uuid }
            ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.M233, account.uuid)
            val cred = JSONObject().apply {
                put("m233Uuid", account.uuid)
                put("m233CombineToken", account.combineToken)
                put("m233SessionId", account.sessionId)
                put("m233Nickname", account.nickname)
                put("m233IsRealName", account.isRealName)
                put("m233Age", account.age)
                put("nick", nick)
                put("updatedAt", System.currentTimeMillis())
            }
            ChannelStore.saveCredJson(context, gameKey, ChannelType.M233, cred)
            return nick
        }

        val gpAppId = config.get("gp_app_id").trim()
        val gpAppKey = config.get("gp_app_key").trim()
        val gpPid = config.getInt("gp_pid")
        val verName = config.get("version_name", DEFAULT_VERSION_NAME)
        val verCode = config.getInt("version_code", DEFAULT_VERSION_CODE)

        val userName = account.nickname.ifBlank { account.uuid }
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

        val nick = account.nickname.ifBlank { gpLogin.gpUserName }.ifBlank { gpLogin.gpUin }
        ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.M233, gpLogin.gpUin)
        val cred = JSONObject().apply {
            put("gpUin", gpLogin.gpUin)
            put("gpToken", gpLogin.gpToken)
            put("gpUserName", gpLogin.gpUserName)
            put("gpZuid", gpLogin.gpZuid)
            put("m233Uuid", account.uuid)
            put("m233CombineToken", account.combineToken)
            put("m233SessionId", account.sessionId)
            put("m233Nickname", account.nickname)
            put("m233IsRealName", account.isRealName)
            put("m233Age", account.age)
            put("nick", nick)
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.M233, cred)
        return nick
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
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

        val uuid = cred.optString("m233Uuid")
        val combineToken = cred.optString("m233CombineToken")
        if (uuid.isNotBlank() && combineToken.isNotBlank()) {
            val refreshed = runCatching {
                refreshAccount(config, dev, uuid, combineToken)
            }.getOrNull()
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
                    diag = "m233_refresh_ok"
                }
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
        var diag = "m233_direct_cached"

        val combineToken = cred.optString("m233CombineToken")
        if (uuid.isNotBlank() && combineToken.isNotBlank()) {
            val refreshed = runCatching {
                refreshAccount(config, dev, uuid, combineToken)
            }.getOrNull()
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
                diag = "m233_direct_refresh_ok"
            }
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

    // ── Stage 1: 233 MPG Combine API (AES-128-ECB "AO") ─────────────────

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
    ): M233Account {
        val data = combinePost(
            config = config,
            dev = dev,
            path = PATH_ACCOUNT_CHECK,
            bodyObj = JSONObject(),
            extraHeaders = mapOf(
                "uuid" to uuid,
                "Authorization" to combineToken,
            ),
        )
        return parseAccount(data, fallbackCombineToken = combineToken)
    }
}
