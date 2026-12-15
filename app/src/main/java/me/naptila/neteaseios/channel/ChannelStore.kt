package me.naptila.neteaseios.channel

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

internal object ChannelStore {
    private const val PREFS_NAME = "netease_channel_creds"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun credKey(gameKey: String, channel: ChannelType): String =
        "cred_${gameKey}_${channel.id}"

    private fun deviceKey(gameKey: String, group: String): String =
        "dev_${gameKey}_$group"

    private fun configKey(packageName: String, channel: ChannelType): String =
        "cfg_${packageName}_${channel.id}"

    fun loadCredJson(context: Context, gameKey: String, channel: ChannelType): JSONObject? {
        val raw = prefs(context).getString(credKey(gameKey, channel), null) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    fun saveCredJson(context: Context, gameKey: String, channel: ChannelType, json: JSONObject) {
        prefs(context).edit()
            .putString(credKey(gameKey, channel), json.toString())
            .apply()
    }

    fun clearCred(context: Context, gameKey: String, channel: ChannelType) {
        prefs(context).edit()
            .remove(credKey(gameKey, channel))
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
        val cred = loadCredJson(context, gameKey, channel) ?: return ChannelAccountSummary(
            channel = channel,
            loggedIn = false,
        )
        val loggedIn = when (channel) {
            ChannelType.M4399 -> cred.optString("uid").isNotBlank() && cred.optString("state").isNotBlank()
            ChannelType.BILIBILI -> cred.optString("uid").isNotBlank() && cred.optString("accessKey").isNotBlank()
            ChannelType.HUAWEI -> cred.optString("serviceToken").isNotBlank()
            ChannelType.HONOR -> cred.optString("serviceToken").isNotBlank() || cred.optJSONObject("unionToken") != null
            ChannelType.VIVO -> cred.optString("subOpenId").isNotBlank() && cred.optJSONObject("cookies") != null
            ChannelType.OPPO -> cred.optJSONObject("loginResp")?.optJSONObject("accountToken")?.optString("idToken")?.isNotBlank() == true
            ChannelType.MYAPP -> cred.optString("openid").isNotBlank() && cred.optString("atk").isNotBlank()
            ChannelType.MYAPP_QQ -> cred.optString("openid").isNotBlank() && cred.optString("atk").isNotBlank()
            ChannelType.UC -> cred.optString("sid").isNotBlank() || cred.optString("refreshToken").isNotBlank()
        }
        if (!loggedIn) {
            return ChannelAccountSummary(channel = channel, loggedIn = false)
        }
        val uid = cred.optString("uid")
            .ifBlank { cred.optString("subOpenId") }
            .ifBlank { cred.optString("chosenAccountId") }
            .ifBlank { cred.optString("openid") }
            .ifBlank { cred.optString("userId") }
            .ifBlank { cred.optString("accountId") }
            .ifBlank { cred.optString("uuid") }
        val nick = cred.optString("nick").ifBlank { uid }
        val updatedAt = cred.optLong("updatedAt", 0L)
        val subs = when (channel) {
            ChannelType.VIVO -> parseSubAccounts(cred.optJSONArray("subAccounts"), "subOpenId", "nickName")
            ChannelType.OPPO -> parseSubAccounts(cred.optJSONArray("accounts"), "accountId", "label")
            else -> emptyList()
        }
        val selectedSubId = when (channel) {
            ChannelType.VIVO -> cred.optString("subOpenId")
            ChannelType.OPPO -> cred.optString("chosenAccountId")
            else -> ""
        }
        return ChannelAccountSummary(
            channel = channel,
            loggedIn = true,
            nick = nick,
            uid = uid,
            updatedAt = updatedAt,
            subAccounts = subs,
            selectedSubId = selectedSubId,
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
