package me.naptila.neteaseios.ui.panel

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.naptila.neteaseios.bridge.SeedTransportMode
import me.naptila.neteaseios.ui.AppIcons
import me.naptila.neteaseios.ui.BridgeUiState
import me.naptila.neteaseios.ui.theme.StatusSuccessDark
import me.naptila.neteaseios.ui.theme.StatusSuccessLight
import me.naptila.neteaseios.ui.theme.StatusWarningContainerDark
import me.naptila.neteaseios.ui.theme.StatusWarningContainerLight
import me.naptila.neteaseios.ui.theme.StatusWarningDark
import me.naptila.neteaseios.ui.theme.StatusWarningLight

@Composable
internal fun PrepareIosCard(
    state: BridgeUiState,
    dark: Boolean,
    onSelectTransportMode: (SeedTransportMode) -> Unit,
    onToggleNonEmptyToken: (Boolean) -> Unit,
    onToggleRememberAccount: (Boolean) -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onAuthorizeSafDirectory: () -> Unit,
    onPrepareIosLogin: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val hasGame = state.currentGame != null
    val warnBg = if (dark) StatusWarningContainerDark else StatusWarningContainerLight
    val warnFg = if (dark) StatusWarningDark else StatusWarningLight

    val borderColor by animateColorAsState(
        targetValue = when {
            state.submittedCurrent -> (if (dark) StatusSuccessDark else StatusSuccessLight).copy(alpha = 0.45f)
            hasGame -> scheme.primary.copy(alpha = 0.5f)
            else -> scheme.outlineVariant
        },
        animationSpec = tween(220),
        label = "cardBorder"
    )

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(if (hasGame) 1.3.dp else 1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = if (dark) 0.dp else 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "准备 iOS 登录",
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface
                )
                Text(
                    text = "先在游戏主页登好账号 → 点下方准备 → 回游戏「切换账号」重登",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TransportModeOptionItem(
                    title = "标准缓存（默认）",
                    description = "适用于光·遇等大多数官服游戏",
                    selected = state.transportMode == SeedTransportMode.STANDARD,
                    enabled = !state.busy,
                    onClick = { onSelectTransportMode(SeedTransportMode.STANDARD) }
                )

                TransportModeOptionItem(
                    title = "共享目录（SAF · 阴阳师适用）",
                    description = "授权 Android/media 写入，适配无缓存接口游戏",
                    selected = state.transportMode == SeedTransportMode.SAF_MEDIA,
                    enabled = !state.busy,
                    onClick = { onSelectTransportMode(SeedTransportMode.SAF_MEDIA) }
                )

                if (state.transportMode == SeedTransportMode.SAF_MEDIA) {
                    val authToneFg = if (state.safAuthorized) {
                        if (dark) StatusSuccessDark else StatusSuccessLight
                    } else {
                        scheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(13.dp),
                        color = scheme.surfaceVariant.copy(alpha = if (dark) 0.5f else 0.65f),
                        border = BorderStroke(1.dp, scheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.Folder,
                                contentDescription = null,
                                tint = authToneFg,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                text = if (state.safAuthorized) "已授权 Android/media" else "待授权 Android/media",
                                style = MaterialTheme.typography.bodySmall,
                                color = authToneFg,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onAuthorizeSafDirectory,
                                enabled = !state.busy,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = if (state.safAuthorized) "更换" else "授权",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }

                CompatibilityToggleItem(
                    title = "非空占位凭证（新版阴阳师适用）",
                    description = "默认关闭；仅在准备后重登仍是安卓号时开启",
                    checked = state.nonEmptyToken,
                    enabled = !state.busy,
                    onCheckedChange = onToggleNonEmptyToken
                )

                CompatibilityToggleItem(
                    title = "旧版组件记住标记（决战！平安京适用）",
                    description = "默认关闭；其他游戏开启会导致「切换账号」列表隐藏记录需重登",
                    checked = state.rememberAccount,
                    enabled = !state.busy,
                    onCheckedChange = onToggleRememberAccount
                )

                val overlayActive = state.proxyOverlayEnabled && state.hasOverlayPermission
                CompatibilityToggleItem(
                    title = "悬浮窗防冻结",
                    description = when {
                        overlayActive -> "准备期间显示悬浮胶囊，完成后自动消失"
                        state.proxyOverlayEnabled && !state.hasOverlayPermission -> "尚未授予悬浮窗权限，开启将前往授权"
                        else -> "减少拉起游戏网页时本地服务被系统后台冻结"
                    },
                    checked = overlayActive,
                    enabled = !state.busy,
                    onCheckedChange = onToggleOverlay
                )
            }

            Button(
                onClick = onPrepareIosLogin,
                enabled = !state.busy,
                shape = RoundedCornerShape(15.dp),
                colors = ButtonDefaults.buttonColors(containerColor = scheme.primary),
                contentPadding = PaddingValues(vertical = 15.dp, horizontal = 20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = AppIcons.UserScan,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (hasGame) "一键准备 iOS 登录" else "先选择目标游戏",
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Surface(
                shape = RoundedCornerShape(13.dp),
                color = warnBg,
                border = BorderStroke(1.dp, warnFg.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = AppIcons.Alert,
                        contentDescription = null,
                        tint = warnFg,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(17.dp)
                    )
                    Text(
                        text = "若准备前已点开登录弹窗，回游戏必须先点右上角「×」关闭再重开，直接点旧列表会一直转圈。",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = warnFg
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(13.dp),
                color = scheme.surfaceVariant.copy(alpha = if (dark) 0.45f else 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "• 切号后若变回安卓号：在「切换账号」里再点登一次即恢复 iOS。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                    Text(
                        text = "• 想切回安卓角色：在「切换账号」列表删掉该账号记录后重登。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
internal fun SelectionIndicator(selected: Boolean) {
    val scheme = MaterialTheme.colorScheme
    if (selected) {
        Surface(
            shape = CircleShape,
            color = scheme.primary,
            modifier = Modifier.size(20.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = AppIcons.Check,
                    contentDescription = null,
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    } else {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(Color.Transparent)
        ) {
            Surface(
                shape = CircleShape,
                color = Color.Transparent,
                border = BorderStroke(1.5.dp, scheme.outline),
                modifier = Modifier.fillMaxSize()
            ) {}
        }
    }
}

@Composable
private fun CompatibilityToggleItem(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (checked) scheme.primaryContainer.copy(alpha = 0.55f)
        else scheme.surfaceVariant.copy(alpha = 0.38f),
        border = BorderStroke(
            width = if (checked) 1.4.dp else 1.dp,
            color = if (checked) scheme.primary else scheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = scheme.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled
            )
        }
    }
}

@Composable
private fun TransportModeOptionItem(
    title: String,
    description: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) scheme.primaryContainer.copy(alpha = 0.6f)
        else scheme.surfaceVariant.copy(alpha = 0.38f),
        border = BorderStroke(
            width = if (selected) 1.4.dp else 1.dp,
            color = if (selected) scheme.primary else scheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = scheme.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
            SelectionIndicator(selected = selected)
        }
    }
}
