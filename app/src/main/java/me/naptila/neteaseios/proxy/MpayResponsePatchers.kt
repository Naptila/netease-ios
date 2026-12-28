package me.naptila.neteaseios.proxy

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelType
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

internal object MpayResponsePatchers {
    private const val DEFAULT_IOS_MPAY_CV = "i5.19.2"
    private val UA_CV_REGEX = Regex("NeteaseMobileGame/([aAiIcC]?\\d+(?:\\.\\d+)*)")

    fun buildArmedCreateLoginJson(channel: ChannelType): String {
        val uuid = "bridge_${channel.id}_${UUID.randomUUID().toString().replace("-", "").take(14)}"
        return JSONObject().apply {
            put("uuid", uuid)
            put("qrcode_icon_url", "")
            put("query_interval", 1)
            put("scanner_guide_text", "正在自动注入 ${channel.displayName}，无需扫码...")
        }.toString()
    }

    fun buildArmedQueryJson(
        channel: ChannelType,
        effectiveLoginChannel: String,
        requestedUuid: String?,
    ): Pair<String, Int> {
        val uuid = requestedUuid.orEmpty().ifBlank { "bridge_${channel.id}" }
        val srcClientType = if (channel.isOfficialIosChannel) 2 else 1
        val qrcode = JSONObject().apply {
            put("status", 2)
            put("uuid", uuid)
            put("valid", 1)
        }
        val loginInfo = JSONObject().apply {
            put("login_channel", effectiveLoginChannel)
            put("src_client_type", srcClientType)
            put("code", "bridge_${effectiveLoginChannel}_$uuid")
        }
        val json = JSONObject().apply {
            put("qrcode", qrcode)
            put("login_info", loginInfo)
        }.toString()
        return json to srcClientType
    }

    fun buildOfficialIosExchangeUserJson(session: ChannelSession, persistAccount: Boolean): String {
        val loginType = if (session.channel == ChannelType.IOS_QQ) 10 else 22
        val pcExt = JSONObject().apply {
            put("src_client_type", 2)
            put("is_remember", false)
            if (persistAccount) {
                put("is_from_ticket_login", true)
            }
        }
        val user = JSONObject().apply {
            put("id", session.uid)
            put("token", session.session)
            put("login_channel", "netease")
            put("login_type", loginType)
            put("client_username", session.nick)
            put("display_username", session.nick)
            put("nickname", session.nick)
            put("need_mask", false)
            put("realname_status", session.extraSauth["realname_status"]?.toIntOrNull() ?: 1)
            put("realname_verify_status", session.extraSauth["realname_verify_status"]?.toIntOrNull() ?: 2)
            put("need_aas", false)
            put("mobile_bind_status", session.extraSauth["mobile_bind_status"]?.toIntOrNull() ?: 0)
            put("related_login_status", session.extraSauth["related_login_status"]?.toIntOrNull() ?: 0)
            put("force_realname", 0)
            put("pc_ext_info", pcExt)
        }
        return JSONObject().put("user", user).toString()
    }

    fun buildChannelExchangeUserJson(session: ChannelSession): String {
        val extraSauth = JSONObject()
        for ((k, v) in session.extraSauth) {
            extraSauth.put(k, v)
        }
        val extraSauthB64 = Base64.encodeToString(
            extraSauth.toString().toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP,
        )
        val extraUnisdkData = JSONObject().apply {
            put("SAUTH_JSON", extraSauthB64)
        }
        val pcExt = JSONObject().apply {
            put("src_client_type", 1)
            put("src_app_channel", session.appChannel)
            put("src_pay_channel", session.appChannel)
            put("src_sdk_version", session.sdkVersion)
            put("src_udid", session.udid)
            put("src_device_id", session.udid)
            put("extra_unisdk_data", extraUnisdkData.toString())
        }
        val tokenB64 = Base64.encodeToString(
            session.session.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP,
        )
        val user = JSONObject().apply {
            put("id", session.uid)
            put("token", tokenB64)
            put("login_channel", session.loginChannel)
            put("login_type", 17)
            put("client_username", session.nick)
            put("display_username", session.nick)
            put("nickname", session.nick)
            put("need_mask", false)
            put("realname_status", 2)
            put("realname_verify_status", 2)
            put("need_aas", false)
            put("mobile_bind_status", 0)
            put("force_realname", 0)
            put("pc_ext_info", pcExt)
        }
        return JSONObject().put("user", user).toString()
    }

    fun patchConfig(
        origBytes: ByteArray,
        legacyMuMuIosFallback: Boolean,
    ): ByteArray = runCatching {
        val root = JSONObject(String(origBytes, StandardCharsets.UTF_8))
        val cfg = root.optJSONObject("game")?.optJSONObject("config")
        if (cfg != null) {
            cfg.put("expire_time", 0)
            cfg.put("qrcode_login_allow_third_party_channel", true)
            val modules = cfg.optJSONObject("modules") ?: JSONObject().also { cfg.put("modules", it) }
            fun patchQrObj(qr: JSONObject) {
                qr.put("enabled", true)
                qr.put("allow_mobile", 1)
                qr.put("allow_third_party_channel", true)
                qr.put("allow_scan_mobile_qrcode", true)
                qr.put("only_allow_ios_scan", false)
                if (!qr.has("reason")) {
                    qr.put("reason", "")
                }
            }
            val flatQr = modules.optJSONObject("login.qrcode")
            val nestedQr = modules.optJSONObject("login")?.optJSONObject("qrcode")
            if (flatQr != null) patchQrObj(flatQr)
            if (nestedQr != null) patchQrObj(nestedQr)
            if (flatQr == null && nestedQr == null) {
                val created = JSONObject()
                patchQrObj(created)
                modules.put("login.qrcode", created)
            }
            // Legacy MPay (< 5.10, e.g. 5.6.0 in yysbwp) discards pc_ext_info.src_client_type when
            // login_channel == "netease" and needs MuMu force_use_platform via ad_platform_list.
            // Do NOT inject ad_platform_list on modern MPay (>= 5.10), otherwise MPay treats the phone
            // as an emulator (K.a() == true) and disables carrier one-click login (QuickLogin).
            if (legacyMuMuIosFallback) {
                val adPlatformList = cfg.optJSONObject("ad_platform_list")
                    ?: JSONObject().also { cfg.put("ad_platform_list", it) }
                val buildId = Build.ID.orEmpty().trim()
                if (buildId.isNotEmpty()) {
                    adPlatformList.put(buildId, "MuMu")
                }
                val propBuildId = readSystemProperty("ro.build.id")
                if (propBuildId.isNotEmpty()) {
                    adPlatformList.put(propBuildId, "MuMu")
                }
                adPlatformList.put("unknown", "MuMu")

                val loginModule = modules.optJSONObject("login")
                    ?: JSONObject().also { modules.put("login", it) }
                loginModule.put("force_use_platform", 2)
            }
        }
        ProxyLog.add(
            if (legacyMuMuIosFallback) "<< 常驻扫码已启用 (/config, 含旧版 iOS 平台兼容)"
            else "<< 常驻扫码已启用 (/config)",
        )
        root.toString().toByteArray(StandardCharsets.UTF_8)
    }.getOrElse { err ->
        ProxyLog.add("patchConfig 失败，原样透传: ${err.message}")
        origBytes
    }

    fun patchLoginMethods(
        origBytes: ByteArray,
        channelBridgeActive: Boolean,
        enableAppleWebLogin: Boolean,
    ): ByteArray = runCatching {
        val root = JSONObject(String(origBytes, StandardCharsets.UTF_8))
        root.put("expire_time", 0)

        val entrance = root.optJSONArray("entrance") ?: JSONArray().also { root.put("entrance", it) }
        var hasAppleMethod = false
        for (g in 0 until entrance.length()) {
            val grp = entrance.optJSONArray(g) ?: continue
            for (i in 0 until grp.length()) {
                if (grp.optJSONObject(i)?.optInt("type", -1) == 22) {
                    hasAppleMethod = true
                    break
                }
            }
            if (hasAppleMethod) break
        }

        val firstGroup = if (entrance.length() > 0) entrance.optJSONArray(0) else null
        var existingQr: JSONObject? = null
        val others = ArrayList<Any>()
        if (firstGroup != null) {
            for (i in 0 until firstGroup.length()) {
                val item = firstGroup.optJSONObject(i)
                if (item != null && item.optInt("type", -1) == 17) {
                    existingQr = item
                } else {
                    others.add(firstGroup.get(i))
                }
            }
        }

        val qrMethod = (existingQr ?: JSONObject()).apply {
            if (!has("login_url")) put("login_url", "")
            put("name", if (channelBridgeActive) "渠道服秒登(扫码)" else "扫码登录")
            if (!has("icon_url")) put("icon_url", "")
            if (!has("text_color")) put("text_color", "")
            put("hot", channelBridgeActive)
            put("type", 17)
            if (!has("icon_url_large")) put("icon_url_large", "")
        }

        val rebuilt = JSONArray()
        if (channelBridgeActive) {
            rebuilt.put(qrMethod)
        }
        for (o in others) {
            rebuilt.put(o)
        }
        if (!channelBridgeActive) {
            rebuilt.put(qrMethod)
        }
        if (enableAppleWebLogin && !hasAppleMethod) {
            rebuilt.put(
                JSONObject().apply {
                    put("login_url", "")
                    put("name", "通过Apple登录")
                    put("icon_url", "")
                    put("text_color", "")
                    put("hot", false)
                    put("type", 22)
                    put("icon_url_large", "")
                },
            )
        }
        entrance.put(0, rebuilt)

        val config = root.optJSONObject("config") ?: JSONObject().also { root.put("config", it) }
        if (!config.has("17")) {
            config.put(
                "17",
                JSONObject().apply {
                    put("persistent", false)
                    put("permission_confirm", false)
                    put("binding", false)
                },
            )
        }
        if (enableAppleWebLogin && !config.has("22")) {
            config.put(
                "22",
                JSONObject().apply {
                    put("bind_guest", false)
                    put("binding", false)
                    put("select_platforms", JSONArray())
                    put("user_icon_url", "")
                    put("mobile_related_login", false)
                    put("welcome_icon_url", "")
                },
            )
        }
        ProxyLog.add(
            when {
                channelBridgeActive -> "<< 常驻扫码已置顶 (/login_methods: 渠道服秒登)"
                enableAppleWebLogin -> "<< 常驻扫码+Apple登录已注入 (/login_methods)"
                else -> "<< 常驻扫码已注入 (/login_methods: 扫码登录)"
            },
        )
        root.toString().toByteArray(StandardCharsets.UTF_8)
    }.getOrElse { err ->
        ProxyLog.add("patchLoginMethods 失败，原样透传: ${err.message}")
        origBytes
    }

    fun patchUserResponseIfPresent(
        origBytes: ByteArray,
        path: String,
        srcClientType: Int,
        tag: String,
        persistAccount: Boolean,
    ): ByteArray = runCatching {
        val text = String(origBytes, StandardCharsets.UTF_8).trim()
        if (!text.startsWith("{")) {
            return origBytes
        }
        val root = JSONObject(text)
        val user = root.optJSONObject("user")
        if (user == null) {
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                val keys = root.keys().asSequence().toList().joinToString(",")
                ProxyLog.add("[DBG] $path 无 user 对象 (keys=[$keys])")
            }
            return origBytes
        }
        val hasId = user.optString("id").isNotBlank()
        val loginCh = user.optString("login_channel")
        val loginType = user.optInt("login_type", -1)
        val existingPcExt = user.optJSONObject("pc_ext_info")
        val existingPcExtSummary = if (existingPcExt != null) {
            "src=${existingPcExt.opt("src_client_type")},rem=${existingPcExt.opt("is_remember")}," +
                "tkt=${existingPcExt.opt("is_from_ticket_login")}," +
                "keys=[${existingPcExt.keys().asSequence().joinToString(",")}]"
        } else {
            "null"
        }
        // Note: GET /mpay/games/.../devices/.../users/<uid> omits user.id in the JSON body
        // because the uid is already in the URL path, while still carrying login_channel / login_type.
        if (!hasId && loginCh.isBlank() && loginType < 0) {
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                ProxyLog.add("[DBG] $path 跳过: 非登录 user 对象 (pc_ext=$existingPcExtSummary)")
            }
            return origBytes
        }
        // Only rewrite official NetEase logins; for real 3rd-party channel QR scans, backfill
        // Android MPay fields omitted by upstream exchange_token (e.g. login_type, realname_status,
        // nickname, src_device_id) without overwriting any existing channel credentials.
        if (loginCh.isNotBlank() && loginCh != "netease" && loginCh != "external_netease") {
            if (path.endsWith("/api/users/login/qrcode/exchange_token") &&
                backfillThirdPartyQrUser(user, existingPcExt, loginType)
            ) {
                ProxyLog.add("<< [扫码兼容] 已补齐第三方扫码字段: ch=$loginCh")
                return root.toString().toByteArray(StandardCharsets.UTF_8)
            }
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                ProxyLog.add("[DBG] $path 跳过: 非官服 login_channel=$loginCh (type=$loginType, pc_ext=$existingPcExtSummary)")
            }
            return origBytes
        }
        val pcExt = existingPcExt ?: JSONObject().also {
            user.put("pc_ext_info", it)
        }
        pcExt.put("src_client_type", srcClientType)
        if (persistAccount) {
            pcExt.put("is_from_ticket_login", true)
        } else {
            pcExt.remove("is_from_ticket_login")
        }
        pcExt.put("is_remember", false)
        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
            val userKeys = user.keys().asSequence().toList().joinToString(",")
            ProxyLog.add("[DBG] $path 注入前: ch=$loginCh, type=$loginType, pc_ext=$existingPcExtSummary, userKeys=[$userKeys]")
        }
        val persistTag = if (persistAccount) "留号" else "不留号"
        ProxyLog.add("<< [$tag] 已注入 $path -> src_client_type=$srcClientType ($persistTag)")
        root.toString().toByteArray(StandardCharsets.UTF_8)
    }.getOrElse { err ->
        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
            ProxyLog.add("[DBG] $path 解析异常: ${err.message}")
        }
        origBytes
    }

    private fun backfillThirdPartyQrUser(
        user: JSONObject,
        pcExt: JSONObject?,
        loginType: Int,
    ): Boolean {
        var patched = false
        if (loginType <= 0) {
            user.put("login_type", 17)
            patched = true
        }
        val fallbackName = user.optString("nickname")
            .ifBlank { user.optString("display_username") }
            .ifBlank { user.optString("client_username") }
            .ifBlank { user.optString("id") }
        if (user.optString("client_username").isBlank() && fallbackName.isNotBlank()) {
            user.put("client_username", fallbackName)
            patched = true
        }
        if (user.optString("display_username").isBlank() && fallbackName.isNotBlank()) {
            user.put("display_username", fallbackName)
            patched = true
        }
        if (user.optString("nickname").isBlank() && fallbackName.isNotBlank()) {
            user.put("nickname", fallbackName)
            patched = true
        }
        if (!user.has("need_mask")) {
            user.put("need_mask", false)
            patched = true
        }
        if (!user.has("realname_status")) {
            user.put("realname_status", 2)
            patched = true
        }
        if (!user.has("realname_verify_status")) {
            user.put("realname_verify_status", 2)
            patched = true
        }
        if (!user.has("need_aas")) {
            user.put("need_aas", false)
            patched = true
        }
        if (!user.has("mobile_bind_status")) {
            user.put("mobile_bind_status", 0)
            patched = true
        }
        if (!user.has("force_realname")) {
            user.put("force_realname", 0)
            patched = true
        }
        if (pcExt != null) {
            val srcUdid = pcExt.optString("src_udid")
            if (pcExt.optString("src_device_id").isBlank() && srcUdid.isNotBlank()) {
                pcExt.put("src_device_id", srcUdid)
                patched = true
            }
        }
        return patched
    }

    fun extractCvFromUserAgent(userAgent: String?): String? {
        if (userAgent.isNullOrBlank()) return null
        return UA_CV_REGEX.find(userAgent)?.groupValues?.getOrNull(1)
    }

    fun isLegacyMpayVersion(rawCv: String?): Boolean {
        val clean = rawCv?.trim().orEmpty().dropWhile { !it.isDigit() }
        if (clean.isEmpty()) return false
        val parts = clean.split('.')
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return false
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return major < 5 || (major == 5 && minor < 10)
    }

    fun toIosClientVersion(rawCv: String?): String {
        val trimmed = rawCv?.trim().orEmpty()
        return when {
            trimmed.isEmpty() -> DEFAULT_IOS_MPAY_CV
            trimmed.startsWith("i", ignoreCase = true) -> "i" + trimmed.substring(1)
            trimmed.startsWith("a", ignoreCase = true) -> "i" + trimmed.substring(1)
            else -> DEFAULT_IOS_MPAY_CV
        }
    }

    fun buildQrPlaceholderPng(): ByteArray {
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.parseColor("#1D4ED8") }
        canvas.drawRect(16f, 16f, 112f, 112f, paint)
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
        bmp.recycle()
        return bos.toByteArray()
    }

    private fun readSystemProperty(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val get = cls.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")
}
