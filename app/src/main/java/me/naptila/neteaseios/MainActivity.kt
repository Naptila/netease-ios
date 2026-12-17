package me.naptila.neteaseios

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.naptila.neteaseios.bridge.BridgeProtocol
import me.naptila.neteaseios.bridge.DirectoryAccessRequired
import me.naptila.neteaseios.bridge.GameSpec
import me.naptila.neteaseios.bridge.GameTarget
import me.naptila.neteaseios.bridge.InstalledGame
import me.naptila.neteaseios.bridge.MpayBridgeSession
import me.naptila.neteaseios.bridge.SeedStorage
import me.naptila.neteaseios.bridge.SeedStorageException
import me.naptila.neteaseios.bridge.SeedTransportMode
import me.naptila.neteaseios.channel.AppUpdateOffer
import me.naptila.neteaseios.channel.CatalogSyncResult
import me.naptila.neteaseios.channel.ChannelAccountSummary
import me.naptila.neteaseios.channel.ChannelAuthKind
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog
import me.naptila.neteaseios.channel.provider.OppoChannelProvider
import me.naptila.neteaseios.channel.provider.VivoChannelProvider
import me.naptila.neteaseios.channel.ui.ChannelWebLoginActivity
import me.naptila.neteaseios.proxy.ActiveProxyTarget
import me.naptila.neteaseios.proxy.AppManifestInspector
import me.naptila.neteaseios.proxy.ClassicPrepareOverlay
import me.naptila.neteaseios.proxy.DeepLinkLauncher
import me.naptila.neteaseios.proxy.MpayProxyService
import me.naptila.neteaseios.proxy.ProxyDebugFlags
import me.naptila.neteaseios.proxy.ProxyLog
import me.naptila.neteaseios.proxy.ProxyTargetMode
import me.naptila.neteaseios.ui.BridgeEngineTab
import me.naptila.neteaseios.ui.BridgeScreen
import me.naptila.neteaseios.ui.BridgeUiState
import me.naptila.neteaseios.ui.ChannelConfigEditorDialog
import me.naptila.neteaseios.ui.QrChannelLoginDialog
import me.naptila.neteaseios.ui.StatusTone
import me.naptila.neteaseios.ui.UcSmsLoginDialog
import me.naptila.neteaseios.ui.theme.NeteaseiosTheme

/** Generic NetEase iOS & Android third-party channel login helper. */
class MainActivity : ComponentActivity() {

    private var uiState by mutableStateOf(BridgeUiState())
    private var session: MpayBridgeSession? = null
    private var classicOverlay: ClassicPrepareOverlay? = null
    private var directorySpec: GameSpec? = null
    private var resumePrepareAfterGrant: Boolean = false
    private var pendingLaunchAfterNotifPermission: Boolean = false
    private var pendingEnableOverlayAfterPermission: Boolean = false

    private data class ActiveQrDialog(
        val channel: ChannelType,
        val gameKey: String,
        val config: ChannelConfig,
    )

    private data class ActiveUcDialog(
        val gameKey: String,
        val config: ChannelConfig,
    )

    private data class ActiveConfigEditor(
        val packageName: String,
        val detectedGameId: String?,
        val channel: ChannelType,
    )

    private var activeQrDialog by mutableStateOf<ActiveQrDialog?>(null)
    private var activeUcDialog by mutableStateOf<ActiveUcDialog?>(null)
    private var activeConfigEditor by mutableStateOf<ActiveConfigEditor?>(null)
    private var appUpdateOffer by mutableStateOf<AppUpdateOffer?>(null)

    private val directoryPicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val spec = directorySpec
            val shouldResumePrepare = resumePrepareAfterGrant
            directorySpec = null
            resumePrepareAfterGrant = false

            val uri = result.data?.data
            if (spec == null || result.resultCode != RESULT_OK || uri == null) {
                if (shouldResumePrepare) {
                    complete("未授权目录，本次准备已取消。", StatusTone.Warning)
                } else {
                    complete("已取消目录授权。", StatusTone.Neutral)
                }
            } else {
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            SeedStorage.saveDirectoryGrant(
                                context = this@MainActivity,
                                packageName = spec.packageName,
                                uri = uri,
                                flags = result.data?.flags ?: 0
                            )
                        }
                        uiState = uiState.copy(busy = false)
                        refreshFromPrefs(updateStatusMessage = false)

                        if (shouldResumePrepare) {
                            if (uiState.currentGame?.spec?.packageName == spec.packageName) {
                                beginPrepare()
                            } else {
                                showMessage("已保存目录授权，请重新选择目标游戏。", StatusTone.Warning)
                            }
                        } else {
                            showMessage("已保存「${spec.displayName}」目录授权。", StatusTone.Success)
                        }
                    } catch (e: Exception) {
                        val msg = if (e is SeedStorageException) {
                            e.message.orEmpty().ifBlank { "目录授权失败，请重试。" }
                        } else {
                            "目录授权失败，请重试。"
                        }
                        complete(msg, StatusTone.Warning)
                    }
                }
            }
        }

    private val webLoginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val chId = result.data?.getStringExtra(ChannelWebLoginActivity.EXTRA_CHANNEL_ID)
                val nick = result.data?.getStringExtra(ChannelWebLoginActivity.EXTRA_NICK).orEmpty()
                val channel = ChannelType.fromId(chId)
                if (channel != null) {
                    onChannelLoginSucceeded(channel, nick)
                } else {
                    refreshChannelState()
                }
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            if (pendingLaunchAfterNotifPermission) {
                pendingLaunchAfterNotifPermission = false
                performStartProxyAndLaunch()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        MpayBridgeSession.cleanup(this)
        val savedGame = loadSavedGameSpec()?.let { GameTarget.inspect(this, it, loadIcon = true) }
        val savedTab = when (MpayBridgeSession.prefs(this).getString("engine_tab", null)) {
            BridgeEngineTab.GM_BRIDGE.name -> BridgeEngineTab.GM_BRIDGE
            else -> BridgeEngineTab.LOCAL_PROXY
        }

        val savedQrPersist = MpayBridgeSession.prefs(this).getBoolean("proxy_qr_persist", false)
        val savedOverlayEnabled = MpayProxyService.isOverlayEnabled(this)
        val hasOverlayPerm = MpayProxyService.hasOverlayPermission(this)

        uiState = uiState.copy(
            engineTab = savedTab,
            currentGame = savedGame,
            proxyQrPersist = savedQrPersist,
            proxyOverlayEnabled = savedOverlayEnabled,
            hasOverlayPermission = hasOverlayPerm,
        )
        savedInstanceState?.getString("directory_package")?.let { pkg ->
            if (BridgeProtocol.isValidPackageName(pkg)) {
                directorySpec = GameSpec(pkg, savedInstanceState.getString("directory_name") ?: pkg)
                resumePrepareAfterGrant = savedInstanceState.getBoolean("directory_resume_prepare", false)
                uiState = uiState.copy(busy = true)
            }
        }
        refreshFromPrefs(updateStatusMessage = true)
        savedGame?.spec?.packageName?.let { inspectProxyTargetAsync(it) }
        loadInstalledAppsAsync()
        syncChannelCatalogSilently()

        lifecycleScope.launch {
            MpayProxyService.runtimeState.collect { rt ->
                val syncedMode = if (
                    rt.running &&
                    rt.target != null &&
                    rt.target.packageName == uiState.currentGame?.spec?.packageName
                ) {
                    rt.target.mode
                } else {
                    uiState.proxyMode
                }
                uiState = uiState.copy(proxyRuntime = rt, proxyMode = syncedMode)
            }
        }

        setContent {
            val proxyLogs by ProxyLog.entries.collectAsState()

            NeteaseiosTheme {
                BridgeScreen(
                    state = uiState,
                    proxyLogs = proxyLogs,
                    onSelectEngineTab = ::selectEngineTab,
                    onOpenGame = ::openTargetGame,
                    onSelectInstalledGame = ::selectInstalledGame,
                    onRefreshApps = ::loadInstalledAppsAsync,
                    onSelectTransportMode = ::selectTransportMode,
                    onToggleNonEmptyToken = ::toggleNonEmptyToken,
                    onToggleRememberAccount = ::toggleRememberAccount,
                    onAuthorizeSafDirectory = ::authorizeCurrentGameDirectory,
                    onPrepareIosLogin = ::beginPrepare,
                    onSelectProxyMode = ::selectProxyMode,
                    onToggleProxyQrPersist = ::toggleProxyQrPersist,
                    onToggleProxyOverlay = ::toggleProxyOverlay,
                    onLoginChannel = ::startChannelLogin,
                    onClearChannel = ::clearChannelCredential,
                    onEditChannelConfig = ::openChannelConfigEditor,
                    onSelectChannelSubAccount = ::selectChannelSubAccount,
                    onUpdateDeepLinkOverride = ::updateDeepLinkOverride,
                    onResetDeepLinkOverride = ::resetDeepLinkOverride,
                    onStartAndLaunchGame = ::startProxyAndLaunchWithPermissionCheck,
                    onStopProxy = ::stopProxy,
                    onOpenForceStopSettings = ::openTargetForceStopSettings,
                    onClearProxyLogs = { ProxyLog.clear() },
                )

                activeQrDialog?.let { dlg ->
                    QrChannelLoginDialog(
                        channel = dlg.channel,
                        gameKey = dlg.gameKey,
                        config = dlg.config,
                        onDismiss = { activeQrDialog = null },
                        onOpenSameDeviceWeb = { webUrl ->
                            val pkg = uiState.currentGame?.spec?.packageName
                            val gid = uiState.effectiveGameId
                            activeQrDialog = null
                            if (!pkg.isNullOrBlank()) {
                                webLoginLauncher.launch(
                                    ChannelWebLoginActivity.createIntent(
                                        context = this@MainActivity,
                                        channel = dlg.channel,
                                        packageName = pkg,
                                        detectedGameId = gid,
                                        qrWebUrl = webUrl,
                                    ),
                                )
                            }
                        },
                        onSuccess = { nick ->
                            activeQrDialog = null
                            onChannelLoginSucceeded(dlg.channel, nick)
                        },
                    )
                }

                activeUcDialog?.let { dlg ->
                    UcSmsLoginDialog(
                        gameKey = dlg.gameKey,
                        config = dlg.config,
                        onDismiss = { activeUcDialog = null },
                        onSuccess = { nick ->
                            activeUcDialog = null
                            onChannelLoginSucceeded(ChannelType.UC, nick)
                        },
                    )
                }

                activeConfigEditor?.let { editor ->
                    ChannelConfigEditorDialog(
                        packageName = editor.packageName,
                        detectedGameId = editor.detectedGameId,
                        channel = editor.channel,
                        onDismiss = { activeConfigEditor = null },
                        onSaved = {
                            activeConfigEditor = null
                            refreshChannelState()
                            showMessage("已更新「${editor.channel.displayName}」渠道参数。", StatusTone.Success)
                        },
                    )
                }

                appUpdateOffer?.let { offer ->
                    AlertDialog(
                        onDismissRequest = { appUpdateOffer = null },
                        title = { Text("发现新版本") },
                        text = {
                            val currentLabel = GameChannelCatalog.formatVersionLabel(offer.currentVersion)
                            val latestLabel = GameChannelCatalog.formatVersionLabel(offer.latestVersion)
                            val details = buildString {
                                append("当前版本：$currentLabel\n")
                                append("最新版本：$latestLabel")
                                if (offer.changelog.isNotBlank()) {
                                    append("\n\n更新内容：\n${offer.changelog}")
                                }
                            }
                            Text(
                                text = details,
                                modifier = Modifier
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                        },
                        dismissButton = {
                            TextButton(onClick = { appUpdateOffer = null }) {
                                Text("稍后再说")
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    appUpdateOffer = null
                                    runCatching {
                                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(offer.releaseUrl)))
                                    }.onFailure {
                                        showMessage("无法打开浏览器，请手动访问 GitHub 获取更新。", StatusTone.Warning)
                                    }
                                },
                            ) {
                                Text("前往 GitHub")
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (session == null && !uiState.busy) {
            MpayBridgeSession.cleanup(this)
        }
        val hasOverlayPerm = MpayProxyService.hasOverlayPermission(this)
        var overlayEnabled = MpayProxyService.isOverlayEnabled(this)
        var overlayGrantedNow = false
        if (pendingEnableOverlayAfterPermission) {
            pendingEnableOverlayAfterPermission = false
            if (hasOverlayPerm) {
                overlayEnabled = true
                MpayProxyService.setOverlayEnabled(this, true)
                MpayProxyService.syncOverlayIfRunning(this)
                overlayGrantedNow = true
            }
        } else if (overlayEnabled && hasOverlayPerm) {
            MpayProxyService.syncOverlayIfRunning(this)
        }
        val current = uiState.currentGame
        uiState = uiState.copy(
            currentGame = current?.let { GameTarget.inspect(this, it.spec, loadIcon = true) },
            proxyOverlayEnabled = overlayEnabled,
            hasOverlayPermission = hasOverlayPerm,
        )
        refreshFromPrefs(updateStatusMessage = !uiState.busy && !overlayGrantedNow)
        if (overlayGrantedNow) {
            showMessage("已开启悬浮窗防冻结，启动代理后将显示悬浮球。", StatusTone.Success)
        }
        if (current != null && uiState.proxyInspection?.packageName != current.spec.packageName) {
            inspectProxyTargetAsync(current.spec.packageName)
        } else {
            refreshChannelState()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        classicOverlay?.onScreenMetricsChanged()
    }

    override fun onDestroy() {
        classicOverlay?.hide()
        classicOverlay = null
        session?.close()
        session = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        directorySpec?.let {
            outState.putString("directory_package", it.packageName)
            outState.putString("directory_name", it.displayName)
            outState.putBoolean("directory_resume_prepare", resumePrepareAfterGrant)
        }
        super.onSaveInstanceState(outState)
    }

    private fun selectEngineTab(tab: BridgeEngineTab) {
        if (uiState.busy) return
        MpayBridgeSession.prefs(this).edit().putString("engine_tab", tab.name).apply()
        uiState = uiState.copy(engineTab = tab)
        refreshFromPrefs(updateStatusMessage = true)
    }

    private fun loadInstalledAppsAsync() {
        if (uiState.loadingApps) return
        uiState = uiState.copy(loadingApps = true)
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) {
                GameTarget.listInstalledLauncherApps(this@MainActivity)
            }
            uiState = uiState.copy(
                installedApps = apps,
                loadingApps = false
            )
        }
    }

    private fun selectInstalledGame(game: InstalledGame) {
        if (uiState.busy) return
        val withIcon = GameTarget.inspect(this, game.spec, loadIcon = true)
        persistSelectedSpec(withIcon.spec)
        uiState = uiState.copy(
            currentGame = withIcon,
            proxyInspection = null,
        )
        refreshFromPrefs(updateStatusMessage = true)
        inspectProxyTargetAsync(withIcon.spec.packageName)
    }

    private fun inspectProxyTargetAsync(packageName: String) {
        lifecycleScope.launch {
            val inspection = withContext(Dispatchers.IO) {
                AppManifestInspector.inspect(this@MainActivity, packageName)
            }
            if (uiState.currentGame?.spec?.packageName != packageName) return@launch
            uiState = uiState.copy(proxyInspection = inspection)
            refreshChannelState()
            syncRunningProxyTargetIfNeeded()
        }
    }

    private fun currentGameKey(): String? {
        val pkg = uiState.currentGame?.spec?.packageName ?: return null
        return GameChannelCatalog.resolveGameIdForPackage(this, pkg, uiState.effectiveGameId)
    }

    private fun refreshChannelState() {
        val pkg = uiState.currentGame?.spec?.packageName
        if (pkg == null) {
            uiState = uiState.copy(
                configuredChannels = emptySet(),
                channelAccounts = emptyMap(),
            )
            return
        }
        val detectedGid = uiState.effectiveGameId
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(this, pkg, detectedGid)
        val configured = GameChannelCatalog.supportedChannelsFor(this, pkg, detectedGid)
        val accounts = LinkedHashMap<ChannelType, ChannelAccountSummary>()
        for (ch in ChannelType.entries) {
            accounts[ch] = ChannelStore.summarizeAccount(this, gameKey, ch)
        }
        uiState = uiState.copy(
            configuredChannels = configured,
            channelAccounts = accounts,
        )
    }

    private fun selectProxyMode(mode: ProxyTargetMode) {
        val pkg = uiState.currentGame?.spec?.packageName ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        if (mode is ProxyTargetMode.Channel) {
            val ch = mode.channelType
            val account = uiState.channelAccounts[ch]
            if (account == null || !account.loggedIn) {
                startChannelLogin(ch)
                return
            }
        }
        MpayBridgeSession.prefs(this).edit().putString("proxy_mode_$pkg", mode.id).apply()
        uiState = uiState.copy(proxyMode = mode)
        syncRunningProxyTargetIfNeeded()
        val running = uiState.proxyRuntime.running
        val tip = when (mode) {
            is ProxyTargetMode.Channel ->
                if (running) "已切换为「${mode.displayName}」：若游戏已通过代理启动，回游戏点「扫码登录」即可切换；否则强停后冷启。"
                else "已切换为「${mode.displayName}」，强停目标游戏后冷启即可登录。"
            ProxyTargetMode.OfficialIos ->
                if (running) "已切换为「iOS 官服」：若游戏已通过代理启动，回游戏「切换账号」重选同一账号即可切到 iOS，无需删号。"
                else "已切换为「iOS 官服」，强停目标游戏后冷启生效。"
            ProxyTargetMode.OfficialAndroid ->
                if (running) "已切换为「安卓官服」：若游戏已通过代理启动，回游戏「切换账号」重选同一账号即可切到安卓，无需删号。"
                else "已切换为「安卓官服」，强停目标游戏后冷启生效。"
        }
        showMessage(tip, StatusTone.Success)
    }

    private fun startChannelLogin(channel: ChannelType) {
        val pkg = uiState.currentGame?.spec?.packageName ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        val detectedGid = uiState.effectiveGameId
        val config = GameChannelCatalog.resolveConfig(this, pkg, detectedGid, channel)
        if (config == null || !config.isConfigured()) {
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                openChannelConfigEditor(channel)
                showMessage("请先填写「${channel.displayName}」所需渠道参数。", StatusTone.Warning)
            } else {
                showMessage("当前游戏暂不支持「${channel.displayName}」。", StatusTone.Warning)
            }
            return
        }
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(this, pkg, detectedGid)
        when (channel.authKind) {
            ChannelAuthKind.WEBVIEW -> {
                webLoginLauncher.launch(
                    ChannelWebLoginActivity.createIntent(
                        context = this,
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
                activeUcDialog = ActiveUcDialog(gameKey = gameKey, config = config)
            }
        }
    }

    private fun onChannelLoginSucceeded(channel: ChannelType, nick: String) {
        val pkg = uiState.currentGame?.spec?.packageName
        if (pkg != null) {
            MpayBridgeSession.prefs(this).edit().putString("proxy_mode_$pkg", channel.id).apply()
        }
        uiState = uiState.copy(proxyMode = ProxyTargetMode.Channel(channel))
        refreshChannelState()
        syncRunningProxyTargetIfNeeded()
        val label = if (nick.isNotBlank()) "（$nick）" else ""
        showMessage(
            "「${channel.displayName}」登录成功$label，已设为当前模式；强停目标游戏后冷启即可自动登录。",
            StatusTone.Success,
        )
    }

    private fun clearChannelCredential(channel: ChannelType) {
        val gameKey = currentGameKey() ?: return
        ChannelStore.clearCred(this, gameKey, channel)
        val pkg = uiState.currentGame?.spec?.packageName
        if ((uiState.proxyMode as? ProxyTargetMode.Channel)?.channelType == channel && pkg != null) {
            MpayBridgeSession.prefs(this).edit()
                .putString("proxy_mode_$pkg", ProxyTargetMode.OfficialAndroid.id)
                .apply()
            uiState = uiState.copy(proxyMode = ProxyTargetMode.OfficialAndroid)
        }
        refreshChannelState()
        syncRunningProxyTargetIfNeeded()
        showMessage("已清除「${channel.displayName}」登录凭据。", StatusTone.Neutral)
    }

    private fun openChannelConfigEditor(channel: ChannelType) {
        if (!ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) return
        val pkg = uiState.currentGame?.spec?.packageName ?: return
        activeConfigEditor = ActiveConfigEditor(
            packageName = pkg,
            detectedGameId = uiState.effectiveGameId,
            channel = channel,
        )
    }

    private fun selectChannelSubAccount(channel: ChannelType, subId: String) {
        val pkg = uiState.currentGame?.spec?.packageName ?: return
        val detectedGid = uiState.effectiveGameId
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(this, pkg, detectedGid)
        if (channel == ChannelType.OPPO) {
            val ok = OppoChannelProvider.selectSubAccount(this, gameKey, subId)
            refreshChannelState()
            syncRunningProxyTargetIfNeeded()
            if (ok) {
                showMessage("已切换 OPPO 小号，重新冷启或点扫码登录生效。", StatusTone.Success)
            } else {
                showMessage("切换 OPPO 小号失败，请重新登录 OPPO 账号。", StatusTone.Warning)
            }
            return
        }
        if (channel == ChannelType.VIVO) {
            val config = GameChannelCatalog.resolveConfig(this, pkg, detectedGid, ChannelType.VIVO) ?: return
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        VivoChannelProvider.selectSubAccount(this@MainActivity, gameKey, config, subId)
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
        }
    }

    private fun updateDeepLinkOverride(value: String) {
        val pkg = uiState.currentGame?.spec?.packageName ?: return
        val trimmed = value.trim()
        MpayBridgeSession.prefs(this).edit().putString("proxy_deeplink_$pkg", trimmed).apply()
        uiState = uiState.copy(deepLinkOverride = trimmed)
    }

    private fun resetDeepLinkOverride() {
        val pkg = uiState.currentGame?.spec?.packageName ?: return
        MpayBridgeSession.prefs(this).edit().remove("proxy_deeplink_$pkg").apply()
        uiState = uiState.copy(deepLinkOverride = "")
    }

    private fun toggleProxyQrPersist(enabled: Boolean) {
        MpayBridgeSession.prefs(this).edit().putBoolean("proxy_qr_persist", enabled).apply()
        uiState = uiState.copy(proxyQrPersist = enabled)
        syncRunningProxyTargetIfNeeded()
    }

    private fun toggleProxyOverlay(enabled: Boolean) {
        if (enabled) {
            if (!MpayProxyService.hasOverlayPermission(this)) {
                pendingEnableOverlayAfterPermission = true
                uiState = uiState.copy(hasOverlayPermission = false)
                showMessage("请授予「显示在其他应用上层」悬浮窗权限，返回后将自动开启。", StatusTone.Warning)
                MpayProxyService.openOverlayPermissionSettings(this)
                return
            }
            MpayProxyService.setOverlayEnabled(this, true)
            uiState = uiState.copy(proxyOverlayEnabled = true, hasOverlayPermission = true)
            MpayProxyService.syncOverlayIfRunning(this)
            showMessage("已开启悬浮窗防冻结，代理运行期间将显示悬浮球。", StatusTone.Success)
        } else {
            pendingEnableOverlayAfterPermission = false
            MpayProxyService.setOverlayEnabled(this, false)
            uiState = uiState.copy(proxyOverlayEnabled = false)
            classicOverlay?.hide()
            MpayProxyService.syncOverlayIfRunning(this)
            showMessage("已关闭悬浮窗防冻结。", StatusTone.Neutral)
        }
    }

    private fun buildActiveProxyTarget(): ActiveProxyTarget? {
        val pkg = uiState.currentGame?.spec?.packageName ?: return null
        val detectedGid = uiState.effectiveGameId
        val gameKey = GameChannelCatalog.resolveGameIdForPackage(this, pkg, detectedGid)
        return ActiveProxyTarget(
            packageName = pkg,
            gameKey = gameKey,
            detectedGameId = detectedGid,
            mode = uiState.proxyMode,
            persistQrLogin = uiState.proxyQrPersist,
        )
    }

    private fun syncRunningProxyTargetIfNeeded() {
        val target = buildActiveProxyTarget() ?: return
        MpayProxyService.updateTargetIfRunning(this, target)
    }

    private fun startProxyAndLaunchWithPermissionCheck() {
        val current = uiState.currentGame ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        val mode = uiState.proxyMode
        if (mode is ProxyTargetMode.Channel) {
            val summary = uiState.channelAccounts[mode.channelType]
            if (summary == null || !summary.loggedIn) {
                startChannelLogin(mode.channelType)
                return
            }
        }
        if (uiState.effectiveDeepLinkUri.isBlank()) {
            val msg = if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                "未检测到「${current.spec.displayName}」的深链地址，请展开「深链与调试设置」手动填写，或改用「经典模式」。"
            } else {
                "「${current.spec.displayName}」暂不支持代理模式，请改用「经典模式」。"
            }
            showMessage(msg, StatusTone.Warning)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingLaunchAfterNotifPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        performStartProxyAndLaunch()
    }

    private fun performStartProxyAndLaunch() {
        val current = uiState.currentGame ?: return
        val target = buildActiveProxyTarget() ?: return
        val deepLinkUri = uiState.effectiveDeepLinkUri
        if (deepLinkUri.isBlank()) {
            showMessage(
                if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) "请先在「深链与调试设置」中填写目标游戏的深链地址。"
                else "「${current.spec.displayName}」暂不支持代理模式，请改用「经典模式」。",
                StatusTone.Warning,
            )
            return
        }
        runCatching {
            val port = MpayProxyService.ensureStarted(this, target)
            DeepLinkLauncher.launchColdStart(
                context = this,
                packageName = current.spec.packageName,
                deepLinkActivityName = uiState.proxyInspection?.deepLinkActivityName,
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

    private fun stopProxy() {
        MpayProxyService.stopProxy(this)
        showMessage("已停止本地 MPay 代理服务。", StatusTone.Neutral)
    }

    private fun openTargetForceStopSettings() {
        val pkg = uiState.currentGame?.spec?.packageName ?: return
        runCatching {
            DeepLinkLauncher.openAppDetailsSettings(this, pkg)
        }.onFailure {
            showMessage("无法打开目标应用设置页。", StatusTone.Warning)
        }
    }

    private fun syncChannelCatalogSilently() {
        lifecycleScope.launch {
            val (catalogResult, updateOffer) = withContext(Dispatchers.IO) {
                val sync = GameChannelCatalog.syncFromCloud(this@MainActivity)
                val remoteMeta = when (sync) {
                    is CatalogSyncResult.Updated -> sync.meta
                    is CatalogSyncResult.UpToDate -> sync.meta
                    is CatalogSyncResult.Failed -> GameChannelCatalog.currentMeta(this@MainActivity)
                }
                val offer = GameChannelCatalog.checkAppUpdate(this@MainActivity, remoteMeta)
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

    // ── Legacy GM Bridge controls (100% preserved) ──────────────────────

    private fun selectTransportMode(mode: SeedTransportMode) {
        if (uiState.busy) return
        val pkg = uiState.currentGame?.spec?.packageName
        if (pkg != null) {
            SeedStorage.setTransportMode(this, pkg, mode)
            val granted = SeedStorage.hasValidDirectoryGrant(this, pkg)
            uiState = uiState.copy(transportMode = mode, safAuthorized = granted)
        } else {
            uiState = uiState.copy(transportMode = mode)
        }
    }

    private fun toggleNonEmptyToken(enabled: Boolean) {
        if (uiState.busy) return
        val pkg = uiState.currentGame?.spec?.packageName
        if (pkg != null) {
            SeedStorage.setNonEmptyTokenEnabled(this, pkg, enabled)
        }
        uiState = uiState.copy(nonEmptyToken = enabled)
    }

    private fun toggleRememberAccount(enabled: Boolean) {
        if (uiState.busy) return
        val pkg = uiState.currentGame?.spec?.packageName
        if (pkg != null) {
            SeedStorage.setRememberAccountEnabled(this, pkg, enabled)
        }
        uiState = uiState.copy(rememberAccount = enabled)
    }

    private fun authorizeCurrentGameDirectory() {
        if (uiState.busy) return
        val spec = uiState.currentGame?.spec ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        launchDirectoryPicker(spec, resumePrepare = false)
    }

    private fun launchDirectoryPicker(spec: GameSpec, resumePrepare: Boolean) {
        if (isFinishing || isDestroyed) return
        session?.close()
        session = null
        directorySpec = spec
        resumePrepareAfterGrant = resumePrepare
        uiState = uiState.copy(busy = true)
        showMessage("请选择内部存储 Android/media（或 ${spec.packageName}）目录。", StatusTone.Warning)
        try {
            directoryPicker.launch(SeedStorage.directoryIntent())
        } catch (_: Exception) {
            directorySpec = null
            resumePrepareAfterGrant = false
            complete("系统目录选择器不可用。", StatusTone.Error)
        }
    }

    private fun loadSavedGameSpec(): GameSpec? {
        val p = MpayBridgeSession.prefs(this)
        val pkg = p.getString("selected_package", null)
            ?.takeIf { BridgeProtocol.isValidPackageName(it) }
            ?: return null
        val name = p.getString("selected_name", pkg) ?: pkg
        return GameSpec(
            packageName = pkg,
            displayName = name
        )
    }

    private fun persistSelectedSpec(spec: GameSpec) {
        MpayBridgeSession.prefs(this).edit()
            .putString("selected_package", spec.packageName)
            .putString("selected_name", spec.displayName)
            .apply()
    }

    private fun openTargetGame() {
        val spec = uiState.currentGame?.spec ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        try {
            if (!GameTarget.open(this, spec.packageName)) {
                showMessage("无法打开「${spec.displayName}」。", StatusTone.Error)
            }
        } catch (_: Exception) {
            showMessage("无法打开「${spec.displayName}」，请手动启动。", StatusTone.Warning)
        }
    }

    private fun beginPrepare() {
        if (uiState.busy) return
        val spec = uiState.currentGame?.spec ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }

        val selectedMode = uiState.transportMode
        val useNonEmptyToken = uiState.nonEmptyToken
        val useRememberAccount = uiState.rememberAccount
        uiState = uiState.copy(
            busy = true,
            statusMessage = "正在连接「${spec.displayName}」准备 iOS 登录…",
            statusTone = StatusTone.Neutral
        )

        Thread({
            try {
                val target = GameTarget.verify(this, spec)
                val next = MpayBridgeSession(
                    context = this,
                    target = target,
                    transportMode = selectedMode,
                    nonEmptyToken = useNonEmptyToken,
                    rememberAccount = useRememberAccount,
                    listener = object : MpayBridgeSession.Listener {
                        override fun onSubmitted(gameId: String, confirmed: Boolean, usedSaf: Boolean) {
                            val text = if (confirmed) {
                                "准备完成，回「${target.appLabel}」点「切换账号」重登即可。"
                            } else {
                                "请求已发送（无独立回调），回「${target.appLabel}」点「切换账号」重登核对即可。"
                            }
                            complete(
                                text = text,
                                tone = if (confirmed) StatusTone.Success else StatusTone.Warning
                            )
                        }

                        override fun onFailed(message: String) {
                            complete(text = message, tone = StatusTone.Error)
                        }
                    }
                )
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        next.close()
                        return@runOnUiThread
                    }
                    session?.close()
                    session = next
                    refreshFromPrefs(updateStatusMessage = false)
                    if (MpayProxyService.isOverlayEnabled(this) && MpayProxyService.hasOverlayPermission(this)) {
                        val overlay = classicOverlay ?: ClassicPrepareOverlay(this) {
                            complete("已取消本次 iOS 登录准备。", StatusTone.Neutral)
                        }.also { classicOverlay = it }
                        overlay.show("准备 iOS 中…")
                    }
                    next.start()
                }
            } catch (_: PackageManager.NameNotFoundException) {
                runOnUiThread { complete("未找到已安装的「${spec.displayName}」。", StatusTone.Error) }
            } catch (_: DirectoryAccessRequired) {
                runOnUiThread {
                    launchDirectoryPicker(spec, resumePrepare = true)
                }
            } catch (e: SeedStorageException) {
                runOnUiThread {
                    complete(e.message ?: "准备文件通道不可用。", StatusTone.Error)
                }
            } catch (_: IllegalStateException) {
                runOnUiThread {
                    complete("「${spec.displayName}」不支持此登录方式。", StatusTone.Warning)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    complete("准备失败，请检查目录授权或剩余空间后重试。", StatusTone.Error)
                }
            }
        }, "NeteaseBridgeSetup").apply {
            isDaemon = true
            start()
        }
    }

    private fun complete(text: String, tone: StatusTone) {
        classicOverlay?.hide()
        session?.close()
        session = null
        uiState = uiState.copy(busy = false)
        refreshFromPrefs(updateStatusMessage = false)
        showMessage(text, tone)
    }

    private fun showMessage(text: String, tone: StatusTone) {
        uiState = uiState.copy(
            statusMessage = text,
            statusTone = tone
        )
    }

    private fun refreshFromPrefs(updateStatusMessage: Boolean) {
        val current = uiState.currentGame
        if (current == null) {
            uiState = uiState.copy(
                detectedGameId = null,
                submittedCurrent = false,
                unconfirmedCurrent = false,
                safAuthorized = false,
                deepLinkOverride = "",
                statusMessage = if (updateStatusMessage && !uiState.busy) "请先选择目标网易游戏。" else uiState.statusMessage,
                statusTone = if (updateStatusMessage && !uiState.busy) StatusTone.Neutral else uiState.statusTone
            )
            return
        }

        val pkg = current.spec.packageName
        val gameName = current.spec.displayName
        val p = MpayBridgeSession.prefs(this)
        val detectedGid = p.getString("last_game_id_$pkg", null)
        val stateForCurrentPkg = p.getString("state_package", null) == pkg
        val state = if (stateForCurrentPkg) (p.getString("state", "") ?: "") else ""
        val currentOpMatches = p.getString("operation", "new") == p.getString("completed_operation", "old")
        val submittedCurrent = state == "submitted" && currentOpMatches
        val unconfirmedCurrent = state == "unconfirmed" && currentOpMatches
        val mode = SeedStorage.getTransportMode(this, pkg)
        val nonEmptyToken = SeedStorage.isNonEmptyTokenEnabled(this, pkg)
        val rememberAccount = SeedStorage.isRememberAccountEnabled(this, pkg)
        val safAuthorized = SeedStorage.hasValidDirectoryGrant(this, pkg)

        val savedProxyMode = ProxyTargetMode.fromId(p.getString("proxy_mode_$pkg", null))
        val savedDeepLink = p.getString("proxy_deeplink_$pkg", "").orEmpty()

        var message = uiState.statusMessage
        var tone = uiState.statusTone

        if (updateStatusMessage && !uiState.busy) {
            if (uiState.engineTab == BridgeEngineTab.LOCAL_PROXY) {
                val rt = uiState.proxyRuntime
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

        uiState = uiState.copy(
            detectedGameId = detectedGid,
            submittedCurrent = submittedCurrent,
            unconfirmedCurrent = unconfirmedCurrent,
            transportMode = mode,
            nonEmptyToken = nonEmptyToken,
            rememberAccount = rememberAccount,
            safAuthorized = safAuthorized,
            proxyMode = savedProxyMode,
            deepLinkOverride = savedDeepLink,
            statusMessage = message,
            statusTone = tone
        )
    }
}
