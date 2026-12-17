package me.naptila.neteaseios.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.naptila.neteaseios.R
import me.naptila.neteaseios.channel.ChannelAccountSummary
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.proxy.ProxyDebugFlags
import me.naptila.neteaseios.proxy.ProxyTargetMode
import me.naptila.neteaseios.ui.theme.StatusSuccessContainerDark
import me.naptila.neteaseios.ui.theme.StatusSuccessContainerLight
import me.naptila.neteaseios.ui.theme.StatusSuccessDark
import me.naptila.neteaseios.ui.theme.StatusSuccessLight
import me.naptila.neteaseios.ui.theme.StatusWarningContainerDark
import me.naptila.neteaseios.ui.theme.StatusWarningContainerLight
import me.naptila.neteaseios.ui.theme.StatusWarningDark
import me.naptila.neteaseios.ui.theme.StatusWarningLight

private data class ChannelVisual(
    @param:DrawableRes val drawableRes: Int,
    val fullColorBitmap: Boolean,
    val accentLight: Color,
    val accentDark: Color,
    val iconPadding: Dp = 7.dp,
) {
    fun accent(dark: Boolean): Color = if (dark) accentDark else accentLight
}

private fun channelVisual(channel: ChannelType): ChannelVisual = when (channel) {
    ChannelType.M4399 -> ChannelVisual(R.drawable.ic_brand_4399, true, Color(0xFF16A34A), Color(0xFF4ADE80), 0.dp)
    ChannelType.BILIBILI -> ChannelVisual(R.drawable.ic_brand_bilibili, false, Color(0xFFFB7299), Color(0xFFFF85AD), 7.dp)
    ChannelType.HUAWEI -> ChannelVisual(R.drawable.ic_brand_huawei, false, Color(0xFFCF0A2C), Color(0xFFF87171), 7.dp)
    ChannelType.HONOR -> ChannelVisual(R.drawable.ic_brand_honor, false, Color(0xFF2563EB), Color(0xFF60A5FA), 4.dp)
    ChannelType.VIVO -> ChannelVisual(R.drawable.ic_brand_vivo, false, Color(0xFF415FFF), Color(0xFF818CF8), 4.dp)
    ChannelType.OPPO -> ChannelVisual(R.drawable.ic_brand_oppo, false, Color(0xFF059669), Color(0xFF34D399), 4.dp)
    ChannelType.MYAPP -> ChannelVisual(R.drawable.ic_brand_wechat, false, Color(0xFF07C160), Color(0xFF4ADE80), 7.dp)
    ChannelType.MYAPP_QQ -> ChannelVisual(R.drawable.ic_brand_qq, false, Color(0xFF0EA5E9), Color(0xFF38BDF8), 7.dp)
    ChannelType.UC -> ChannelVisual(R.drawable.ic_brand_uc, true, Color(0xFFEA580C), Color(0xFFFB923C), 0.dp)
}

@Composable
private fun ChannelBrandBadge(
    channel: ChannelType,
    dark: Boolean,
    size: Dp,
) {
    val visual = channelVisual(channel)
    val accent = visual.accent(dark)
    if (visual.fullColorBitmap) {
        Image(
            painter = painterResource(visual.drawableRes),
            contentDescription = channel.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(12.dp)),
        )
    } else {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = accent.copy(alpha = if (dark) 0.22f else 0.13f),
            modifier = Modifier.size(size),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(visual.iconPadding),
            ) {
                Icon(
                    painter = painterResource(visual.drawableRes),
                    contentDescription = channel.displayName,
                    tint = accent,
                    modifier = Modifier.size(size - visual.iconPadding * 2),
                )
            }
        }
    }
}

@Composable
internal fun ProxyEngineCard(
    state: BridgeUiState,
    proxyLogs: List<String>,
    dark: Boolean,
    onSelectProxyMode: (ProxyTargetMode) -> Unit,
    onToggleProxyQrPersist: (Boolean) -> Unit,
    onToggleProxyOverlay: (Boolean) -> Unit,
    onLoginChannel: (ChannelType) -> Unit,
    onClearChannel: (ChannelType) -> Unit,
    onEditChannelConfig: (ChannelType) -> Unit,
    onSelectChannelSubAccount: (ChannelType, String) -> Unit,
    onUpdateDeepLinkOverride: (String) -> Unit,
    onResetDeepLinkOverride: () -> Unit,
    onStartAndLaunchGame: () -> Unit,
    onStopProxy: () -> Unit,
    onOpenForceStopSettings: () -> Unit,
    onClearProxyLogs: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val hasGame = state.currentGame != null
    val successBg = if (dark) StatusSuccessContainerDark else StatusSuccessContainerLight
    val successFg = if (dark) StatusSuccessDark else StatusSuccessLight
    val warnBg = if (dark) StatusWarningContainerDark else StatusWarningContainerLight
    val warnFg = if (dark) StatusWarningDark else StatusWarningLight

    var showAdvanced by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) }
    val context = LocalContext.current

    val selectedMode = state.proxyMode
    val selectedChannel = (selectedMode as? ProxyTargetMode.Channel)?.channelType
    val selectedChannelSummary = selectedChannel?.let { state.channelAccounts[it] }
    val channelArmed = selectedChannel != null && selectedChannelSummary?.loggedIn == true

    var focusedChannel by remember(state.currentGame?.spec?.packageName) {
        mutableStateOf(selectedChannel)
    }
    LaunchedEffect(selectedChannel) {
        if (selectedChannel != null) {
            focusedChannel = selectedChannel
        }
    }

    val borderColor by animateColorAsState(
        targetValue = when {
            state.proxyRuntime.running -> successFg.copy(alpha = 0.55f)
            hasGame -> scheme.primary.copy(alpha = 0.5f)
            else -> scheme.outlineVariant
        },
        animationSpec = tween(220),
        label = "proxyCardBorder",
    )

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Card 1: Official Modes & Launch Controls
        Card(
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = scheme.surface),
            border = BorderStroke(if (hasGame) 1.3.dp else 1.dp, borderColor),
            elevation = CardDefaults.cardElevation(defaultElevation = if (dark) 0.dp else 1.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "代理与登录",
                        style = MaterialTheme.typography.titleMedium,
                        color = scheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (state.proxyRuntime.running) successBg else scheme.surfaceVariant,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = if (state.proxyRuntime.running) AppIcons.Bolt else AppIcons.StopCircle,
                                contentDescription = null,
                                tint = if (state.proxyRuntime.running) successFg else scheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = if (state.proxyRuntime.running) ":${state.proxyRuntime.port}" else "未启动",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (state.proxyRuntime.running) successFg else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Official modes row with iOS / Android icons
                Text(
                    text = "官服模式",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OfficialPlatformCard(
                        iconRes = R.drawable.ic_brand_android,
                        iconTint = if (dark) Color(0xFF4ADE80) else Color(0xFF16A34A),
                        iconBg = if (dark) Color(0xFF163827) else Color(0xFFDCFCE7),
                        title = "安卓官服",
                        selected = selectedMode == ProxyTargetMode.OfficialAndroid,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectProxyMode(ProxyTargetMode.OfficialAndroid) },
                    )
                    OfficialPlatformCard(
                        iconRes = R.drawable.ic_brand_apple,
                        iconTint = if (dark) Color(0xFFE2E8F0) else Color(0xFF1E293B),
                        iconBg = if (dark) Color(0xFF28354D) else Color(0xFFE2E8F0).copy(alpha = 0.7f),
                        title = "iOS 官服",
                        selected = selectedMode == ProxyTargetMode.OfficialIos,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectProxyMode(ProxyTargetMode.OfficialIos) },
                    )
                }

                if (selectedChannel == null) {
                    Surface(
                        shape = RoundedCornerShape(13.dp),
                        color = scheme.surfaceVariant.copy(alpha = if (dark) 0.35f else 0.48f),
                        border = BorderStroke(1.dp, scheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleProxyQrPersist(!state.proxyQrPersist) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "记住账号",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = scheme.onSurface,
                                )
                                Text(
                                    text = "扫码登录时保留官服账号",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = state.proxyQrPersist,
                                onCheckedChange = onToggleProxyQrPersist,
                            )
                        }
                    }
                }

                // Optional floating overlay toggle to keep proxy visible & prevent OEM background freezing
                val overlayActive = state.proxyOverlayEnabled && state.hasOverlayPermission
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = scheme.surfaceVariant.copy(alpha = if (dark) 0.35f else 0.48f),
                    border = BorderStroke(1.dp, scheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleProxyOverlay(!overlayActive) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "悬浮窗防冻结",
                                style = MaterialTheme.typography.titleSmall,
                                color = scheme.onSurface,
                            )
                            Text(
                                text = when {
                                    overlayActive -> "代理运行时显示悬浮球，可快捷切平台或停止"
                                    state.proxyOverlayEnabled && !state.hasOverlayPermission -> "尚未授予悬浮窗权限，开启将前往授权"
                                    else -> "减少切回游戏时代理被系统后台冻结"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = overlayActive,
                            onCheckedChange = onToggleProxyOverlay,
                        )
                    }
                }

                // Active channel status hint (official modes are already highlighted above)
                if (selectedChannel != null) {
                    Surface(
                        shape = RoundedCornerShape(13.dp),
                        color = if (channelArmed) successBg else scheme.surfaceVariant.copy(alpha = if (dark) 0.45f else 0.6f),
                        border = BorderStroke(
                            1.dp,
                            if (channelArmed) successFg.copy(alpha = 0.35f) else scheme.outlineVariant,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = AppIcons.QrCode,
                                contentDescription = null,
                                tint = if (channelArmed) successFg else scheme.primary,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = if (channelArmed) {
                                    "${selectedChannel.displayName}（游戏内点「扫码登录」自动登录）"
                                } else {
                                    "请先在下方登录「${selectedChannel.displayName}」"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (channelArmed) successFg else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Primary launch & stop buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onStartAndLaunchGame,
                        enabled = !state.busy,
                        shape = RoundedCornerShape(15.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = scheme.primary),
                        contentPadding = PaddingValues(vertical = 14.dp, horizontal = 16.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = AppIcons.Play,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                !hasGame -> "先选择目标游戏"
                                state.proxyRuntime.running -> "冷启并进入游戏"
                                else -> "启动代理并冷启游戏"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (state.proxyRuntime.running) {
                        FilledTonalButton(
                            onClick = onStopProxy,
                            shape = RoundedCornerShape(15.dp),
                            contentPadding = PaddingValues(vertical = 14.dp, horizontal = 14.dp),
                        ) {
                            Icon(
                                imageVector = AppIcons.StopCircle,
                                contentDescription = "停止代理",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("停止", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                OutlinedButton(
                    onClick = onOpenForceStopSettings,
                    enabled = hasGame,
                    shape = RoundedCornerShape(13.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = AppIcons.StopCircle,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "先强停游戏",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Cold-start & anti-freeze reminder (text-only; OEM battery settings vary across devices)
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = warnBg,
                    border = BorderStroke(1.dp, warnFg.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = AppIcons.Alert,
                            contentDescription = null,
                            tint = warnFg,
                            modifier = Modifier.padding(top = 1.dp).size(16.dp),
                        )
                        Text(
                            text = "首次启动前请先点「先强停游戏」彻底结束后台，再点「启动代理并冷启游戏」。为避免切回游戏时代理被系统冻结，请自行在手机系统设置中将本应用设为允许后台运行 / 不限制电池优化。",
                            style = MaterialTheme.typography.bodySmall,
                            color = warnFg,
                        )
                    }
                }
            }
        }

        // Card 2: Third-party Android Channels (3x3 Grid Layout)
        Card(
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = scheme.surface),
            border = BorderStroke(1.dp, scheme.outlineVariant),
            elevation = CardDefaults.cardElevation(defaultElevation = if (dark) 0.dp else 1.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "第三方安卓渠道服",
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                )

                val visibleChannels = remember(state.configuredChannels) {
                    if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                        ChannelType.entries.sortedByDescending { it in state.configuredChannels }
                    } else {
                        ChannelType.entries.filter { it in state.configuredChannels }
                    }
                }
                val rows = remember(visibleChannels) { visibleChannels.chunked(3) }

                if (visibleChannels.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(13.dp),
                        color = scheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (hasGame) {
                                "当前游戏暂未适配第三方渠道服，可使用上方官服模式。"
                            } else {
                                "选择目标游戏后，将自动显示该游戏支持的渠道服。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (rowItems in rows) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (channel in rowItems) {
                                    val configured = channel in state.configuredChannels
                                    val summary = state.channelAccounts[channel] ?: ChannelAccountSummary(channel, false)
                                    val isActiveMode = selectedChannel == channel
                                    val isFocused = focusedChannel == channel
                                    ChannelGridTile(
                                        channel = channel,
                                        summary = summary,
                                        configured = configured,
                                        isActiveMode = isActiveMode,
                                        isFocused = isFocused,
                                        dark = dark,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            val alreadyFocused = focusedChannel == channel
                                            focusedChannel = channel
                                            when {
                                                summary.loggedIn -> onSelectProxyMode(ProxyTargetMode.Channel(channel))
                                                configured && alreadyFocused -> onLoginChannel(channel)
                                                !configured && alreadyFocused && ProxyDebugFlags.ENABLE_DEBUG_SETTINGS ->
                                                    onEditChannelConfig(channel)
                                            }
                                        },
                                    )
                                }
                                repeat(3 - rowItems.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // Compact Action Panel for the focused / active channel
                val detailChannel = (focusedChannel ?: selectedChannel)?.takeIf { it in visibleChannels }
                if (detailChannel != null) {
                    val detailConfigured = detailChannel in state.configuredChannels
                    val detailSummary = state.channelAccounts[detailChannel] ?: ChannelAccountSummary(detailChannel, false)
                    ChannelDetailBar(
                        channel = detailChannel,
                        summary = detailSummary,
                        configured = detailConfigured,
                        isActiveMode = selectedChannel == detailChannel,
                        dark = dark,
                        onActivate = { onSelectProxyMode(ProxyTargetMode.Channel(detailChannel)) },
                        onLogin = { onLoginChannel(detailChannel) },
                        onClear = { onClearChannel(detailChannel) },
                        onEditConfig = { onEditChannelConfig(detailChannel) },
                        onSelectSubAccount = { subId -> onSelectChannelSubAccount(detailChannel, subId) },
                    )
                }
            }
        }

        // Card 3: DeepLink & Logs (Only enabled when ProxyDebugFlags.ENABLE_DEBUG_SETTINGS is flipped true in code)
        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = scheme.surface),
                border = BorderStroke(1.dp, scheme.outlineVariant),
                elevation = CardDefaults.cardElevation(defaultElevation = if (dark) 0.dp else 1.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showAdvanced = !showAdvanced }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = AppIcons.Tune,
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "深链与调试设置",
                                style = MaterialTheme.typography.titleSmall,
                                color = scheme.onSurface,
                            )
                        }
                        Text(
                            text = if (showAdvanced) "收起" else "展开",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.primary,
                        )
                    }

                    if (showAdvanced) {
                        val inspection = state.proxyInspection
                        val autoUri = inspection?.primaryDeepLinkUri.orEmpty()
                        Text(
                            text = buildString {
                                append("检测结果：")
                                if (inspection?.hasUniDeepLink == true) {
                                    append("已找到 UniDeepLinkActivity")
                                    if (autoUri.isNotBlank()) append(" ($autoUri)")
                                } else {
                                    append("未自动检测到 UniDeepLinkActivity，可手动填写深链或切换「经典模式」")
                                }
                                if (inspection?.usesCleartextTraffic == false) {
                                    append(" · 注意：目标 APK 未开启明文 HTTP")
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )

                        OutlinedTextField(
                            value = state.effectiveDeepLinkUri,
                            onValueChange = onUpdateDeepLinkOverride,
                            label = { Text("冷启深链 URI（如 ntes://game.mobile/sky）") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        if (state.deepLinkOverride.isNotBlank() && autoUri.isNotBlank()) {
                            TextButton(
                                onClick = onResetDeepLinkOverride,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            ) {
                                Text("恢复自动识别 ($autoUri)", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    // Logs header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showLogs = !showLogs }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = AppIcons.Terminal,
                                contentDescription = null,
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "实时代理日志 (${proxyLogs.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = scheme.onSurface,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (showLogs && proxyLogs.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(
                                            ClipData.newPlainText(
                                                "mpay_proxy_logs",
                                                proxyLogs.joinToString("\n"),
                                            ),
                                        )
                                        Toast.makeText(context, "已复制代理日志", Toast.LENGTH_SHORT).show()
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                ) {
                                    Text("复制", style = MaterialTheme.typography.labelMedium)
                                }
                                TextButton(
                                    onClick = onClearProxyLogs,
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                ) {
                                    Text("清空", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            Text(
                                text = if (showLogs) "收起" else "展开",
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.primary,
                            )
                        }
                    }

                    if (showLogs) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (dark) Color(0xFF0E1522) else Color(0xFF141A24),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 240.dp),
                        ) {
                            val logText = if (proxyLogs.isEmpty()) {
                                "暂无日志，启动代理并冷启目标游戏后将在此显示请求转发与改写状态。"
                            } else {
                                proxyLogs.asReversed().joinToString("\n")
                            }
                            Text(
                                text = logText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                ),
                                color = Color(0xFF8BE9FD),
                                modifier = Modifier
                                    .padding(12.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfficialPlatformCard(
    @DrawableRes iconRes: Int,
    iconTint: Color,
    iconBg: Color,
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) scheme.primaryContainer.copy(alpha = 0.72f)
        else scheme.surfaceVariant.copy(alpha = 0.42f),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) scheme.primary else scheme.outlineVariant,
        ),
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(11.dp),
                color = iconBg,
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) scheme.primary else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ChannelGridTile(
    channel: ChannelType,
    summary: ChannelAccountSummary,
    configured: Boolean,
    isActiveMode: Boolean,
    isFocused: Boolean,
    dark: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val visual = channelVisual(channel)
    val accent = visual.accent(dark)
    val successFg = if (dark) StatusSuccessDark else StatusSuccessLight

    val bg = when {
        isActiveMode -> accent.copy(alpha = if (dark) 0.22f else 0.12f)
        isFocused -> scheme.primaryContainer.copy(alpha = 0.45f)
        configured -> scheme.surfaceVariant.copy(alpha = if (dark) 0.42f else 0.52f)
        else -> scheme.surfaceVariant.copy(alpha = 0.22f)
    }
    val border = when {
        isActiveMode -> accent
        isFocused -> scheme.primary.copy(alpha = 0.7f)
        else -> scheme.outlineVariant
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bg,
        border = BorderStroke(if (isActiveMode || isFocused) 1.5.dp else 1.dp, border),
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 10.dp),
        ) {
            // Top-right badge dot
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 2.dp),
            ) {
                when {
                    isActiveMode && summary.loggedIn -> {
                        Surface(
                            shape = CircleShape,
                            color = accent,
                            modifier = Modifier.size(16.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = AppIcons.Check,
                                    contentDescription = "已启用",
                                    tint = Color.White,
                                    modifier = Modifier.size(10.dp),
                                )
                            }
                        }
                    }
                    summary.loggedIn -> {
                        Icon(
                            imageVector = AppIcons.CheckCircle,
                            contentDescription = "已登录",
                            tint = successFg,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    !configured -> {
                        Icon(
                            imageVector = AppIcons.Info,
                            contentDescription = "暂不支持",
                            tint = scheme.outline.copy(alpha = 0.6f),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (configured) 1f else 0.58f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ChannelBrandBadge(channel = channel, dark = dark, size = 40.dp)

                Text(
                    text = channel.shortName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isActiveMode) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (isActiveMode) accent else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = when {
                        summary.loggedIn -> summary.nick
                        configured -> "未登录"
                        else -> "需配参"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (summary.loggedIn) successFg else scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun ChannelDetailBar(
    channel: ChannelType,
    summary: ChannelAccountSummary,
    configured: Boolean,
    isActiveMode: Boolean,
    dark: Boolean,
    onActivate: () -> Unit,
    onLogin: () -> Unit,
    onClear: () -> Unit,
    onEditConfig: () -> Unit,
    onSelectSubAccount: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val visual = channelVisual(channel)
    val accent = visual.accent(dark)
    val successBg = if (dark) StatusSuccessContainerDark else StatusSuccessContainerLight
    val successFg = if (dark) StatusSuccessDark else StatusSuccessLight

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceVariant.copy(alpha = if (dark) 0.48f else 0.55f),
        border = BorderStroke(1.dp, if (isActiveMode) accent.copy(alpha = 0.55f) else scheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ChannelBrandBadge(channel = channel, dark = dark, size = 36.dp)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = channel.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            color = scheme.onSurface,
                        )
                        if (isActiveMode && summary.loggedIn) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = successBg,
                            ) {
                                Text(
                                    text = "当前生效",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = successFg,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = when {
                            summary.loggedIn -> "账号：${summary.nick}"
                            configured -> channel.description
                            else -> "内置库暂未匹配此游戏的 ${channel.shortName} 参数，可手动填写"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                    IconButton(
                        onClick = onEditConfig,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = "编辑参数",
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }

            if ((channel == ChannelType.VIVO || channel == ChannelType.OPPO) &&
                summary.loggedIn &&
                summary.subAccounts.size > 1
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (sub in summary.subAccounts) {
                        val isCurrentSub = sub.id == summary.selectedSubId
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isCurrentSub) accent else scheme.surface,
                            border = BorderStroke(1.dp, if (isCurrentSub) accent else scheme.outlineVariant),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectSubAccount(sub.id) },
                        ) {
                            Text(
                                text = sub.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isCurrentSub) Color.White else scheme.onSurface,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!configured) {
                    if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                        Button(
                            onClick = onEditConfig,
                            shape = RoundedCornerShape(11.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                            modifier = Modifier.height(34.dp),
                        ) {
                            Text("配置渠道参数", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else {
                    if (summary.loggedIn && !isActiveMode) {
                        Button(
                            onClick = onActivate,
                            shape = RoundedCornerShape(11.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                            modifier = Modifier.height(34.dp),
                        ) {
                            Text("启用此渠道", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    FilledTonalButton(
                        onClick = onLogin,
                        shape = RoundedCornerShape(11.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text(
                            text = if (summary.loggedIn) "重新登录" else "立即登录",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    if (summary.loggedIn) {
                        TextButton(
                            onClick = onClear,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp),
                        ) {
                            Text(
                                text = "清除凭据",
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}
