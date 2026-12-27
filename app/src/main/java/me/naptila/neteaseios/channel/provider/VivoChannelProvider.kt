package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.net.Uri
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelSubAccount
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONArray
import org.json.JSONObject

internal object VivoChannelProvider {
    const val LOGIN_URL =
        "https://passport.vivo.com.cn/#/login?client_id=67&redirect_uri=https%3A%2F%2Fjoint.vivo.com.cn%2Fgame-subaccount-login%3Ffrom%3Dlogin"
    const val CALLBACK_PREFIX = "https://joint.vivo.com.cn/game-subaccount-login"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/105.0.0.0 Safari/537.36 Edg/105.0.1343.27"
    private const val GET_BASE_URL = "https://joint.vivo.com.cn/h5/union/get"
    private const val USE_URL = "https://joint.vivo.com.cn/h5/union/use"

    private fun fetchSubAccounts(
        gamePackage: String,
        cookies: Map<String, String>,
    ): Pair<JSONObject?, MutableMap<String, String>> {
        val url = "$GET_BASE_URL?gamePackage=${ChannelHttp.quoteStrict(gamePackage)}"
        val resp = ChannelHttp.request(
            urlStr = url,
            method = "GET",
            headers = mapOf(
                "Cookie" to ChannelHttp.serializeCookies(cookies),
                "User-Agent" to USER_AGENT,
            ),
        )
        val merged = ChannelHttp.mergeSetCookies(cookies, resp.setCookies)
        val json = runCatching { JSONObject(resp.body) }.getOrNull()
        val data = if (json?.optInt("code", -1) == 0) json.optJSONObject("data") else null
        return data to merged
    }

    private fun useSubAccount(
        gamePackage: String,
        cookies: Map<String, String>,
        subOpenId: String,
    ): Pair<String, MutableMap<String, String>> {
        val resp = ChannelHttp.request(
            urlStr = USE_URL,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "Cookie" to ChannelHttp.serializeCookies(cookies),
                "User-Agent" to USER_AGENT,
            ),
            body = ChannelHttp.encodeForm(
                mapOf(
                    "noLoading" to "true",
                    "subOpenId" to subOpenId,
                    "gamePackage" to gamePackage,
                ),
            ),
        )
        val merged = ChannelHttp.mergeSetCookies(cookies, resp.setCookies)
        val json = runCatching { JSONObject(resp.body) }.getOrNull()
        val token = if (json?.optInt("code", -1) == 0) json.optString("data") else ""
        return token to merged
    }

    fun handleCallback(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        callbackUrl: String,
        cookieHeader: String?,
    ): String {
        val uri = Uri.parse(callbackUrl)
        val openidParam = uri.getQueryParameter("openid").orEmpty()
        val initialCookies = ChannelHttp.parseCookieString(cookieHeader)
        // Fetch callback URL once so any Set-Cookie from joint.vivo.com.cn is merged
        val cbResp = runCatching {
            ChannelHttp.request(
                urlStr = callbackUrl,
                method = "GET",
                headers = buildMap {
                    put("User-Agent", USER_AGENT)
                    if (initialCookies.isNotEmpty()) put("Cookie", ChannelHttp.serializeCookies(initialCookies))
                },
            )
        }.getOrNull()
        var cookies = if (cbResp != null) {
            ChannelHttp.mergeSetCookies(initialCookies, cbResp.setCookies)
        } else {
            initialCookies
        }

        val gamePackage = config.get("package_name")
        val (data, cookiesAfterGet) = fetchSubAccounts(gamePackage, cookies)
        cookies = cookiesAfterGet
        if (data == null) {
            throw IllegalStateException("VIVO 登录成功但拉取小号列表失败，请确认游戏包名参数正确")
        }
        val rawSubs = data.optJSONArray("subAccounts") ?: JSONArray()
        val subs = ArrayList<ChannelSubAccount>()
        for (i in 0 until rawSubs.length()) {
            val item = rawSubs.optJSONObject(i) ?: continue
            val subId = item.optString("subOpenId")
            if (subId.isNotBlank()) {
                subs.add(ChannelSubAccount(subId, item.optString("nickName", "默认帐号")))
            }
        }
        if (subs.isEmpty()) {
            throw IllegalStateException("未找到可用的 VIVO 小号")
        }

        val resolvedOpenId = data.optString("openId").ifBlank { openidParam }
        val prev = ChannelStore.loadCredJsonForAccount(
            context,
            gameKey,
            ChannelType.VIVO,
            resolvedOpenId.ifBlank { subs.first().id },
        )
        val prevSubId = prev?.optString("subOpenId").orEmpty()
        val chosen = subs.firstOrNull { it.id == prevSubId } ?: subs.first()
        val (openToken, cookiesAfterUse) = useSubAccount(gamePackage, cookies, chosen.id)
        cookies = cookiesAfterUse

        val subsJson = JSONArray().apply {
            for (s in subs) {
                put(JSONObject().put("subOpenId", s.id).put("nickName", s.label))
            }
        }
        val mainNick = data.optString("nickName").ifBlank { data.optString("openId", openidParam) }
        val displayNick = "$mainNick-${chosen.label}"
        val cred = JSONObject().apply {
            put("openId", data.optString("openId").ifBlank { openidParam })
            put("mainNick", mainNick)
            put("nick", displayNick)
            put("subOpenId", chosen.id)
            put("openToken", openToken)
            put("subAccounts", subsJson)
            put("cookies", ChannelHttp.cookiesToJson(cookies))
            put("udid", prev?.optString("udid").orEmpty().ifBlank { ChannelCrypto.randomHex(32) })
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.VIVO, cred)
        return displayNick
    }

    fun selectSubAccount(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        subOpenId: String,
    ): Boolean {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.VIVO) ?: return false
        val cookies = ChannelHttp.jsonToCookies(cred.optJSONObject("cookies"))
        val (openToken, merged) = useSubAccount(config.get("package_name"), cookies, subOpenId)
        if (openToken.isBlank()) return false

        val subs = cred.optJSONArray("subAccounts")
        var subNick = subOpenId
        if (subs != null) {
            for (i in 0 until subs.length()) {
                val obj = subs.optJSONObject(i) ?: continue
                if (obj.optString("subOpenId") == subOpenId) {
                    subNick = obj.optString("nickName", subOpenId)
                    break
                }
            }
        }
        val mainNick = cred.optString("mainNick").ifBlank { cred.optString("nick").substringBefore('-') }
        cred.put("subOpenId", subOpenId)
        cred.put("openToken", openToken)
        cred.put("nick", "$mainNick-$subNick")
        cred.put("cookies", ChannelHttp.cookiesToJson(merged))
        cred.put("updatedAt", System.currentTimeMillis())
        ChannelStore.saveCredJson(context, gameKey, ChannelType.VIVO, cred)
        return true
    }

    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        forceRefresh: Boolean = false,
    ): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.VIVO) ?: return null
        val subOpenId = cred.optString("subOpenId")
        var cookies = ChannelHttp.jsonToCookies(cred.optJSONObject("cookies"))
        if (subOpenId.isBlank() || cookies.isEmpty()) return null

        val gamePackage = config.get("package_name")
        if (forceRefresh && gamePackage.isNotBlank()) {
            runCatching {
                val (data, mergedAfterGet) = fetchSubAccounts(gamePackage, cookies)
                cookies = mergedAfterGet
                if (data != null) {
                    val rawSubs = data.optJSONArray("subAccounts")
                    if (rawSubs != null && rawSubs.length() > 0) {
                        val subsJson = JSONArray()
                        var activeSubLabel = ""
                        for (i in 0 until rawSubs.length()) {
                            val item = rawSubs.optJSONObject(i) ?: continue
                            val id = item.optString("subOpenId")
                            if (id.isNotBlank()) {
                                val label = item.optString("nickName", "默认帐号")
                                subsJson.put(JSONObject().put("subOpenId", id).put("nickName", label))
                                if (id == subOpenId) activeSubLabel = label
                            }
                        }
                        if (subsJson.length() > 0) {
                            cred.put("subAccounts", subsJson)
                            val mainNick = data.optString("nickName")
                                .ifBlank { cred.optString("mainNick") }
                            if (mainNick.isNotBlank()) {
                                cred.put("mainNick", mainNick)
                                if (activeSubLabel.isNotBlank()) {
                                    cred.put("nick", "$mainNick-$activeSubLabel")
                                }
                            }
                        }
                    }
                }
            }
        }

        var openToken = cred.optString("openToken")
        var diag = "cached"
        runCatching {
            val (refreshedToken, merged) = useSubAccount(gamePackage, cookies, subOpenId)
            if (refreshedToken.isNotBlank()) {
                openToken = refreshedToken
                cred.put("openToken", openToken)
                cred.put("cookies", ChannelHttp.cookiesToJson(merged))
                cred.put("updatedAt", System.currentTimeMillis())
                ChannelStore.saveCredJson(context, gameKey, ChannelType.VIVO, cred)
                diag = "use_ok"
            }
        }
        if (openToken.isBlank()) return null

        val udid = cred.optString("udid").ifBlank { ChannelCrypto.randomHex(32) }
        return ChannelSession(
            channel = ChannelType.VIVO,
            loginChannel = ChannelType.VIVO.loginChannel,
            appChannel = ChannelType.VIVO.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = subOpenId,
            session = openToken,
            udid = udid,
            nick = cred.optString("nick").ifBlank { subOpenId },
            extraSauth = mapOf(
                "get_access_token" to "1",
                "realname" to ChannelSession.REALNAME_ADULT_JSON,
            ),
            diag = diag,
        )
    }
}
