package me.naptila.neteaseios

import android.Manifest
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.naptila.neteaseios.bridge.ClassicBridgeController
import me.naptila.neteaseios.bridge.GameTarget
import me.naptila.neteaseios.bridge.InstalledGame
import me.naptila.neteaseios.bridge.MpayBridgeSession
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.ui.ChannelWebLoginActivity
import me.naptila.neteaseios.proxy.MpayProxyService
import me.naptila.neteaseios.proxy.ProxyChannelController
import me.naptila.neteaseios.proxy.ProxyLog
import me.naptila.neteaseios.ui.BridgeEngineTab
import me.naptila.neteaseios.ui.BridgeScreen
import me.naptila.neteaseios.ui.BridgeUiState
import me.naptila.neteaseios.ui.StatusTone
import me.naptila.neteaseios.ui.dialog.MainModalDialogs
import me.naptila.neteaseios.ui.theme.NeteaseiosTheme

/** Generic NetEase iOS & Android third-party channel login helper. */
class MainActivity : ComponentActivity() {

    private var uiState by mutableStateOf(BridgeUiState())
    private var showSecurityNotice by mutableStateOf(false)

    private lateinit var classicController: ClassicBridgeController
    private lateinit var proxyController: ProxyChannelController

    private val directoryPicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            classicController.onDirectoryPickerResult(result)
        }

    private val webLoginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val chId = result.data?.getStringExtra(ChannelWebLoginActivity.EXTRA_CHANNEL_ID)
                val nick = result.data?.getStringExtra(ChannelWebLoginActivity.EXTRA_NICK).orEmpty()
                val channel = ChannelType.fromId(chId)
                if (channel != null) {
                    proxyController.onChannelLoginSucceeded(channel, nick)
                } else {
                    proxyController.refreshChannelState()
                }
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            proxyController.onNotificationPermissionResult()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        classicController = ClassicBridgeController(
            activity = this,
            scope = lifecycleScope,
            readState = { uiState },
            updateState = { transform -> uiState = transform(uiState) },
            refreshFromPrefs = ::refreshFromPrefs,
            showMessage = ::showMessage,
            launchDirectoryPickerIntent = directoryPicker::launch,
        )

        proxyController = ProxyChannelController(
            context = this,
            scope = lifecycleScope,
            readState = { uiState },
            updateState = { transform -> uiState = transform(uiState) },
            showMessage = ::showMessage,
            launchWebLogin = webLoginLauncher::launch,
            requestNotificationPermission = {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            },
            hideClassicOverlay = classicController::hideOverlay,
        )

        MpayBridgeSession.cleanup(this)
        showSecurityNotice = !MainPreferences.isSecurityNoticeAccepted(this)
        val savedGame = MainPreferences.loadSelectedGameSpec(this)
            ?.let { GameTarget.inspect(this, it, loadIcon = true) }

        uiState = uiState.copy(
            engineTab = MainPreferences.loadEngineTab(this),
            currentGame = savedGame,
            proxyQrPersist = MainPreferences.loadProxyQrPersist(this),
            proxyOverlayEnabled = MpayProxyService.isOverlayEnabled(this),
            hasOverlayPermission = MpayProxyService.hasOverlayPermission(this),
        )
        classicController.restoreInstanceState(savedInstanceState)
        refreshFromPrefs(updateStatusMessage = true)
        savedGame?.spec?.packageName?.let { proxyController.inspectProxyTargetAsync(it) }
        loadInstalledAppsAsync()
        proxyController.syncChannelCatalogSilently()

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
                val accountChanged = rt.accountRevision != uiState.proxyRuntime.accountRevision
                uiState = uiState.copy(proxyRuntime = rt, proxyMode = syncedMode)
                if (accountChanged) {
                    proxyController.refreshChannelState()
                }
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
                    onSelectTransportMode = classicController::selectTransportMode,
                    onToggleNonEmptyToken = classicController::toggleNonEmptyToken,
                    onToggleRememberAccount = classicController::toggleRememberAccount,
                    onAuthorizeSafDirectory = classicController::authorizeCurrentGameDirectory,
                    onPrepareIosLogin = classicController::beginPrepare,
                    onSelectProxyMode = proxyController::selectProxyMode,
                    onToggleProxyQrPersist = proxyController::toggleProxyQrPersist,
                    onToggleProxyOverlay = proxyController::toggleProxyOverlay,
                    onLoginChannel = proxyController::startChannelLogin,
                    onVerifyChannel = proxyController::verifyChannelSession,
                    onSelectChannelAccount = proxyController::selectChannelAccount,
                    onRemoveChannelAccount = proxyController::removeChannelAccount,
                    onVerifySavedQrAccount = proxyController::verifySavedQrAccount,
                    onRemoveSavedQrAccount = proxyController::removeSavedQrAccount,
                    onEditChannelConfig = proxyController::openChannelConfigEditor,
                    onSelectChannelSubAccount = proxyController::selectChannelSubAccount,
                    onUpdateDeepLinkOverride = proxyController::updateDeepLinkOverride,
                    onResetDeepLinkOverride = proxyController::resetDeepLinkOverride,
                    onStartAndLaunchGame = proxyController::startProxyAndLaunchWithPermissionCheck,
                    onStopProxy = proxyController::stopProxy,
                    onOpenForceStopSettings = proxyController::openTargetForceStopSettings,
                    onClearProxyLogs = { ProxyLog.clear() },
                )

                MainModalDialogs(
                    showSecurityNotice = showSecurityNotice,
                    qrDialog = proxyController.activeQrDialog,
                    smsDialog = proxyController.activeSmsDialog,
                    configEditor = proxyController.activeConfigEditor,
                    appUpdateOffer = proxyController.appUpdateOffer,
                    onAcknowledgeSecurityNotice = {
                        MainPreferences.markSecurityNoticeAccepted(this@MainActivity)
                        showSecurityNotice = false
                    },
                    onDismissQr = { proxyController.activeQrDialog = null },
                    onOpenQrSameDeviceWeb = proxyController::openQrSameDeviceWeb,
                    onQrSuccess = { channel, nick ->
                        proxyController.activeQrDialog = null
                        proxyController.onChannelLoginSucceeded(channel, nick)
                    },
                    onDismissSms = { proxyController.activeSmsDialog = null },
                    onSmsSuccess = { channel, nick ->
                        proxyController.activeSmsDialog = null
                        proxyController.onChannelLoginSucceeded(channel, nick)
                    },
                    onDismissConfigEditor = { proxyController.activeConfigEditor = null },
                    onConfigSaved = { channel ->
                        proxyController.activeConfigEditor = null
                        proxyController.refreshChannelState()
                        showMessage("已更新「${channel.displayName}」渠道参数。", StatusTone.Success)
                    },
                    onDismissUpdateOffer = proxyController::dismissUpdateOffer,
                    onOpenUpdateRelease = proxyController::openUpdateRelease,
                    onOpenUpdateMirror = proxyController::openUpdateMirror,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!classicController.hasActiveSession && !uiState.busy) {
            MpayBridgeSession.cleanup(this)
        }
        val (overlayEnabled, hasOverlayPerm, overlayGrantedNow) = proxyController.onResumeOverlaySync()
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
            proxyController.inspectProxyTargetAsync(current.spec.packageName)
        } else {
            proxyController.refreshChannelState()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        classicController.onConfigurationChanged()
    }

    override fun onDestroy() {
        classicController.destroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        classicController.saveInstanceState(outState)
        super.onSaveInstanceState(outState)
    }

    private fun selectEngineTab(tab: BridgeEngineTab) {
        if (uiState.busy) return
        MainPreferences.saveEngineTab(this, tab)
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
            uiState = uiState.copy(installedApps = apps, loadingApps = false)
        }
    }

    private fun selectInstalledGame(game: InstalledGame) {
        if (uiState.busy) return
        val withIcon = GameTarget.inspect(this, game.spec, loadIcon = true)
        MainPreferences.saveSelectedGameSpec(this, withIcon.spec)
        uiState = uiState.copy(currentGame = withIcon, proxyInspection = null)
        refreshFromPrefs(updateStatusMessage = true)
        proxyController.inspectProxyTargetAsync(withIcon.spec.packageName)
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

    private fun showMessage(text: String, tone: StatusTone) {
        uiState = uiState.copy(
            statusMessage = text,
            statusTone = tone,
            statusNonce = uiState.statusNonce + 1L,
        )
    }

    private fun refreshFromPrefs(updateStatusMessage: Boolean) {
        val prevMsg = uiState.statusMessage
        val prevSubmitted = uiState.submittedCurrent
        val prevUnconfirmed = uiState.unconfirmedCurrent
        val hydrated = MainPreferences.hydrateUiState(this, uiState, updateStatusMessage)
        val classicTransition = updateStatusMessage &&
            hydrated.engineTab == BridgeEngineTab.GM_BRIDGE &&
            hydrated.statusMessage != prevMsg &&
            (
                (hydrated.submittedCurrent && !prevSubmitted) ||
                    (hydrated.unconfirmedCurrent && !prevUnconfirmed) ||
                    hydrated.statusTone == StatusTone.Error
                )
        uiState = if (classicTransition) {
            hydrated.copy(statusNonce = hydrated.statusNonce + 1L)
        } else {
            hydrated
        }
    }
}
