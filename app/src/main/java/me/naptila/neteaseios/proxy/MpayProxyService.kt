package me.naptila.neteaseios.proxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.naptila.neteaseios.MainActivity
import me.naptila.neteaseios.bridge.MpayBridgeSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog
import java.io.IOException

internal class MpayProxyService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var floatingOverlay: ProxyFloatingOverlay? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startAsForeground(buildNotification("正在运行本地 MPay 转发服务"))
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        acquireWakeLock()
        val server = getOrCreateServer(this)
        try {
            val port = if (server.isRunning()) server.getPort() else server.start(DEFAULT_PORT)
            val target = server.activeTarget
            publishState(ProxyRuntimeState(running = true, port = port, target = target, accountRevision = accountRevision))
            val modeLabel = formatModeLabel(target)
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(NOTIF_ID, buildNotification("127.0.0.1:$port · $modeLabel（等待目标游戏连接）"))
            syncOverlay(target)
        } catch (e: IOException) {
            ProxyLog.add("代理服务启动失败: ${e.message}")
            floatingOverlay?.hide()
            publishState(ProxyRuntimeState(running = false, port = -1, target = server.activeTarget, accountRevision = accountRevision))
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        floatingOverlay?.onScreenMetricsChanged()
    }

    override fun onDestroy() {
        floatingOverlay?.hide()
        floatingOverlay = null
        releaseWakeLock()
        sharedServer?.let { server ->
            if (server.isRunning()) {
                server.stop()
            }
        }
        publishState(ProxyRuntimeState(running = false, port = -1, target = sharedServer?.activeTarget, accountRevision = accountRevision))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureOverlay(): ProxyFloatingOverlay {
        val existing = floatingOverlay
        if (existing != null) return existing
        return ProxyFloatingOverlay(
            context = this,
            onSwitchMode = ::switchModeFromOverlay,
            onSwitchAccount = ::switchAccountFromOverlay,
            onOpenMainApp = {
                runCatching {
                    startActivity(
                        Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        },
                    )
                }
            },
            onStopProxy = { stopProxy(this) },
        ).also { floatingOverlay = it }
    }

    private fun resolveLoggedInChannels(target: ActiveProxyTarget?): List<ChannelType> {
        if (target == null) return emptyList()
        val supported = GameChannelCatalog.supportedChannelsFor(this, target.packageName, target.detectedGameId)
        return ChannelType.entries.filter { ch ->
            ch in supported && ChannelStore.summarizeAccount(this, target.gameKey, ch).loggedIn
        }
    }

    private fun formatModeLabel(target: ActiveProxyTarget?): String {
        val mode = target?.mode ?: return "待命"
        if (mode is ProxyTargetMode.Channel) {
            val summary = ChannelStore.summarizeAccount(this, target.gameKey, mode.channelType)
            if (summary.loggedIn && summary.nick.isNotBlank()) {
                return "${mode.displayName} · ${summary.nick}"
            }
        }
        return mode.displayName
    }

    private fun syncOverlay(target: ActiveProxyTarget?) {
        val running = sharedServer?.isRunning() == true
        if (running && isOverlayEnabled(this) && hasOverlayPermission(this)) {
            val mode = target?.mode ?: ProxyTargetMode.OfficialAndroid
            val activeSummary = if (target != null && mode is ProxyTargetMode.Channel) {
                ChannelStore.summarizeAccount(this, target.gameKey, mode.channelType)
            } else {
                null
            }
            val savedQrList = if (target != null) {
                ChannelStore.listSavedQrAccounts(this, target.gameKey)
            } else {
                emptyList()
            }
            ensureOverlay().showOrUpdate(
                mode = mode,
                channels = resolveLoggedInChannels(target),
                channelAccounts = activeSummary?.accounts.orEmpty(),
                selectedAccountId = activeSummary?.activeAccountId.orEmpty(),
                savedQrAccounts = savedQrList,
            )
        } else {
            floatingOverlay?.hide()
        }
    }

    private fun switchModeFromOverlay(mode: ProxyTargetMode) {
        val server = sharedServer ?: return
        if (!server.isRunning()) return
        val current = server.activeTarget ?: return
        if (current.mode == mode) return
        val updated = current.copy(mode = mode)
        server.updateTarget(updated)
        MpayBridgeSession.prefs(this).edit().putString("proxy_mode_${updated.packageName}", mode.id).apply()
        val port = server.getPort()
        publishState(ProxyRuntimeState(running = true, port = port, target = updated, accountRevision = accountRevision))
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIF_ID, buildNotification("127.0.0.1:$port · ${formatModeLabel(updated)}（等待目标游戏连接）"))
        syncOverlay(updated)
        val toastMsg = when (mode) {
            is ProxyTargetMode.Channel -> "已切换为 ${formatModeLabel(updated)}，游戏内点扫码登录生效"
            is ProxyTargetMode.SavedQr -> "已切换为 ${mode.label}，游戏内点扫码登录生效"
            else -> "已切换为 ${mode.displayName}"
        }
        Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
    }

    private fun switchAccountFromOverlay(channel: ChannelType, accountId: String) {
        val server = sharedServer ?: return
        if (!server.isRunning()) return
        val current = server.activeTarget ?: return
        if (!ChannelStore.selectAccount(this, current.gameKey, channel, accountId)) return
        val summary = ChannelStore.summarizeAccount(this, current.gameKey, channel)
        val updated = if (current.mode is ProxyTargetMode.Channel && current.mode.channelType == channel) {
            current
        } else {
            val mode = ProxyTargetMode.Channel(channel)
            MpayBridgeSession.prefs(this).edit().putString("proxy_mode_${current.packageName}", mode.id).apply()
            current.copy(mode = mode).also { server.updateTarget(it) }
        }
        accountRevision += 1L
        val port = server.getPort()
        publishState(ProxyRuntimeState(running = true, port = port, target = updated, accountRevision = accountRevision))
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIF_ID, buildNotification("127.0.0.1:$port · ${formatModeLabel(updated)}（等待目标游戏连接）"))
        syncOverlay(updated)
        Toast.makeText(this, "已切换账号：${summary.nick}，游戏内点扫码登录生效", Toast.LENGTH_SHORT).show()
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
            val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "neteaseios:mpayproxy").apply {
                setReferenceCounted(false)
                wakeLock = this
            }
            wl.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            val wl = wakeLock
            if (wl != null && wl.isHeld) {
                wl.release()
            }
        }
        wakeLock = null
    }

    private fun ensureChannel() {
        val ch = NotificationChannel(
            CHANNEL_ID,
            "本地代理服务",
            NotificationManager.IMPORTANCE_LOW,
        )
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
        nm?.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("网易跨端 / 渠道服代理运行中")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val DEFAULT_PORT = 18439
        private const val CHANNEL_ID = "netease_mpay_proxy"
        private const val NOTIF_ID = 18439
        private const val WAKE_LOCK_TIMEOUT_MS = 15L * 60L * 1000L
        private const val PREF_FLOATING_OVERLAY = "proxy_floating_overlay"

        @Volatile
        private var sharedServer: MpayProxyServer? = null

        @Volatile
        private var accountRevision: Long = 0L

        private val _runtimeState = MutableStateFlow(ProxyRuntimeState())
        val runtimeState: StateFlow<ProxyRuntimeState> = _runtimeState.asStateFlow()

        fun hasOverlayPermission(context: Context): Boolean =
            Settings.canDrawOverlays(context.applicationContext)

        fun isOverlayEnabled(context: Context): Boolean =
            MpayBridgeSession.prefs(context).getBoolean(PREF_FLOATING_OVERLAY, false)

        fun setOverlayEnabled(context: Context, enabled: Boolean) {
            MpayBridgeSession.prefs(context).edit().putBoolean(PREF_FLOATING_OVERLAY, enabled).apply()
        }

        fun openOverlayPermissionSettings(context: Context) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
            } catch (_: Exception) {
                DeepLinkLauncher.openAppDetailsSettings(context, context.packageName)
            }
        }

        fun syncOverlayIfRunning(context: Context) {
            val server = sharedServer ?: return
            if (!server.isRunning()) return
            val appCtx = context.applicationContext
            runCatching {
                appCtx.startForegroundService(Intent(appCtx, MpayProxyService::class.java))
            }
        }

        @Synchronized
        private fun getOrCreateServer(context: Context): MpayProxyServer {
            val existing = sharedServer
            if (existing != null) return existing
            return MpayProxyServer(context.applicationContext).also { sharedServer = it }
        }

        private fun publishState(state: ProxyRuntimeState) {
            _runtimeState.value = state
        }

        @Throws(IOException::class)
        fun ensureStarted(context: Context, target: ActiveProxyTarget): Int {
            val appCtx = context.applicationContext
            val server = getOrCreateServer(appCtx)
            server.updateTarget(target)
            val port = if (server.isRunning()) server.getPort() else server.start(DEFAULT_PORT)
            publishState(ProxyRuntimeState(running = true, port = port, target = target, accountRevision = accountRevision))
            val intent = Intent(appCtx, MpayProxyService::class.java)
            appCtx.startForegroundService(intent)
            return port
        }

        fun updateTargetIfRunning(context: Context, target: ActiveProxyTarget) {
            val server = sharedServer ?: return
            if (!server.isRunning()) return
            server.updateTarget(target)
            val port = server.getPort()
            publishState(ProxyRuntimeState(running = true, port = port, target = target, accountRevision = accountRevision))
            val nm = context.applicationContext.getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            val intent = Intent(context.applicationContext, MpayProxyService::class.java)
            runCatching { context.applicationContext.startForegroundService(intent) }
                .onFailure {
                    nm?.notify(NOTIF_ID, Notification.Builder(context.applicationContext, CHANNEL_ID)
                        .setContentTitle("网易跨端 / 渠道服代理运行中")
                        .setContentText("127.0.0.1:$port · ${target.mode.displayName}")
                        .setSmallIcon(android.R.drawable.stat_notify_sync)
                        .setOngoing(true)
                        .build())
                }
        }

        fun notifyAccountStoreChanged(context: Context) {
            accountRevision += 1L
            val server = sharedServer
            val running = server?.isRunning() == true
            val port = if (running) server.getPort() else -1
            publishState(
                ProxyRuntimeState(
                    running = running,
                    port = port,
                    target = server?.activeTarget,
                    accountRevision = accountRevision,
                ),
            )
            if (running) {
                syncOverlayIfRunning(context)
            }
        }

        fun stopProxy(context: Context) {
            val appCtx = context.applicationContext
            sharedServer?.stop()
            publishState(ProxyRuntimeState(running = false, port = -1, target = sharedServer?.activeTarget, accountRevision = accountRevision))
            appCtx.stopService(Intent(appCtx, MpayProxyService::class.java))
        }
    }
}

internal object DeepLinkLauncher {
    private const val DEFAULT_DEEPLINK_ACTIVITY = "com.netease.ntunisdk.base.deeplink.UniDeepLinkActivity"

    fun buildColdStartUri(
        baseDeepLinkUri: String,
        port: Int,
    ): Uri {
        return Uri.parse(baseDeepLinkUri.trim()).buildUpon()
            .appendQueryParameter("CHANNEL_MAIN_HOST", "http://127.0.0.1:$port")
            .appendQueryParameter("ENABLE_IP_V6", "0")
            .build()
    }

    fun launchColdStart(
        context: Context,
        packageName: String,
        deepLinkActivityName: String?,
        baseDeepLinkUri: String,
        port: Int,
        mode: ProxyTargetMode,
    ): Uri {
        val uri = buildColdStartUri(baseDeepLinkUri, port)
        val activityClass = deepLinkActivityName?.takeIf { it.isNotBlank() } ?: DEFAULT_DEEPLINK_ACTIVITY
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            component = ComponentName(packageName, activityClass)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        ProxyLog.add("拉起深链 (${mode.displayName}): $packageName -> $baseDeepLinkUri")
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            // Fallback to package-scoped VIEW intent if the activity is an alias or differently named
            val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(fallback)
        }
        return uri
    }

    fun openAppDetailsSettings(context: Context, packageName: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
