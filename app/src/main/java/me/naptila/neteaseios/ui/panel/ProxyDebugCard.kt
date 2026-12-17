package me.naptila.neteaseios.ui.panel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.naptila.neteaseios.proxy.ProxyDebugFlags
import me.naptila.neteaseios.ui.AppIcons
import me.naptila.neteaseios.ui.BridgeUiState

@Composable
internal fun ProxyDebugCard(
    state: BridgeUiState,
    proxyLogs: List<String>,
    dark: Boolean,
    onUpdateDeepLinkOverride: (String) -> Unit,
    onResetDeepLinkOverride: () -> Unit,
    onClearProxyLogs: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    var showAdvanced by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) }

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
