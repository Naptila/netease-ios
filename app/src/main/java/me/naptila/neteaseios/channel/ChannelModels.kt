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
    APPLE(
        id = "apple",
        loginChannel = "netease",
        displayName = "Apple ID（iOS）",
        shortName = "Apple ID",
        description = "内置网页登录 Apple ID，游戏内扫码一步直进 iOS 官服，支持多账号切换",
        authKind = ChannelAuthKind.WEBVIEW,
    ),
    IOS_QQ(
        id = "ios_qq",
        loginChannel = "netease",
        displayName = "iOS QQ",
        shortName = "iOS QQ",
        description = "支持扫码、拉起 QQ 一键授权或网页登录，直进 iOS 官服，支持多账号切换",
        authKind = ChannelAuthKind.QR_WEB,
    ),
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
        description = "扫码或网页登录华为账号，实时签发登录凭据",
        authKind = ChannelAuthKind.QR_WEB,
    ),
    HONOR(
        id = "honor_sdk",
        loginChannel = "honor_sdk",
        displayName = "荣耀渠道服",
        shortName = "荣耀",
        description = "扫码或网页登录荣耀账号并自动续期",
        authKind = ChannelAuthKind.QR_WEB,
    ),
    VIVO(
        id = "nearme_vivo",
        loginChannel = "nearme_vivo",
        displayName = "VIVO 渠道服",
        shortName = "VIVO",
        description = "扫码或网页登录 VIVO 账号，支持小号切换",
        authKind = ChannelAuthKind.QR_WEB,
    ),
    OPPO(
        id = "oppo",
        loginChannel = "oppo",
        displayName = "OPPO 渠道服",
        shortName = "OPPO",
        description = "扫码或网页登录 OPPO 欢太账号，支持角色小号切换",
        authKind = ChannelAuthKind.QR_WEB,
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
        description = "支持扫码、拉起 QQ 一键授权或网页登录应用宝渠道",
        authKind = ChannelAuthKind.QR_WEB,
    ),
    UC(
        id = "uc_platform",
        loginChannel = "uc_platform",
        displayName = "九游 / UC 渠道服",
        shortName = "九游",
        description = "手机号短信验证码登录，支持小号切换与自动续期",
        authKind = ChannelAuthKind.SMS,
    ),
    BAIDU(
        id = "baidu",
        loginChannel = "guopan",
        displayName = "百度渠道服",
        shortName = "百度",
        description = "内置网页登录百度账号并自动续期",
        authKind = ChannelAuthKind.WEBVIEW,
    ),
    EWAN(
        id = "iaround",
        loginChannel = "iaround",
        displayName = "一号玩家渠道服",
        shortName = "一号玩家",
        description = "手机号短信验证码登录，支持多账号选择与自动续期",
        authKind = ChannelAuthKind.SMS,
    ),
    M233(
        id = "m233",
        loginChannel = "guopan",
        displayName = "233 乐园渠道服",
        shortName = "233乐园",
        description = "手机号短信验证码登录，双 Token 自动续期",
        authKind = ChannelAuthKind.SMS,
    ),
    GUOPAN(
        id = "guopan",
        loginChannel = "guopan",
        displayName = "果盘渠道服",
        shortName = "果盘",
        description = "手机号短信验证码登录，支持小号切换与自动续期",
        authKind = ChannelAuthKind.SMS,
    ),
    KUAISHOU(
        id = "kuaishou_new",
        loginChannel = "kuaishou_new",
        displayName = "快手渠道服",
        shortName = "快手",
        description = "内置网页完成快手授权登录并自动续期",
        authKind = ChannelAuthKind.WEBVIEW,
    );

    val catalogKey: String
        get() = if (this == MYAPP_QQ) "myapp" else id

    val isOfficialIosChannel: Boolean
        get() = this == APPLE || this == IOS_QQ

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

    fun getBoolean(key: String, default: Boolean = false): Boolean =
        when (params[key]?.trim()?.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> default
        }

    fun hasGuopanBridgeParams(): Boolean =
        get("gp_app_id").isNotBlank() &&
            get("gp_app_key").length == 16 &&
            getInt("gp_pid") > 0

    fun effectiveLoginChannel(): String = get("login_channel").ifBlank {
        if (channel == ChannelType.M233 && !hasGuopanBridgeParams()) {
            "233leyuan"
        } else {
            channel.loginChannel
        }
    }

    fun isConfigured(): Boolean = when (channel) {
        ChannelType.M4399 -> get("game_key").isNotBlank() && get("package_name").isNotBlank()
        ChannelType.BILIBILI -> get("bili_game_id").isNotBlank() && get("app_key").isNotBlank()
        ChannelType.HUAWEI -> get("app_id").isNotBlank() && get("cp_id").isNotBlank() && get("package_name").isNotBlank()
        ChannelType.HONOR -> get("app_id").isNotBlank() && get("cp_id").isNotBlank() && get("package_name").isNotBlank()
        ChannelType.VIVO -> get("package_name").isNotBlank()
        ChannelType.OPPO -> get("package_name").isNotBlank()
        ChannelType.MYAPP -> get("wx_app_id").isNotBlank() && get("offer_id").isNotBlank()
        ChannelType.MYAPP_QQ -> get("offer_id").isNotBlank()
        ChannelType.UC -> getInt("uc_game_id") > 0
        ChannelType.BAIDU ->
            get("bd_app_id").toLongOrNull() != null &&
                get("bd_app_key").isNotBlank() &&
                get("gp_app_id").isNotBlank() &&
                get("gp_app_key").length == 16 &&
                getInt("gp_pid") > 0
        ChannelType.EWAN ->
            get("super_app_id").isNotBlank() &&
                get("super_sign_key").isNotBlank() &&
                get("package_name").isNotBlank()
        ChannelType.M233 -> {
            val hasBase = get("app_key").isNotBlank() && get("package_name").isNotBlank()
            val hasAnyGp = get("gp_app_id").isNotBlank() ||
                get("gp_app_key").isNotBlank() ||
                getInt("gp_pid") > 0
            hasBase && (!hasAnyGp || hasGuopanBridgeParams())
        }
        ChannelType.GUOPAN ->
            get("app_id").isNotBlank() &&
                get("app_key").length == 16
        ChannelType.KUAISHOU ->
            get("app_id").isNotBlank() &&
                get("package_name").isNotBlank()
        ChannelType.APPLE ->
            getBoolean("enabled", true) && get("game_id").isNotBlank()
        ChannelType.IOS_QQ ->
            getBoolean("enabled", true) &&
                get("qq_app_id").isNotBlank() &&
                get("game_id").isNotBlank()
    }

    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("sdk_version", sdkVersion)
        for ((k, v) in params) {
            obj.put(k, v)
        }
        return obj
    }

    companion object {
        private val LEGACY_KEY_MAP = mapOf(
            "sdkVersion" to "sdk_version",
            "gameKey" to "game_key",
            "gameVersion" to "game_version",
            "gameVersionCode" to "game_version_code",
            "bid" to "package_name",
            "biliGameId" to "bili_game_id",
            "appKey" to "app_key",
            "appId" to "app_id",
            "cpId" to "cp_id",
            "packageName" to "package_name",
            "gamePackage" to "package_name",
            "wxAppId" to "wx_app_id",
            "offerId" to "offer_id",
            "ucGameId" to "uc_game_id",
            "versionCode" to "version_code",
            "versionName" to "version_name",
        )

        fun normalizeKey(key: String): String = LEGACY_KEY_MAP[key] ?: key

        fun editableKeysFor(channel: ChannelType): List<Pair<String, String>> = when (channel) {
            ChannelType.M4399 -> listOf(
                "game_key" to "Game Key (如 114816)",
                "package_name" to "渠道包名 (如 com.netease.sky.m4399)",
                "sdk_version" to "SDK 版本 (默认 3.16.0)",
            )
            ChannelType.BILIBILI -> listOf(
                "bili_game_id" to "B站 Game ID (如 833)",
                "app_key" to "App Key",
                "sdk_version" to "SDK 版本 (默认 5.9.6)",
            )
            ChannelType.HUAWEI -> listOf(
                "app_id" to "华为 App ID",
                "cp_id" to "华为 CP ID",
                "package_name" to "渠道包名 (如 com.netease.sky.huawei)",
                "sdk_version" to "SDK 版本 (默认 6.1.0.301)",
            )
            ChannelType.HONOR -> listOf(
                "app_id" to "荣耀 App ID",
                "cp_id" to "荣耀 CP ID",
                "package_name" to "渠道包名 (如 com.netease.sky.honor)",
                "sdk_version" to "SDK 版本 (默认 2.0.17.301)",
            )
            ChannelType.VIVO -> listOf(
                "package_name" to "VIVO 渠道包名 (如 com.netease.sky.vivo)",
                "sdk_version" to "SDK 版本 (默认 4.7.2.0)",
            )
            ChannelType.OPPO -> listOf(
                "package_name" to "OPPO 渠道包名 (如 com.netease.sky.nearme.gamecenter)",
                "sdk_version" to "SDK 版本 (默认 6070105)",
            )
            ChannelType.MYAPP -> listOf(
                "wx_app_id" to "微信 AppID (wx...)",
                "offer_id" to "应用宝 Offer ID",
                "sdk_version" to "SDK 版本 (默认 2.2.2)",
            )
            ChannelType.MYAPP_QQ -> listOf(
                "offer_id" to "QQ AppID / Offer ID",
                "wx_app_id" to "微信 AppID (可选)",
                "sdk_version" to "SDK 版本 (默认 2.2.2)",
            )
            ChannelType.UC -> listOf(
                "uc_game_id" to "九游 Game ID (数字)",
                "version_code" to "渠道 Version Code",
                "version_name" to "渠道 Version Name",
                "sdk_version" to "SDK 版本 (默认 9.7.12.0)",
            )
            ChannelType.BAIDU -> listOf(
                "bd_app_id" to "百度 App ID (数字)",
                "bd_app_key" to "百度 App Key",
                "gp_app_id" to "联运 App ID",
                "gp_app_key" to "联运 16 位 App Key",
                "gp_pid" to "联运 PID (数字)",
                "package_name" to "渠道包名",
                "sdk_version" to "SDK 版本 (默认 4.7.1.1)",
            )
            ChannelType.EWAN -> listOf(
                "super_app_id" to "SuperSDK App ID (如 11126)",
                "super_sign_key" to "SuperSDK Sign Key",
                "super_packet_id" to "SuperSDK Packet ID (默认 10001)",
                "cw_packet_id" to "一号玩家 Packet ID (如 180030)",
                "channel_id" to "渠道 ID (默认 1000)",
                "bai" to "bai 参数 (如 1011198)",
                "bci" to "bci 参数 (如 31000)",
                "sst" to "sst 参数 (默认 1)",
                "package_name" to "渠道包名 (如 com.netease.dwrg.ewan)",
                "sdk_version" to "SDK 版本 (默认 5.1.1)",
            )
            ChannelType.M233 -> listOf(
                "app_key" to "233 乐园 App Key",
                "cp_id" to "233 乐园 CP ID (如 1240 / 168061)",
                "login_channel" to "网易渠道标识 (直连 233leyuan，联运 guopan)",
                "app_channel" to "应用渠道标识 (直连 allysdk.233leyuan)",
                "gp_app_id" to "联运 App ID (仅果盘联运游戏填写)",
                "gp_app_key" to "联运 16 位 App Key (仅果盘联运填写)",
                "gp_pid" to "联运 PID (仅果盘联运填写)",
                "package_name" to "渠道包名 (如 com.netease.sky.meta)",
                "sdk_version" to "SDK 版本 (直连 3.2.22，联运 4.7.1.1)",
            )
            ChannelType.GUOPAN -> listOf(
                "app_id" to "果盘 App ID (如 115500)",
                "app_key" to "果盘 16 位 App Key",
                "package_name" to "渠道包名 (如 com.netease.dwrg.guopan)",
                "sdk_version" to "SDK 版本 (默认 4.7.1.1)",
            )
            ChannelType.KUAISHOU -> listOf(
                "app_id" to "快手 App ID (如 ks700309745414378879)",
                "package_name" to "渠道包名 (如 com.netease.party.kuaishou)",
                "sdk_version" to "SDK 版本 (默认 1.5.0.465)",
            )
            ChannelType.APPLE -> listOf(
                "enabled" to "是否启用 (true / false)",
                "game_id" to "网易 Game ID (如 ma75 / h55)",
                "jf_game_id" to "短 Game ID (可选)",
            )
            ChannelType.IOS_QQ -> listOf(
                "qq_app_id" to "iOS QQ AppID (如 1106654694)",
                "game_id" to "网易 Game ID (如 aecfscj3iyaaaajx-g-g78)",
                "jf_game_id" to "短 Game ID (可选)",
                "enabled" to "是否启用 (true / false)",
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
            ChannelType.BAIDU -> "4.7.1.1"
            ChannelType.EWAN -> "5.1.1"
            ChannelType.M233 -> "4.7.1.1"
            ChannelType.GUOPAN -> "4.7.1.1"
            ChannelType.KUAISHOU -> "1.5.0.465"
            ChannelType.APPLE, ChannelType.IOS_QQ -> "5.19.2"
        }

        fun fromJson(channel: ChannelType, obj: JSONObject, isCustom: Boolean): ChannelConfig {
            val map = LinkedHashMap<String, String>()
            var sdkVer = ""
            val iter = obj.keys()
            while (iter.hasNext()) {
                val rawKey = iter.next()
                val key = normalizeKey(rawKey)
                val value = obj.opt(rawKey)
                if (value == null || value == JSONObject.NULL) continue
                val str = value.toString()
                if (key == "sdk_version") {
                    if (str.isNotBlank()) sdkVer = str
                } else {
                    map[key] = str
                }
            }
            if (sdkVer.isBlank()) sdkVer = defaultSdkVersion(channel)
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
) {
    companion object {
        const val REALNAME_ADULT_JSON = "{\"realname_type\":0,\"age\":22}"
        const val REALNAME_DURATION_JSON = "{\"realname_type\":0,\"duration\":0}"
    }
}

internal data class ChannelSubAccount(
    val id: String,
    val label: String,
)

internal data class SmsAccountChoice(
    val id: String,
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

internal data class SavedQrChannelAccount(
    val id: String,
    val loginChannel: String,
    val uid: String,
    val displayLabel: String,
    val srcClientType: Int = 1,
    val savedAt: Long = 0L,
    val expiresAt: Long = 0L,
    val refreshExpiresAt: Long = 0L,
    val hasRefreshToken: Boolean = false,
    val invalidated: Boolean = false,
)

internal data class QrStartResult(
    val qrText: String? = null,
    val qrImageBase64: String? = null,
    val webUrl: String? = null,
    val appAuthUrl: String? = null,
    val appAuthLabel: String? = null,
    val tip: String,
)

internal sealed interface QrPollResult {
    data class Pending(val message: String) : QrPollResult
    data class Scanned(val message: String) : QrPollResult
    data class NeedGrant(val message: String, val tip: String) : QrPollResult
    data class NeedCaptcha(
        val captchaDomain: String,
        val captchaAppId: String,
        val message: String,
        val tip: String,
    ) : QrPollResult
    data class NeedVerify(
        val verifyUrl: String,
        val verifyOrigin: String,
        val message: String,
        val tip: String,
    ) : QrPollResult
    data class Success(val nick: String) : QrPollResult
    data class Expired(val message: String) : QrPollResult
    data class Error(val message: String) : QrPollResult
}

internal data class SmsCaptchaChallenge(
    val token: String,
    val bgBase64: String,
    val pieceBase64: String,
    val bgWidth: Int,
    val bgHeight: Int,
    val pieceWidth: Int,
    val pieceHeight: Int,
)

internal sealed interface SmsSendResult {
    data class Sent(val codeLength: Int = 6) : SmsSendResult
    data class NeedCaptcha(val message: String) : SmsSendResult
    data class NeedRecheck(val authUrl: String, val message: String) : SmsSendResult
    data class Error(val message: String) : SmsSendResult
}

internal sealed interface SmsLoginResult {
    data class Success(val nick: String) : SmsLoginResult
    data class NeedSelectAccount(
        val mobile: String,
        val sessionToken: String,
        val accounts: List<SmsAccountChoice>,
    ) : SmsLoginResult
    data class NeedRecheck(val authUrl: String, val message: String) : SmsLoginResult
    data class Error(val message: String) : SmsLoginResult
}

internal sealed interface ChannelVerifyResult {
    data class Valid(val nick: String) : ChannelVerifyResult
    data class Expired(val message: String) : ChannelVerifyResult
    data class NetworkError(val message: String) : ChannelVerifyResult
}
