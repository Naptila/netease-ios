package me.naptila.neteaseios.ui.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import me.naptila.neteaseios.channel.AppUpdateOffer
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog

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
    qrDialog: ActiveQrDialog?,
    smsDialog: ActiveSmsDialog?,
    configEditor: ActiveConfigEditor?,
    appUpdateOffer: AppUpdateOffer?,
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
