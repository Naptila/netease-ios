package me.naptila.neteaseios.ui.dialog

import android.graphics.Bitmap
import android.os.SystemClock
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSessionManager
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog
import me.naptila.neteaseios.channel.QrPollResult
import me.naptila.neteaseios.channel.SmsAccountChoice
import me.naptila.neteaseios.channel.SmsLoginResult
import me.naptila.neteaseios.channel.net.QrBitmapGenerator
import java.util.concurrent.ConcurrentHashMap

private object SmsCooldownStore {
    private val expiresAtMs = ConcurrentHashMap<ChannelType, Long>()

    fun start(channel: ChannelType, seconds: Int) {
        if (seconds <= 0) return
        expiresAtMs[channel] = SystemClock.elapsedRealtime() + seconds * 1000L
    }

    fun remainingSeconds(channel: ChannelType): Int {
        val until = expiresAtMs[channel] ?: return 0
        val remainingMs = until - SystemClock.elapsedRealtime()
        if (remainingMs <= 0L) {
            expiresAtMs.remove(channel)
            return 0
        }
        return ((remainingMs + 999L) / 1000L).toInt()
    }

    fun clear(channel: ChannelType) {
        expiresAtMs.remove(channel)
    }
}

@Composable
internal fun QrChannelLoginDialog(
    channel: ChannelType,
    gameKey: String,
    config: ChannelConfig,
    onDismiss: () -> Unit,
    onOpenSameDeviceWeb: (String) -> Unit,
    onSuccess: (String) -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var reloadNonce by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var webUrl by remember { mutableStateOf<String?>(null) }
    var tipText by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("正在获取二维码…") }
    var terminalError by remember { mutableStateOf(false) }
    var handedOffToWeb by remember { mutableStateOf(false) }

    DisposableEffect(gameKey, channel) {
        onDispose {
            if (!handedOffToWeb) {
                ChannelSessionManager.cancelQr(gameKey, channel)
            }
        }
    }

    LaunchedEffect(gameKey, channel, reloadNonce) {
        loading = true
        terminalError = false
        qrBitmap = null
        webUrl = null
        statusText = "正在获取二维码…"

        val startResult = withContext(Dispatchers.IO) {
            runCatching { ChannelSessionManager.startQr(context, gameKey, config) }
        }
        startResult.onFailure { err ->
            loading = false
            terminalError = true
            statusText = err.message ?: "二维码获取失败"
            return@LaunchedEffect
        }

        val qr = startResult.getOrThrow()
        val bmp = withContext(Dispatchers.Default) {
            when {
                !qr.qrImageBase64.isNullOrBlank() -> QrBitmapGenerator.decodeBase64Image(qr.qrImageBase64)
                !qr.qrText.isNullOrBlank() -> QrBitmapGenerator.encodeToBitmap(qr.qrText)
                else -> null
            }
        }
        qrBitmap = bmp
        webUrl = qr.webUrl
        tipText = qr.tip
        loading = false
        statusText = if (bmp != null) "等待扫码确认…" else "二维码渲染失败，可尝试刷新"

        val pollIntervalMs = if (channel == ChannelType.MYAPP) 1200L else 1800L
        while (isActive) {
            delay(pollIntervalMs)
            val poll = withContext(Dispatchers.IO) {
                runCatching { ChannelSessionManager.pollQr(context, gameKey, config) }
                    .getOrElse { QrPollResult.Error(it.message ?: "轮询异常") }
            }
            when (poll) {
                is QrPollResult.Pending -> statusText = poll.message
                is QrPollResult.Scanned -> statusText = poll.message
                is QrPollResult.Success -> {
                    statusText = "登录成功：${poll.nick}"
                    onSuccess(poll.nick)
                    return@LaunchedEffect
                }
                is QrPollResult.Expired -> {
                    terminalError = true
                    statusText = poll.message
                    return@LaunchedEffect
                }
                is QrPollResult.Error -> {
                    terminalError = true
                    statusText = poll.message
                    return@LaunchedEffect
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = scheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 20.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "${channel.displayName} · 扫码登录",
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, scheme.outlineVariant),
                    modifier = Modifier.size(228.dp),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(12.dp)) {
                        when {
                            loading -> CircularProgressIndicator(modifier = Modifier.size(32.dp))
                            qrBitmap != null -> Image(
                                bitmap = qrBitmap!!.asImageBitmap(),
                                contentDescription = "渠道登录二维码",
                                modifier = Modifier.size(204.dp),
                            )
                            else -> Text(
                                text = "暂无二维码",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.DarkGray,
                            )
                        }
                    }
                }

                if (tipText.isNotBlank()) {
                    Text(
                        text = tipText,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (terminalError) scheme.error else scheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }

                val sameDeviceUrl = webUrl
                if (!sameDeviceUrl.isNullOrBlank()) {
                    Button(
                        onClick = {
                            handedOffToWeb = true
                            onOpenSameDeviceWeb(sameDeviceUrl)
                        },
                        shape = RoundedCornerShape(13.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("本机网页直接登录")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { reloadNonce++ },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("刷新二维码")
                    }
                    FilledTonalButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("关闭")
                    }
                }
            }
        }
    }
}

@Composable
internal fun SmsChannelLoginDialog(
    channel: ChannelType,
    gameKey: String,
    config: ChannelConfig,
    onDismiss: () -> Unit,
    onSuccess: (String) -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val showCountryCode = channel == ChannelType.UC
    val titlePrefix = if (channel == ChannelType.UC) "九游 / UC" else channel.shortName
    val smsCooldownSeconds = if (channel == ChannelType.GUOPAN) 120 else 60

    var countryCode by remember { mutableStateOf("86") }
    var mobile by remember { mutableStateOf("") }
    var smsCode by remember { mutableStateOf("") }
    var countdown by remember(channel) { mutableIntStateOf(SmsCooldownStore.remainingSeconds(channel)) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var pendingSessionToken by remember { mutableStateOf<String?>(null) }
    var pendingAccounts by remember { mutableStateOf<List<SmsAccountChoice>>(emptyList()) }

    LaunchedEffect(channel, countdown) {
        if (countdown > 0) {
            delay(1000L)
            countdown = SmsCooldownStore.remainingSeconds(channel)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = scheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 20.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "$titlePrefix 短信验证码登录",
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                )

                if (pendingAccounts.isEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showCountryCode) {
                            OutlinedTextField(
                                value = countryCode,
                                onValueChange = { countryCode = it.take(4) },
                                label = { Text("区号") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.width(80.dp),
                            )
                        }
                        OutlinedTextField(
                            value = mobile,
                            onValueChange = { mobile = it.trim().take(20) },
                            label = { Text("手机号") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = smsCode,
                            onValueChange = { smsCode = it.trim().take(8) },
                            label = { Text("短信验证码") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(
                            onClick = {
                                if (busy || countdown > 0) return@FilledTonalButton
                                busy = true
                                statusText = "正在发送验证码…"
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        ChannelSessionManager.sendSms(context, gameKey, config, mobile, countryCode)
                                    }
                                    busy = false
                                    res.onSuccess {
                                        SmsCooldownStore.start(channel, smsCooldownSeconds)
                                        countdown = SmsCooldownStore.remainingSeconds(channel)
                                        statusText = "验证码已发送，请查收短信"
                                    }.onFailure { err ->
                                        statusText = err.message ?: "发送失败"
                                    }
                                }
                            },
                            enabled = !busy && countdown == 0,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        ) {
                            Text(if (countdown > 0) "${countdown}s" else "发验证码")
                        }
                    }

                    Button(
                        onClick = {
                            if (busy) return@Button
                            busy = true
                            statusText = "正在登录…"
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    ChannelSessionManager.loginBySms(
                                        context = context,
                                        gameKey = gameKey,
                                        config = config,
                                        mobile = mobile,
                                        smsCode = smsCode,
                                        countryCode = countryCode,
                                    )
                                }
                                busy = false
                                when (res) {
                                    is SmsLoginResult.Success -> {
                                        SmsCooldownStore.clear(channel)
                                        onSuccess(res.nick)
                                    }
                                    is SmsLoginResult.NeedSelectAccount -> {
                                        mobile = res.mobile
                                        pendingSessionToken = res.sessionToken
                                        pendingAccounts = res.accounts
                                        statusText = "该手机号下有多个${channel.shortName}账号，请选择一个"
                                    }
                                    is SmsLoginResult.Error -> statusText = res.message
                                }
                            }
                        },
                        enabled = !busy && mobile.isNotBlank() && smsCode.isNotBlank(),
                        shape = RoundedCornerShape(13.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("登录${channel.shortName}账号")
                    }
                } else {
                    Text(
                        text = "请选择要登录的${channel.shortName}账号：",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    ) {
                        for (acct in pendingAccounts) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = scheme.surfaceVariant.copy(alpha = 0.55f),
                                border = BorderStroke(1.dp, scheme.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !busy) {
                                        busy = true
                                        statusText = "正在登录 ${acct.label}…"
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                ChannelSessionManager.loginBySms(
                                                    context = context,
                                                    gameKey = gameKey,
                                                    config = config,
                                                    mobile = mobile,
                                                    smsCode = smsCode,
                                                    countryCode = countryCode,
                                                    sessionToken = pendingSessionToken,
                                                    accountId = acct.id,
                                                )
                                            }
                                            busy = false
                                            when (res) {
                                                is SmsLoginResult.Success -> {
                                                    SmsCooldownStore.clear(channel)
                                                    onSuccess(res.nick)
                                                }
                                                is SmsLoginResult.Error -> statusText = res.message
                                                is SmsLoginResult.NeedSelectAccount -> Unit
                                            }
                                        }
                                    },
                            ) {
                                Text(
                                    text = acct.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = scheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                }

                if (statusText.isNotBlank()) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) {
                        Text("关闭")
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChannelConfigEditorDialog(
    packageName: String,
    detectedGameId: String?,
    channel: ChannelType,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val existing = remember(packageName, detectedGameId, channel) {
        GameChannelCatalog.resolveConfig(context, packageName, detectedGameId, channel)
    }
    val fields = remember(channel) { ChannelConfig.editableKeysFor(channel) }
    val values = remember(existing, channel) {
        mutableStateMapOf<String, String>().apply {
            for ((k, _) in fields) {
                put(
                    k,
                    if (k == "sdk_version") {
                        existing?.sdkVersion ?: ChannelConfig.defaultSdkVersion(channel)
                    } else {
                        existing?.get(k).orEmpty()
                    },
                )
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = scheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 20.dp)
                .widthIn(max = 500.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "${channel.displayName} · 渠道参数",
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                )
                Text(
                    text = if (existing?.isCustom == true) {
                        "当前使用自定义覆盖参数；清空恢复后将回退内置游戏库配置。"
                    } else if (existing != null) {
                        "已自动匹配内置游戏库参数，可按需微调。"
                    } else {
                        "当前游戏未在内置库中找到该渠道参数，可手动填写后保存。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )

                for ((key, label) in fields) {
                    OutlinedTextField(
                        value = values[key].orEmpty(),
                        onValueChange = { values[key] = it.trim() },
                        label = { Text(label) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (existing?.isCustom == true) {
                        OutlinedButton(
                            onClick = {
                                ChannelStore.clearCustomConfig(context, packageName, channel)
                                onSaved()
                            },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("恢复默认")
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text("取消")
                    }
                    Button(
                        onClick = {
                            val sdkVer = values["sdk_version"].orEmpty().ifBlank {
                                ChannelConfig.defaultSdkVersion(channel)
                            }
                            val params = LinkedHashMap<String, String>()
                            for ((k, _) in fields) {
                                if (k != "sdk_version") {
                                    params[k] = values[k].orEmpty()
                                }
                            }
                            ChannelStore.saveCustomConfig(
                                context,
                                packageName,
                                ChannelConfig(channel = channel, sdkVersion = sdkVer, params = params, isCustom = true),
                            )
                            onSaved()
                        },
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("保存")
                    }
                }
            }
        }
    }
}
