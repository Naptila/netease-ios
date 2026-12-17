package me.naptila.neteaseios.channel

import org.json.JSONObject

internal enum class ChannelAuthKind {
    WEBVIEW,
    QR_TEXT,
    QR_WEB,
    QR_IMAGE,
    SMS,
}

internal enum class ChannelType(
    val id: String,
    val loginChannel: String,
    val displayName: String,
    val shortName: String,
    val description: String,
    val authKind: ChannelAuthKind,
) {
    M4399(
        id = "4399com",
        loginChannel = "4399com",
        displayName = "4399 渠道服",
        shortName = "4399",
        description = "内置网页完成 4399 授权并自动续期",
        authKind = ChannelAuthKind.WEBVIEW,
    ),
    BILIBILI(
        id = "bilibili_sdk",
        loginChannel = "bilibili_sdk",
        displayName = "B 站渠道服",
        shortName = "B站",
        description = "哔哩哔哩 App 扫码登录并自动续期",
        authKind = ChannelAuthKind.QR_TEXT,
    ),
    HUAWEI(
        id = "huawei",
        loginChannel = "huawei",
        displayName = "华为渠道服",
        shortName = "华为",
        description = "华为扫码或本机网页登录，实时签发登录凭据",
        authKind = ChannelAuthKind.QR_WEB,
    ),
    HONOR(
        id = "honor_sdk",
        loginChannel = "honor_sdk",
        displayName = "荣耀渠道服",
        shortName = "荣耀",
        description = "荣耀扫码或本机网页登录并自动续期",
        authKind = ChannelAuthKind.QR_WEB,
    ),
    VIVO(
        id = "nearme_vivo",
        loginChannel = "nearme_vivo",
        displayName = "VIVO 渠道服",
        shortName = "VIVO",
        description = "内置网页登录 VIVO 账号，支持小号切换",
        authKind = ChannelAuthKind.WEBVIEW,
    ),
    OPPO(
        id = "oppo",
        loginChannel = "oppo",
        displayName = "OPPO 渠道服",
        shortName = "OPPO",
        description = "内置网页登录 OPPO 欢太账号，支持角色小号切换",
        authKind = ChannelAuthKind.WEBVIEW,
    ),
    MYAPP(
        id = "myapp",
        loginChannel = "myapp",
        displayName = "应用宝（微信）",
        shortName = "微信",
        description = "微信扫码登录应用宝渠道并自动续期",
        authKind = ChannelAuthKind.QR_IMAGE,
    ),
    MYAPP_QQ(
        id = "myapp_qq",
        loginChannel = "myapp",
        displayName = "应用宝（QQ）",
        shortName = "QQ",
        description = "内置网页完成 QQ 授权登录应用宝渠道",
        authKind = ChannelAuthKind.WEBVIEW,
    ),
    UC(
        id = "uc_platform",
        loginChannel = "uc_platform",
        displayName = "九游 / UC 渠道服",
        shortName = "九游",
        description = "手机号短信验证码登录，支持多账号选择与自动续期",
        authKind = ChannelAuthKind.SMS,
    );

    val catalogKey: String
        get() = if (this == MYAPP_QQ) "myapp" else id

    companion object {
        fun fromId(id: String?): ChannelType? = entries.firstOrNull { it.id == id }
    }
}

internal data class ChannelConfig(
    val channel: ChannelType,
    val sdkVersion: String,
    val params: Map<String, String>,
    val isCustom: Boolean = false,
) {
    fun get(key: String, default: String = ""): String = params[key].orEmpty().ifBlank { default }

    fun getInt(key: String, default: Int = 0): Int = params[key]?.toIntOrNull() ?: default

    fun isConfigured(): Boolean = when (channel) {
        ChannelType.M4399 -> get("gameKey").isNotBlank() && get("bid").isNotBlank()
        ChannelType.BILIBILI -> get("biliGameId").isNotBlank() && get("appKey").isNotBlank()
        ChannelType.HUAWEI -> get("appId").isNotBlank() && get("cpId").isNotBlank() && get("packageName").isNotBlank()
        ChannelType.HONOR -> get("appId").isNotBlank() && get("cpId").isNotBlank() && get("packageName").isNotBlank()
        ChannelType.VIVO -> get("gamePackage").isNotBlank()
        ChannelType.OPPO -> get("packageName").isNotBlank()
        ChannelType.MYAPP -> get("wxAppId").isNotBlank() && get("offerId").isNotBlank()
        ChannelType.MYAPP_QQ -> get("offerId").isNotBlank()
        ChannelType.UC -> getInt("ucGameId") > 0
    }

    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("sdkVersion", sdkVersion)
        for ((k, v) in params) {
            obj.put(k, v)
        }
        return obj
    }

    companion object {
        fun editableKeysFor(channel: ChannelType): List<Pair<String, String>> = when (channel) {
            ChannelType.M4399 -> listOf(
                "gameKey" to "Game Key (如 114816)",
                "bid" to "渠道包名 (如 com.netease.sky.m4399)",
                "sdkVersion" to "SDK 版本 (默认 3.16.0)",
            )
            ChannelType.BILIBILI -> listOf(
                "biliGameId" to "B站 Game ID (如 833)",
                "appKey" to "App Key",
                "sdkVersion" to "SDK 版本 (默认 5.9.6)",
            )
            ChannelType.HUAWEI -> listOf(
                "appId" to "华为 App ID",
                "cpId" to "华为 CP ID",
                "packageName" to "渠道包名 (如 com.netease.sky.huawei)",
                "sdkVersion" to "SDK 版本 (默认 6.1.0.301)",
            )
            ChannelType.HONOR -> listOf(
                "appId" to "荣耀 App ID",
                "cpId" to "荣耀 CP ID",
                "packageName" to "渠道包名 (如 com.netease.sky.honor)",
                "sdkVersion" to "SDK 版本 (默认 2.0.17.301)",
            )
            ChannelType.VIVO -> listOf(
                "gamePackage" to "VIVO 渠道包名 (如 com.netease.sky.vivo)",
                "sdkVersion" to "SDK 版本 (默认 4.7.2.0)",
            )
            ChannelType.OPPO -> listOf(
                "packageName" to "OPPO 渠道包名 (如 com.netease.sky.nearme.gamecenter)",
                "sdkVersion" to "SDK 版本 (默认 6070105)",
            )
            ChannelType.MYAPP -> listOf(
                "wxAppId" to "微信 AppID (wx...)",
                "offerId" to "应用宝 Offer ID",
                "sdkVersion" to "SDK 版本 (默认 2.2.2)",
            )
            ChannelType.MYAPP_QQ -> listOf(
                "offerId" to "QQ AppID / Offer ID",
                "wxAppId" to "微信 AppID (可选)",
                "sdkVersion" to "SDK 版本 (默认 2.2.2)",
            )
            ChannelType.UC -> listOf(
                "ucGameId" to "九游 Game ID (数字)",
                "versionCode" to "渠道 Version Code",
                "versionName" to "渠道 Version Name",
                "sdkVersion" to "SDK 版本 (默认 9.7.12.0)",
            )
        }

        fun defaultSdkVersion(channel: ChannelType): String = when (channel) {
            ChannelType.M4399 -> "3.16.0"
            ChannelType.BILIBILI -> "5.9.6"
            ChannelType.HUAWEI -> "6.1.0.301"
            ChannelType.HONOR -> "2.0.17.301"
            ChannelType.VIVO -> "4.7.2.0"
            ChannelType.OPPO -> "6070105"
            ChannelType.MYAPP, ChannelType.MYAPP_QQ -> "2.2.2"
            ChannelType.UC -> "9.7.12.0"
        }

        fun fromJson(channel: ChannelType, obj: JSONObject, isCustom: Boolean): ChannelConfig {
            val map = LinkedHashMap<String, String>()
            val iter = obj.keys()
            while (iter.hasNext()) {
                val key = iter.next()
                if (key == "sdkVersion") continue
                val value = obj.opt(key)
                if (value != null && value != JSONObject.NULL) {
                    map[key] = value.toString()
                }
            }
            val sdkVer = obj.optString("sdkVersion", "").ifBlank { defaultSdkVersion(channel) }
            return ChannelConfig(channel = channel, sdkVersion = sdkVer, params = map, isCustom = isCustom)
        }
    }
}

internal data class ChannelSession(
    val channel: ChannelType,
    val loginChannel: String,
    val appChannel: String,
    val sdkVersion: String,
    val uid: String,
    val session: String,
    val udid: String,
    val nick: String,
    val extraSauth: Map<String, String> = emptyMap(),
    val diag: String = "",
)

internal data class ChannelSubAccount(
    val id: String,
    val label: String,
)

internal data class UcAccountChoice(
    val accountId: String,
    val label: String,
)

internal data class ChannelSavedAccount(
    val id: String,
    val nick: String,
    val uid: String = "",
    val updatedAt: Long = 0L,
    val subAccounts: List<ChannelSubAccount> = emptyList(),
    val selectedSubId: String = "",
)

internal data class ChannelAccountSummary(
    val channel: ChannelType,
    val loggedIn: Boolean,
    val nick: String = "",
    val uid: String = "",
    val updatedAt: Long = 0L,
    val subAccounts: List<ChannelSubAccount> = emptyList(),
    val selectedSubId: String = "",
    val activeAccountId: String = "",
    val accounts: List<ChannelSavedAccount> = emptyList(),
)

internal data class QrStartResult(
    val qrText: String? = null,
    val qrImageBase64: String? = null,
    val webUrl: String? = null,
    val tip: String,
)

internal sealed interface QrPollResult {
    data class Pending(val message: String) : QrPollResult
    data class Scanned(val message: String) : QrPollResult
    data class Success(val nick: String) : QrPollResult
    data class Expired(val message: String) : QrPollResult
    data class Error(val message: String) : QrPollResult
}

internal sealed interface UcLoginResult {
    data class Success(val nick: String) : UcLoginResult
    data class NeedSelectAccount(
        val mobile: String,
        val serviceTicket: String,
        val accounts: List<UcAccountChoice>,
    ) : UcLoginResult
    data class Error(val message: String) : UcLoginResult
}
