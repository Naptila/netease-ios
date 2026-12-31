package me.naptila.neteaseios.proxy

import android.content.Context
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelVerifyResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Rolling 30-day renewal and live server verification for cached 3rd-party QR scan sessions.
 *
 * Uses the target game's own installed APK UniSDK config (read dynamically via
 * [AppManifestInspector.inspectUniSdkGasConfig], never embedded in the app) to:
 * 1. Exchange the initial 72h JWT SAUTH_JSON at `POST /<game>/sdk/uni_sauth` for a 30-day
 *    `oauth2.refresh_token`.
 * 2. Refresh expired/expiring 72h `access_token` via `POST /<game>/sdk/iam/oauth2/refresh`
 *    and roll a fresh 30-day `refresh_token` on each login or manual verification.
 * 3. Mark the cached record as invalidated when the server explicitly returns 401.
 */
internal object SavedQrRenewal {
    private const val ACCESS_REFRESH_WINDOW_MS = 12L * 3_600_000L
    private const val REFRESH_ROLL_INTERVAL_MS = 12L * 3_600_000L
    private const val EXPIRY_SAFETY_MARGIN_MS = 60_000L

    private sealed interface GasCallOutcome {
        data class Ok(val token: String, val accessToken: String = "") : GasCallOutcome
        data class Unauthorized(val code: Int) : GasCallOutcome
        data class OtherError(val code: Int) : GasCallOutcome
        data class NetworkError(val message: String) : GasCallOutcome
    }

    private fun applyNewerAccessToken(curUser: JSONObject, candidateAccessToken: String): JSONObject? {
        val at = candidateAccessToken.trim()
        if (at.isEmpty()) return null
        val newExp = ChannelStore.decodeJwtExpMs(at)
        if (newExp <= 0L) return null
        val curAt = ChannelStore.extractSauthJson(curUser)?.optString("access_token").orEmpty()
        val curExp = ChannelStore.decodeJwtExpMs(curAt)
        if (curExp > 0L && newExp <= curExp) return null
        return ChannelStore.replaceSauthAccessToken(curUser, at)
    }

    fun bootstrapRefreshTokenAsync(
        context: Context,
        packageName: String,
        gameKey: String,
        recordId: String,
    ) {
        val appCtx = context.applicationContext
        Thread(
            {
                runCatching {
                    ensureFreshUserJson(
                        context = appCtx,
                        packageName = packageName,
                        gameKey = gameKey,
                        recordId = recordId,
                        bootstrapOnly = true,
                    )
                }
            },
            "saved-qr-rt-bootstrap",
        ).apply { isDaemon = true }.start()
    }

    fun ensureFreshUserJson(
        context: Context,
        packageName: String,
        gameKey: String,
        recordId: String,
        bootstrapOnly: Boolean = false,
    ): JSONObject? {
        val appCtx = context.applicationContext
        val stored = ChannelStore.loadSavedQrEntry(appCtx, gameKey, recordId) ?: return null
        val gasCfg = AppManifestInspector.inspectUniSdkGasConfig(appCtx, packageName)
            ?: return stored.userObj

        var curUser = stored.userObj
        var curRt = stored.refreshToken
        var accessExp = stored.account.expiresAt
        val refExp = stored.account.refreshExpiresAt
        val nowMs = System.currentTimeMillis()
        var mutated = false

        val rtValid = curRt.isNotBlank() && (refExp == 0L || nowMs < refExp - EXPIRY_SAFETY_MARGIN_MS)
        val accessValid = accessExp == 0L || nowMs < accessExp - EXPIRY_SAFETY_MARGIN_MS
        val accessNeedsRefresh = accessExp == 0L || nowMs >= accessExp - ACCESS_REFRESH_WINDOW_MS

        if (!bootstrapOnly && rtValid && accessNeedsRefresh) {
            when (val refreshOutcome = callOauth2Refresh(gasCfg, curRt)) {
                is GasCallOutcome.Ok -> {
                    val patchedUser = ChannelStore.replaceSauthAccessToken(curUser, refreshOutcome.token)
                    if (patchedUser != null) {
                        curUser = patchedUser
                        accessExp = ChannelStore.decodeJwtExpMs(refreshOutcome.token)
                        ChannelStore.updateSavedQrTokens(
                            context = appCtx,
                            gameKey = gameKey,
                            recordId = recordId,
                            updatedUserObj = curUser,
                        )
                        mutated = true
                        ProxyLog.add("<< [扫码续期] 已用长效凭证刷新 72h 票据 (ch=${stored.account.loginChannel})")

                        val sauthOutcome = callUniSauthForRefreshToken(gasCfg, curUser)
                        if (sauthOutcome is GasCallOutcome.Ok) {
                            val newerUser = applyNewerAccessToken(curUser, sauthOutcome.accessToken)
                            if (newerUser != null) curUser = newerUser
                            if (sauthOutcome.token.isNotBlank() || newerUser != null) {
                                ChannelStore.updateSavedQrTokens(
                                    context = appCtx,
                                    gameKey = gameKey,
                                    recordId = recordId,
                                    updatedUserObj = newerUser,
                                    refreshToken = sauthOutcome.token.takeIf { it.isNotBlank() },
                                )
                                ProxyLog.add("<< [扫码续期] 已滚动续期 30 天长效凭证 (ch=${stored.account.loginChannel})")
                            }
                        }
                    }
                }
                is GasCallOutcome.Unauthorized -> {
                    ChannelStore.markSavedQrInvalidated(
                        context = appCtx,
                        gameKey = gameKey,
                        recordId = recordId,
                        clearRefreshToken = true,
                        markInvalidated = !accessValid,
                    )
                    mutated = true
                    ProxyLog.add("!! [扫码续期] 长效凭证已失效 (401, ch=${stored.account.loginChannel})")
                }
                else -> {
                    if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                        ProxyLog.add("[DBG][扫码续期] oauth2/refresh 未成功: $refreshOutcome")
                    }
                }
            }
        } else if (curRt.isBlank() && accessValid) {
            when (val sauthOutcome = callUniSauthForRefreshToken(gasCfg, curUser)) {
                is GasCallOutcome.Ok -> {
                    val newerUser = applyNewerAccessToken(curUser, sauthOutcome.accessToken)
                    if (newerUser != null) curUser = newerUser
                    if (sauthOutcome.token.isNotBlank() || newerUser != null) {
                        ChannelStore.updateSavedQrTokens(
                            context = appCtx,
                            gameKey = gameKey,
                            recordId = recordId,
                            updatedUserObj = newerUser,
                            refreshToken = sauthOutcome.token.takeIf { it.isNotBlank() },
                        )
                        mutated = true
                        ProxyLog.add("<< [扫码续期] 已获取 30 天滚动续期凭证 (ch=${stored.account.loginChannel})")
                    }
                }
                is GasCallOutcome.Unauthorized -> {
                    ChannelStore.markSavedQrInvalidated(
                        context = appCtx,
                        gameKey = gameKey,
                        recordId = recordId,
                        clearRefreshToken = true,
                        markInvalidated = true,
                    )
                    mutated = true
                    ProxyLog.add("!! [扫码续期] 扫码凭证已失效 (401, ch=${stored.account.loginChannel})")
                }
                else -> Unit
            }
        } else if (!bootstrapOnly &&
            rtValid &&
            accessValid &&
            nowMs - stored.account.savedAt >= REFRESH_ROLL_INTERVAL_MS
        ) {
            val userSnapshot = curUser
            Thread(
                {
                    when (val rolled = callUniSauthForRefreshToken(gasCfg, userSnapshot)) {
                        is GasCallOutcome.Ok -> {
                            val newerUser = applyNewerAccessToken(userSnapshot, rolled.accessToken)
                            if (rolled.token.isNotBlank() || newerUser != null) {
                                ChannelStore.updateSavedQrTokens(
                                    context = appCtx,
                                    gameKey = gameKey,
                                    recordId = recordId,
                                    updatedUserObj = newerUser,
                                    refreshToken = rolled.token.takeIf { it.isNotBlank() },
                                )
                                ProxyLog.add("<< [扫码续期] 已后台滚动续期 30 天凭证 (ch=${stored.account.loginChannel})")
                                MpayProxyService.notifyAccountStoreChanged(appCtx)
                            }
                        }
                        is GasCallOutcome.Unauthorized -> {
                            // Access token might have been revoked early; try oauth2/refresh once
                            when (val fallback = callOauth2Refresh(gasCfg, curRt)) {
                                is GasCallOutcome.Ok -> {
                                    val patched = ChannelStore.replaceSauthAccessToken(userSnapshot, fallback.token)
                                    if (patched != null) {
                                        val nextRt = (callUniSauthForRefreshToken(gasCfg, patched) as? GasCallOutcome.Ok)?.token
                                        ChannelStore.updateSavedQrTokens(
                                            context = appCtx,
                                            gameKey = gameKey,
                                            recordId = recordId,
                                            updatedUserObj = patched,
                                            refreshToken = nextRt,
                                        )
                                        MpayProxyService.notifyAccountStoreChanged(appCtx)
                                    }
                                }
                                is GasCallOutcome.Unauthorized -> {
                                    ChannelStore.markSavedQrInvalidated(
                                        context = appCtx,
                                        gameKey = gameKey,
                                        recordId = recordId,
                                        clearRefreshToken = true,
                                        markInvalidated = true,
                                    )
                                    MpayProxyService.notifyAccountStoreChanged(appCtx)
                                }
                                else -> Unit
                            }
                        }
                        else -> Unit
                    }
                },
                "saved-qr-rt-roll",
            ).apply { isDaemon = true }.start()
        }

        if (mutated) {
            MpayProxyService.notifyAccountStoreChanged(appCtx)
        }
        return curUser
    }

    fun verifyAndRefresh(
        context: Context,
        packageName: String,
        gameKey: String,
        recordId: String,
    ): ChannelVerifyResult {
        val appCtx = context.applicationContext
        val stored = ChannelStore.loadSavedQrEntry(appCtx, gameKey, recordId)
            ?: return ChannelVerifyResult.Expired("该扫码缓存不存在或已被移除")
        val gasCfg = AppManifestInspector.inspectUniSdkGasConfig(appCtx, packageName)
            ?: return ChannelVerifyResult.NetworkError("当前游戏暂不支持联网检测，请进游戏实测")

        var curUser = stored.userObj
        var rtCleared = false

        // 1. If a 30-day refresh_token exists, verify & refresh via /iam/oauth2/refresh first
        if (stored.refreshToken.isNotBlank()) {
            when (val refreshOutcome = callOauth2Refresh(gasCfg, stored.refreshToken)) {
                is GasCallOutcome.Ok -> {
                    val patched = ChannelStore.replaceSauthAccessToken(curUser, refreshOutcome.token) ?: curUser
                    curUser = patched
                    val rolled = callUniSauthForRefreshToken(gasCfg, curUser) as? GasCallOutcome.Ok
                    val rolledRt = rolled?.token?.takeIf { it.isNotBlank() }
                    val newerUser = rolled?.let { applyNewerAccessToken(curUser, it.accessToken) } ?: curUser
                    ChannelStore.updateSavedQrTokens(
                        context = appCtx,
                        gameKey = gameKey,
                        recordId = recordId,
                        updatedUserObj = newerUser,
                        refreshToken = rolledRt,
                    )
                    MpayProxyService.notifyAccountStoreChanged(appCtx)
                    return ChannelVerifyResult.Valid(stored.account.displayLabel)
                }
                is GasCallOutcome.Unauthorized -> {
                    ChannelStore.markSavedQrInvalidated(
                        context = appCtx,
                        gameKey = gameKey,
                        recordId = recordId,
                        clearRefreshToken = true,
                        markInvalidated = false,
                    )
                    rtCleared = true
                }
                is GasCallOutcome.NetworkError -> {
                    return ChannelVerifyResult.NetworkError("网络连接异常，请检查网络后重试")
                }
                is GasCallOutcome.OtherError -> Unit
            }
        }

        // 2. Verify the current 72h access_token directly via /uni_sauth (and bootstrap/roll 30d RT)
        return when (val sauthOutcome = callUniSauthForRefreshToken(gasCfg, curUser)) {
            is GasCallOutcome.Ok -> {
                val newerUser = applyNewerAccessToken(curUser, sauthOutcome.accessToken) ?: curUser
                ChannelStore.updateSavedQrTokens(
                    context = appCtx,
                    gameKey = gameKey,
                    recordId = recordId,
                    updatedUserObj = newerUser,
                    refreshToken = sauthOutcome.token.takeIf { it.isNotBlank() },
                )
                MpayProxyService.notifyAccountStoreChanged(appCtx)
                ChannelVerifyResult.Valid(stored.account.displayLabel)
            }
            is GasCallOutcome.Unauthorized -> {
                ChannelStore.markSavedQrInvalidated(
                    context = appCtx,
                    gameKey = gameKey,
                    recordId = recordId,
                    clearRefreshToken = true,
                    markInvalidated = true,
                )
                MpayProxyService.notifyAccountStoreChanged(appCtx)
                ChannelVerifyResult.Expired("凭证已失效，请切回官服重新扫码")
            }
            is GasCallOutcome.NetworkError -> {
                if (rtCleared) MpayProxyService.notifyAccountStoreChanged(appCtx)
                ChannelVerifyResult.NetworkError("网络连接异常，请检查网络后重试")
            }
            is GasCallOutcome.OtherError -> {
                if (rtCleared) MpayProxyService.notifyAccountStoreChanged(appCtx)
                ChannelVerifyResult.NetworkError("服务端返回状态 ${sauthOutcome.code}，请进游戏实测或重扫")
            }
        }
    }

    private fun callOauth2Refresh(gasCfg: UniSdkGasConfig, refreshToken: String): GasCallOutcome {
        val url = "${gasCfg.gas3BaseUrl}iam/oauth2/refresh"
        val path = URI(url).rawPath.orEmpty()
        if (path.isBlank()) return GasCallOutcome.OtherError(-1)
        val body = JSONObject().put("refresh_token", refreshToken).toString()
        val resp = try {
            signedGasPost(gasCfg, url, path, body)
        } catch (e: IOException) {
            return GasCallOutcome.NetworkError(e.message.orEmpty())
        }
        val d = runCatching { JSONObject(resp.body) }.getOrNull()
        val jsonCode = d?.optInt("code", -1) ?: -1
        if (resp.statusCode == 401 ||
            resp.statusCode == 403 ||
            jsonCode == 400 ||
            jsonCode == 401 ||
            jsonCode == 403
        ) {
            return GasCallOutcome.Unauthorized(if (jsonCode in listOf(400, 401, 403)) jsonCode else resp.statusCode)
        }
        if (resp.statusCode != 200) {
            return GasCallOutcome.OtherError(resp.statusCode)
        }
        val codeOk = d != null && (jsonCode == 200 || d.optString("code") == "200")
        if (!codeOk) {
            return GasCallOutcome.OtherError(jsonCode)
        }
        val token = d.optString("access_token")
            .ifBlank { d.optJSONObject("data")?.optString("access_token").orEmpty() }
            .ifBlank { d.optJSONObject("oauth2")?.optString("access_token").orEmpty() }
            .trim()
        return if (token.isNotBlank()) GasCallOutcome.Ok(token) else GasCallOutcome.OtherError(jsonCode)
    }

    private fun callUniSauthForRefreshToken(gasCfg: UniSdkGasConfig, userObj: JSONObject): GasCallOutcome {
        val sauthObj = ChannelStore.extractSauthJson(userObj) ?: return GasCallOutcome.OtherError(-1)
        val pcExt = userObj.optJSONObject("pc_ext_info")
        val loginChannel = sauthObj.optString("login_channel")
            .ifBlank { userObj.optString("login_channel") }
            .trim()
        if (loginChannel.isBlank() || loginChannel == "netease" || loginChannel == "external_netease") {
            return GasCallOutcome.OtherError(-1)
        }
        val appChannel = sauthObj.optString("app_channel")
            .ifBlank { pcExt?.optString("src_app_channel").orEmpty() }
            .ifBlank { loginChannel }
            .trim()
        val uid = sauthObj.optString("sdkuid")
            .ifBlank { userObj.optString("id") }
            .trim()
        var sessionId = sauthObj.optString("sessionid").trim()
        if (sessionId.isBlank()) {
            val rawTok = userObj.optString("token").trim()
            sessionId = decodeBase64AsciiIfApplicable(rawTok)
        }
        if (uid.isBlank() || sessionId.isBlank()) return GasCallOutcome.OtherError(-1)

        val sdkVersion = sauthObj.optString("sdk_version")
            .ifBlank { pcExt?.optString("src_sdk_version").orEmpty() }
            .trim()
        val udid = sauthObj.optString("udid")
            .ifBlank { pcExt?.optString("src_udid").orEmpty() }
            .ifBlank { ChannelCrypto.randomHex(32) }
            .trim()
        val deviceId = sauthObj.optString("deviceid")
            .ifBlank { pcExt?.optString("src_device_id").orEmpty() }
            .ifBlank { udid }
            .trim()

        val payload = JSONObject()
        val keys = sauthObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "channel_gameid" || k == "sdklog") continue
            payload.put(k, sauthObj.get(k))
        }
        payload.put("gameid", gasCfg.gameId)
        payload.put("platform", "ad")
        payload.put("source_platform", "ad")
        payload.put("login_channel", loginChannel)
        payload.put("app_channel", appChannel)
        payload.put("source_app_channel", appChannel)
        payload.put("sdkuid", uid)
        payload.put("sessionid", sessionId)
        if (sdkVersion.isNotBlank()) payload.put("sdk_version", sdkVersion)
        payload.put("udid", udid)
        payload.put("deviceid", deviceId)
        payload.put("ip", "127.0.0.1")
        payload.put("hostid", 0)
        payload.put("client_login_sn", UUID.randomUUID().toString().replace("-", ""))
        if (payload.optString("aim_info").isBlank()) {
            payload.put(
                "aim_info",
                """{"aim":"127.0.0.1","country":"CN","tz":"+0800","tzid":"Asia/Shanghai"}""",
            )
        }

        val url = "${gasCfg.gas3BaseUrl}uni_sauth"
        val path = URI(url).rawPath.orEmpty()
        if (path.isBlank()) return GasCallOutcome.OtherError(-1)
        val body = payload.toString()
        val resp = try {
            signedGasPost(gasCfg, url, path, body)
        } catch (e: IOException) {
            return GasCallOutcome.NetworkError(e.message.orEmpty())
        }
        val respObj = runCatching { JSONObject(resp.body) }.getOrNull()
        val jsonCode = respObj?.optInt("code", -1) ?: -1
        if (resp.statusCode == 401 || jsonCode == 401) {
            return GasCallOutcome.Unauthorized(401)
        }
        if (resp.statusCode != 200) {
            return GasCallOutcome.OtherError(resp.statusCode)
        }
        val codeOk = respObj != null && (jsonCode == 200 || respObj.optString("code") == "200")
        if (!codeOk) {
            return GasCallOutcome.OtherError(jsonCode)
        }
        val loginB64 = respObj.optString("unisdk_login_json").trim()
        val oauth2 = if (loginB64.isNotBlank()) {
            val loginJsonStr = runCatching {
                String(Base64.decode(loginB64, Base64.DEFAULT), StandardCharsets.UTF_8)
            }.getOrNull()
            loginJsonStr?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.optJSONObject("oauth2")
        } else {
            null
        }
        val rt = oauth2?.optString("refresh_token").orEmpty().trim()
        val at = oauth2?.optString("access_token").orEmpty().trim()
        return GasCallOutcome.Ok(token = rt, accessToken = at)
    }

    private fun signedGasPost(
        gasCfg: UniSdkGasConfig,
        url: String,
        path: String,
        body: String,
    ) = ChannelHttp.request(
        urlStr = url,
        method = "POST",
        headers = run {
            val ts = (System.currentTimeMillis() / 1000L).toString()
            val nonce = ChannelCrypto.randomHex(32).uppercase(Locale.US)
            val sign = ChannelCrypto.hmacSha256Hex(gasCfg.signKey, "POST$path$body\n$ts\n$nonce")
            linkedMapOf(
                "Content-Type" to "application/json",
                "Accept" to "application/json",
                "X-Gas-Timestamp" to ts,
                "X-Gas-Nonce" to nonce,
                "X-Client-Sign" to sign,
                "X-Common-SDK" to "android=2.9.3",
            )
        },
        body = body,
        connectTimeoutMs = 10_000,
        readTimeoutMs = 12_000,
    )

    private fun decodeBase64AsciiIfApplicable(raw: String): String {
        if (raw.length < 16) return raw
        val dec = runCatching {
            String(Base64.decode(raw, Base64.DEFAULT), StandardCharsets.UTF_8)
        }.getOrNull() ?: return raw
        return if (dec.isNotEmpty() && dec.all { it.code in 0x20..0x7E }) dec else raw
    }
}
