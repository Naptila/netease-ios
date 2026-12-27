package me.naptila.neteaseios.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.naptila.neteaseios.R
import me.naptila.neteaseios.bridge.GameSpec
import me.naptila.neteaseios.bridge.InstalledGame
import me.naptila.neteaseios.bridge.SeedTransportMode
import me.naptila.neteaseios.channel.ChannelAccountSummary
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.proxy.GameProxyInspection
import me.naptila.neteaseios.proxy.ProxyRuntimeState
import me.naptila.neteaseios.proxy.ProxyTargetMode
import me.naptila.neteaseios.ui.dialog.AsyncGameAppAvatar
import me.naptila.neteaseios.ui.dialog.InstalledAppPickerDialog
import me.naptila.neteaseios.ui.panel.PrepareIosCard
import me.naptila.neteaseios.ui.panel.ProxyEngineCard
import me.naptila.neteaseios.ui.theme.NeteaseiosTheme
import me.naptila.neteaseios.ui.theme.StatusErrorContainerDark
import me.naptila.neteaseios.ui.theme.StatusErrorContainerLight
import me.naptila.neteaseios.ui.theme.StatusErrorDark
import me.naptila.neteaseios.ui.theme.StatusErrorLight
import me.naptila.neteaseios.ui.theme.StatusSuccessContainerDark
import me.naptila.neteaseios.ui.theme.StatusSuccessContainerLight
import me.naptila.neteaseios.ui.theme.StatusSuccessDark
import me.naptila.neteaseios.ui.theme.StatusSuccessLight
import me.naptila.neteaseios.ui.theme.StatusWarningContainerDark
import me.naptila.neteaseios.ui.theme.StatusWarningContainerLight
import me.naptila.neteaseios.ui.theme.StatusWarningDark
import me.naptila.neteaseios.ui.theme.StatusWarningLight

enum class BridgeEngineTab {
    LOCAL_PROXY,
    GM_BRIDGE,
}

enum class StatusTone {
    Neutral,
    Success,
    Warning,
    Error
}

internal data class BridgeUiState(
    val engineTab: BridgeEngineTab = BridgeEngineTab.LOCAL_PROXY,
    val currentGame: InstalledGame? = null,
    val installedApps: List<InstalledGame> = emptyList(),
    val loadingApps: Boolean = false,
    val detectedGameId: String? = null,
    val busy: Boolean = false,
    val statusMessage: String = "请先选择目标网易游戏。",
    val statusTone: StatusTone = StatusTone.Neutral,
    val submittedCurrent: Boolean = false,
    val unconfirmedCurrent: Boolean = false,
    val transportMode: SeedTransportMode = SeedTransportMode.STANDARD,
    val nonEmptyToken: Boolean = false,
    val rememberAccount: Boolean = false,
    val safAuthorized: Boolean = false,
    val proxyMode: ProxyTargetMode = ProxyTargetMode.OfficialAndroid,
    val proxyQrPersist: Boolean = false,
    val proxyOverlayEnabled: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val proxyRuntime: ProxyRuntimeState = ProxyRuntimeState(),
    val proxyInspection: GameProxyInspection? = null,
    val deepLinkOverride: String = "",
    val configuredChannels: Set<ChannelType> = emptySet(),
    val channelAccounts: Map<ChannelType, ChannelAccountSummary> = emptyMap(),
    val verifyingChannel: ChannelType? = null,
    val expiredChannels: Set<ChannelType> = emptySet(),
) {
    val effectiveGameId: String?
        get() = currentGame?.spec?.gameId
            ?: proxyInspection?.detectedGameId
            ?: detectedGameId

    val gameDisplayName: String
        get() = currentGame?.spec?.displayName ?: "目标游戏"

    val effectiveDeepLinkUri: String
        get() = deepLinkOverride.ifBlank { proxyInspection?.primaryDeepLinkUri.orEmpty() }
}

@Composable
internal fun BridgeScreen(
    state: BridgeUiState,
    proxyLogs: List<String>,
    onSelectEngineTab: (BridgeEngineTab) -> Unit,
    onOpenGame: () -> Unit,
    onSelectInstalledGame: (InstalledGame) -> Unit,
    onRefreshApps: () -> Unit,
    onSelectTransportMode: (SeedTransportMode) -> Unit,
    onToggleNonEmptyToken: (Boolean) -> Unit,
    onToggleRememberAccount: (Boolean) -> Unit,
    onAuthorizeSafDirectory: () -> Unit,
    onPrepareIosLogin: () -> Unit,
    onSelectProxyMode: (ProxyTargetMode) -> Unit,
    onToggleProxyQrPersist: (Boolean) -> Unit,
    onToggleProxyOverlay: (Boolean) -> Unit,
    onLoginChannel: (ChannelType) -> Unit,
    onVerifyChannel: (ChannelType) -> Unit,
    onSelectChannelAccount: (ChannelType, String) -> Unit,
    onRemoveChannelAccount: (ChannelType, String) -> Unit,
    onEditChannelConfig: (ChannelType) -> Unit,
    onSelectChannelSubAccount: (ChannelType, String) -> Unit,
    onUpdateDeepLinkOverride: (String) -> Unit,
    onResetDeepLinkOverride: () -> Unit,
    onStartAndLaunchGame: () -> Unit,
    onStopProxy: () -> Unit,
    onOpenForceStopSettings: () -> Unit,
    onClearProxyLogs: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    var showAppPicker by remember { mutableStateOf(false) }

    if (showAppPicker) {
        InstalledAppPickerDialog(
            currentGame = state.currentGame,
            installedApps = state.installedApps,
            loading = state.loadingApps,
            onDismiss = { showAppPicker = false },
            onRefresh = onRefreshApps,
            onSelectApp = { app ->
                onSelectInstalledGame(app)
                showAppPicker = false
            }
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = scheme.background
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isWide = maxWidth >= 700.dp
            val isTabletWide = maxWidth >= 840.dp
            val isShortLandscape = isWide && maxHeight < 500.dp
            val isMedium = maxWidth >= 600.dp && !isWide
            val useTwoColumnProxy = isWide && state.engineTab == BridgeEngineTab.LOCAL_PROXY
            val contentMaxWidth = when {
                useTwoColumnProxy -> 1040.dp
                isWide -> 760.dp
                isMedium -> 620.dp
                else -> Dp.Unspecified
            }
            val horizontalPadding = when {
                isTabletWide -> 28.dp
                isWide -> 16.dp
                isMedium -> 24.dp
                else -> 18.dp
            }
            val verticalPadding = if (isShortLandscape) 10.dp else 16.dp
            val sectionSpacing = if (isShortLandscape) 10.dp else 14.dp

            AmbientBackdrop(dark = dark)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .safeDrawingPadding()
                    .padding(horizontal = horizontalPadding, vertical = verticalPadding),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .then(
                            if (contentMaxWidth != Dp.Unspecified) {
                                Modifier.widthIn(max = contentMaxWidth)
                            } else {
                                Modifier
                            }
                        )
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(sectionSpacing)
                ) {
                    HeroHeaderCard(
                        state = state,
                        dark = dark,
                        wideLayout = isWide,
                        onShowPicker = { showAppPicker = true },
                        onOpenGame = onOpenGame,
                    )

                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusFeedbackBanner(
                                busy = state.busy,
                                message = state.statusMessage,
                                tone = state.statusTone,
                                dark = dark,
                                modifier = Modifier.weight(1f),
                            )
                            EngineTabSwitcher(
                                activeTab = state.engineTab,
                                enabled = !state.busy,
                                onSelectTab = onSelectEngineTab,
                                modifier = Modifier.width(if (isTabletWide) 280.dp else 236.dp),
                            )
                        }
                    } else {
                        StatusFeedbackBanner(
                            busy = state.busy,
                            message = state.statusMessage,
                            tone = state.statusTone,
                            dark = dark
                        )

                        EngineTabSwitcher(
                            activeTab = state.engineTab,
                            enabled = !state.busy,
                            onSelectTab = onSelectEngineTab,
                        )
                    }

                    if (state.engineTab == BridgeEngineTab.LOCAL_PROXY) {
                        ProxyEngineCard(
                            state = state,
                            proxyLogs = proxyLogs,
                            dark = dark,
                            twoColumn = useTwoColumnProxy,
                            onSelectProxyMode = onSelectProxyMode,
                            onToggleProxyQrPersist = onToggleProxyQrPersist,
                            onToggleProxyOverlay = onToggleProxyOverlay,
                            onLoginChannel = { ch ->
                                if (state.currentGame == null) showAppPicker = true else onLoginChannel(ch)
                            },
                            onVerifyChannel = onVerifyChannel,
                            onSelectChannelAccount = onSelectChannelAccount,
                            onRemoveChannelAccount = onRemoveChannelAccount,
                            onEditChannelConfig = { ch ->
                                if (state.currentGame == null) showAppPicker = true else onEditChannelConfig(ch)
                            },
                            onSelectChannelSubAccount = onSelectChannelSubAccount,
                            onUpdateDeepLinkOverride = onUpdateDeepLinkOverride,
                            onResetDeepLinkOverride = onResetDeepLinkOverride,
                            onStartAndLaunchGame = {
                                if (state.currentGame == null) showAppPicker = true else onStartAndLaunchGame()
                            },
                            onStopProxy = onStopProxy,
                            onOpenForceStopSettings = {
                                if (state.currentGame == null) showAppPicker = true else onOpenForceStopSettings()
                            },
                            onClearProxyLogs = onClearProxyLogs,
                        )
                    } else {
                        PrepareIosCard(
                            state = state,
                            dark = dark,
                            onSelectTransportMode = onSelectTransportMode,
                            onToggleNonEmptyToken = onToggleNonEmptyToken,
                            onToggleRememberAccount = onToggleRememberAccount,
                            onToggleOverlay = onToggleProxyOverlay,
                            onAuthorizeSafDirectory = {
                                if (state.currentGame == null) showAppPicker = true else onAuthorizeSafDirectory()
                            },
                            onPrepareIosLogin = {
                                if (state.currentGame == null) showAppPicker = true else onPrepareIosLogin()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineTabSwitcher(
    activeTab: BridgeEngineTab,
    enabled: Boolean,
    onSelectTab: (BridgeEngineTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            EngineTabButton(
                icon = AppIcons.QrCode,
                title = "代理模式",
                selected = activeTab == BridgeEngineTab.LOCAL_PROXY,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = { onSelectTab(BridgeEngineTab.LOCAL_PROXY) },
            )
            EngineTabButton(
                icon = AppIcons.IosBridgeLogo,
                title = "经典模式",
                selected = activeTab == BridgeEngineTab.GM_BRIDGE,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = { onSelectTab(BridgeEngineTab.GM_BRIDGE) },
            )
        }
    }
}

@Composable
private fun EngineTabButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) scheme.surface else Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.4f)) else null,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) scheme.primary else scheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) scheme.primary else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AmbientBackdrop(dark: Boolean) {
    val topGlow = if (dark) Color(0xFF1A2F5A) else Color(0xFFDCE8FF)
    val goldGlow = if (dark) Color(0x33F6C36B) else Color(0x38F59E0B)
    val baseColor = MaterialTheme.colorScheme.background

    Canvas(modifier = Modifier.fillMaxSize()) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(topGlow.copy(alpha = if (dark) 0.55f else 0.7f), baseColor),
                startY = 0f,
                endY = size.height * 0.42f
            )
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(goldGlow, Color.Transparent),
                center = Offset(size.width * 0.88f, size.height * 0.08f),
                radius = size.minDimension * 0.45f
            ),
            radius = size.minDimension * 0.45f,
            center = Offset(size.width * 0.88f, size.height * 0.08f)
        )
    }
}

@Composable
private fun HeroHeaderCard(
    state: BridgeUiState,
    dark: Boolean,
    wideLayout: Boolean = false,
    onShowPicker: () -> Unit,
    onOpenGame: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val gradientColors = if (dark) {
        listOf(Color(0xFF182949), Color(0xFF131F36))
    } else {
        listOf(Color(0xFFFFFFFF), Color(0xFFF5F8FF))
    }
    val selected = state.currentGame

    val (modeLabel, modeIcon, modeTone) = if (state.engineTab == BridgeEngineTab.LOCAL_PROXY) {
        when {
            state.proxyRuntime.running -> Triple("运行中", AppIcons.Bolt, StatusTone.Success)
            state.effectiveDeepLinkUri.isNotBlank() -> Triple("已就绪", AppIcons.Link, StatusTone.Success)
            else -> Triple("待配置", AppIcons.Alert, StatusTone.Warning)
        }
    } else {
        when {
            state.submittedCurrent -> Triple("已准备", AppIcons.CheckCircle, StatusTone.Success)
            state.unconfirmedCurrent -> Triple("待核对", AppIcons.Alert, StatusTone.Warning)
            state.transportMode == SeedTransportMode.SAF_MEDIA -> {
                if (state.safAuthorized) Triple("已授权", AppIcons.CheckCircle, StatusTone.Success)
                else Triple("待授权", AppIcons.Alert, StatusTone.Warning)
            }
            else -> Triple("标准缓存", AppIcons.Folder, StatusTone.Neutral)
        }
    }

    val gameSelector: @Composable (Modifier) -> Unit = { selectorModifier ->
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = scheme.surfaceVariant.copy(alpha = if (dark) 0.55f else 0.7f),
            border = BorderStroke(
                width = if (selected == null) 1.4.dp else 1.dp,
                color = if (selected == null) scheme.primary.copy(alpha = 0.6f) else scheme.outlineVariant
            ),
            modifier = selectorModifier
                .clip(RoundedCornerShape(16.dp))
                .clickable(enabled = !state.busy, onClick = onShowPicker)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = if (wideLayout) 10.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (selected != null) {
                    AsyncGameAppAvatar(
                        packageName = selected.spec.packageName,
                        cachedIcon = selected.icon,
                        size = if (wideLayout) 38 else 42
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = selected.spec.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            val gameCode = state.effectiveGameId
                            if (!gameCode.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = scheme.primaryContainer
                                ) {
                                    Text(
                                        text = gameCode,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = scheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                        val sub = buildString {
                            append(selected.spec.packageName)
                            if (selected.versionName.isNotBlank()) {
                                append(" · v")
                                append(selected.versionName)
                            }
                        }
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(11.dp),
                        color = scheme.primaryContainer,
                        modifier = Modifier.size(if (wideLayout) 38.dp else 42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AppIcons.Gamepad,
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "点击选择目标游戏",
                            style = MaterialTheme.typography.titleSmall,
                            color = scheme.primary
                        )
                        Text(
                            text = "从本机已安装应用中选择",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (selected == null) "选择" else "更换",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary
                    )
                    Icon(
                        imageVector = AppIcons.ChevronDown,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        border = BorderStroke(1.dp, scheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = if (dark) 0.dp else 2.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(gradientColors))
                .padding(if (wideLayout) 16.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (wideLayout) 10.dp else 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_app_logo),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(if (wideLayout) 42.dp else 46.dp)
                        .clip(RoundedCornerShape(14.dp)),
                )

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "网易游戏 iOS / 渠道服登录",
                        style = MaterialTheme.typography.headlineSmall,
                        color = scheme.onSurface
                    )
                    Text(
                        text = "在官服登录 iOS 与安卓渠道服角色",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }

                if (wideLayout) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HeaderLinkChip(
                            icon = AppIcons.GitHub,
                            label = "GitHub",
                            accentColor = scheme.primary,
                            dark = dark,
                            compact = true,
                            onClick = {
                                runCatching { uriHandler.openUri("https://github.com/Naptila/netease-ios") }
                            }
                        )
                        HeaderLinkChip(
                            icon = AppIcons.Bilibili,
                            label = "BiliBili",
                            accentColor = if (dark) Color(0xFFFF85AD) else Color(0xFFE0487B),
                            dark = dark,
                            compact = true,
                            onClick = {
                                runCatching { uriHandler.openUri("https://space.bilibili.com/330170655") }
                            }
                        )
                    }
                }
            }

            if (!wideLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HeaderLinkChip(
                        icon = AppIcons.GitHub,
                        label = "GitHub",
                        accentColor = scheme.primary,
                        dark = dark,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runCatching { uriHandler.openUri("https://github.com/Naptila/netease-ios") }
                        }
                    )
                    HeaderLinkChip(
                        icon = AppIcons.Bilibili,
                        label = "BiliBili",
                        accentColor = if (dark) Color(0xFFFF85AD) else Color(0xFFE0487B),
                        dark = dark,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runCatching { uriHandler.openUri("https://space.bilibili.com/330170655") }
                        }
                    )
                }
            }

            if (wideLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    gameSelector(Modifier.weight(1f))
                    if (selected != null) {
                        StatusPill(
                            text = if (selected.installed) "已安装" else "已卸载",
                            icon = if (selected.installed) AppIcons.CheckCircle else AppIcons.Alert,
                            tone = if (selected.installed) StatusTone.Success else StatusTone.Error,
                            dark = dark,
                            fillWidth = false,
                        )
                        StatusPill(
                            text = modeLabel,
                            icon = modeIcon,
                            tone = modeTone,
                            dark = dark,
                            fillWidth = false,
                        )
                        FilledTonalButton(
                            onClick = onOpenGame,
                            enabled = !state.busy && selected.installed,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.OpenExternal,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "打开游戏",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            } else {
                gameSelector(Modifier.fillMaxWidth())

                if (selected != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = if (selected.installed) "已安装" else "已卸载",
                            icon = if (selected.installed) AppIcons.CheckCircle else AppIcons.Alert,
                            tone = if (selected.installed) StatusTone.Success else StatusTone.Error,
                            dark = dark,
                            modifier = Modifier.weight(1f)
                        )
                        StatusPill(
                            text = modeLabel,
                            icon = modeIcon,
                            tone = modeTone,
                            dark = dark,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = onOpenGame,
                            enabled = !state.busy && selected.installed,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.OpenExternal,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "打开游戏",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    icon: ImageVector,
    tone: StatusTone,
    dark: Boolean,
    fillWidth: Boolean = true,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (tone) {
        StatusTone.Success -> if (dark) StatusSuccessContainerDark to StatusSuccessDark else StatusSuccessContainerLight to StatusSuccessLight
        StatusTone.Warning -> if (dark) StatusWarningContainerDark to StatusWarningDark else StatusWarningContainerLight to StatusWarningLight
        StatusTone.Error -> if (dark) StatusErrorContainerDark to StatusErrorDark else StatusErrorContainerLight to StatusErrorLight
        StatusTone.Neutral -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bg,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = if (fillWidth) 10.dp else 12.dp, vertical = if (fillWidth) 8.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StatusFeedbackBanner(
    busy: Boolean,
    message: String,
    tone: StatusTone,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val targetBg = when {
        busy -> scheme.primaryContainer
        tone == StatusTone.Success -> if (dark) StatusSuccessContainerDark else StatusSuccessContainerLight
        tone == StatusTone.Warning -> if (dark) StatusWarningContainerDark else StatusWarningContainerLight
        tone == StatusTone.Error -> if (dark) StatusErrorContainerDark else StatusErrorContainerLight
        else -> scheme.surfaceVariant.copy(alpha = if (dark) 0.75f else 0.85f)
    }
    val targetFg = when {
        busy -> scheme.onPrimaryContainer
        tone == StatusTone.Success -> if (dark) StatusSuccessDark else StatusSuccessLight
        tone == StatusTone.Warning -> if (dark) StatusWarningDark else StatusWarningLight
        tone == StatusTone.Error -> if (dark) StatusErrorDark else StatusErrorLight
        else -> scheme.onSurfaceVariant
    }

    val containerColor by animateColorAsState(targetBg, tween(250), label = "statusBg")
    val contentColor by animateColorAsState(targetFg, tween(250), label = "statusFg")

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.18f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.4.dp,
                    color = contentColor
                )
            } else {
                val icon = when (tone) {
                    StatusTone.Success -> AppIcons.Check
                    StatusTone.Warning, StatusTone.Error -> AppIcons.Alert
                    StatusTone.Neutral -> AppIcons.Info
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp)
                )
            }

            AnimatedContent(
                targetState = message,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                label = "statusText",
                modifier = Modifier.weight(1f)
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = contentColor
                )
            }
        }
    }
}

@Composable
private fun HeaderLinkChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    accentColor: Color,
    dark: Boolean,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accentColor.copy(alpha = if (dark) 0.14f else 0.09f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = if (dark) 0.35f else 0.25f)),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accentColor,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (compact) Modifier else Modifier.weight(1f)
            )
            Icon(
                imageVector = AppIcons.OpenExternal,
                contentDescription = null,
                tint = accentColor.copy(alpha = 0.8f),
                modifier = Modifier.size(12.dp)
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BridgeScreenPreview() {
    NeteaseiosTheme {
        BridgeScreen(
            state = BridgeUiState(
                currentGame = InstalledGame(
                    spec = GameSpec(packageName = "com.netease.sky", displayName = "光·遇", gameId = "ma75"),
                    versionName = "0.16.8",
                    installed = true
                ),
                statusMessage = "已就绪：先强停目标游戏，再点启动代理冷启即可。",
                statusTone = StatusTone.Neutral
            ),
            proxyLogs = emptyList(),
            onSelectEngineTab = {},
            onOpenGame = {},
            onSelectInstalledGame = {},
            onRefreshApps = {},
            onSelectTransportMode = {},
            onToggleNonEmptyToken = {},
            onToggleRememberAccount = {},
            onAuthorizeSafDirectory = {},
            onPrepareIosLogin = {},
            onSelectProxyMode = {},
            onToggleProxyQrPersist = {},
            onToggleProxyOverlay = {},
            onLoginChannel = {},
            onVerifyChannel = {},
            onSelectChannelAccount = { _, _ -> },
            onRemoveChannelAccount = { _, _ -> },
            onEditChannelConfig = {},
            onSelectChannelSubAccount = { _, _ -> },
            onUpdateDeepLinkOverride = {},
            onResetDeepLinkOverride = {},
            onStartAndLaunchGame = {},
            onStopProxy = {},
            onOpenForceStopSettings = {},
            onClearProxyLogs = {},
        )
    }
}
