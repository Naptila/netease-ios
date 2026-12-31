package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.QrPollResult
import me.naptila.neteaseios.channel.QrStartResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal object OppoChannelProvider {
    const val LOGIN_URL = "https://muc.heytap.com/account-external-sdk/login"
    const val WEBVIEW_UA =
        "Mozilla/5.0 (Linux; Android 12.0.0; MI=8 Build/V417IR; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/101.0.4951.61 " +
            "Safari/537.36 DayNight/0 ColorOSVersion/ language/zh languageTag/zh-CN " +
            "locale/zh_CN timeZone/Asia/Shanghai model/MI appPackageName/com.heytap.htms " +
            "appVersion/2012701 foldMode/ largeScreen/false displayWidth/1600 displayHeight/864 " +
            "realScreenWidth/1600 realScreenHeight/900 navHeight/72 isThird/1 X-BusinessSystem/other " +
            "hardwareType/Mobile isMagicWindow/0 isTalkBackState/0 JSBridge/2 ClientType/UserCenter " +
            "usercenter/2.1.27_efe796d_250819_outgoing_dom_f91d222_250808 WebFitMethod/1 switchHost/1 " +
            "localstorageEncrypt/1 deepThemeColor/rgba(0,189,19,1.0) themeColor/rgba(0,189,19,1.0) " +
            "isPanel/0 regionCode/CN Business/account"

    private const val PKG_ACCOUNT_SDK = "com.oplus.account.open.sdk"
    private const val PKG_HOST = "com.heytap.htms"
    private const val APP_VERSION = 2012701
    private const val APP_VERSION_STR = "2012701"
    private const val BIZK = "3cd48b0c781835478b0a1783a9eff0c9"
    private const val BIZK_SECRET = "6CyfIPKEDKF0RIR3fdtFsQ=="
    private const val BIZ_APP_KEY = "cd73441423364d90a6ac6fe2bc727542"
    private const val APP_ID = "31288517"
    private const val PKG_NAME_SIGN = "00e7ec6745698936072925f64fc2a3e8"
    private const val OPEN_ACCOUNT_BASE = "https://uc-client-cn.heytapmobi.com"
    private const val AUTH_VERIFY_BASE = "https://client-uc.heytapmobi.com"
    private const val GAMESDK_BASE = "https://isdk.heytapmobi.com"

    private const val ID_V1_BASE_URL = "https://id-cn.heytap.com"
    private const val ID_V1_SIGN_KEY = "4iAEb620alQ8s8c8ss8o0K8sS"
    private const val ID_V1_SIGN_SECRET = "80620774fE983aab1E8C564e3f213b62"
    private const val ID_V1_AC_APP_KEY = "CuGsbe6HdAe6vDBHFew2Di"
    private const val ID_V1_RSA_PUB_SPKI =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDpgSW5VkZ6/xvh+wMXezrOokNd" +
            "iupuvuMj4RVJy44byWDupl4H37z907A26RVdFzMeyLUQB4rsDIaXdxCODlljWW+/" +
            "K96uF5MsDtOFUBw7VlOclIjcYTv/YDQEul8JoXoOuy1Yf3b5sbTpTuVTcl97tAuL" +
            "J8PoGe2K7N3B1eUQqQIDAQAB"
    private const val ID_V1_SCENE_WEB = "7ZnczV5V9PmYBpMCKTiL"
    private const val ID_V1_SCENE_ANDROID_SDK = "99m1eE15MAUPz7pEtMUw"
    private const val ID_V1_CAPTCHA_APP_ID = "4060aaa7cc8011b8664cb83cf655c3c0"
    private const val ID_V1_CAPTCHA_DOMAIN = "https://captcha-sec.heytapmobi.com"
    private const val ID_V1_VERIFY_ORIGIN = "https://id.heytap.com"

    private data class PendingOppoQr(
        val deviceId: String,
        val traceId: String,
        val aesKey: String,
        val aesIv: String,
        val encKey: String,
        val encIv: String,
        val qid: String,
        var confirmed: Boolean = false,
        var processToken: String = "",
        var sceneId: String = "",
        var usedSdkHeaders: Boolean = false,
    )

    private val pendingQr = ConcurrentHashMap<String, PendingOppoQr>()

    private const val SIGN2_OAK = "a78b923440df20ce"
    private const val SIGN2_SALT = "a31cfccd172003e00f5ac59c95387a3b"
    private const val RSA_BLOB_STORENEW =
        "STORENEW" +
            "MIICeAIBADANBgkqhkiG9w0BAQEFAASCAmIwggJeAgEAAoGBANYFY/UJGSzhIhpx6YM5KJ9yRHc7YeURxzb9tDvJvMfENHlnP3DtVkOIjERbpsSd76fjtZnMWY60TpGLGyrNkvuV40L15JQhHAo9yURpPQoI0eg3SLFmTEI/MUiPRCwfwYf2deqKKlsmMSysYYHX9JiGzQuWiYZaawxprSuiqDGvAgMBAAECgYEAtQ0QV00gGABISljNMy5aeDBBTSBWG2OjxJhxLRbndZM81OsMFysgC7dq+bUS6ke1YrDWgsoFhRxxTtx/2gDYciGp/c/h0Td5pGw7T9W6zo2xWI5oh1WyTnn0Xj17O9CmOk4fFDpJ6bapL+fyDy7gkEUChJ9+p66WSAlsfUhJ2TECQQD5sFWMGE2IiEuz4fIPaDrNSTHeFQQr/ZpZ7VzB2tcG7GyZRx5YORbZmX1jR7l3H4F98MgqCGs88w6FKnCpxDK3AkEA225CphAcfyiH0ShlZxEXBgIYt3V8nQuc/g2KJtiV6eeFkxmOMHbVTPGkARvt5VoPYEjwPTg43oqTDJVtlWagyQJBAOvEeJLno9aHNExvznyD4/pR4hec6qqLNgMyIYMfHCl6d3UodVvC1HO1/nMPl+4GvuRnxuoBtxj/PTe7AlUbYPMCQQDOkf4sVv58tqslO+I6JNyHy3F5RCELtuMUR6rG5x46FLqqwGQbO8ORq+m5IZHTV/Uhr4h6GXNwDQRh1EpVW0gBAkAp/v3tPI1riz6UuG0I6uf5er26yl5evPyPrjrD299L4Qy/1EIunayC7JYcSGlR01+EDYYgwUkec+QgrRC/NstV"

    private val rsqCounter = AtomicInteger((System.currentTimeMillis() / 1000L % 100000L).toInt())

    internal data class OppoDeviceState(
        val guidUuid: String,
        val vaid: String,
        val udid: String,
        val deviceId: String,
    ) {
        val guid: String get() = "$PKG_HOST$guidUuid"
    }

    internal fun ensureDevice(context: Context, gameKey: String, deviceIdOverride: String = ""): OppoDeviceState {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "oppo")
        val guidUuid = prev.optString("guidUuid").ifBlank { UUID.randomUUID().toString().replace("-", "") }
        val vaid = prev.optString("vaid").takeIf { it.matches(Regex("^\\d{8}[0-9a-f]{32}$")) }
            ?: (SimpleDateFormat("yyMMddHH", Locale.US).format(Date()) + guidUuid.take(32))
        val udid = prev.optString("udid").ifBlank { ChannelCrypto.randomHex(32) }
        val devId = deviceIdOverride.ifBlank { prev.optString("deviceId") }

        if (prev.optString("guidUuid").isBlank() || prev.optString("vaid").isBlank() || devId != prev.optString("deviceId")) {
            val saved = JSONObject().apply {
                put("guidUuid", guidUuid)
                put("vaid", vaid)
                put("udid", udid)
                put("deviceId", devId)
            }
            ChannelStore.saveDeviceJson(context, gameKey, "oppo", saved)
        }
        return OppoDeviceState(guidUuid = guidUuid, vaid = vaid, udid = udid, deviceId = devId)
    }

    private fun jsonToBase64(obj: JSONObject): String =
        Base64.encodeToString(obj.toString().toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)

    fun buildVipHeaders(dev: OppoDeviceState): MutableMap<String, String> {
        val rawXDevice = JSONObject().put("wd", 1600).put("ht", 900).put("devicetype", "Mobile")
        val rawXApp = JSONObject().apply {
            put("ucVersion", 0)
            put("ucPackage", "")
            put("acVersion", 200202)
            put("acPackage", PKG_ACCOUNT_SDK)
            put("payVersion", 0)
            put("appPackage", PKG_HOST)
            put("deviceId", dev.deviceId)
            put("appVersion", APP_VERSION)
            put("instantVersion", "")
            put("hostPackage", PKG_HOST)
            put("hostVersion", APP_VERSION)
            put("fromHT", "true")
            put("overseaClient", "false")
            put("foldMode", "")
        }
        val rawXContext = JSONObject().apply {
            put("country", "CN")
            put("maskRegion", "CN")
            put("timeZone", "Asia/Shanghai")
            put("locale", "zh_CN")
        }
        val rawXSdk = JSONObject().apply {
            put("sdkName", "UCBasic")
            put("sdkBuildTime", "2024-01-16 14:58:22")
            put("sdkVersionName", "2.0.8")
            put("headerRevisedVersion", 1)
        }
        val rawXSys = JSONObject().apply {
            put("romVersion", "0")
            put("osVersion", "12.0.0")
            put("androidVersion", "31")
            put("osVersionCode", "31")
            put("osBuildTime", 1752315442000L)
            put("uid", "0")
            put("utype", "P")
            put("betaEnv", false)
            put("rpname", "dipper")
            put("rotaver", "0")
            put("guid", dev.guid)
        }
        val rawXSystem = JSONObject().apply {
            put("uid", "0")
            put("usn", "")
            put("utype", "P")
            put("rpname", "dipper")
            put("rotaver", "0")
        }
        val rawXDeviceInfo = JSONObject().apply {
            put("model", "MI")
            put("ht", 900)
            put("wd", 1600)
            put("brand", "Xiaomi")
            put("hardwareType", "Mobile")
            put("nfc", false)
            put("lsd", false)
        }
        val emptySec = JSONObject().apply {
            put("imei", "")
            put("imei1", "")
            put("mac", "")
            put("serialNum", "")
            put("serial", "")
            put("wifissid", "")
            put("hasPermission", false)
            put("deviceName", "")
            put("marketName", "")
        }.toString()

        return linkedMapOf(
            "Ext-App" to "/$APP_VERSION_STR/$PKG_HOST",
            "Ext-Instant-Version" to "",
            "Ext-Mobile" to "//${dev.deviceId}/1/CN",
            "Ext-System" to "MI/12.0.0/2/Xiaomi//CHINA+MOBILE/200202/",
            "X-APP" to ChannelHttp.quoteStrict(rawXApp.toString()),
            "X-BIZ-PACKAGE" to PKG_HOST,
            "X-BIZ-VERSION" to "2.1.27_efe796d_250819_outgoing_dom",
            "X-BusinessSystem" to "other",
            "X-Client-Country" to "CN",
            "X-Client-Device" to dev.deviceId,
            "X-Client-GUID" to dev.guid,
            "X-Client-HTOSVersion" to "0",
            "X-Client-Locale" to "zh_CN",
            "X-Client-Timezone" to "Asia/Shanghai",
            "X-Client-package" to PKG_ACCOUNT_SDK,
            "X-Context" to ChannelHttp.quoteStrict(rawXContext.toString()),
            "X-Device" to jsonToBase64(rawXDevice),
            "X-Device-Info" to ChannelHttp.quoteStrict(rawXDeviceInfo.toString()),
            "X-From-HT" to "true",
            "X-Op-Upgrade" to "true",
            "X-SDK" to ChannelHttp.quoteStrict(rawXSdk.toString()),
            "X-SDK-TYPE" to "open",
            "X-SDK-VERSION" to "2.2.2",
            "X-Safety" to emptySec,
            "X-Security" to emptySec,
            "X-Sys" to ChannelHttp.quoteStrict(rawXSys.toString()),
            "X-Sys-TalkBackState" to "false",
            "X-System" to jsonToBase64(rawXSystem),
            "accept-language" to "zh-CN",
        )
    }

    fun buildMockMethodResult(method: String, dev: OppoDeviceState): JSONObject {
        fun ok(data: JSONObject) = JSONObject().put("code", 0).put("msg", "success!").put("data", data)
        return when (method) {
            "accountExternalSdk.getSDKConfig" -> ok(
                JSONObject().apply {
                    put("bizk", BIZK)
                    put("brand", "other")
                    put("business", PKG_HOST)
                    put("country", "CN")
                    put(
                        "envInfo",
                        JSONObject().apply {
                            put("appId", APP_ID)
                            put("deviceId", dev.deviceId)
                            put("envParam", "")
                            put("pkgName", PKG_ACCOUNT_SDK)
                            put("pkgNameSign", PKG_NAME_SIGN)
                        }.toString(),
                    )
                },
            )
            "vip.getClientContext" -> ok(
                JSONObject().apply {
                    put("ColorOsVersion", "0")
                    put("GUID", dev.guid)
                    put("appVersion", 0)
                    put("buzRegion", "")
                    put("deviceId", dev.guid)
                    put("deviceRegion", "CN")
                    put("fromPackageName", PKG_HOST)
                    put("isHTExp", false)
                    put("language", "zh")
                    put("languageTag", "zh-CN")
                    put("locale", "zh_CN")
                    put("model", "MI")
                    put("openId", dev.guid)
                    put("packagename", PKG_HOST)
                    put("payApkVersionCode", 0)
                    put("romBuildDisplay", "V417IR release-keys")
                    put("timeZone", "Asia/Shanghai")
                },
            )
            "account.getCurrentDomain" -> ok(JSONObject().put("domain", OPEN_ACCOUNT_BASE))
            "vip.reportWebLog", "vip.setClientTitle" -> ok(JSONObject())
            "accountExternalSdk.getSupportThirdLoginTypes" -> ok(JSONObject().put("loginTypes", "[]"))
            "accountExternalSdk.isOpLogin" -> JSONObject().put("code", 5999).put("msg", "handleJsApi failed! exception").put("data", JSONObject())
            "account.getClientHeader", "vip.setTitle" -> JSONObject().put("code", 1).put("msg", "unsupported operation!").put("data", JSONObject())
            "vip.getToken" -> ok(
                JSONObject().apply {
                    put("accountName", "")
                    put("classifyByAge", "")
                    put("country", "")
                    put("ssoid", "")
                    put("ssoid_s", "")
                    put("token", "")
                    put("token_s", "")
                },
            )
            "vip.getHeaderJson" -> {
                val h = JSONObject()
                for ((k, v) in buildVipHeaders(dev)) h.put(k, v)
                ok(h)
            }
            else -> JSONObject().put("code", -1).put("msg", "unknown method").put("data", JSONObject())
        }
    }

    private fun buildEnvParamMinimal(): String {
        val nowMs = System.currentTimeMillis()
        val upMs = SystemClock.elapsedRealtime()
        val payload = JSONObject().apply {
            put(
                "SysInfo",
                JSONObject().apply {
                    put("osVersion", "V10.0.11.0")
                    put("romVersion", "V417IR release-keys")
                    put("apiVersion", 31)
                    put("secVersion", "2018-10-01")
                    put("bootloaderVersion", "unknown")
                    put("usbStatus", false)
                    put("curTime", nowMs)
                    put("upTime", upMs)
                    put("activeTime", upMs)
                },
            )
            put(
                "DevInfo",
                JSONObject().apply {
                    put("buildID", "1.0.0.0")
                    put("model", "MI")
                    put("product", "dipper")
                    put("brand", "Xiaomi")
                    put("hwName", "Xiaomi")
                    put("platform", "phone")
                },
            )
            put(
                "NetInfo",
                JSONObject().apply {
                    put("networkType", "")
                    put("cellIP", "")
                    put("isVpn", false)
                    put("vpnIP", "")
                },
            )
            put(
                "EnvInfo",
                JSONObject().apply {
                    put("isRoot", false)
                    put("isVirtual", false)
                    put("vmApp", "")
                    put("hookFrame", false)
                    put("hookMethods", false)
                    put("isFileExist", false)
                    put("OSisDebuggable", false)
                    put("roSecure", 1)
                },
            )
            put(
                "HardInfo",
                JSONObject().apply {
                    put("screenSize", "1600,900")
                    put("screenDpi", 240)
                    put("cpuID", "fp asimd aes pmull sha1 sha2 crc32 atomics,ARMv8 processor rev 1 (aarch64),8,placeholder,null")
                    put("cpuType", "arm64-v8a,armeabi-v7a,armeabi")
                    put("btName", "NOP")
                    put("btMac", JSONObject.NULL)
                },
            )
            put(
                "OtherInfo",
                JSONObject().apply {
                    put("batteryStatus", "charging")
                    put("batteryPresent", true)
                    put("batteryHealth", 2)
                    put("sdkVersion", "1.1.0")
                },
            )
        }
        return ChannelHttp.quoteStrict(payload.toString())
    }

    private fun buildEnvInfoPkg(deviceId: String): String =
        JSONObject().apply {
            put("appId", APP_ID)
            put("deviceId", deviceId)
            put("envParam", buildEnvParamMinimal())
            put("pkgName", PKG_ACCOUNT_SDK)
            put("pkgNameSign", PKG_NAME_SIGN)
        }.toString()

    private fun javaValueToString(value: Any?): String = when (value) {
        null -> "null"
        is Boolean -> if (value) "true" else "false"
        is Map<*, *> -> {
            val sorted = value.entries.sortedBy { it.key.toString() }
            "{" + sorted.joinToString(", ") { (k, v) -> "${javaValueToString(k)}=${javaValueToString(v)}" } + "}"
        }
        is List<*> -> "[" + value.joinToString(", ") { javaValueToString(it) } + "]"
        else -> value.toString()
    }

    private fun signOpenAccountRequest(fields: Map<String, Any?>): String {
        val parts = ArrayList<String>()
        for ((name, value) in fields) {
            if (name == "sign" || value == null) continue
            if (value is String && value.isBlank()) continue
            if (value is Collection<*> && value.isEmpty()) continue
            if (value is Map<*, *> && value.isEmpty()) continue
            parts.add("$name=${javaValueToString(value)}&")
        }
        parts.sortBy { it.lowercase(Locale.US) }
        val src = parts.joinToString("")
        val withKey = if (src.isEmpty() || src.endsWith("&")) "${src}key=$BIZK_SECRET" else "$src&key=$BIZK_SECRET"
        return ChannelCrypto.md5Hex(withKey)
    }

    private fun postPlainOpenAccount(
        baseUrl: String,
        path: String,
        dev: OppoDeviceState,
        payloadFields: Map<String, Any?>,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject {
        val headers = buildVipHeaders(dev)
        headers["is_open_account"] = "true"
        headers["Accept"] = "application/json"
        headers["X-Protocol-Ver"] = "3.0"
        headers["X-Protocol-Version"] = "3.0"
        headers["Content-Type"] = "application/json; charset=UTF-8"
        for (drop in listOf("X-Key", "X-I-V", "X-Security", "X-Safety", "X-Protocol", "X-Session-Ticket")) {
            headers.remove(drop)
        }
        headers.putAll(extraHeaders)

        val bodyObj = JSONObject()
        for ((k, v) in payloadFields) {
            when (v) {
                null -> bodyObj.put(k, JSONObject.NULL)
                is Map<*, *> -> {
                    val m = JSONObject()
                    for ((mk, mv) in v) {
                        if (mk != null) m.put(mk.toString(), mv ?: JSONObject.NULL)
                    }
                    bodyObj.put(k, m)
                }
                else -> bodyObj.put(k, v)
            }
        }
        val url = "${baseUrl.trimEnd('/')}/${path.trimStart('/')}"
        val raw = ChannelHttp.requestRaw(
            urlStr = url,
            method = "POST",
            headers = headers,
            body = bodyObj.toString().toByteArray(StandardCharsets.UTF_8),
        )
        val text = String(raw.bodyBytes, StandardCharsets.UTF_8)
        return runCatching { JSONObject(text) }.getOrDefault(JSONObject())
    }

    fun buildVerifyUrlFromCallExecutor(dev: OppoDeviceState, param: JSONObject): String {
        val fields = LinkedHashMap<String, Any?>().apply {
            put("mspBizK", param.optString("bizk"))
            put("mspBizSec", param.optString("bizs"))
            put("appId", param.optString("appId").ifBlank { "3574817" })
            put("ssoId", "")
            put("businessId", param.optString("businessId"))
            put("deviceId", "")
            put("userToken", "")
            put("processToken", param.optString("processToken"))
            put("captchaCode", "")
            put("envParam", buildEnvParamMinimal())
            put("isBiometricClear", true)
            put("isLockScreenClear", false)
            put("validateSdkVersion", "2.2.1")
            put("duid", dev.guid)
            put("source", "app")
            put("bizk", BIZK)
            put("timestamp", System.currentTimeMillis())
        }
        fields["sign"] = signOpenAccountRequest(fields)
        val resp = postPlainOpenAccount(
            baseUrl = AUTH_VERIFY_BASE,
            path = "api/v2/business/authentication/auth",
            dev = dev,
            payloadFields = fields,
            extraHeaders = mapOf(
                "X-Sys-TalkBackState" to "false",
                "X-BusinessSystem" to "other",
                "X-Client-package" to PKG_HOST,
                "Ext-Mobile" to "///1/CN",
                "X-Client-DUID" to dev.guid,
            ),
        )
        val data = resp.optJSONObject("data") ?: resp.optJSONObject("result")
        val verifyUrl = data?.optString("verificationUrl").orEmpty()
        if (verifyUrl.isBlank()) {
            throw IllegalStateException("OPPO 获取安全校验页地址失败")
        }
        return verifyUrl
    }

    private fun authorizeOpenAccount(dev: OppoDeviceState, idToken: String): JSONObject {
        val fields = LinkedHashMap<String, Any?>().apply {
            put("bizk", BIZK)
            put("timestamp", System.currentTimeMillis())
            put("envInfo", buildEnvInfoPkg(dev.deviceId))
            put("accountIdToken", idToken)
            put("bizAppKey", BIZ_APP_KEY)
        }
        fields["sign"] = signOpenAccountRequest(fields)
        return postPlainOpenAccount(OPEN_ACCOUNT_BASE, "api/authorize", dev, fields)
    }

    private fun refreshOpenAccount(dev: OppoDeviceState, loginResp: JSONObject): JSONObject {
        val accountToken = loginResp.optJSONObject("accountToken") ?: JSONObject()
        val secMap = loginResp.optJSONObject("secondaryTokenMap")
        val pkgSignMap = secMap?.optString(PKG_HOST)?.takeIf { it.isNotBlank() }?.let { mapOf(PKG_HOST to it) }
        val fields = LinkedHashMap<String, Any?>().apply {
            put("bizk", BIZK)
            put("timestamp", System.currentTimeMillis())
            put("refreshToken", accountToken.optString("refreshToken"))
            put("ssoid", loginResp.optString("ssoid"))
            put("primaryToken", loginResp.optString("primaryToken"))
            put("packageSignMap", pkgSignMap)
            put("refreshTicket", loginResp.optString("refreshTicket"))
            put("envInfo", buildEnvInfoPkg(dev.deviceId))
            put("accessToken", accountToken.optString("accessToken"))
        }
        fields["sign"] = signOpenAccountRequest(fields)
        return postPlainOpenAccount(OPEN_ACCOUNT_BASE, "api/token/refresh", dev, fields)
    }

    private fun pickSecondaryToken(cred: JSONObject): String {
        val lr = cred.optJSONObject("loginResp")
        val sec1 = lr?.optJSONObject("secondaryTokenMap")
        val sec2 = cred.optJSONObject("secondaryTokenMap")
        sec1?.optString(PKG_HOST)?.takeIf { it.isNotBlank() }?.let { return it }
        sec2?.optString(PKG_HOST)?.takeIf { it.isNotBlank() }?.let { return it }
        for (m in listOfNotNull(sec1, sec2)) {
            if (m.length() == 1) {
                val k = m.keys().next()
                val v = m.optString(k)
                if (v.isNotBlank()) return v
            }
        }
        return ""
    }

    // ── GameSDK (isdk.heytapmobi.com + Sign2 + Proto3) ──────────────────

    private fun buildGameSdkHeaders(fullUrl: String, dev: OppoDeviceState, sdkVersion: Int): Map<String, String> {
        val ua = ChannelHttp.quoteStrict("Xiaomi/M2102K1AC/32/12/unknown/$sdkVersion/2401/$sdkVersion")
        val ocs = ChannelHttp.quoteStrict("Xiaomi/M2102K1AC/32/12/unknown/$sdkVersion/unknown/$sdkVersion")
        val tMs = System.currentTimeMillis()
        val deviceIdHdr = "///${dev.vaid}"
        val uri = URI(fullUrl)
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery.orEmpty()
        val prefix = "$SIGN2_OAK$SIGN2_SALT$ocs$tMs$deviceIdHdr$path$query"
        val sign = ChannelCrypto.md5Hex("$prefix${prefix.length}$RSA_BLOB_STORENEW")

        return linkedMapOf(
            "Accept" to "application/x-protostuff; charset=UTF-8",
            "User-Agent" to ua,
            "t" to tMs.toString(),
            "id" to deviceIdHdr,
            "udid" to dev.udid,
            "oaid" to "",
            "vaid" to dev.vaid,
            "MkMixId" to "",
            "ocs" to ocs,
            "ch" to "2401",
            "oak" to SIGN2_OAK,
            "locale" to "-;cn",
            "rom" to "unknown",
            "pid" to "1001",
            "country" to "CN",
            "sdkversion" to sdkVersion.toString(),
            "sdkType" to "0",
            "net" to "wifi",
            "sign" to sign,
            "appversion" to "2.0.15",
            "appid" to "OPPO#1001#CN",
            "ouidStatus" to "false",
            "clientTime" to tMs.toString(),
            "ct" to tMs.toString(),
            "h" to "900",
            "w" to "1600",
            "rsq" to rsqCounter.incrementAndGet().toString(),
            "extOriginalUrl" to fullUrl,
        )
    }

    private data class GameSdkLoginResp(
        val code: String,
        val msg: String,
        val ticket: String,
        val userName: String,
        val age: Int,
    )

    private data class OppoRoleAccount(
        val accountId: String,
        val accountName: String,
        val roleName: String,
        val loginTime: Long,
    )

    private data class LatestRoleResp(
        val code: String,
        val msg: String,
        val accounts: List<OppoRoleAccount>,
    )

    private fun callGameSdkLogin(
        pkgName: String,
        secondaryToken: String,
        dev: OppoDeviceState,
        sdkVersion: Int,
    ): GameSdkLoginResp {
        val query = ChannelHttp.encodeForm(
            linkedMapOf("adId" to "", "pkgName" to pkgName, "token" to secondaryToken),
        )
        val fullUrl = "$GAMESDK_BASE/gamesdk/v2/user/login?$query"
        val raw = ChannelHttp.requestRaw(fullUrl, "GET", buildGameSdkHeaders(fullUrl, dev, sdkVersion))
        if (raw.statusCode != 200) {
            throw IllegalStateException("OPPO GameSDK user/login HTTP ${raw.statusCode}")
        }
        return decodeGameAccountsDto(raw.bodyBytes)
    }

    private fun callGameSdkLatestRole(
        pkgName: String,
        secondaryToken: String,
        dev: OppoDeviceState,
        sdkVersion: Int,
    ): LatestRoleResp {
        val query = ChannelHttp.encodeForm(
            linkedMapOf("pkgName" to pkgName, "token" to secondaryToken),
        )
        val fullUrl = "$GAMESDK_BASE/gamesdk/v2/user/account-latest-role?$query"
        val raw = ChannelHttp.requestRaw(fullUrl, "GET", buildGameSdkHeaders(fullUrl, dev, sdkVersion))
        if (raw.statusCode != 200) {
            throw IllegalStateException("OPPO GameSDK latest-role HTTP ${raw.statusCode}")
        }
        return decodeLatestGameAccountsDto(raw.bodyBytes)
    }

    // ── QR Login (Identity V1 Envelope) ─────────────────────────────────

    private fun createQrSessionCtx(deviceId: String = "", qid: String = ""): PendingOppoQr {
        val aesKey = ChannelCrypto.randomHex(16)
        val aesIv = ChannelCrypto.randomHex(16)
        val encKey = Base64.encodeToString(
            ChannelCrypto.rsaOaepSha1Encrypt(aesKey.toByteArray(StandardCharsets.UTF_8), ID_V1_RSA_PUB_SPKI),
            Base64.NO_WRAP,
        )
        val encIv = Base64.encodeToString(
            ChannelCrypto.rsaOaepSha1Encrypt(aesIv.toByteArray(StandardCharsets.UTF_8), ID_V1_RSA_PUB_SPKI),
            Base64.NO_WRAP,
        )
        return PendingOppoQr(
            deviceId = deviceId.ifBlank { ChannelCrypto.randomHex(32) },
            traceId = "LG_${ChannelCrypto.randomHex(32)}",
            aesKey = aesKey,
            aesIv = aesIv,
            encKey = encKey,
            encIv = encIv,
            qid = qid,
        )
    }

    private fun identityV1Post(
        ctx: PendingOppoQr,
        path: String,
        bodyObj: JSONObject,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject {
        val plain = bodyObj.toString()
        val reqTime = System.currentTimeMillis().toString()
        val rb = ChannelCrypto.md5Hex(plain)
        val sigStr = "requestBody=$rb&requestTime=$reqTime&signAlgorithm=HMAC1_SK$ID_V1_SIGN_KEY"
        val sign = ChannelCrypto.hmacSha1Base64(ID_V1_SIGN_SECRET, sigStr)
        val keyBytes = ctx.aesKey.toByteArray(StandardCharsets.UTF_8)
        val ivBytes = ctx.aesIv.toByteArray(StandardCharsets.UTF_8)
        val encData = Base64.encodeToString(
            ChannelCrypto.aes128CtrCrypt(plain.toByteArray(StandardCharsets.UTF_8), keyBytes, ivBytes),
            Base64.NO_WRAP,
        )
        val payload = JSONObject.quote("${ctx.encKey}.${ctx.encIv}.$encData")
        val headers = linkedMapOf(
            "Content-Type" to "application/json;charset=UTF-8",
            "Accept" to "application/json",
            "X-Envelope-Version" to "V1",
            "X-Sign-Key" to ID_V1_SIGN_KEY,
            "X-Sign" to sign,
            "X-RequestTime" to reqTime,
            "X-App-AcAppKey" to ID_V1_AC_APP_KEY,
            "X-App-DeviceId" to ctx.deviceId,
            "X-App-FromHT" to "true",
            "X-App-OverseaClient" to "false",
            "X-App-TraceId" to ctx.traceId,
            "X-Biz-AppKey" to BIZ_APP_KEY,
            "X-Device-Brand" to "OPPO",
            "X-Device-ClientType" to "WEB",
            "X-Web-Client-Type" to "pc",
            "X-Timezone" to "GMT+8",
            "Accept-Language" to "zh-CN",
        )
        headers.putAll(extraHeaders)
        val resp = ChannelHttp.request("$ID_V1_BASE_URL$path", "POST", headers, payload)
        val raw = resp.body.trim()
        if (raw.isEmpty()) {
            throw IllegalStateException("OPPO 扫码接口空响应 HTTP ${resp.statusCode}")
        }
        if (raw.startsWith("{")) {
            return JSONObject(raw)
        }
        val decBytes = ChannelCrypto.aes128CtrCrypt(Base64.decode(raw, Base64.DEFAULT), keyBytes, ivBytes)
        return JSONObject(String(decBytes, StandardCharsets.UTF_8))
    }

    private fun extractV1Err(res: JSONObject?, fallback: String): String {
        val msg = res?.optJSONObject("error")?.optString("message").orEmpty().ifBlank { fallback }
        val code = if (res != null && res.has("code")) res.optInt("code", -1).toString() else ""
        return if (code.isNotBlank()) "$msg (code=$code)" else msg
    }

    fun startQr(context: Context, gameKey: String, config: ChannelConfig): QrStartResult {
        require(config.get("package_name").isNotBlank()) { "当前游戏缺少 OPPO 包名配置" }
        val dev = ensureDevice(context, gameKey)
        val ctx = createQrSessionCtx(deviceId = dev.guidUuid)
        val res = identityV1Post(
            ctx = ctx,
            path = "/identity/v1/authn/scan-code/generate-qrcode",
            bodyObj = JSONObject().put("appId", "usercenter-web"),
        )
        val data = res.optJSONObject("data")
        val qid = data?.optString("qid").orEmpty().trim()
        val qrcodeUrl = data?.optString("qrcodeUrl").orEmpty().trim()
        if (res.optInt("code", -1) != 200 || qid.isBlank() || qrcodeUrl.isBlank()) {
            throw IllegalStateException("OPPO 二维码获取失败：${extractV1Err(res, "未知错误")}")
        }
        val qrImgB64 = if (qrcodeUrl.startsWith("http://", ignoreCase = true) ||
            qrcodeUrl.startsWith("https://", ignoreCase = true)
        ) {
            val imgResp = ChannelHttp.requestRaw(qrcodeUrl, "GET")
            if (imgResp.statusCode !in 200..299 || imgResp.bodyBytes.isEmpty()) {
                throw IllegalStateException("OPPO 二维码图片下载失败 (HTTP ${imgResp.statusCode})")
            }
            Base64.encodeToString(imgResp.bodyBytes, Base64.NO_WRAP)
        } else {
            qrcodeUrl
        }
        pendingQr[gameKey] = ctx.copy(qid = qid)
        return QrStartResult(
            qrImageBase64 = qrImgB64,
            webUrl = LOGIN_URL,
            tip = "请使用手机，进入“设置-账号”扫码登录，或点下方「网页登录」",
        )
    }

    fun pollQr(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        captchaCode: String = "",
        verifyTicket: String = "",
        verifyProcessToken: String = "",
    ): QrPollResult {
        val p = pendingQr[gameKey]
            ?: return QrPollResult.Expired("二维码会话已过期，请刷新二维码")

        val sdkHeaders = mapOf(
            "X-Biz-AppId" to APP_ID,
            "X-App-HostPackage" to PKG_HOST,
            "X-Biz-Package" to PKG_HOST,
            "X-Biz-Version" to "2.1.27_efe796d_250819_outgoing_dom",
            "X-Sdk-Type" to "open",
            "X-Sdk-Version" to "2.2.2",
            "X-Protocol-Version" to "3.0",
            "X-App" to JSONObject().apply {
                put("appPackage", PKG_HOST)
                put("hostPackage", PKG_HOST)
                put("appVersion", APP_VERSION)
                put("ucPackage", PKG_ACCOUNT_SDK)
                put("fromHT", "true")
            }.toString(),
        )

        val vt = verifyTicket.trim()
        val processToken: String
        var ticket: String

        if (vt.isNotEmpty()) {
            val pt = verifyProcessToken.trim().ifBlank { p.processToken }.trim()
            if (pt.isBlank()) {
                pendingQr.remove(gameKey)
                return QrPollResult.Expired("二次验证会话已过期，请重新扫码")
            }
            processToken = pt
            ticket = vt
            val judgeHeaders = if (p.usedSdkHeaders) sdkHeaders else emptyMap()
            val judgeRes = identityV1Post(
                ctx = p,
                path = "/completion/v1/redirect-judge",
                bodyObj = JSONObject().apply {
                    put("reRegister", false)
                    put("processToken", processToken)
                    put("ticket", ticket)
                },
                extraHeaders = judgeHeaders,
            )
            if (judgeRes.optInt("code", -1) != 200) {
                pendingQr.remove(gameKey)
                return QrPollResult.Error("OPPO 扫码确认失败 [completion]：${extractV1Err(judgeRes, "流程校验失败")}")
            }
            val judgeData = judgeRes.optJSONObject("data")
            if (judgeData != null) {
                val updatedTicket = judgeData.optString("ticket")
                if (updatedTicket.isNotBlank()) ticket = updatedTicket
                if (judgeData.optString("completionUrl").isNotBlank() &&
                    !judgeData.optBoolean("loginInterceptGuide", false)
                ) {
                    pendingQr.remove(gameKey)
                    return QrPollResult.Error("OPPO 账号需补全信息，请点击下方「网页登录」完成")
                }
            }
        } else {
            val cap = captchaCode.trim()
            if (!p.confirmed || cap.isEmpty()) {
                val stRes = identityV1Post(
                    ctx = p,
                    path = "/identity/v1/authn/scan-code/check-qrcode",
                    bodyObj = JSONObject().put("qid", p.qid),
                )
                val stData = stRes.optJSONObject("data")
                if (stRes.optInt("code", -1) != 200 || stData == null) {
                    return QrPollResult.Error("OPPO 扫码状态查询失败：${extractV1Err(stRes, "未知错误")}")
                }
                val st = stData.optString("qrCodeStatus")
                when (st) {
                    "INITIAL" -> return QrPollResult.Pending("等待扫码确认…")
                    "SCANNED" -> return QrPollResult.Scanned("已扫码，请在手机端确认登录…")
                    "EXPIRED", "INVALID", "CANCELED_LOGIN", "CANCELED_AUTHORIZE" -> {
                        pendingQr.remove(gameKey)
                        val msg = if (st.startsWith("CANCELED")) "已取消扫码登录" else "二维码已过期，请重新生成"
                        return QrPollResult.Expired(msg)
                    }
                    "CONFIRMED" -> {
                        p.confirmed = true
                    }
                    else -> return QrPollResult.Pending("等待确认 ($st)…")
                }
            }

            fun buildCheckBody(sceneId: String): JSONObject = JSONObject().apply {
                put("accountId", p.qid)
                put("sceneId", sceneId)
                put("fromRegisterPage", false)
                put("deviceToken", "{}")
                if (cap.isNotEmpty()) {
                    put("captchaCode", cap)
                    put("captchaAppId", ID_V1_CAPTCHA_APP_ID)
                }
            }

            fun needCaptchaResult(): QrPollResult.NeedCaptcha {
                p.confirmed = true
                return QrPollResult.NeedCaptcha(
                    captchaDomain = ID_V1_CAPTCHA_DOMAIN,
                    captchaAppId = ID_V1_CAPTCHA_APP_ID,
                    message = if (cap.isNotEmpty()) "滑块校验未通过，请重试" else "OPPO 触发安全校验，请完成下方滑块验证",
                    tip = "验证通过后将自动登录，无需重新扫码",
                )
            }

            var usedSdkHeaders = false
            var usedSceneId = ID_V1_SCENE_WEB
            val checkRes = identityV1Post(
                ctx = p,
                path = "/identity/v1/authn/check",
                bodyObj = buildCheckBody(ID_V1_SCENE_WEB),
                extraHeaders = mapOf("X-Validation-Method" to "scan"),
            )
            var pt = if (checkRes.optInt("code", -1) == 200) {
                checkRes.optJSONObject("data")?.optString("processToken").orEmpty()
            } else {
                ""
            }
            if (pt.isBlank()) {
                if (checkRes.optInt("code", -1) == 101001) {
                    return needCaptchaResult()
                }
                val retryHeaders = LinkedHashMap<String, String>(sdkHeaders.size + 1).apply {
                    put("X-Validation-Method", "scan")
                    putAll(sdkHeaders)
                }
                val retryRes = identityV1Post(
                    ctx = p,
                    path = "/identity/v1/authn/check",
                    bodyObj = buildCheckBody(ID_V1_SCENE_ANDROID_SDK),
                    extraHeaders = retryHeaders,
                )
                val retryToken = if (retryRes.optInt("code", -1) == 200) {
                    retryRes.optJSONObject("data")?.optString("processToken").orEmpty()
                } else {
                    ""
                }
                when {
                    retryToken.isNotBlank() -> {
                        pt = retryToken
                        usedSdkHeaders = true
                        usedSceneId = ID_V1_SCENE_ANDROID_SDK
                    }
                    retryRes.optInt("code", -1) == 101001 -> {
                        return needCaptchaResult()
                    }
                    else -> {
                        pendingQr.remove(gameKey)
                        return QrPollResult.Error("OPPO 扫码校验失败 [check]：${extractV1Err(checkRes, "无 processToken")}")
                    }
                }
            }
            processToken = pt

            val valHeaders = if (usedSdkHeaders) {
                LinkedHashMap<String, String>(sdkHeaders.size + 1).apply {
                    put("X-Validation-Method", "scan")
                    putAll(sdkHeaders)
                }
            } else {
                mapOf("X-Validation-Method" to "scan")
            }
            val valRes = identityV1Post(
                ctx = p,
                path = "/identity/v1/authn/validate",
                bodyObj = JSONObject()
                    .put("validateParam", JSONObject())
                    .put("processToken", processToken),
                extraHeaders = valHeaders,
            )
            val valData = if (valRes.optInt("code", -1) == 200) valRes.optJSONObject("data") else null
            ticket = valData?.optString("ticket").orEmpty()
            if (ticket.isBlank()) {
                if (valData != null && valData.optString("verificationUrl").isNotBlank()) {
                    p.confirmed = true
                    p.processToken = processToken
                    p.sceneId = usedSceneId
                    p.usedSdkHeaders = usedSdkHeaders
                    val verifyUrl = "$ID_V1_VERIFY_ORIGIN/identify-engine-web" +
                        "?sceneId=${ChannelHttp.quoteStrict(usedSceneId)}" +
                        "&bizAppKey=${ChannelHttp.quoteStrict(BIZ_APP_KEY)}" +
                        "&region=CN" +
                        "&processToken=${ChannelHttp.quoteStrict(processToken)}"
                    return QrPollResult.NeedVerify(
                        verifyUrl = verifyUrl,
                        verifyOrigin = ID_V1_VERIFY_ORIGIN,
                        message = "OPPO 触发二次安全校验，请在弹出的验证页中完成验证",
                        tip = "验证通过后将自动登录，无需重新扫码",
                    )
                }
                pendingQr.remove(gameKey)
                if (valData != null) {
                    val acctStatus = valData.optString("accountStatus")
                    if (acctStatus.isNotBlank() && acctStatus != "NORMAL") {
                        return QrPollResult.Error("OPPO 账号状态异常 ($acctStatus)，请改用「网页登录」查看")
                    }
                    if (valData.has("registered") && !valData.optBoolean("registered", true)) {
                        return QrPollResult.Error("该 OPPO 账号未完成注册，请先在网页端登录")
                    }
                    val keys = valData.keys().asSequence().toList().joinToString(",")
                    return QrPollResult.Error("OPPO 扫码确认失败 [validate]：无 ticket (keys=$keys)")
                }
                return QrPollResult.Error("OPPO 扫码确认失败 [validate]：${extractV1Err(valRes, "无 ticket")}")
            }
        }

        val loginRes = identityV1Post(
            ctx = p,
            path = "/identity/v1/authn/login",
            bodyObj = JSONObject().apply {
                put("packages", JSONArray().put(PKG_HOST))
                put("processToken", processToken)
                put("ticket", ticket)
            },
            extraHeaders = sdkHeaders,
        )
        val lr = if (loginRes.optInt("code", -1) == 200) loginRes.optJSONObject("data") else null
        if (lr == null) {
            pendingQr.remove(gameKey)
            return QrPollResult.Error("OPPO 扫码换票失败 [login]：${extractV1Err(loginRes, "无数据")}")
        }
        val hasIdToken = !lr.optJSONObject("accountToken")?.optString("idToken").isNullOrBlank()
        val secMap = lr.optJSONObject("secondaryTokenMap")
        var hasSecMap = false
        if (secMap != null) {
            val keys = secMap.keys()
            while (keys.hasNext()) {
                if (secMap.optString(keys.next()).isNotBlank()) {
                    hasSecMap = true
                    break
                }
            }
        }
        if (lr.optString("ssoid").isBlank() || (!hasIdToken && !hasSecMap)) {
            pendingQr.remove(gameKey)
            val keys = lr.keys().asSequence().toList().joinToString(",")
            return QrPollResult.Error("OPPO 扫码返回字段异常: keys=$keys")
        }

        val nick = completeWebLogin(context, gameKey, config, lr)
        pendingQr.remove(gameKey)
        return QrPollResult.Success(nick)
    }

    fun cancelQr(gameKey: String) {
        pendingQr.remove(gameKey)
    }

    // ── Public Lifecycle: Web Login -> Authorize -> Fetch Accounts ──────

    private fun isValidGameLogin(res: GameSdkLoginResp?): Boolean =
        res != null && (res.code.isEmpty() || res.code == "200") && res.ticket.isNotBlank()

    private data class EnsureGameLoginOutcome(
        val loginRes: GameSdkLoginResp?,
        val secondaryToken: String,
        val dev: OppoDeviceState,
        val diag: String,
        val lastErr: Throwable?,
    )

    private fun ensureGameLogin(
        context: Context,
        gameKey: String,
        pkgName: String,
        cred: JSONObject,
        dev: OppoDeviceState,
        sdkVer: Int,
        allowRefresh: Boolean,
    ): EnsureGameLoginOutcome {
        var curDev = dev
        var secondaryToken = pickSecondaryToken(cred)
        var loginRes: GameSdkLoginResp? = null
        var lastErr: Throwable? = null
        var diag = "cached"

        if (secondaryToken.isNotBlank()) {
            try {
                loginRes = callGameSdkLogin(pkgName, secondaryToken, curDev, sdkVer)
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        if (!isValidGameLogin(loginRes) && allowRefresh) {
            val loginResp = cred.optJSONObject("loginResp")
            val refreshResp = if (loginResp != null) {
                try {
                    refreshOpenAccount(curDev, loginResp)
                } catch (e: Throwable) {
                    lastErr = e
                    null
                }
            } else {
                null
            }
            if (refreshResp != null && refreshResp.optBoolean("success", false)) {
                val data = refreshResp.optJSONObject("data")
                if (data != null && loginResp != null) {
                    val secMap = data.optJSONObject("secondaryTokenMap")
                    if (secMap != null && secMap.length() > 0) {
                        cred.put("secondaryTokenMap", secMap)
                        val dst = loginResp.optJSONObject("secondaryTokenMap") ?: JSONObject().also {
                            loginResp.put("secondaryTokenMap", it)
                        }
                        val keys = secMap.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            dst.put(k, secMap.optString(k))
                        }
                    }
                    val newDevId = data.optString("deviceId")
                    if (newDevId.isNotBlank()) {
                        loginResp.put("deviceId", newDevId)
                        curDev = ensureDevice(context, gameKey, newDevId)
                    }
                    secondaryToken = pickSecondaryToken(cred)
                    if (secondaryToken.isNotBlank()) {
                        try {
                            loginRes = callGameSdkLogin(pkgName, secondaryToken, curDev, sdkVer)
                            lastErr = null
                            diag = "rt_ok"
                        } catch (e: Throwable) {
                            lastErr = e
                        }
                    }
                }
            }
        }
        return EnsureGameLoginOutcome(
            loginRes = loginRes,
            secondaryToken = secondaryToken,
            dev = curDev,
            diag = diag,
            lastErr = lastErr,
        )
    }

    fun completeWebLogin(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        loginResp: JSONObject,
    ): String {
        val idToken = loginResp.optJSONObject("accountToken")?.optString("idToken").orEmpty()
        val ssoid = loginResp.optString("ssoid")
        if (ssoid.isBlank()) {
            throw IllegalStateException("OPPO 登录响应缺少 ssoid")
        }
        var dev = ensureDevice(context, gameKey, loginResp.optString("deviceId"))
        if (idToken.isNotBlank()) {
            val authResp = authorizeOpenAccount(dev, idToken)
            if (!authResp.optBoolean("success", false)) {
                throw IllegalStateException("OPPO OpenAccount 授权失败")
            }
            val authData = authResp.optJSONObject("data")
            val serverDevId = authData?.optString("deviceId").orEmpty()
            if (serverDevId.isNotBlank()) {
                loginResp.put("deviceId", serverDevId)
                dev = ensureDevice(context, gameKey, serverDevId)
            }
        }

        val cred = JSONObject().apply {
            put("loginResp", loginResp)
            put("authorized", idToken.isNotBlank())
            put("updatedAt", System.currentTimeMillis())
        }

        val sdkVer = config.sdkVersion.toIntOrNull() ?: 6070105
        val pkgName = config.get("package_name")
        var secondaryToken = pickSecondaryToken(cred)
        if (idToken.isBlank() && secondaryToken.isBlank()) {
            throw IllegalStateException("OPPO 登录响应缺少 accountToken 与 secondaryTokenMap")
        }
        var displayNick = loginResp.optString("userName")
            .ifBlank { loginResp.optString("accountName") }
            .ifBlank { ssoid }

        if (secondaryToken.isNotBlank() && pkgName.isNotBlank()) {
            val outcome = ensureGameLogin(
                context = context,
                gameKey = gameKey,
                pkgName = pkgName,
                cred = cred,
                dev = dev,
                sdkVer = sdkVer,
                allowRefresh = idToken.isBlank(),
            )
            dev = outcome.dev
            secondaryToken = outcome.secondaryToken
            val loginRes = outcome.loginRes
            if (idToken.isBlank() && !isValidGameLogin(loginRes)) {
                val detail = when {
                    loginRes != null -> "code=${loginRes.code}" + if (loginRes.msg.isNotBlank()) " ${loginRes.msg}" else ""
                    outcome.lastErr != null -> outcome.lastErr.message ?: outcome.lastErr.javaClass.simpleName
                    else -> "无返回"
                }
                throw IllegalStateException("OPPO 游戏换票失败: $detail")
            }
            if (loginRes != null) {
                if (loginRes.userName.isNotBlank()) displayNick = loginRes.userName
                runCatching {
                    val roleRes = callGameSdkLatestRole(pkgName, secondaryToken, dev, sdkVer)
                    if (roleRes.accounts.isNotEmpty()) {
                        val formatted = formatRoleAccounts(roleRes.accounts)
                        cred.put("accounts", formatted.first)
                        val sorted = roleRes.accounts.sortedByDescending { it.loginTime }
                        val best = sorted.first()
                        cred.put("chosenAccountId", best.accountId)
                        val chosenLabel = formatted.second[best.accountId].orEmpty()
                        if (chosenLabel.isNotBlank()) displayNick = chosenLabel
                    }
                }
            }
        }

        cred.put("nick", displayNick)
        ChannelStore.saveCredJson(context, gameKey, ChannelType.OPPO, cred)
        return displayNick
    }

    fun selectSubAccount(context: Context, gameKey: String, accountId: String): Boolean {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.OPPO) ?: return false
        val arr = cred.optJSONArray("accounts") ?: return false
        var matchedLabel: String? = null
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("accountId") == accountId) {
                matchedLabel = item.optString("label")
                break
            }
        }
        if (matchedLabel == null) return false
        cred.put("chosenAccountId", accountId)
        cred.put("nick", matchedLabel)
        cred.put("updatedAt", System.currentTimeMillis())
        ChannelStore.saveCredJson(context, gameKey, ChannelType.OPPO, cred)
        return true
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.OPPO) ?: return null
        val loginResp = cred.optJSONObject("loginResp") ?: return null
        val pkgName = config.get("package_name")
        if (pkgName.isBlank()) return null

        val sdkVer = config.sdkVersion.toIntOrNull() ?: 6070105
        val initDev = ensureDevice(context, gameKey, loginResp.optString("deviceId"))
        val outcome = ensureGameLogin(
            context = context,
            gameKey = gameKey,
            pkgName = pkgName,
            cred = cred,
            dev = initDev,
            sdkVer = sdkVer,
            allowRefresh = true,
        )
        val dev = outcome.dev
        val secondaryToken = outcome.secondaryToken
        val loginRes = outcome.loginRes
        val diag = outcome.diag
        if (!isValidGameLogin(loginRes) || loginRes == null) {
            return null
        }

        val roleRes = callGameSdkLatestRole(pkgName, secondaryToken, dev, sdkVer)
        if ((roleRes.code.isNotEmpty() && roleRes.code != "200") || roleRes.accounts.isEmpty()) {
            return null
        }

        val (accountsJson, labelMap) = formatRoleAccounts(roleRes.accounts)
        cred.put("accounts", accountsJson)

        val preferredId = cred.optString("chosenAccountId")
        val chosen = roleRes.accounts.firstOrNull { it.accountId == preferredId }
            ?: roleRes.accounts.maxByOrNull { it.loginTime }
            ?: roleRes.accounts.first()

        cred.put("chosenAccountId", chosen.accountId)
        val nick = labelMap[chosen.accountId].orEmpty().ifBlank { loginRes.userName.ifBlank { chosen.accountId } }
        cred.put("nick", nick)
        cred.put("updatedAt", System.currentTimeMillis())
        ChannelStore.saveCredJson(context, gameKey, ChannelType.OPPO, cred)

        val extraData = JSONObject().put("adv_channel", "0").put("adid", "0").toString()
        val realname = JSONObject().put("realname_type", 0).put("age", loginRes.age).toString()

        return ChannelSession(
            channel = ChannelType.OPPO,
            loginChannel = ChannelType.OPPO.loginChannel,
            appChannel = ChannelType.OPPO.loginChannel,
            sdkVersion = sdkVer.toString(),
            uid = chosen.accountId,
            session = loginRes.ticket,
            udid = dev.udid,
            nick = nick,
            extraSauth = mapOf(
                "get_access_token" to "1",
                "extra_data" to extraData,
                "realname" to realname,
            ),
            diag = diag,
        )
    }

    private fun formatRoleAccounts(accounts: List<OppoRoleAccount>): Pair<JSONArray, Map<String, String>> {
        val arr = JSONArray()
        val map = LinkedHashMap<String, String>()
        var guIndex = 0
        for (a in accounts) {
            val base = when {
                a.accountName.startsWith("GU") -> {
                    guIndex++
                    if (a.roleName.isNotBlank()) "默认账号$guIndex (${a.roleName})" else "默认账号$guIndex"
                }
                a.accountName.isNotBlank() -> a.accountName
                a.roleName.isNotBlank() -> a.roleName
                else -> a.accountId
            }
            val label = if (base in map.values) "$base (${a.accountId})" else base
            map[a.accountId] = label
            arr.put(JSONObject().put("accountId", a.accountId).put("label", label))
        }
        return arr to map
    }

    // ── Minimal Protobuf Wire Decoder (Zero External Deps) ──────────────

    private class ProtoReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {
        fun hasRemaining(): Boolean = pos < end

        fun readVarint(): Long {
            var shift = 0
            var result = 0L
            while (pos < end && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return result
        }

        fun readBytes(): ByteArray {
            val len = readVarint().toInt().coerceAtLeast(0).coerceAtMost(end - pos)
            val slice = data.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }

        fun readString(): String = String(readBytes(), StandardCharsets.UTF_8)

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = (pos + 8).coerceAtMost(end)
                2 -> {
                    val len = readVarint().toInt().coerceAtLeast(0)
                    pos = (pos + len).coerceAtMost(end)
                }
                5 -> pos = (pos + 4).coerceAtMost(end)
                else -> pos = end
            }
        }
    }

    private fun decodeGameAccountsDto(bytes: ByteArray): GameSdkLoginResp {
        var code = ""
        var msg = ""
        var ticket = ""
        var userName = ""
        var age = 0
        val reader = ProtoReader(bytes)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint().toInt()
            val field = tag ushr 3
            val wire = tag and 7
            when {
                field == 1 && wire == 2 -> code = reader.readString()
                field == 2 && wire == 2 -> msg = reader.readString()
                field == 11 && wire == 2 -> {
                    val sub = ProtoReader(reader.readBytes())
                    while (sub.hasRemaining()) {
                        val sTag = sub.readVarint().toInt()
                        val sField = sTag ushr 3
                        val sWire = sTag and 7
                        when {
                            sField == 12 && sWire == 2 -> userName = sub.readString()
                            sField == 18 && sWire == 0 -> age = sub.readVarint().toInt()
                            else -> sub.skip(sWire)
                        }
                    }
                }
                field == 15 && wire == 2 -> ticket = reader.readString()
                else -> reader.skip(wire)
            }
        }
        return GameSdkLoginResp(code = code, msg = msg, ticket = ticket, userName = userName, age = age)
    }

    private fun decodeLatestGameAccountsDto(bytes: ByteArray): LatestRoleResp {
        var code = ""
        var msg = ""
        val accounts = ArrayList<OppoRoleAccount>()
        val reader = ProtoReader(bytes)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint().toInt()
            val field = tag ushr 3
            val wire = tag and 7
            when {
                field == 1 && wire == 2 -> code = reader.readString()
                field == 2 && wire == 2 -> msg = reader.readString()
                field == 11 && wire == 2 -> {
                    val sub = ProtoReader(reader.readBytes())
                    var accountId = ""
                    var roleName = ""
                    var accountName = ""
                    var loginTime = 0L
                    while (sub.hasRemaining()) {
                        val sTag = sub.readVarint().toInt()
                        val sField = sTag ushr 3
                        val sWire = sTag and 7
                        when {
                            sField == 12 && sWire == 2 -> accountId = sub.readString()
                            sField == 16 && sWire == 2 -> roleName = sub.readString()
                            sField == 17 && sWire == 0 -> loginTime = sub.readVarint()
                            sField == 19 && sWire == 2 -> accountName = sub.readString()
                            else -> sub.skip(sWire)
                        }
                    }
                    if (accountId.isNotBlank()) {
                        accounts.add(OppoRoleAccount(accountId, accountName, roleName, loginTime))
                    }
                }
                else -> reader.skip(wire)
            }
        }
        return LatestRoleResp(code = code, msg = msg, accounts = accounts)
    }
}
