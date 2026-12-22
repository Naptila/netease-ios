package me.naptila.neteaseios.ui.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import me.naptila.neteaseios.channel.AppUpdateOffer
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog
import me.naptila.neteaseios.ui.AppIcons

internal data class ActiveQrDialog(
    val channel: ChannelType,
    val gameKey: String,
    val config: ChannelConfig,
)

internal data class ActiveSmsDialog(
    val channel: ChannelType,
    val gameKey: String,
    val config: ChannelConfig,
)

internal data class ActiveConfigEditor(
    val packageName: String,
    val detectedGameId: String?,
    val channel: ChannelType,
)

@Composable
internal fun MainModalDialogs(
    showSecurityNotice: Boolean,
    qrDialog: ActiveQrDialog?,
    smsDialog: ActiveSmsDialog?,
    configEditor: ActiveConfigEditor?,
    appUpdateOffer: AppUpdateOffer?,
    onAcknowledgeSecurityNotice: () -> Unit,
    onDismissQr: () -> Unit,
    onOpenQrSameDeviceWeb: (ChannelType, String) -> Unit,
    onQrSuccess: (ChannelType, String) -> Unit,
    onDismissSms: () -> Unit,
    onSmsSuccess: (ChannelType, String) -> Unit,
    onDismissConfigEditor: () -> Unit,
    onConfigSaved: (ChannelType) -> Unit,
    onDismissUpdateOffer: () -> Unit,
    onOpenUpdateRelease: (AppUpdateOffer) -> Unit,
    onOpenUpdateMirror: (AppUpdateOffer) -> Unit,
) {
    if (showSecurityNotice) {
        SecurityNoticeDialog(onAcknowledge = onAcknowledgeSecurityNotice)
        return
    }

    qrDialog?.let { dlg ->
        QrChannelLoginDialog(
            channel = dlg.channel,
            gameKey = dlg.gameKey,
            config = dlg.config,
            onDismiss = onDismissQr,
            onOpenSameDeviceWeb = { webUrl -> onOpenQrSameDeviceWeb(dlg.channel, webUrl) },
            onSuccess = { nick -> onQrSuccess(dlg.channel, nick) },
        )
    }

    smsDialog?.let { dlg ->
        SmsChannelLoginDialog(
            channel = dlg.channel,
            gameKey = dlg.gameKey,
            config = dlg.config,
            onDismiss = onDismissSms,
            onSuccess = { nick -> onSmsSuccess(dlg.channel, nick) },
        )
    }

    configEditor?.let { editor ->
        ChannelConfigEditorDialog(
            packageName = editor.packageName,
            detectedGameId = editor.detectedGameId,
            channel = editor.channel,
            onDismiss = onDismissConfigEditor,
            onSaved = { onConfigSaved(editor.channel) },
        )
    }

    appUpdateOffer?.let { offer ->
        AlertDialog(
            onDismissRequest = {
                if (!offer.forceUpdate) onDismissUpdateOffer()
            },
            properties = DialogProperties(
                dismissOnBackPress = !offer.forceUpdate,
                dismissOnClickOutside = !offer.forceUpdate,
            ),
            title = { Text(if (offer.forceUpdate) "需要更新版本" else "发现新版本") },
            text = {
                val currentLabel = GameChannelCatalog.formatVersionLabel(offer.currentVersion)
                val latestLabel = GameChannelCatalog.formatVersionLabel(offer.latestVersion)
                val details = buildString {
                    append("当前版本：$currentLabel\n")
                    append("最新版本：$latestLabel")
                    if (offer.changelog.isNotBlank()) {
                        append("\n\n更新内容：\n${offer.changelog}")
                    } else if (offer.forceUpdate) {
                        append("\n\n当前版本已不再兼容最新渠道配置，请更新后再继续使用。")
                    }
                }
                Text(
                    text = details,
                    modifier = Modifier
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            dismissButton = if (offer.forceUpdate) {
                null
            } else {
                {
                    TextButton(onClick = onDismissUpdateOffer) {
                        Text("稍后再说")
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (offer.mirrorUrl.isNotBlank()) {
                        FilledTonalButton(onClick = { onOpenUpdateMirror(offer) }) {
                            Text("镜像下载")
                        }
                    }
                    Button(onClick = { onOpenUpdateRelease(offer) }) {
                        Text("前往 GitHub")
                    }
                }
            },
        )
    }
}

private const val OFFICIAL_REPO_URL = "https://github.com/Naptila/netease-ios"

@Composable
private fun SecurityNoticeDialog(
    onAcknowledge: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        icon = {
            Icon(
                imageVector = AppIcons.Alert,
                contentDescription = null,
                tint = scheme.error,
            )
        },
        title = {
            Text(
                text = "防盗号安全提醒",
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.errorContainer.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "本工具完全免费开源，切勿使用贴吧、闲鱼、QQ 群、网盘或第三方网站二次分发的安装包，谨防被植入恶意代码导致盗号！",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = scheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
                Text(
                    text = "• 官方唯一发布渠道：\n  GitHub：github.com/Naptila/netease-ios\n  官方镜像：dl.naptila.cc",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurface,
                )
                Text(
                    text = "• 若您是付费购买或从陌生渠道获取的安装包，请立即卸载并前往官方渠道重新下载，切勿在来路不明的版本中登录账号或输入短信验证码。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    text = "• 本工具仅在本地完成登录流程，不会收集或上传您的账号凭据；也请勿将本应用的本地数据或凭证分享给他人。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    runCatching { uriHandler.openUri(OFFICIAL_REPO_URL) }
                },
            ) {
                Text("查看官方仓库")
            }
        },
        confirmButton = {
            Button(onClick = onAcknowledge) {
                Text("我已知晓")
            }
        },
    )
}
