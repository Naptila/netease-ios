package me.naptila.neteaseios

import android.content.Context
import me.naptila.neteaseios.bridge.BridgeProtocol
import me.naptila.neteaseios.bridge.GameSpec
import me.naptila.neteaseios.bridge.MpayBridgeSession
import me.naptila.neteaseios.bridge.SeedStorage
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.GameChannelCatalog
import me.naptila.neteaseios.proxy.ProxyTargetMode
import me.naptila.neteaseios.ui.BridgeEngineTab
import me.naptila.neteaseios.ui.BridgeUiState
import me.naptila.neteaseios.ui.StatusTone

internal object MainPreferences {
    private const val KEY_ENGINE_TAB = "engine_tab"
    private const val KEY_PROXY_QR_PERSIST = "proxy_qr_persist"
    private const val KEY_SELECTED_PACKAGE = "selected_package"
    private const val KEY_SELECTED_NAME = "selected_name"
    private const val KEY_SECURITY_NOTICE_ACK_VERSION = "security_notice_ack_version"
    private const val CURRENT_SECURITY_NOTICE_VERSION = 1

    fun isSecurityNoticeAccepted(context: Context): Boolean =
        MpayBridgeSession.prefs(context)
            .getInt(KEY_SECURITY_NOTICE_ACK_VERSION, 0) >= CURRENT_SECURITY_NOTICE_VERSION

    fun markSecurityNoticeAccepted(context: Context) {
        MpayBridgeSession.prefs(context).edit()
            .putInt(KEY_SECURITY_NOTICE_ACK_VERSION, CURRENT_SECURITY_NOTICE_VERSION)
            .apply()
    }

    fun loadEngineTab(context: Context): BridgeEngineTab =
        when (MpayBridgeSession.prefs(context).getString(KEY_ENGINE_TAB, null)) {
            BridgeEngineTab.GM_BRIDGE.name -> BridgeEngineTab.GM_BRIDGE
            else -> BridgeEngineTab.LOCAL_PROXY
        }

    fun saveEngineTab(context: Context, tab: BridgeEngineTab) {
        MpayBridgeSession.prefs(context).edit().putString(KEY_ENGINE_TAB, tab.name).apply()
    }

    fun loadProxyQrPersist(context: Context): Boolean =
        MpayBridgeSession.prefs(context).getBoolean(KEY_PROXY_QR_PERSIST, false)

    fun saveProxyQrPersist(context: Context, enabled: Boolean) {
        MpayBridgeSession.prefs(context).edit().putBoolean(KEY_PROXY_QR_PERSIST, enabled).apply()
    }

    fun loadSelectedGameSpec(context: Context): GameSpec? {
        val p = MpayBridgeSession.prefs(context)
        val pkg = p.getString(KEY_SELECTED_PACKAGE, null)
            ?.takeIf { BridgeProtocol.isValidPackageName(it) }
            ?: return null
        val name = p.getString(KEY_SELECTED_NAME, pkg) ?: pkg
        return GameSpec(packageName = pkg, displayName = name)
    }

    fun saveSelectedGameSpec(context: Context, spec: GameSpec) {
        MpayBridgeSession.prefs(context).edit()
            .putString(KEY_SELECTED_PACKAGE, spec.packageName)
            .putString(KEY_SELECTED_NAME, spec.displayName)
            .apply()
    }

    fun saveProxyMode(context: Context, packageName: String, modeId: String) {
        MpayBridgeSession.prefs(context).edit().putString("proxy_mode_$packageName", modeId).apply()
    }

    fun saveDeepLinkOverride(context: Context, packageName: String, value: String) {
        MpayBridgeSession.prefs(context).edit().putString("proxy_deeplink_$packageName", value).apply()
    }

    fun clearDeepLinkOverride(context: Context, packageName: String) {
        MpayBridgeSession.prefs(context).edit().remove("proxy_deeplink_$packageName").apply()
    }

    fun hydrateUiState(
        context: Context,
        currentState: BridgeUiState,
        updateStatusMessage: Boolean,
    ): BridgeUiState {
        val current = currentState.currentGame
        if (current == null) {
            return currentState.copy(
                detectedGameId = null,
                submittedCurrent = false,
                unconfirmedCurrent = false,
                safAuthorized = false,
                deepLinkOverride = "",
                statusMessage = if (updateStatusMessage && !currentState.busy) "请先选择目标网易游戏。" else currentState.statusMessage,
                statusTone = if (updateStatusMessage && !currentState.busy) StatusTone.Neutral else currentState.statusTone,
            )
        }

        val pkg = current.spec.packageName
        val gameName = current.spec.displayName
        val p = MpayBridgeSession.prefs(context)
        val detectedGid = p.getString("last_game_id_$pkg", null)
        val stateForCurrentPkg = p.getString("state_package", null) == pkg
        val state = if (stateForCurrentPkg) (p.getString("state", "") ?: "") else ""
        val currentOpMatches = p.getString("operation", "new") == p.getString("completed_operation", "old")
        val submittedCurrent = state == "submitted" && currentOpMatches
        val unconfirmedCurrent = state == "unconfirmed" && currentOpMatches
        val mode = SeedStorage.getTransportMode(context, pkg)
        val nonEmptyToken = SeedStorage.isNonEmptyTokenEnabled(context, pkg)
        val rememberAccount = SeedStorage.isRememberAccountEnabled(context, pkg)
        val safAuthorized = SeedStorage.hasValidDirectoryGrant(context, pkg)

        val gameKey = GameChannelCatalog.resolveGameIdForPackage(context, pkg, detectedGid ?: currentState.effectiveGameId)
        val savedQrAccounts = ChannelStore.listSavedQrAccounts(context, gameKey)
        val savedProxyMode = ProxyTargetMode.fromId(p.getString("proxy_mode_$pkg", null), savedQrAccounts)
        val savedDeepLink = p.getString("proxy_deeplink_$pkg", "").orEmpty()

        var message = currentState.statusMessage
        var tone = currentState.statusTone

        if (updateStatusMessage && !currentState.busy) {
            if (currentState.engineTab == BridgeEngineTab.LOCAL_PROXY) {
                val rt = currentState.proxyRuntime
                if (rt.running) {
                    message = "本地代理运行中 (127.0.0.1:${rt.port})，当前模式：${savedProxyMode.displayName}。"
                    tone = StatusTone.Success
                } else {
                    message = "选择官服或渠道服模式，强停「$gameName」后点「启动代理并冷启游戏」。"
                    tone = StatusTone.Neutral
                }
            } else {
                when {
                    submittedCurrent -> {
                        message = "准备完成，回「$gameName」点「切换账号」重登即可。"
                        tone = StatusTone.Success
                    }

                    unconfirmedCurrent -> {
                        message = "请求已发送（无独立回调），回「$gameName」点「切换账号」重登核对即可。"
                        tone = StatusTone.Warning
                    }

                    state == "failed" -> {
                        message = p.getString("last_error", "操作未完成，请重试。") ?: "操作未完成，请重试。"
                        tone = StatusTone.Error
                    }

                    state == "preparing" -> {
                        message = "操作未完成；若已离开网页，请关闭网页后重试。"
                        tone = StatusTone.Warning
                    }

                    else -> {
                        message = "先在「$gameName」登录账号，再点下方按钮一键准备。"
                        tone = StatusTone.Neutral
                    }
                }
            }
        }

        return currentState.copy(
            detectedGameId = detectedGid,
            submittedCurrent = submittedCurrent,
            unconfirmedCurrent = unconfirmedCurrent,
            transportMode = mode,
            nonEmptyToken = nonEmptyToken,
            rememberAccount = rememberAccount,
            safAuthorized = safAuthorized,
            proxyMode = savedProxyMode,
            deepLinkOverride = savedDeepLink,
            savedQrAccounts = savedQrAccounts,
            statusMessage = message,
            statusTone = tone,
        )
    }
}
