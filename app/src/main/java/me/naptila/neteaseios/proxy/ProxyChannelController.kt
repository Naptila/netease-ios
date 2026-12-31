package me.naptila.neteaseios.proxy

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.naptila.neteaseios.MainPreferences
import me.naptila.neteaseios.channel.AppUpdateOffer
import me.naptila.neteaseios.channel.CatalogSyncResult
import me.naptila.neteaseios.channel.ChannelAccountSummary
import me.naptila.neteaseios.channel.ChannelAuthKind
import me.naptila.neteaseios.channel.ChannelSessionManager
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.ChannelVerifyResult
import me.naptila.neteaseios.channel.GameChannelCatalog
import me.naptila.neteaseios.channel.provider.GuopanChannelProvider
import me.naptila.neteaseios.channel.provider.OppoChannelProvider
import me.naptila.neteaseios.channel.provider.UcChannelProvider
import me.naptila.neteaseios.channel.provider.VivoChannelProvider
import me.naptila.neteaseios.channel.ui.ChannelWebLoginActivity
import me.naptila.neteaseios.ui.BridgeUiState
import me.naptila.neteaseios.ui.StatusTone
import me.naptila.neteaseios.ui.dialog.ActiveConfigEditor
import me.naptila.neteaseios.ui.dialog.ActiveQrDialog
import me.naptila.neteaseios.ui.dialog.ActiveSmsDialog

internal class ProxyChannelController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val readState: () -> BridgeUiState,
    private val updateState: ((BridgeUiState) -> BridgeUiState) -> Unit,
    private val showMessage: (String, StatusTone) -> Unit,
    private val launchWebLogin: (Intent) -> Unit,
    private val requestNotificationPermission: () -> Unit,
    private val hideClassicOverlay: () -> Unit,
) {
    var activeQrDialog by mutableStateOf<ActiveQrDialog?>(null)
    var activeSmsDialog by mutableStateOf<ActiveSmsDialog?>(null)
    var activeConfigEditor by mutableStateOf<ActiveConfigEditor?>(null)
    var appUpdateOffer by mutableStateOf<AppUpdateOffer?>(null)

    private var pendingLaunchAfterNotifPermission: Boolean = false
    private var pendingEnableOverlayAfterPermission: Boolean = false

    fun onNotificationPermissionResult() {
        if (pendingLaunchAfterNotifPermission) {
            pendingLaunchAfterNotifPermission = false
            performStartProxyAndLaunch()
        }
    }

    fun onResumeOverlaySync(): Triple<Boolean, Boolean, Boolean> {
        val hasOverlayPerm = MpayProxyService.hasOverlayPermission(context)
        var overlayEnabled = MpayProxyService.isOverlayEnabled(context)
        var overlayGrantedNow = false
        if (pendingEnableOverlayAfterPermission) {
            pendingEnableOverlayAfterPermission = false
            if (hasOverlayPerm) {
                overlayEnabled = true
                MpayProxyService.setOverlayEnabled(context, true)
                MpayProxyService.syncOverlayIfRunning(context)
                overlayGrantedNow = true
            }
        } else if (overlayEnabled && hasOverlayPerm) {
            MpayProxyService.syncOverlayIfRunning(context)
        }
        return Triple(overlayEnabled, hasOverlayPerm, overlayGrantedNow)
    }

    fun inspectProxyTargetAsync(packageName: String) {
        updateState { it.copy(expiredChannels = emptySet(), verifyingChannel = null, verifyingSavedQrId = null) }
        scope.launch {
            val inspection = withContext(Dispatchers.IO) {
                AppManifestInspector.inspect(context, packageName)
            }
            if (readState().currentGame?.spec?.packageName != packageName) return@launch
            updateState { it.copy(proxyInspection = inspection) }
            refreshChannelState()
            syncRunningProxyTargetIfNeeded()
        }
    }

    fun currentGameKey(): String? {
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName ?: return null
        return GameChannelCatalog.resolveGameIdForPackage(context, pkg, state.effectiveGameId)
    }

    fun refreshChannelState() {
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName
        if (pkg == null) {
            updateState {
                it.copy(
                    configuredChannels = emptySet(),
                    channelAccounts = emptyMap(),
                    savedQrAccounts = emptyList(),
                )
            }
            return
        }
        val detectedGid = state.effectiveGameId
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(context, pkg, detectedGid)
        val configured = GameChannelCatalog.supportedChannelsFor(context, pkg, detectedGid)
        val accounts = LinkedHashMap<ChannelType, ChannelAccountSummary>()
        for (ch in ChannelType.entries) {
            accounts[ch] = ChannelStore.summarizeAccount(context, gameKey, ch)
        }
        val savedQr = ChannelStore.listSavedQrAccounts(context, gameKey)
        val resolvedMode = when (val curMode = state.proxyMode) {
            is ProxyTargetMode.SavedQr -> {
                val matched = savedQr.firstOrNull { it.id == curMode.recordId }
                if (matched != null) {
                    ProxyTargetMode.SavedQr(matched.id, matched.loginChannel, matched.displayLabel)
                } else {
                    MainPreferences.saveProxyMode(context, pkg, ProxyTargetMode.OfficialAndroid.id)
                    ProxyTargetMode.OfficialAndroid
                }
            }
            else -> curMode
        }
        updateState {
            it.copy(
                configuredChannels = configured,
                channelAccounts = accounts,
                savedQrAccounts = savedQr,
                proxyMode = resolvedMode,
            )
        }
    }

    fun selectProxyMode(mode: ProxyTargetMode) {
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        if (mode is ProxyTargetMode.Channel) {
            val ch = mode.channelType
            val account = state.channelAccounts[ch]
            if (account == null || !account.loggedIn) {
                startChannelLogin(ch)
                return
            }
        }
        MainPreferences.saveProxyMode(context, pkg, mode.id)
        updateState { it.copy(proxyMode = mode) }
        syncRunningProxyTargetIfNeeded()
        val running = readState().proxyRuntime.running
        val tip = when (mode) {
            is ProxyTargetMode.Channel ->
                if (running) "已切换为「${mode.displayName}」：若游戏已通过代理启动，回游戏点「扫码登录」即可切换；否则强停后冷启。"
                else "已切换为「${mode.displayName}」，强停目标游戏后冷启即可登录。"
            is ProxyTargetMode.SavedQr ->
                if (running) "已切换为「${mode.label}」：回游戏点「扫码登录」即可免扫码直进（如已过期请切回官服重扫）。"
                else "已切换为「${mode.label}」，冷启游戏后点「扫码登录」即可免扫码直进。"
            ProxyTargetMode.OfficialIos ->
                if (running) "已切换为「iOS 官服」：若游戏已通过代理启动，回游戏「切换账号」重选同一账号即可切到 iOS，无需删号。"
                else "已切换为「iOS 官服」，强停目标游戏后冷启生效。"
            ProxyTargetMode.OfficialAndroid ->
                if (running) "已切换为「安卓官服」：若游戏已通过代理启动，回游戏「切换账号」重选同一账号即可切到安卓，无需删号。"
                else "已切换为「安卓官服」，强停目标游戏后冷启生效。"
        }
        showMessage(tip, StatusTone.Success)
    }

    fun startChannelLogin(channel: ChannelType) {
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        val detectedGid = state.effectiveGameId
        val config = GameChannelCatalog.resolveConfig(context, pkg, detectedGid, channel)
        if (config == null || !config.isConfigured()) {
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                openChannelConfigEditor(channel)
                showMessage("请先填写「${channel.displayName}」所需渠道参数。", StatusTone.Warning)
            } else {
                showMessage("当前游戏暂不支持「${channel.displayName}」。", StatusTone.Warning)
            }
            return
        }
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(context, pkg, detectedGid)
        when (channel.authKind) {
            ChannelAuthKind.WEBVIEW -> {
                launchWebLogin(
                    ChannelWebLoginActivity.createIntent(
                        context = context,
                        channel = channel,
                        packageName = pkg,
                        detectedGameId = detectedGid,
                    ),
                )
            }
            ChannelAuthKind.QR_TEXT, ChannelAuthKind.QR_WEB, ChannelAuthKind.QR_IMAGE -> {
                activeQrDialog = ActiveQrDialog(channel = channel, gameKey = gameKey, config = config)
            }
            ChannelAuthKind.SMS -> {
                activeSmsDialog = ActiveSmsDialog(channel = channel, gameKey = gameKey, config = config)
            }
        }
    }

    fun openQrSameDeviceWeb(channel: ChannelType, webUrl: String) {
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName
        val gid = state.effectiveGameId
        activeQrDialog = null
        if (!pkg.isNullOrBlank()) {
            val useQrPollingWeb = channel == ChannelType.HUAWEI || channel == ChannelType.HONOR
            launchWebLogin(
                ChannelWebLoginActivity.createIntent(
                    context = context,
                    channel = channel,
                    packageName = pkg,
                    detectedGameId = gid,
                    qrWebUrl = if (useQrPollingWeb) webUrl else null,
                ),
            )
        }
    }

    fun onChannelLoginSucceeded(channel: ChannelType, nick: String) {
        val pkg = readState().currentGame?.spec?.packageName
        if (pkg != null) {
            MainPreferences.saveProxyMode(context, pkg, channel.id)
        }
        updateState {
            it.copy(
                proxyMode = ProxyTargetMode.Channel(channel),
                expiredChannels = it.expiredChannels - channel,
            )
        }
        refreshChannelState()
        syncRunningProxyTargetIfNeeded()
        val label = if (nick.isNotBlank()) "（$nick）" else ""
        showMessage(
            "「${channel.displayName}」登录成功$label，已设为当前模式；强停目标游戏后冷启即可自动登录。",
            StatusTone.Success,
        )
    }

    fun selectChannelAccount(channel: ChannelType, accountId: String) {
        val gameKey = currentGameKey() ?: return
        val ok = ChannelStore.selectAccount(context, gameKey, channel, accountId)
        if (!ok) return
        val summary = ChannelStore.summarizeAccount(context, gameKey, channel)
        updateState { it.copy(expiredChannels = it.expiredChannels - channel) }
        refreshChannelState()
        syncRunningProxyTargetIfNeeded()
        val running = readState().proxyRuntime.running
        val suffix = if (running) "，回游戏点「扫码登录」即可切换。" else "，冷启游戏后点「扫码登录」生效。"
        showMessage("已切换「${channel.shortName}」账号为「${summary.nick}」$suffix", StatusTone.Success)
    }

    fun removeChannelAccount(channel: ChannelType, accountId: String) {
        val gameKey = currentGameKey() ?: return
        val removed = ChannelStore.removeAccount(context, gameKey, channel, accountId)
        if (!removed) return
        val summary = ChannelStore.summarizeAccount(context, gameKey, channel)
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName
        if (!summary.loggedIn && (state.proxyMode as? ProxyTargetMode.Channel)?.channelType == channel && pkg != null) {
            MainPreferences.saveProxyMode(context, pkg, ProxyTargetMode.OfficialAndroid.id)
            updateState {
                it.copy(
                    proxyMode = ProxyTargetMode.OfficialAndroid,
                    expiredChannels = it.expiredChannels - channel,
                )
            }
        } else {
            updateState { it.copy(expiredChannels = it.expiredChannels - channel) }
        }
        refreshChannelState()
        syncRunningProxyTargetIfNeeded()
        val msg = if (summary.loggedIn) {
            "已移除账号，当前「${channel.shortName}」已切换为「${summary.nick}」。"
        } else {
            "已移除「${channel.displayName}」登录凭据。"
        }
        showMessage(msg, StatusTone.Neutral)
    }

    fun removeSavedQrAccount(recordId: String) {
        val gameKey = currentGameKey() ?: return
        val removed = ChannelStore.removeSavedQrAccount(context, gameKey, recordId)
        if (!removed) return
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName
        if ((state.proxyMode as? ProxyTargetMode.SavedQr)?.recordId == recordId && pkg != null) {
            MainPreferences.saveProxyMode(context, pkg, ProxyTargetMode.OfficialAndroid.id)
            updateState { it.copy(proxyMode = ProxyTargetMode.OfficialAndroid) }
        }
        refreshChannelState()
        syncRunningProxyTargetIfNeeded()
        showMessage("已移除该条扫码缓存。", StatusTone.Neutral)
    }

    fun verifySavedQrAccount(recordId: String) {
        val state = readState()
        if (state.verifyingChannel != null || state.verifyingSavedQrId != null) return
        val pkg = state.currentGame?.spec?.packageName ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        val target = state.savedQrAccounts.firstOrNull { it.id == recordId } ?: return
        val gameKey = currentGameKey() ?: return
        updateState { it.copy(verifyingSavedQrId = recordId) }
        showMessage("正在检测并续期「${target.displayLabel}」...", StatusTone.Neutral)

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                SavedQrRenewal.verifyAndRefresh(context, pkg, gameKey, recordId)
            }
            if (readState().currentGame?.spec?.packageName != pkg) {
                updateState { it.copy(verifyingSavedQrId = null) }
                return@launch
            }
            updateState { it.copy(verifyingSavedQrId = null) }
            refreshChannelState()
            when (result) {
                is ChannelVerifyResult.Valid -> {
                    syncRunningProxyTargetIfNeeded()
                    showMessage("「${target.displayLabel}」凭证有效，已滚动续期。", StatusTone.Success)
                }
                is ChannelVerifyResult.Expired -> {
                    showMessage("「${target.displayLabel}」${result.message}。", StatusTone.Warning)
                }
                is ChannelVerifyResult.NetworkError -> {
                    showMessage("「${target.displayLabel}」检测失败：${result.message}。", StatusTone.Warning)
                }
            }
        }
    }

    fun verifyChannelSession(channel: ChannelType) {
        val state = readState()
        if (state.verifyingChannel != null) return
        val pkg = state.currentGame?.spec?.packageName ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        val summary = state.channelAccounts[channel]
        if (summary == null || !summary.loggedIn) {
            showMessage("「${channel.shortName}」尚未登录。", StatusTone.Warning)
            return
        }
        val detectedGid = state.effectiveGameId
        val config = GameChannelCatalog.resolveConfig(context, pkg, detectedGid, channel)
        if (config == null || !config.isConfigured()) {
            showMessage("当前游戏缺少「${channel.displayName}」参数配置。", StatusTone.Warning)
            return
        }
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(context, pkg, detectedGid)
        val expectedAccountId = summary.activeAccountId
        updateState { it.copy(verifyingChannel = channel) }
        showMessage("正在检测并刷新「${channel.shortName}」凭证...", StatusTone.Neutral)

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                ChannelSessionManager.verifySession(context, gameKey, config)
            }
            if (readState().currentGame?.spec?.packageName != pkg) {
                updateState { it.copy(verifyingChannel = null) }
                return@launch
            }
            val latestSummary = ChannelStore.summarizeAccount(context, gameKey, channel)
            if (!latestSummary.loggedIn || latestSummary.activeAccountId != expectedAccountId) {
                updateState { it.copy(verifyingChannel = null) }
                refreshChannelState()
                return@launch
            }
            when (result) {
                is ChannelVerifyResult.Valid -> {
                    updateState {
                        it.copy(
                            verifyingChannel = null,
                            expiredChannels = it.expiredChannels - channel,
                        )
                    }
                    refreshChannelState()
                    syncRunningProxyTargetIfNeeded()
                    val refreshedSummary = ChannelStore.summarizeAccount(context, gameKey, channel)
                    val label = result.nick.ifBlank { refreshedSummary.nick }
                    val nickSuffix = if (label.isNotBlank()) "（$label）" else ""
                    val msg = if (refreshedSummary.subAccounts.isNotEmpty()) {
                        "「${channel.shortName}」$nickSuffix 凭证有效，已同步 ${refreshedSummary.subAccounts.size} 个小号。"
                    } else {
                        "「${channel.shortName}」$nickSuffix 凭证有效，已自动续期。"
                    }
                    showMessage(msg, StatusTone.Success)
                }
                is ChannelVerifyResult.Expired -> {
                    updateState {
                        it.copy(
                            verifyingChannel = null,
                            expiredChannels = it.expiredChannels + channel,
                        )
                    }
                    refreshChannelState()
                    showMessage("「${channel.shortName}」${result.message}。", StatusTone.Warning)
                }
                is ChannelVerifyResult.NetworkError -> {
                    updateState { it.copy(verifyingChannel = null) }
                    showMessage("「${channel.shortName}」检测失败：${result.message}。", StatusTone.Warning)
                }
            }
        }
    }

    fun openChannelConfigEditor(channel: ChannelType) {
        if (!ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) return
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName ?: return
        activeConfigEditor = ActiveConfigEditor(
            packageName = pkg,
            detectedGameId = state.effectiveGameId,
            channel = channel,
        )
    }

    fun selectChannelSubAccount(channel: ChannelType, subId: String) {
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName ?: return
        val detectedGid = state.effectiveGameId
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(context, pkg, detectedGid)
        if (channel == ChannelType.OPPO) {
            val ok = OppoChannelProvider.selectSubAccount(context, gameKey, subId)
            refreshChannelState()
            syncRunningProxyTargetIfNeeded()
            if (ok) {
                showMessage("已切换 OPPO 小号，重新冷启或点扫码登录生效。", StatusTone.Success)
            } else {
                showMessage("切换 OPPO 小号失败，请重新登录 OPPO 账号。", StatusTone.Warning)
            }
            return
        }
        if (channel == ChannelType.GUOPAN) {
            val ok = GuopanChannelProvider.selectSubAccount(context, gameKey, subId)
            refreshChannelState()
            syncRunningProxyTargetIfNeeded()
            if (ok) {
                showMessage("已切换果盘小号，重新冷启或点扫码登录生效。", StatusTone.Success)
            } else {
                showMessage("切换果盘小号失败，请重新登录果盘账号。", StatusTone.Warning)
            }
            return
        }
        if (channel == ChannelType.VIVO) {
            val config = GameChannelCatalog.resolveConfig(context, pkg, detectedGid, ChannelType.VIVO) ?: return
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        VivoChannelProvider.selectSubAccount(context, gameKey, config, subId)
                    }.getOrDefault(false)
                }
                refreshChannelState()
                syncRunningProxyTargetIfNeeded()
                if (ok) {
                    showMessage("已切换 VIVO 小号，重新冷启或点扫码登录生效。", StatusTone.Success)
                } else {
                    showMessage("切换 VIVO 小号失败，请重新登录 VIVO 账号。", StatusTone.Warning)
                }
            }
            return
        }
        if (channel == ChannelType.UC) {
            val config = GameChannelCatalog.resolveConfig(context, pkg, detectedGid, ChannelType.UC) ?: return
            showMessage("正在切换九游小号...", StatusTone.Neutral)
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    UcChannelProvider.switchSubAccount(context, gameKey, config, subId)
                }
                result.onSuccess {
                    updateState { it.copy(expiredChannels = it.expiredChannels - ChannelType.UC) }
                    refreshChannelState()
                    syncRunningProxyTargetIfNeeded()
                    showMessage("已切换九游小号，重新冷启或点扫码登录生效。", StatusTone.Success)
                }.onFailure { err ->
                    refreshChannelState()
                    showMessage("切换九游小号失败：${err.message ?: "请重新登录九游账号"}。", StatusTone.Warning)
                }
            }
        }
    }

    fun updateDeepLinkOverride(value: String) {
        val pkg = readState().currentGame?.spec?.packageName ?: return
        val trimmed = value.trim()
        MainPreferences.saveDeepLinkOverride(context, pkg, trimmed)
        updateState { it.copy(deepLinkOverride = trimmed) }
    }

    fun resetDeepLinkOverride() {
        val pkg = readState().currentGame?.spec?.packageName ?: return
        MainPreferences.clearDeepLinkOverride(context, pkg)
        updateState { it.copy(deepLinkOverride = "") }
    }

    fun toggleProxyQrPersist(enabled: Boolean) {
        MainPreferences.saveProxyQrPersist(context, enabled)
        updateState { it.copy(proxyQrPersist = enabled) }
        syncRunningProxyTargetIfNeeded()
    }

    fun toggleProxyOverlay(enabled: Boolean) {
        if (enabled) {
            if (!MpayProxyService.hasOverlayPermission(context)) {
                pendingEnableOverlayAfterPermission = true
                updateState { it.copy(hasOverlayPermission = false) }
                showMessage("请授予「显示在其他应用上层」悬浮窗权限，返回后将自动开启。", StatusTone.Warning)
                MpayProxyService.openOverlayPermissionSettings(context)
                return
            }
            MpayProxyService.setOverlayEnabled(context, true)
            updateState { it.copy(proxyOverlayEnabled = true, hasOverlayPermission = true) }
            MpayProxyService.syncOverlayIfRunning(context)
            showMessage("已开启悬浮窗防冻结，代理运行期间将显示悬浮球。", StatusTone.Success)
        } else {
            pendingEnableOverlayAfterPermission = false
            MpayProxyService.setOverlayEnabled(context, false)
            updateState { it.copy(proxyOverlayEnabled = false) }
            hideClassicOverlay()
            MpayProxyService.syncOverlayIfRunning(context)
            showMessage("已关闭悬浮窗防冻结。", StatusTone.Neutral)
        }
    }

    fun syncRunningProxyTargetIfNeeded() {
        val target = buildActiveProxyTarget() ?: return
        MpayProxyService.updateTargetIfRunning(context, target)
    }

    fun startProxyAndLaunchWithPermissionCheck() {
        val state = readState()
        val current = state.currentGame ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        val mode = state.proxyMode
        if (mode is ProxyTargetMode.Channel) {
            val summary = state.channelAccounts[mode.channelType]
            if (summary == null || !summary.loggedIn) {
                startChannelLogin(mode.channelType)
                return
            }
        }
        if (state.effectiveDeepLinkUri.isBlank()) {
            val msg = if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                "未检测到「${current.spec.displayName}」的深链地址，请展开「深链与调试设置」手动填写，或改用「经典模式」。"
            } else {
                "「${current.spec.displayName}」暂不支持代理模式，请改用「经典模式」。"
            }
            showMessage(msg, StatusTone.Warning)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingLaunchAfterNotifPermission = true
            requestNotificationPermission()
            return
        }
        performStartProxyAndLaunch()
    }

    fun performStartProxyAndLaunch() {
        val state = readState()
        val current = state.currentGame ?: return
        val target = buildActiveProxyTarget() ?: return
        val deepLinkUri = state.effectiveDeepLinkUri
        if (deepLinkUri.isBlank()) {
            showMessage(
                if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) "请先在「深链与调试设置」中填写目标游戏的深链地址。"
                else "「${current.spec.displayName}」暂不支持代理模式，请改用「经典模式」。",
                StatusTone.Warning,
            )
            return
        }
        runCatching {
            val port = MpayProxyService.ensureStarted(context, target)
            DeepLinkLauncher.launchColdStart(
                context = context,
                packageName = current.spec.packageName,
                deepLinkActivityName = state.proxyInspection?.deepLinkActivityName,
                baseDeepLinkUri = deepLinkUri,
                port = port,
                mode = target.mode,
            )
            showMessage(
                "代理已启动 (:$port)，正在冷启「${current.spec.displayName}」(${target.mode.displayName})。",
                StatusTone.Success,
            )
        }.onFailure { err ->
            ProxyLog.add("冷启拉起失败: ${err.message}")
            showMessage(
                "拉起「${current.spec.displayName}」失败：${err.message ?: "请检查深链 URI 或改用经典模式"}",
                StatusTone.Error,
            )
        }
    }

    fun stopProxy() {
        MpayProxyService.stopProxy(context)
        showMessage("已停止本地 MPay 代理服务。", StatusTone.Neutral)
    }

    fun openTargetForceStopSettings() {
        val pkg = readState().currentGame?.spec?.packageName ?: return
        runCatching {
            DeepLinkLauncher.openAppDetailsSettings(context, pkg)
        }.onFailure {
            showMessage("无法打开目标应用设置页。", StatusTone.Warning)
        }
    }

    fun dismissUpdateOffer() {
        if (appUpdateOffer?.forceUpdate == true) return
        appUpdateOffer = null
    }

    fun openUpdateRelease(offer: AppUpdateOffer) {
        if (!offer.forceUpdate) {
            appUpdateOffer = null
        }
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(offer.releaseUrl)))
        }.onFailure {
            showMessage("无法打开浏览器，请手动访问 GitHub 获取更新。", StatusTone.Warning)
        }
    }

    fun openUpdateMirror(offer: AppUpdateOffer) {
        val url = offer.mirrorUrl
        if (url.isBlank()) return
        if (!offer.forceUpdate) {
            appUpdateOffer = null
        }
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            showMessage("无法打开浏览器，请手动访问镜像站获取更新。", StatusTone.Warning)
        }
    }

    fun syncChannelCatalogSilently() {
        scope.launch {
            val (catalogResult, updateOffer) = withContext(Dispatchers.IO) {
                val sync = GameChannelCatalog.syncFromCloud(context)
                val remoteMeta = when (sync) {
                    is CatalogSyncResult.Updated -> sync.meta
                    is CatalogSyncResult.UpToDate -> sync.meta
                    is CatalogSyncResult.Failed -> GameChannelCatalog.currentMeta(context)
                }
                val offer = GameChannelCatalog.checkAppUpdate(context, remoteMeta)
                sync to offer
            }
            if (catalogResult is CatalogSyncResult.Updated) {
                refreshChannelState()
            }
            if (updateOffer != null) {
                appUpdateOffer = updateOffer
            }
        }
    }

    private fun buildActiveProxyTarget(): ActiveProxyTarget? {
        val state = readState()
        val pkg = state.currentGame?.spec?.packageName ?: return null
        val detectedGid = state.effectiveGameId
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(context, pkg, detectedGid)
        return ActiveProxyTarget(
            packageName = pkg,
            gameKey = gameKey,
            detectedGameId = detectedGid,
            mode = state.proxyMode,
            persistQrLogin = state.proxyQrPersist,
        )
    }
}
