package me.naptila.neteaseios.ui.panel

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.naptila.neteaseios.channel.BrandVisuals
import me.naptila.neteaseios.channel.ChannelAccountSummary
import me.naptila.neteaseios.channel.ChannelSavedAccount
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.SavedQrChannelAccount
import me.naptila.neteaseios.proxy.ProxyDebugFlags
import me.naptila.neteaseios.proxy.ProxyTargetMode
import me.naptila.neteaseios.ui.AppIcons
import me.naptila.neteaseios.ui.BridgeUiState
import me.naptila.neteaseios.ui.theme.StatusSuccessDark
import me.naptila.neteaseios.ui.theme.StatusSuccessLight
import me.naptila.neteaseios.ui.theme.StatusWarningDark
import me.naptila.neteaseios.ui.theme.StatusWarningLight

@Composable
private fun ChannelBrandBadge(
    channel: ChannelType,
    dark: Boolean,
    size: Dp,
) {
    val visual = BrandVisuals.forChannel(channel)
    val accent = Color(visual.accentArgb(dark))
    val iconPadding = visual.iconPaddingDp.dp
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
                modifier = Modifier.padding(iconPadding),
            ) {
                Icon(
                    painter = painterResource(visual.drawableRes),
                    contentDescription = channel.displayName,
                    tint = accent,
                    modifier = Modifier.size(size - iconPadding * 2),
                )
            }
        }
    }
}

@Composable
internal fun ProxyChannelsCard(
    state: BridgeUiState,
    dark: Boolean,
    onSelectProxyMode: (ProxyTargetMode) -> Unit,
    onLoginChannel: (ChannelType) -> Unit,
    onVerifyChannel: (ChannelType) -> Unit,
    onSelectChannelAccount: (ChannelType, String) -> Unit,
    onRemoveChannelAccount: (ChannelType, String) -> Unit,
    onVerifySavedQrAccount: (String) -> Unit,
    onRemoveSavedQrAccount: (String) -> Unit,
    onEditChannelConfig: (ChannelType) -> Unit,
    onSelectChannelSubAccount: (ChannelType, String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val hasGame = state.currentGame != null
    val selectedChannel = (state.proxyMode as? ProxyTargetMode.Channel)?.channelType

    var focusedChannel by remember(state.currentGame?.spec?.packageName) {
        mutableStateOf(selectedChannel)
    }
    LaunchedEffect(selectedChannel) {
        if (selectedChannel != null) {
            focusedChannel = selectedChannel
        }
    }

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
                text = "第三方渠道",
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
                            "当前游戏暂未适配第三方渠道，可使用上方官服模式。"
                        } else {
                            "选择目标游戏后，将自动显示该游戏支持的第三方渠道。"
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
                                val isExpired = channel in state.expiredChannels
                                ChannelGridTile(
                                    channel = channel,
                                    summary = summary,
                                    configured = configured,
                                    isActiveMode = isActiveMode,
                                    isFocused = isFocused,
                                    isExpired = isExpired,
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
                    isVerifying = state.verifyingChannel == detailChannel,
                    verifyBusy = state.verifyingChannel != null,
                    isExpired = detailChannel in state.expiredChannels,
                    dark = dark,
                    onActivate = { onSelectProxyMode(ProxyTargetMode.Channel(detailChannel)) },
                    onLogin = { onLoginChannel(detailChannel) },
                    onVerify = { onVerifyChannel(detailChannel) },
                    onSelectAccount = { accountId -> onSelectChannelAccount(detailChannel, accountId) },
                    onRemoveAccount = { accountId -> onRemoveChannelAccount(detailChannel, accountId) },
                    onEditConfig = { onEditChannelConfig(detailChannel) },
                    onSelectSubAccount = { subId -> onSelectChannelSubAccount(detailChannel, subId) },
                )
            }

            if (state.savedQrAccounts.isNotEmpty()) {
                SavedQrAccountsSection(
                    accounts = state.savedQrAccounts,
                    activeSavedQrId = (state.proxyMode as? ProxyTargetMode.SavedQr)?.recordId,
                    verifyingSavedQrId = state.verifyingSavedQrId,
                    verifyBusy = state.verifyingChannel != null || state.verifyingSavedQrId != null,
                    dark = dark,
                    onSelect = { acct ->
                        onSelectProxyMode(
                            ProxyTargetMode.SavedQr(
                                recordId = acct.id,
                                loginChannel = acct.loginChannel,
                                label = acct.displayLabel,
                            ),
                        )
                    },
                    onVerify = onVerifySavedQrAccount,
                    onRemove = onRemoveSavedQrAccount,
                )
            }
        }
    }
}

@Composable
private fun SavedQrAccountsSection(
    accounts: List<SavedQrChannelAccount>,
    activeSavedQrId: String?,
    verifyingSavedQrId: String?,
    verifyBusy: Boolean,
    dark: Boolean,
    onSelect: (SavedQrChannelAccount) -> Unit,
    onVerify: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val warnFg = if (dark) StatusWarningDark else StatusWarningLight
    var expanded by remember(accounts.isEmpty()) { mutableStateOf(activeSavedQrId != null) }
    var pendingDelete by remember { mutableStateOf<SavedQrChannelAccount?>(null) }

    LaunchedEffect(activeSavedQrId) {
        if (activeSavedQrId != null) {
            expanded = true
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("移除扫码缓存") },
            text = { Text("确定移除「${target.displayLabel}」吗？移除后如需登录该渠道需重新扫码。") },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("取消")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        onRemove(target.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = scheme.error),
                ) {
                    Text("移除")
                }
            },
        )
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(180),
        label = "savedQrChevronRotation",
    )
    val activeAcct = accounts.firstOrNull { it.id == activeSavedQrId }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceVariant.copy(alpha = if (dark) 0.42f else 0.5f),
        border = BorderStroke(
            1.dp,
            if (activeAcct != null) scheme.primary.copy(alpha = 0.55f) else scheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = AppIcons.QrCode,
                    contentDescription = null,
                    tint = if (activeAcct != null) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (activeAcct != null) "扫码缓存 · ${activeAcct.displayLabel}" else "扫码缓存",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (activeAcct != null) scheme.primary else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${accounts.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Icon(
                    imageVector = AppIcons.ChevronDown,
                    contentDescription = if (expanded) "收起扫码缓存" else "展开扫码缓存",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = scheme.outlineVariant.copy(alpha = 0.6f),
                    )
                    val nowMs = System.currentTimeMillis()
                    for (acct in accounts) {
                        val isCurrent = acct.id == activeSavedQrId
                        val isVerifying = acct.id == verifyingSavedQrId
                        val effectiveExp = maxOf(
                            acct.expiresAt,
                            if (acct.hasRefreshToken) acct.refreshExpiresAt else 0L,
                        )
                        val (statusBadge, isExpiredBadge) = when {
                            acct.invalidated -> "已失效" to true
                            effectiveExp > 0L -> {
                                val remainingMs = effectiveExp - nowMs
                                when {
                                    remainingMs <= 0L -> "已过期" to true
                                    remainingMs < 3_600_000L -> {
                                        val mins = ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                                        "剩${mins}分" to false
                                    }
                                    remainingMs < 86_400_000L -> "剩${remainingMs / 3_600_000L}小时" to false
                                    else -> {
                                        val days = remainingMs / 86_400_000L
                                        val hours = (remainingMs % 86_400_000L) / 3_600_000L
                                        val text = when {
                                            days >= 4L -> "剩${days}天"
                                            hours > 0L -> "剩${days}天${hours}时"
                                            else -> "剩${days}天"
                                        }
                                        text to false
                                    }
                                }
                            }
                            else -> {
                                val ageHours = if (acct.savedAt > 0L) ((nowMs - acct.savedAt).coerceAtLeast(0L) / 3_600_000L) else 0L
                                val likelyExpired = acct.savedAt > 0L && ageHours >= 72L
                                val label = when {
                                    acct.savedAt <= 0L -> ""
                                    likelyExpired -> "可能已过期"
                                    ageHours < 1L -> "刚刚"
                                    ageHours < 24L -> "${ageHours}小时前"
                                    else -> "${ageHours / 24L}天前"
                                }
                                label to likelyExpired
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isCurrent) scheme.primary.copy(alpha = if (dark) 0.16f else 0.09f)
                                    else Color.Transparent,
                                )
                                .clickable { onSelect(acct) }
                                .padding(start = 13.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (isCurrent) {
                                Icon(
                                    imageVector = AppIcons.Check,
                                    contentDescription = null,
                                    tint = scheme.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                            } else {
                                Spacer(modifier = Modifier.size(14.dp))
                            }
                            Text(
                                text = acct.displayLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) scheme.primary else scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (statusBadge.isNotBlank()) {
                                Text(
                                    text = statusBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isExpiredBadge) warnFg else scheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { onVerify(acct.id) },
                                enabled = !verifyBusy,
                                modifier = Modifier.size(28.dp),
                            ) {
                                if (isVerifying) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = scheme.primary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                } else {
                                    Icon(
                                        imageVector = AppIcons.Refresh,
                                        contentDescription = "检测并续期",
                                        tint = if (isExpiredBadge) warnFg else scheme.onSurfaceVariant.copy(alpha = 0.78f),
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { pendingDelete = acct },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = AppIcons.Trash,
                                    contentDescription = "移除扫码缓存",
                                    tint = scheme.onSurfaceVariant.copy(alpha = 0.78f),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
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
    isExpired: Boolean,
    dark: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = Color(BrandVisuals.forChannel(channel).accentArgb(dark))
    val successFg = if (dark) StatusSuccessDark else StatusSuccessLight
    val warnFg = if (dark) StatusWarningDark else StatusWarningLight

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
            // Top-right status icon badge
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 2.dp),
            ) {
                when {
                    summary.loggedIn && isExpired -> {
                        Icon(
                            imageVector = AppIcons.Alert,
                            contentDescription = "凭证已过期",
                            tint = warnFg,
                            modifier = Modifier.size(14.dp),
                        )
                    }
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
                        summary.loggedIn && isExpired -> "已过期"
                        summary.loggedIn -> summary.nick
                        configured -> "未登录"
                        else -> "需配参"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        summary.loggedIn && isExpired -> warnFg
                        summary.loggedIn -> successFg
                        else -> scheme.onSurfaceVariant
                    },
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
    isVerifying: Boolean,
    verifyBusy: Boolean,
    isExpired: Boolean,
    dark: Boolean,
    onActivate: () -> Unit,
    onLogin: () -> Unit,
    onVerify: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onRemoveAccount: (String) -> Unit,
    onEditConfig: () -> Unit,
    onSelectSubAccount: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = Color(BrandVisuals.forChannel(channel).accentArgb(dark))
    val warnFg = if (dark) StatusWarningDark else StatusWarningLight

    var accountsExpanded by remember(channel) { mutableStateOf(false) }
    var subAccountsExpanded by remember(channel, summary.activeAccountId) { mutableStateOf(false) }
    var pendingDeleteAccount by remember(channel) { mutableStateOf<ChannelSavedAccount?>(null) }

    LaunchedEffect(summary.loggedIn) {
        if (!summary.loggedIn) {
            accountsExpanded = false
            subAccountsExpanded = false
            pendingDeleteAccount = null
        }
    }

    pendingDeleteAccount?.let { targetAcct ->
        AlertDialog(
            onDismissRequest = { pendingDeleteAccount = null },
            title = { Text("移除渠道账号") },
            text = { Text("确定移除「${targetAcct.nick}」吗？移除后如需使用需重新登录。") },
            dismissButton = {
                TextButton(onClick = { pendingDeleteAccount = null }) {
                    Text("取消")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteAccount = null
                        onRemoveAccount(targetAcct.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = scheme.error),
                ) {
                    Text("移除")
                }
            },
        )
    }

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
                ChannelBrandBadge(channel = channel, dark = dark, size = 34.dp)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = channel.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!summary.loggedIn) {
                        Text(
                            text = if (configured) {
                                channel.description
                            } else {
                                "内置库暂未匹配此游戏的 ${channel.shortName} 参数，可手动填写"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!configured) {
                    if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                        Button(
                            onClick = onEditConfig,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text("配参", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else if (!summary.loggedIn) {
                    FilledTonalButton(
                        onClick = onLogin,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Text("登录", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!isActiveMode) {
                            Button(
                                onClick = onActivate,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text("启用", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        IconButton(
                            onClick = onVerify,
                            enabled = !verifyBusy,
                            modifier = Modifier.size(30.dp),
                        ) {
                            if (isVerifying) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = accent,
                                    modifier = Modifier.size(15.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = AppIcons.Refresh,
                                    contentDescription = "刷新并检测凭证",
                                    tint = if (isExpired) warnFg else scheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = onLogin,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(30.dp),
                        ) {
                            Icon(
                                imageVector = AppIcons.Plus,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("添加", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS && configured) {
                    IconButton(
                        onClick = onEditConfig,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = "编辑参数",
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Expandable multi-account selector (collapsed by default to keep UI clean)
            if (summary.loggedIn && summary.accounts.isNotEmpty()) {
                val chevronRotation by animateFloatAsState(
                    targetValue = if (accountsExpanded) 180f else 0f,
                    animationSpec = tween(180),
                    label = "accountChevronRotation",
                )
                val duplicateNicks = remember(summary.accounts) {
                    summary.accounts.groupingBy { it.nick }.eachCount().filterValues { it > 1 }.keys
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.surface,
                    border = BorderStroke(
                        1.dp,
                        when {
                            isExpired -> warnFg.copy(alpha = 0.65f)
                            accountsExpanded -> accent.copy(alpha = 0.55f)
                            else -> scheme.outlineVariant
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { accountsExpanded = !accountsExpanded }
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (isExpired) AppIcons.Alert else AppIcons.CheckCircle,
                                contentDescription = if (isExpired) "凭证已过期" else null,
                                tint = if (isExpired) warnFg else accent,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = summary.nick,
                                style = MaterialTheme.typography.titleSmall,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isExpired) {
                                Text(
                                    text = "已过期",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = warnFg,
                                )
                            } else if (summary.accounts.size > 1) {
                                Text(
                                    text = "${summary.accounts.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                imageVector = AppIcons.ChevronDown,
                                contentDescription = if (accountsExpanded) "收起账号列表" else "展开账号列表",
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(16.dp)
                                    .graphicsLayer { rotationZ = chevronRotation },
                            )
                        }

                        AnimatedVisibility(
                            visible = accountsExpanded,
                            enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                            exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = scheme.outlineVariant.copy(alpha = 0.6f),
                                )
                                for (acct in summary.accounts) {
                                    val isCurrent = acct.id == summary.activeAccountId
                                    val disambiguator = if (acct.nick in duplicateNicks) {
                                        val tail = acct.uid.ifBlank { acct.id }.takeLast(4)
                                        if (tail.isNotBlank()) " (…$tail)" else ""
                                    } else {
                                        ""
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(
                                                if (isCurrent) accent.copy(alpha = if (dark) 0.14f else 0.08f)
                                                else Color.Transparent,
                                            )
                                            .clickable {
                                                if (!isCurrent) {
                                                    onSelectAccount(acct.id)
                                                }
                                                accountsExpanded = false
                                            }
                                            .padding(start = 11.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (isCurrent) {
                                            Icon(
                                                imageVector = AppIcons.Check,
                                                contentDescription = null,
                                                tint = accent,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        } else {
                                            Spacer(modifier = Modifier.size(14.dp))
                                        }
                                        Text(
                                            text = "${acct.nick}$disambiguator",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isCurrent) accent else scheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(
                                            onClick = { pendingDeleteAccount = acct },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(
                                                imageVector = AppIcons.Trash,
                                                contentDescription = "移除账号",
                                                tint = scheme.onSurfaceVariant.copy(alpha = 0.78f),
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if ((channel == ChannelType.VIVO ||
                    channel == ChannelType.OPPO ||
                    channel == ChannelType.UC ||
                    channel == ChannelType.GUOPAN) &&
                summary.loggedIn &&
                summary.subAccounts.size > 1
            ) {
                val subChevronRotation by animateFloatAsState(
                    targetValue = if (subAccountsExpanded) 180f else 0f,
                    animationSpec = tween(180),
                    label = "subAccountChevronRotation",
                )
                val currentSub = summary.subAccounts.firstOrNull { it.id == summary.selectedSubId }
                    ?: summary.subAccounts.first()

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.surface,
                    border = BorderStroke(
                        1.dp,
                        if (subAccountsExpanded) accent.copy(alpha = 0.55f) else scheme.outlineVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { subAccountsExpanded = !subAccountsExpanded }
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = accent.copy(alpha = if (dark) 0.18f else 0.10f),
                            ) {
                                Text(
                                    text = "小号",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = accent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = currentSub.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${summary.subAccounts.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                            Icon(
                                imageVector = AppIcons.ChevronDown,
                                contentDescription = if (subAccountsExpanded) "收起小号列表" else "展开小号列表",
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(16.dp)
                                    .graphicsLayer { rotationZ = subChevronRotation },
                            )
                        }

                        AnimatedVisibility(
                            visible = subAccountsExpanded,
                            enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                            exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = scheme.outlineVariant.copy(alpha = 0.6f),
                                )
                                for (sub in summary.subAccounts) {
                                    val isCurrentSub = sub.id == summary.selectedSubId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(
                                                if (isCurrentSub) accent.copy(alpha = if (dark) 0.14f else 0.08f)
                                                else Color.Transparent,
                                            )
                                            .clickable {
                                                if (!isCurrentSub) {
                                                    onSelectSubAccount(sub.id)
                                                }
                                                subAccountsExpanded = false
                                            }
                                            .padding(horizontal = 11.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (isCurrentSub) {
                                            Icon(
                                                imageVector = AppIcons.Check,
                                                contentDescription = null,
                                                tint = accent,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        } else {
                                            Spacer(modifier = Modifier.size(14.dp))
                                        }
                                        Text(
                                            text = sub.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isCurrentSub) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isCurrentSub) accent else scheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
