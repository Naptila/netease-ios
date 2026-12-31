package me.naptila.neteaseios.channel

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

internal object ChannelStore {
    private const val PREFS_NAME = "netease_channel_creds"
    private const val MAX_SAVED_QR_ACCOUNTS = 10

    private val QR_CHANNEL_NAME_MAP = mapOf(
        "nearme_vivo" to "VIVO",
        "oppo" to "OPPO",
        "huawei" to "华为",
        "honor_sdk" to "荣耀",
        "harmony" to "鸿蒙",
        "xiaomi_app" to "小米",
        "bilibili_sdk" to "B站",
        "uc_platform" to "九游",
        "4399com" to "4399",
        "myapp" to "应用宝",
        "kuaishou_new" to "快手",
        "233leyuan" to "233乐园",
        "360_assistant" to "360",
        "flyme" to "魅族",
        "lenovo_open" to "联想",
        "baidu" to "百度",
        "coolpad_sdk" to "酷派",
        "gionee" to "金立",
        "nubia" to "努比亚",
        "nubia_2" to "努比亚",
        "blackshark_sdk" to "黑鲨",
        "douyin" to "抖音",
        "toutiao_sdk" to "头条",
        "sogou" to "搜狗",
        "guopan" to "果盘",
        "appchina" to "应用汇",
        "dangle" to "当乐",
        "52tt" to "TT语音",
        "taptap" to "TapTap",
        "hykb" to "好游快爆",
        "iaround" to "一号玩家",
    )

    private data class StoredAccount(
        val id: String,
        val cred: JSONObject,
    )

    private data class AccountBucket(
        var activeId: String,
        val accounts: MutableList<StoredAccount>,
    ) {
        fun activeAccount(): StoredAccount? {
            if (accounts.isEmpty()) return null
            return accounts.firstOrNull { it.id == activeId } ?: accounts.first()
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun legacyCredKey(gameKey: String, channel: ChannelType): String =
        "cred_${gameKey}_${channel.id}"

    private fun accountsKey(gameKey: String, channel: ChannelType): String =
        "accts_${gameKey}_${channel.id}"

    private fun deviceKey(gameKey: String, group: String): String =
        "dev_${gameKey}_$group"

    private fun configKey(packageName: String, channel: ChannelType): String =
        "cfg_${packageName}_${channel.id}"

    private fun qrCacheKey(gameKey: String): String =
        "qr_cache_$gameKey"

    private fun hasNonEmptyJsonStringValue(obj: JSONObject?): Boolean {
        if (obj == null) return false
        val keys = obj.keys()
        while (keys.hasNext()) {
            if (obj.optString(keys.next()).isNotBlank()) return true
        }
        return false
    }

    private fun isCredLoggedIn(channel: ChannelType, cred: JSONObject): Boolean = when (channel) {
        ChannelType.M4399 -> cred.optString("uid").isNotBlank() && cred.optString("state").isNotBlank()
        ChannelType.BILIBILI -> cred.optString("uid").isNotBlank() && cred.optString("accessKey").isNotBlank()
        ChannelType.HUAWEI -> cred.optString("serviceToken").isNotBlank()
        ChannelType.HONOR -> cred.optString("serviceToken").isNotBlank() || cred.optJSONObject("unionToken") != null
        ChannelType.VIVO -> cred.optString("subOpenId").isNotBlank() && cred.optJSONObject("cookies") != null
        ChannelType.OPPO -> {
            val lr = cred.optJSONObject("loginResp")
            lr != null && (
                lr.optJSONObject("accountToken")?.optString("idToken")?.isNotBlank() == true ||
                    hasNonEmptyJsonStringValue(lr.optJSONObject("secondaryTokenMap")) ||
                    hasNonEmptyJsonStringValue(cred.optJSONObject("secondaryTokenMap"))
                )
        }
        ChannelType.MYAPP -> cred.optString("openid").isNotBlank() && cred.optString("atk").isNotBlank()
        ChannelType.MYAPP_QQ -> cred.optString("openid").isNotBlank() && cred.optString("atk").isNotBlank()
        ChannelType.UC -> cred.optString("sid").isNotBlank() ||
            cred.optString("refreshToken").isNotBlank() ||
            cred.optString("serviceTicket").isNotBlank()
        ChannelType.BAIDU -> cred.optString("gpUin").isNotBlank() && cred.optString("gpToken").isNotBlank()
        ChannelType.EWAN -> cred.optString("openId").isNotBlank() &&
            (cred.optString("signToken").isNotBlank() || cred.optString("token").isNotBlank())
        ChannelType.M233 -> (cred.optString("gpUin").isNotBlank() && cred.optString("gpToken").isNotBlank()) ||
            (cred.optString("m233Uuid").isNotBlank() && cred.optString("m233SessionId").isNotBlank()) ||
            cred.optString("m233AccessToken").isNotBlank() ||
            cred.optString("m233RefreshToken").isNotBlank()
        ChannelType.GUOPAN -> cred.optString("uin").isNotBlank() && cred.optString("token").isNotBlank()
        ChannelType.KUAISHOU -> cred.optString("gameId").isNotBlank() && cred.optString("gameToken").isNotBlank()
        ChannelType.APPLE -> cred.optString("uid").isNotBlank() && cred.optString("token").isNotBlank()
        ChannelType.IOS_QQ -> cred.optString("uid").isNotBlank() && cred.optString("token").isNotBlank()
    }

    private fun deriveAccountId(channel: ChannelType, cred: JSONObject): String {
        val raw = when (channel) {
            ChannelType.M4399 -> cred.optString("uid")
            ChannelType.BILIBILI -> cred.optString("uid")
            ChannelType.HUAWEI -> cred.optString("userId")
            ChannelType.HONOR -> cred.optString("userId")
                .ifBlank { cred.optJSONObject("unionToken")?.optString("openId").orEmpty() }
            ChannelType.VIVO -> cred.optString("openId")
                .ifBlank { cred.optString("subOpenId") }
            ChannelType.OPPO -> cred.optJSONObject("loginResp")?.optString("ssoid").orEmpty()
                .ifBlank { cred.optString("chosenAccountId") }
            ChannelType.MYAPP -> cred.optString("openid")
            ChannelType.MYAPP_QQ -> cred.optString("openid")
            ChannelType.UC -> cred.optString("passportKey")
                .ifBlank { cred.optString("accountId") }
            ChannelType.BAIDU -> cred.optString("gpUin")
                .ifBlank { cred.optString("bdUid") }
            ChannelType.EWAN -> cred.optString("openId")
                .ifBlank { cred.optString("channelUid") }
            ChannelType.M233 -> cred.optString("gpUin")
                .ifBlank { cred.optString("m233Uuid") }
            ChannelType.GUOPAN -> cred.optString("uin")
            ChannelType.KUAISHOU -> cred.optString("gameId")
            ChannelType.APPLE -> cred.optString("uid")
            ChannelType.IOS_QQ -> cred.optString("uid")
        }
        return raw.ifBlank {
            cred.optString("_accountId").ifBlank { "legacy_${channel.id}" }
        }
    }

    private fun extractUid(channel: ChannelType, cred: JSONObject): String = when (channel) {
        ChannelType.OPPO -> cred.optString("chosenAccountId")
            .ifBlank { cred.optJSONObject("loginResp")?.optString("ssoid").orEmpty() }
        ChannelType.BAIDU -> cred.optString("gpUin")
            .ifBlank { cred.optString("bdUid") }
        ChannelType.EWAN -> cred.optString("openId")
            .ifBlank { cred.optString("channelUid") }
        ChannelType.M233 -> cred.optString("gpUin")
            .ifBlank { cred.optString("m233Uuid") }
        ChannelType.GUOPAN -> cred.optString("gameUid")
            .ifBlank { cred.optString("uin") }
        ChannelType.KUAISHOU -> cred.optString("gameId")
        else -> cred.optString("uid")
            .ifBlank { cred.optString("subOpenId") }
            .ifBlank { cred.optString("chosenAccountId") }
            .ifBlank { cred.optString("openid") }
            .ifBlank { cred.optString("userId") }
            .ifBlank { cred.optString("accountId") }
            .ifBlank { cred.optString("uuid") }
    }

    private fun toSavedAccount(channel: ChannelType, id: String, cred: JSONObject): ChannelSavedAccount {
        val uid = extractUid(channel, cred)
        val nick = cred.optString("nick").ifBlank { uid }.ifBlank { id }
        val updatedAt = cred.optLong("updatedAt", 0L)
        val subs = when (channel) {
            ChannelType.VIVO -> parseSubAccounts(cred.optJSONArray("subAccounts"), "subOpenId", "nickName")
            ChannelType.OPPO -> parseSubAccounts(cred.optJSONArray("accounts"), "accountId", "label")
            ChannelType.UC -> parseSubAccounts(cred.optJSONArray("subAccounts"), "subOpenId", "nickName")
            ChannelType.GUOPAN -> parseSubAccounts(cred.optJSONArray("subAccounts"), "gameUid", "name")
            else -> emptyList()
        }
        val selectedSubId = when (channel) {
            ChannelType.VIVO -> cred.optString("subOpenId")
            ChannelType.OPPO -> cred.optString("chosenAccountId")
            ChannelType.UC -> cred.optString("accountId")
            ChannelType.GUOPAN -> cred.optString("gameUid")
            else -> ""
        }
        return ChannelSavedAccount(
            id = id,
            nick = nick,
            uid = uid,
            updatedAt = updatedAt,
            subAccounts = subs,
            selectedSubId = selectedSubId,
        )
    }

    private fun loadBucket(context: Context, gameKey: String, channel: ChannelType): AccountBucket {
        val sp = prefs(context)
        val rawBucket = sp.getString(accountsKey(gameKey, channel), null)
        if (!rawBucket.isNullOrBlank()) {
            val obj = runCatching { JSONObject(rawBucket) }.getOrNull()
            if (obj != null) {
                val arr = obj.optJSONArray("accounts")
                val list = ArrayList<StoredAccount>()
                if (arr != null) {
                    val seen = HashSet<String>()
                    for (i in 0 until arr.length()) {
                        val entry = arr.optJSONObject(i) ?: continue
                        val cred = entry.optJSONObject("cred") ?: continue
                        if (!isCredLoggedIn(channel, cred)) continue
                        val id = entry.optString("id").ifBlank { deriveAccountId(channel, cred) }
                        if (seen.add(id)) {
                            list.add(StoredAccount(id = id, cred = cred))
                        }
                    }
                }
                val savedActive = obj.optString("activeId")
                val activeId = when {
                    list.isEmpty() -> ""
                    list.any { it.id == savedActive } -> savedActive
                    else -> list.first().id
                }
                return AccountBucket(activeId = activeId, accounts = list)
            }
        }

        // Seamless migration from legacy single-account storage
        val legacyRaw = sp.getString(legacyCredKey(gameKey, channel), null)
        if (!legacyRaw.isNullOrBlank()) {
            val legacyCred = runCatching { JSONObject(legacyRaw) }.getOrNull()
            if (legacyCred != null && isCredLoggedIn(channel, legacyCred)) {
                val id = deriveAccountId(channel, legacyCred)
                val migrated = AccountBucket(
                    activeId = id,
                    accounts = mutableListOf(StoredAccount(id = id, cred = legacyCred)),
                )
                saveBucket(context, gameKey, channel, migrated)
                return migrated
            }
        }
        return AccountBucket(activeId = "", accounts = mutableListOf())
    }

    private fun saveBucket(context: Context, gameKey: String, channel: ChannelType, bucket: AccountBucket) {
        val editor = prefs(context).edit()
        editor.remove(legacyCredKey(gameKey, channel))
        if (bucket.accounts.isEmpty()) {
            editor.remove(accountsKey(gameKey, channel))
        } else {
            val activeId = if (bucket.accounts.any { it.id == bucket.activeId }) {
                bucket.activeId
            } else {
                bucket.accounts.first().id
            }
            val arr = JSONArray()
            for (item in bucket.accounts) {
                arr.put(
                    JSONObject().apply {
                        put("id", item.id)
                        put("cred", item.cred)
                    },
                )
            }
            val root = JSONObject().apply {
                put("v", 2)
                put("activeId", activeId)
                put("accounts", arr)
            }
            editor.putString(accountsKey(gameKey, channel), root.toString())
        }
        editor.apply()
    }

    fun loadCredJson(context: Context, gameKey: String, channel: ChannelType): JSONObject? =
        loadBucket(context, gameKey, channel).activeAccount()?.cred

    fun loadCredJsonForAccount(
        context: Context,
        gameKey: String,
        channel: ChannelType,
        accountId: String,
    ): JSONObject? {
        if (accountId.isBlank()) return null
        return loadBucket(context, gameKey, channel).accounts.firstOrNull { it.id == accountId }?.cred
    }

    fun saveCredJson(context: Context, gameKey: String, channel: ChannelType, json: JSONObject) {
        val bucket = loadBucket(context, gameKey, channel)
        val id = deriveAccountId(channel, json)
        val idx = bucket.accounts.indexOfFirst { it.id == id }
        if (idx >= 0) {
            bucket.accounts[idx] = StoredAccount(id = id, cred = json)
        } else {
            bucket.accounts.add(StoredAccount(id = id, cred = json))
        }
        bucket.activeId = id
        saveBucket(context, gameKey, channel, bucket)
    }

    fun selectAccount(context: Context, gameKey: String, channel: ChannelType, accountId: String): Boolean {
        if (accountId.isBlank()) return false
        val bucket = loadBucket(context, gameKey, channel)
        if (bucket.accounts.none { it.id == accountId }) return false
        bucket.activeId = accountId
        saveBucket(context, gameKey, channel, bucket)
        return true
    }

    fun removeAccount(context: Context, gameKey: String, channel: ChannelType, accountId: String): Boolean {
        if (accountId.isBlank()) return false
        val bucket = loadBucket(context, gameKey, channel)
        val removed = bucket.accounts.removeAll { it.id == accountId }
        if (!removed) return false
        if (bucket.activeId == accountId || bucket.accounts.none { it.id == bucket.activeId }) {
            bucket.activeId = bucket.accounts.firstOrNull()?.id.orEmpty()
        }
        saveBucket(context, gameKey, channel, bucket)
        return true
    }

    fun clearCred(context: Context, gameKey: String, channel: ChannelType) {
        prefs(context).edit()
            .remove(accountsKey(gameKey, channel))
            .remove(legacyCredKey(gameKey, channel))
            .apply()
    }

    fun loadDeviceJson(context: Context, gameKey: String, group: String): JSONObject {
        val raw = prefs(context).getString(deviceKey(gameKey, group), null)
        return raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
    }

    fun saveDeviceJson(context: Context, gameKey: String, group: String, json: JSONObject) {
        prefs(context).edit()
            .putString(deviceKey(gameKey, group), json.toString())
            .apply()
    }

    fun loadCustomConfig(context: Context, packageName: String, channel: ChannelType): ChannelConfig? {
        val raw = prefs(context).getString(configKey(packageName, channel), null) ?: return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return ChannelConfig.fromJson(channel, json, isCustom = true)
    }

    fun saveCustomConfig(context: Context, packageName: String, config: ChannelConfig) {
        prefs(context).edit()
            .putString(configKey(packageName, config.channel), config.toJson().toString())
            .apply()
    }

    fun clearCustomConfig(context: Context, packageName: String, channel: ChannelType) {
        prefs(context).edit()
            .remove(configKey(packageName, channel))
            .apply()
    }

    // ── Saved 3rd-Party QR Channel Cache ────────────────────────────────

    fun qrChannelDisplayName(loginChannel: String): String =
        QR_CHANNEL_NAME_MAP[loginChannel] ?: loginChannel

    private fun loadSavedQrEntriesRaw(context: Context, gameKey: String): MutableList<JSONObject> {
        val raw = prefs(context).getString(qrCacheKey(gameKey), null) ?: return ArrayList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return ArrayList()
        val list = ArrayList<JSONObject>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val entry = arr.optJSONObject(i) ?: continue
            val id = entry.optString("id")
            val ch = entry.optString("loginChannel")
            val userRaw = entry.optString("userJson")
            if (id.isNotBlank() && ch.isNotBlank() && userRaw.isNotBlank() && seen.add(id)) {
                list.add(entry)
            }
        }
        return list
    }

    private fun saveQrEntriesRaw(context: Context, gameKey: String, entries: List<JSONObject>) {
        val editor = prefs(context).edit()
        if (entries.isEmpty()) {
            editor.remove(qrCacheKey(gameKey))
        } else {
            val arr = JSONArray()
            for (item in entries) {
                arr.put(item)
            }
            editor.putString(qrCacheKey(gameKey), arr.toString())
        }
        editor.apply()
    }

    internal data class SavedQrStoredPayload(
        val account: SavedQrChannelAccount,
        val userObj: JSONObject,
        val refreshToken: String,
    )

    private fun entryToSavedQrAccount(entry: JSONObject): SavedQrChannelAccount {
        val storedExp = entry.optLong("expiresAt", 0L)
        val expiresAt = if (storedExp > 0L) {
            storedExp
        } else {
            val rawUser = entry.optString("userJson")
            if (rawUser.isNotBlank()) {
                runCatching { extractQrJwtExpiresAtMs(JSONObject(rawUser)) }.getOrDefault(0L)
            } else {
                0L
            }
        }
        val refreshToken = entry.optString("refreshToken").trim()
        val storedRefExp = entry.optLong("refreshExpiresAt", 0L)
        val refreshExpiresAt = when {
            storedRefExp > 0L -> storedRefExp
            refreshToken.isNotBlank() -> decodeJwtExpMs(refreshToken)
            else -> 0L
        }
        return SavedQrChannelAccount(
            id = entry.optString("id"),
            loginChannel = entry.optString("loginChannel"),
            uid = entry.optString("uid"),
            displayLabel = entry.optString("displayLabel").ifBlank { entry.optString("loginChannel") },
            srcClientType = entry.optInt("srcClientType", 1),
            savedAt = entry.optLong("savedAt", 0L),
            expiresAt = expiresAt,
            refreshExpiresAt = refreshExpiresAt,
            hasRefreshToken = refreshToken.isNotBlank(),
            invalidated = entry.optBoolean("invalidated", false),
        )
    }

    fun decodeJwtExpMs(token: String?): Long {
        val raw = token?.trim().orEmpty()
        if (raw.isEmpty()) return 0L
        val parts = raw.split('.')
        if (parts.size != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) return 0L
        val payloadBytes = runCatching {
            Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }.getOrNull() ?: return 0L
        val payloadObj = runCatching {
            JSONObject(String(payloadBytes, StandardCharsets.UTF_8))
        }.getOrNull() ?: return 0L
        val exp = payloadObj.optLong("exp", 0L)
        return when {
            exp in 1_600_000_000L..4_102_444_800L -> exp * 1000L
            exp in 1_600_000_000_000L..4_102_444_800_000L -> exp
            else -> 0L
        }
    }

    private fun decodeJsonFlexible(raw: String?): JSONObject? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrNull()
        }
        val b64Decoded = runCatching {
            String(Base64.decode(trimmed, Base64.DEFAULT), StandardCharsets.UTF_8).trim()
        }.getOrNull() ?: runCatching {
            String(Base64.decode(trimmed, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), StandardCharsets.UTF_8).trim()
        }.getOrNull() ?: return null
        if (!b64Decoded.startsWith("{")) return null
        return runCatching { JSONObject(b64Decoded) }.getOrNull()
    }

    fun extractSauthJson(userObj: JSONObject): JSONObject? {
        val pcExt = userObj.optJSONObject("pc_ext_info") ?: return null
        val extraRaw = pcExt.opt("extra_unisdk_data")
        val extraObj = when (extraRaw) {
            is JSONObject -> extraRaw
            is String -> decodeJsonFlexible(extraRaw)
            else -> null
        } ?: return null
        val sauthRaw = extraObj.opt("SAUTH_JSON")
        return when (sauthRaw) {
            is JSONObject -> sauthRaw
            is String -> decodeJsonFlexible(sauthRaw)
            else -> null
        }
    }

    fun replaceSauthAccessToken(userObj: JSONObject, newAccessToken: String): JSONObject? {
        if (newAccessToken.isBlank()) return null
        val copy = runCatching { JSONObject(userObj.toString()) }.getOrNull() ?: return null
        val pcExt = copy.optJSONObject("pc_ext_info") ?: return null
        val extraRaw = pcExt.opt("extra_unisdk_data")
        val extraWasString = extraRaw is String
        val extraObj = when (extraRaw) {
            is JSONObject -> extraRaw
            is String -> decodeJsonFlexible(extraRaw)
            else -> null
        } ?: return null
        val sauthRaw = extraObj.opt("SAUTH_JSON")
        val sauthWasPlainJsonString = sauthRaw is String && sauthRaw.trim().startsWith("{")
        val sauthWasJsonObject = sauthRaw is JSONObject
        val sauthObj = when (sauthRaw) {
            is JSONObject -> sauthRaw
            is String -> decodeJsonFlexible(sauthRaw)
            else -> null
        } ?: return null

        sauthObj.put("access_token", newAccessToken)
        val encodedSauth: Any = when {
            sauthWasJsonObject -> sauthObj
            sauthWasPlainJsonString -> sauthObj.toString()
            else -> Base64.encodeToString(
                sauthObj.toString().toByteArray(StandardCharsets.UTF_8),
                Base64.NO_WRAP,
            )
        }
        extraObj.put("SAUTH_JSON", encodedSauth)
        pcExt.put("extra_unisdk_data", if (extraWasString) extraObj.toString() else extraObj)
        return copy
    }

    private fun extractQrJwtExpiresAtMs(userObj: JSONObject): Long {
        val sauthObj = extractSauthJson(userObj)
        if (sauthObj != null) {
            for (key in listOf("access_token", "sessionid", "token")) {
                val exp = decodeJwtExpMs(sauthObj.optString(key))
                if (exp > 0L) return exp
            }
        }
        val userToken = userObj.optString("token").trim()
        val directExp = decodeJwtExpMs(userToken)
        if (directExp > 0L) return directExp
        if (userToken.isNotEmpty()) {
            val decodedTok = runCatching {
                String(Base64.decode(userToken, Base64.DEFAULT), StandardCharsets.UTF_8).trim()
            }.getOrNull()
            val nestedExp = decodeJwtExpMs(decodedTok)
            if (nestedExp > 0L) return nestedExp
        }
        return 0L
    }

    fun listSavedQrAccounts(context: Context, gameKey: String): List<SavedQrChannelAccount> =
        loadSavedQrEntriesRaw(context, gameKey)
            .map(::entryToSavedQrAccount)
            .sortedByDescending { it.savedAt }

    fun findSavedQrAccount(context: Context, gameKey: String, recordId: String): SavedQrChannelAccount? {
        if (recordId.isBlank()) return null
        return loadSavedQrEntriesRaw(context, gameKey)
            .firstOrNull { it.optString("id") == recordId }
            ?.let(::entryToSavedQrAccount)
    }

    fun loadSavedQrEntry(context: Context, gameKey: String, recordId: String): SavedQrStoredPayload? {
        if (recordId.isBlank()) return null
        val entry = loadSavedQrEntriesRaw(context, gameKey)
            .firstOrNull { it.optString("id") == recordId }
            ?: return null
        val rawUser = entry.optString("userJson")
        if (rawUser.isBlank()) return null
        val userObj = runCatching { JSONObject(rawUser) }.getOrNull() ?: return null
        return SavedQrStoredPayload(
            account = entryToSavedQrAccount(entry),
            userObj = userObj,
            refreshToken = entry.optString("refreshToken").trim(),
        )
    }

    fun loadSavedQrUserJson(context: Context, gameKey: String, recordId: String): JSONObject? =
        loadSavedQrEntry(context, gameKey, recordId)?.userObj

    fun updateSavedQrTokens(
        context: Context,
        gameKey: String,
        recordId: String,
        updatedUserObj: JSONObject? = null,
        refreshToken: String? = null,
    ): SavedQrChannelAccount? {
        if (recordId.isBlank()) return null
        val list = loadSavedQrEntriesRaw(context, gameKey)
        val idx = list.indexOfFirst { it.optString("id") == recordId }
        if (idx < 0) return null
        val entry = list[idx]
        if (updatedUserObj != null) {
            entry.put("userJson", updatedUserObj.toString())
            val newExp = extractQrJwtExpiresAtMs(updatedUserObj)
            if (newExp > 0L) entry.put("expiresAt", newExp)
        }
        if (!refreshToken.isNullOrBlank()) {
            val cleanRt = refreshToken.trim()
            entry.put("refreshToken", cleanRt)
            val rtExp = decodeJwtExpMs(cleanRt)
            if (rtExp > 0L) entry.put("refreshExpiresAt", rtExp)
        }
        entry.put("invalidated", false)
        entry.put("savedAt", System.currentTimeMillis())
        saveQrEntriesRaw(context, gameKey, list)
        return entryToSavedQrAccount(entry)
    }

    fun markSavedQrInvalidated(
        context: Context,
        gameKey: String,
        recordId: String,
        clearRefreshToken: Boolean = false,
        markInvalidated: Boolean = true,
    ): SavedQrChannelAccount? {
        if (recordId.isBlank()) return null
        val list = loadSavedQrEntriesRaw(context, gameKey)
        val idx = list.indexOfFirst { it.optString("id") == recordId }
        if (idx < 0) return null
        val entry = list[idx]
        if (clearRefreshToken) {
            entry.remove("refreshToken")
            entry.remove("refreshExpiresAt")
        }
        if (markInvalidated) {
            entry.put("invalidated", true)
        }
        saveQrEntriesRaw(context, gameKey, list)
        return entryToSavedQrAccount(entry)
    }

    fun saveScannedQrAccount(
        context: Context,
        gameKey: String,
        userObj: JSONObject,
    ): SavedQrChannelAccount? {
        val loginChannel = userObj.optString("login_channel").trim()
        val token = userObj.optString("token").trim()
        if (loginChannel.isBlank() ||
            loginChannel == "netease" ||
            loginChannel == "external_netease" ||
            token.isBlank()
        ) {
            return null
        }
        val uid = userObj.optString("id").trim()
        if (uid.isBlank()) return null
        val id = "$loginChannel:$uid"
        val channelName = qrChannelDisplayName(loginChannel)
        val uidTail = if (uid.length >= 4) "(${uid.takeLast(4)})" else ""
        val rawNick = userObj.optString("nickname").trim()
            .ifBlank { userObj.optString("display_username").trim() }
            .ifBlank { userObj.optString("client_username").trim() }
        val genericNick = rawNick.isBlank() ||
            rawNick == uid ||
            rawNick == "${loginChannel}_$uid" ||
            rawNick.equals(loginChannel, ignoreCase = true)
        val displayLabel = if (genericNick) {
            "${channelName}扫码$uidTail"
        } else {
            "$channelName · $rawNick"
        }
        val srcClientType = userObj.optJSONObject("pc_ext_info")?.optInt("src_client_type", 1) ?: 1
        val savedAt = System.currentTimeMillis()
        val expiresAt = extractQrJwtExpiresAtMs(userObj)
        val userCopy = runCatching { JSONObject(userObj.toString()) }.getOrElse { return null }
        val newEntry = JSONObject().apply {
            put("id", id)
            put("loginChannel", loginChannel)
            put("uid", uid)
            put("displayLabel", displayLabel)
            put("srcClientType", srcClientType)
            put("savedAt", savedAt)
            put("expiresAt", expiresAt)
            put("invalidated", false)
            put("userJson", userCopy.toString())
        }
        val list = loadSavedQrEntriesRaw(context, gameKey)
        list.removeAll { it.optString("id") == id }
        list.add(0, newEntry)
        if (list.size > MAX_SAVED_QR_ACCOUNTS) {
            list.subList(MAX_SAVED_QR_ACCOUNTS, list.size).clear()
        }
        saveQrEntriesRaw(context, gameKey, list)
        return entryToSavedQrAccount(newEntry)
    }

    fun removeSavedQrAccount(context: Context, gameKey: String, recordId: String): Boolean {
        if (recordId.isBlank()) return false
        val list = loadSavedQrEntriesRaw(context, gameKey)
        val removed = list.removeAll { it.optString("id") == recordId }
        if (!removed) return false
        saveQrEntriesRaw(context, gameKey, list)
        return true
    }

    fun summarizeAccount(context: Context, gameKey: String, channel: ChannelType): ChannelAccountSummary {
        val bucket = loadBucket(context, gameKey, channel)
        val active = bucket.activeAccount() ?: return ChannelAccountSummary(
            channel = channel,
            loggedIn = false,
        )
        val savedAccounts = bucket.accounts.map { toSavedAccount(channel, it.id, it.cred) }
        val activeSummary = savedAccounts.firstOrNull { it.id == active.id } ?: savedAccounts.first()
        return ChannelAccountSummary(
            channel = channel,
            loggedIn = true,
            nick = activeSummary.nick,
            uid = activeSummary.uid,
            updatedAt = activeSummary.updatedAt,
            subAccounts = activeSummary.subAccounts,
            selectedSubId = activeSummary.selectedSubId,
            activeAccountId = activeSummary.id,
            accounts = savedAccounts,
        )
    }

    private fun parseSubAccounts(arr: JSONArray?, idKey: String, labelKey: String): List<ChannelSubAccount> {
        if (arr == null) return emptyList()
        val list = ArrayList<ChannelSubAccount>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString(idKey)
            if (id.isNotBlank()) {
                list.add(
                    ChannelSubAccount(
                        id = id,
                        label = item.optString(labelKey, "默认帐号"),
                    ),
                )
            }
        }
        return list
    }
}
