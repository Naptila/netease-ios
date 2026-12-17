package me.naptila.neteaseios.ui.dialog

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.naptila.neteaseios.channel.AppUpdateOffer
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog

internal data class ActiveQrDialog(
    val channel: ChannelType,
    val gameKey: String,
    val config: ChannelConfig,
)

internal data class ActiveUcDialog(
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
    ucDialog: ActiveUcDialog?,
    configEditor: ActiveConfigEditor?,
    appUpdateOffer: AppUpdateOffer?,
    onDismissQr: () -> Unit,
    onOpenQrSameDeviceWeb: (ChannelType, String) -> Unit,
    onQrSuccess: (ChannelType, String) -> Unit,
    onDismissUc: () -> Unit,
    onUcSuccess: (String) -> Unit,
    onDismissConfigEditor: () -> Unit,
    onConfigSaved: (ChannelType) -> Unit,
    onDismissUpdateOffer: () -> Unit,
    onOpenUpdateRelease: (AppUpdateOffer) -> Unit,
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

    ucDialog?.let { dlg ->
        UcSmsLoginDialog(
            gameKey = dlg.gameKey,
            config = dlg.config,
            onDismiss = onDismissUc,
            onSuccess = onUcSuccess,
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
            onDismissRequest = onDismissUpdateOffer,
            title = { Text("发现新版本") },
            text = {
                val currentLabel = GameChannelCatalog.formatVersionLabel(offer.currentVersion)
                val latestLabel = GameChannelCatalog.formatVersionLabel(offer.latestVersion)
                val details = buildString {
                    append("当前版本：$currentLabel\n")
                    append("最新版本：$latestLabel")
                    if (offer.changelog.isNotBlank()) {
                        append("\n\n更新内容：\n${offer.changelog}")
                    }
                }
                Text(
                    text = details,
                    modifier = Modifier
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            dismissButton = {
                TextButton(onClick = onDismissUpdateOffer) {
                    Text("稍后再说")
                }
            },
            confirmButton = {
                Button(onClick = { onOpenUpdateRelease(offer) }) {
                    Text("前往 GitHub")
                }
            },
        )
    }
}
