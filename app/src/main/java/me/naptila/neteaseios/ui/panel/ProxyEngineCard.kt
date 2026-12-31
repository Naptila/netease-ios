package me.naptila.neteaseios.ui.panel

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.naptila.neteaseios.channel.BrandVisuals
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.proxy.ProxyDebugFlags
import me.naptila.neteaseios.proxy.ProxyTargetMode
import me.naptila.neteaseios.ui.AppIcons
import me.naptila.neteaseios.ui.BridgeUiState
import me.naptila.neteaseios.ui.theme.StatusSuccessContainerDark
import me.naptila.neteaseios.ui.theme.StatusSuccessContainerLight
import me.naptila.neteaseios.ui.theme.StatusSuccessDark
import me.naptila.neteaseios.ui.theme.StatusSuccessLight
import me.naptila.neteaseios.ui.theme.StatusWarningContainerDark
import me.naptila.neteaseios.ui.theme.StatusWarningContainerLight
import me.naptila.neteaseios.ui.theme.StatusWarningDark
import me.naptila.neteaseios.ui.theme.StatusWarningLight

@Composable
internal fun ProxyEngineCard(
    state: BridgeUiState,
    proxyLogs: List<String>,
    dark: Boolean,
    twoColumn: Boolean = false,
    onSelectProxyMode: (ProxyTargetMode) -> Unit,
    onToggleProxyQrPersist: (Boolean) -> Unit,
    onToggleProxyOverlay: (Boolean) -> Unit,
    onLoginChannel: (ChannelType) -> Unit,
    onVerifyChannel: (ChannelType) -> Unit,
    onSelectChannelAccount: (ChannelType, String) -> Unit,
    onRemoveChannelAccount: (ChannelType, String) -> Unit,
    onVerifySavedQrAccount: (String) -> Unit,
    onRemoveSavedQrAccount: (String) -> Unit,
    onEditChannelConfig: (ChannelType) -> Unit,
    onSelectChannelSubAccount: (ChannelType, String) -> Unit,
    onUpdateDeepLinkOverride: (String) -> Unit,
    onResetDeepLinkOverride: () -> Unit,
    onStartAndLaunchGame: () -> Unit,
    onStopProxy: () -> Unit,
    onOpenForceStopSettings: () -> Unit,
    onClearProxyLogs: () -> Unit,
) {
    val primaryCard: @Composable () -> Unit = {
        ProxyControlCard(
            state = state,
            dark = dark,
            onSelectProxyMode = onSelectProxyMode,
            onToggleProxyQrPersist = onToggleProxyQrPersist,
            onToggleProxyOverlay = onToggleProxyOverlay,
            onStartAndLaunchGame = onStartAndLaunchGame,
            onStopProxy = onStopProxy,
            onOpenForceStopSettings = onOpenForceStopSettings,
        )
    }

    val channelsCard: @Composable () -> Unit = {
        ProxyChannelsCard(
            state = state,
            dark = dark,
            onSelectProxyMode = onSelectProxyMode,
            onLoginChannel = onLoginChannel,
            onVerifyChannel = onVerifyChannel,
            onSelectChannelAccount = onSelectChannelAccount,
            onRemoveChannelAccount = onRemoveChannelAccount,
            onVerifySavedQrAccount = onVerifySavedQrAccount,
            onRemoveSavedQrAccount = onRemoveSavedQrAccount,
            onEditChannelConfig = onEditChannelConfig,
            onSelectChannelSubAccount = onSelectChannelSubAccount,
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (twoColumn) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(modifier = Modifier.weight(1f)) { primaryCard() }
                Box(modifier = Modifier.weight(1f)) { channelsCard() }
            }
        } else {
            primaryCard()
            channelsCard()
        }

        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
            ProxyDebugCard(
                state = state,
                proxyLogs = proxyLogs,
                dark = dark,
                onUpdateDeepLinkOverride = onUpdateDeepLinkOverride,
                onResetDeepLinkOverride = onResetDeepLinkOverride,
                onClearProxyLogs = onClearProxyLogs,
            )
        }
    }
}

@Composable
private fun ProxyControlCard(
    state: BridgeUiState,
    dark: Boolean,
    onSelectProxyMode: (ProxyTargetMode) -> Unit,
    onToggleProxyQrPersist: (Boolean) -> Unit,
    onToggleProxyOverlay: (Boolean) -> Unit,
    onStartAndLaunchGame: () -> Unit,
    onStopProxy: () -> Unit,
    onOpenForceStopSettings: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val hasGame = state.currentGame != null
    val successBg = if (dark) StatusSuccessContainerDark else StatusSuccessContainerLight
    val successFg = if (dark) StatusSuccessDark else StatusSuccessLight
    val warnBg = if (dark) StatusWarningContainerDark else StatusWarningContainerLight
    val warnFg = if (dark) StatusWarningDark else StatusWarningLight

    val selectedMode = state.proxyMode
    val selectedChannel = (selectedMode as? ProxyTargetMode.Channel)?.channelType
    val selectedSavedQr = selectedMode as? ProxyTargetMode.SavedQr
    val selectedChannelSummary = selectedChannel?.let { state.channelAccounts[it] }
    val channelArmed = selectedChannel != null && selectedChannelSummary?.loggedIn == true

    val borderColor by animateColorAsState(
        targetValue = when {
            state.proxyRuntime.running -> successFg.copy(alpha = 0.55f)
            hasGame -> scheme.primary.copy(alpha = 0.5f)
            else -> scheme.outlineVariant
        },
        animationSpec = tween(220),
        label = "proxyCardBorder",
    )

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
                    iconRes = BrandVisuals.OFFICIAL_ANDROID.drawableRes,
                    iconTint = Color(BrandVisuals.OFFICIAL_ANDROID.accentArgb(dark)),
                    iconBg = if (dark) Color(0xFF163827) else Color(0xFFDCFCE7),
                    title = "安卓官服",
                    selected = selectedMode == ProxyTargetMode.OfficialAndroid,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectProxyMode(ProxyTargetMode.OfficialAndroid) },
                )
                OfficialPlatformCard(
                    iconRes = BrandVisuals.OFFICIAL_IOS.drawableRes,
                    iconTint = Color(BrandVisuals.OFFICIAL_IOS.accentArgb(dark)),
                    iconBg = if (dark) Color(0xFF28354D) else Color(0xFFE2E8F0).copy(alpha = 0.7f),
                    title = "iOS 官服",
                    selected = selectedMode == ProxyTargetMode.OfficialIos,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectProxyMode(ProxyTargetMode.OfficialIos) },
                )
            }

            if (selectedChannel == null || selectedChannel.isOfficialIosChannel) {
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
                                text = "扫码登录时保留官服及渠道服账号",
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

            // Active channel / cached QR status hint (official modes are already highlighted above)
            if (selectedChannel != null || selectedSavedQr != null) {
                val isArmed = channelArmed || selectedSavedQr != null
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = if (isArmed) successBg else scheme.surfaceVariant.copy(alpha = if (dark) 0.45f else 0.6f),
                    border = BorderStroke(
                        1.dp,
                        if (isArmed) successFg.copy(alpha = 0.35f) else scheme.outlineVariant,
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
                            tint = if (isArmed) successFg else scheme.primary,
                            modifier = Modifier.size(17.dp),
                        )
                        val bannerText = when {
                            selectedSavedQr != null ->
                                "${selectedSavedQr.label}（游戏内点「扫码登录」自动登录）"
                            selectedChannel != null && channelArmed -> {
                                val activeNick = selectedChannelSummary?.nick.orEmpty()
                                val acctSuffix = if (activeNick.isNotBlank()) " · $activeNick" else ""
                                "${selectedChannel.displayName}$acctSuffix（游戏内点「扫码登录」自动登录）"
                            }
                            selectedChannel != null ->
                                "请先在下方登录「${selectedChannel.displayName}」"
                            else -> ""
                        }
                        Text(
                            text = bannerText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isArmed) successFg else scheme.onSurfaceVariant,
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
                        text = "首次使用请先强停游戏，再冷启进入。\n建议在系统设置中允许本应用后台运行，防止代理被冻结。",
                        style = MaterialTheme.typography.bodySmall,
                        color = warnFg,
                    )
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
