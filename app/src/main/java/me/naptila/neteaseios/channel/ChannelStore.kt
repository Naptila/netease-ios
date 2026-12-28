package me.naptila.neteaseios.channel

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

internal object ChannelStore {
    private const val PREFS_NAME = "netease_channel_creds"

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

    private fun isCredLoggedIn(channel: ChannelType, cred: JSONObject): Boolean = when (channel) {
        ChannelType.M4399 -> cred.optString("uid").isNotBlank() && cred.optString("state").isNotBlank()
        ChannelType.BILIBILI -> cred.optString("uid").isNotBlank() && cred.optString("accessKey").isNotBlank()
        ChannelType.HUAWEI -> cred.optString("serviceToken").isNotBlank()
        ChannelType.HONOR -> cred.optString("serviceToken").isNotBlank() || cred.optJSONObject("unionToken") != null
        ChannelType.VIVO -> cred.optString("subOpenId").isNotBlank() && cred.optJSONObject("cookies") != null
        ChannelType.OPPO -> cred.optJSONObject("loginResp")?.optJSONObject("accountToken")?.optString("idToken")?.isNotBlank() == true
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
