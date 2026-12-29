package me.naptila.neteaseios.ui.dialog

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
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
import me.naptila.neteaseios.channel.SmsCaptchaChallenge
import me.naptila.neteaseios.channel.SmsLoginResult
import me.naptila.neteaseios.channel.SmsSendResult
import me.naptila.neteaseios.channel.net.QrBitmapGenerator
import me.naptila.neteaseios.channel.provider.MyAppQqChannelProvider
import me.naptila.neteaseios.channel.provider.OppoChannelProvider
import me.naptila.neteaseios.channel.provider.QQChannelProvider
import me.naptila.neteaseios.channel.provider.VivoChannelProvider
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.round
import kotlin.math.roundToInt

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
    val scope = rememberCoroutineScope()
    var reloadNonce by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var webUrl by remember { mutableStateOf<String?>(null) }
    var appAuthUrl by remember { mutableStateOf<String?>(null) }
    var appAuthLabel by remember { mutableStateOf<String?>(null) }
    var tipText by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("正在获取二维码…") }
    var terminalError by remember { mutableStateOf(false) }
    var needGrant by remember { mutableStateOf(false) }
    var granting by remember { mutableStateOf(false) }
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
        needGrant = false
        granting = false
        qrBitmap = null
        webUrl = null
        appAuthUrl = null
        appAuthLabel = null
        statusText = "正在获取二维码…"

        val startResult = withContext(Dispatchers.IO) {
            runCatching { ChannelSessionManager.startQr(context, gameKey, config) }
        }
        startResult.onFailure { err ->
            loading = false
            terminalError = true
            webUrl = when (channel) {
                ChannelType.VIVO -> VivoChannelProvider.LOGIN_URL
                ChannelType.OPPO -> OppoChannelProvider.LOGIN_URL
                ChannelType.IOS_QQ -> QQChannelProvider.buildLoginUrl(config)
                ChannelType.MYAPP_QQ -> MyAppQqChannelProvider.buildLoginUrl(config)
                else -> null
            }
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
        appAuthUrl = qr.appAuthUrl
        appAuthLabel = qr.appAuthLabel
        tipText = qr.tip
        loading = false
        statusText = if (bmp != null) "等待扫码确认…" else "二维码渲染失败，可尝试刷新"

        val pollIntervalMs = if (
            channel == ChannelType.MYAPP ||
            channel == ChannelType.MYAPP_QQ ||
            channel == ChannelType.IOS_QQ
        ) {
            1200L
        } else {
            1800L
        }
        while (isActive) {
            delay(pollIntervalMs)
            val poll = withContext(Dispatchers.IO) {
                runCatching { ChannelSessionManager.pollQr(context, gameKey, config) }
                    .getOrElse { QrPollResult.Error(it.message ?: "轮询异常") }
            }
            when (poll) {
                is QrPollResult.Pending -> statusText = poll.message
                is QrPollResult.Scanned -> statusText = poll.message
                is QrPollResult.NeedGrant -> {
                    needGrant = true
                    statusText = poll.message
                    tipText = poll.tip
                    return@LaunchedEffect
                }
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

                if (!needGrant) {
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

                if (needGrant) {
                    Button(
                        onClick = {
                            if (granting) return@Button
                            granting = true
                            terminalError = false
                            statusText = "正在授权并登录…"
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching { ChannelSessionManager.confirmQrGrant(context, gameKey, config) }
                                        .getOrElse { QrPollResult.Error(it.message ?: "授权异常") }
                                }
                                granting = false
                                when (res) {
                                    is QrPollResult.Success -> {
                                        statusText = "登录成功：${res.nick}"
                                        onSuccess(res.nick)
                                    }
                                    is QrPollResult.Expired -> {
                                        needGrant = false
                                        terminalError = true
                                        statusText = res.message
                                    }
                                    is QrPollResult.Error -> {
                                        needGrant = false
                                        terminalError = true
                                        statusText = res.message
                                    }
                                    else -> {
                                        needGrant = false
                                        terminalError = true
                                        statusText = "授权失败，请重新扫码"
                                    }
                                }
                            }
                        },
                        enabled = !granting,
                        shape = RoundedCornerShape(13.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (granting) "授权中…" else "确认授权并登录")
                    }
                } else {
                    val launchAppUrl = appAuthUrl
                    if (!launchAppUrl.isNullOrBlank()) {
                        Button(
                            onClick = {
                                val launched = runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(launchAppUrl)).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        },
                                    )
                                }.isSuccess
                                if (launched) {
                                    statusText = "已拉起 QQ，请在 QQ 内确认登录后切回本页…"
                                } else {
                                    statusText = "未检测到手机 QQ，请扫码或点下方「网页登录」"
                                    Toast.makeText(context, "未检测到手机 QQ", Toast.LENGTH_SHORT).show()
                                }
                            },
                            shape = RoundedCornerShape(13.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(appAuthLabel?.ifBlank { null } ?: "拉起 App 一键授权")
                        }
                    }

                    val sameDeviceUrl = webUrl
                    if (!sameDeviceUrl.isNullOrBlank()) {
                        val isStandaloneWebFallback = channel == ChannelType.VIVO ||
                            channel == ChannelType.OPPO ||
                            channel == ChannelType.IOS_QQ ||
                            channel == ChannelType.MYAPP_QQ
                        val onClickWeb: () -> Unit = {
                            if (!isStandaloneWebFallback) {
                                handedOffToWeb = true
                            }
                            onOpenSameDeviceWeb(sameDeviceUrl)
                        }
                        if (!launchAppUrl.isNullOrBlank()) {
                            FilledTonalButton(
                                onClick = onClickWeb,
                                shape = RoundedCornerShape(13.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("网页登录")
                            }
                        } else {
                            Button(
                                onClick = onClickWeb,
                                shape = RoundedCornerShape(13.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("网页登录")
                            }
                        }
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
    var maxSmsCodeLen by remember(channel) { mutableIntStateOf(6) }
    var countdown by remember(channel) { mutableIntStateOf(SmsCooldownStore.remainingSeconds(channel)) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var captcha by remember(channel) { mutableStateOf<SmsCaptchaChallenge?>(null) }
    var captchaTip by remember(channel) { mutableStateOf("向右拖动滑块完成拼图") }
    var captchaBusy by remember(channel) { mutableStateOf(false) }
    var pendingSessionToken by remember { mutableStateOf<String?>(null) }
    var pendingAccounts by remember { mutableStateOf<List<SmsAccountChoice>>(emptyList()) }

    fun loadCaptchaChallenge() {
        captchaBusy = true
        busy = true
        statusText = "正在获取滑块验证码…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ChannelSessionManager.createSmsCaptcha(context, gameKey, config)
            }
            captchaBusy = false
            busy = false
            res.onSuccess { challenge ->
                captcha = challenge
                captchaTip = "向右拖动滑块完成拼图"
                statusText = "请完成滑块验证，通过后自动发送短信"
            }.onFailure { err ->
                captcha = null
                statusText = err.message ?: "获取滑块验证码失败"
            }
        }
    }

    fun requestSendSms(verificationToken: String? = null) {
        if (busy || countdown > 0) return
        busy = true
        statusText = if (verificationToken.isNullOrBlank()) "正在发送验证码…" else "验证通过，正在发送短信…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ChannelSessionManager.sendSms(
                    context = context,
                    gameKey = gameKey,
                    config = config,
                    mobile = mobile,
                    countryCode = countryCode,
                    verificationToken = verificationToken,
                )
            }
            busy = false
            when (res) {
                is SmsSendResult.Sent -> {
                    captcha = null
                    maxSmsCodeLen = res.codeLength
                    SmsCooldownStore.start(channel, smsCooldownSeconds)
                    countdown = SmsCooldownStore.remainingSeconds(channel)
                    statusText = "验证码已发送，请查收短信"
                }
                is SmsSendResult.NeedCaptcha -> {
                    loadCaptchaChallenge()
                }
                is SmsSendResult.Error -> {
                    statusText = res.message
                }
            }
        }
    }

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
                            onValueChange = { smsCode = it.trim().take(maxSmsCodeLen.coerceAtLeast(6)) },
                            label = { Text("短信验证码") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(
                            onClick = { requestSendSms() },
                            enabled = !busy && !captchaBusy && countdown == 0,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        ) {
                            Text(if (countdown > 0) "${countdown}s" else "发验证码")
                        }
                    }

                    val activeCaptcha = captcha
                    if (activeCaptcha != null) {
                        SmsSliderCaptchaBox(
                            captcha = activeCaptcha,
                            tipText = captchaTip,
                            busy = captchaBusy || busy,
                            onReload = {
                                if (!captchaBusy && !busy) loadCaptchaChallenge()
                            },
                            onSubmit = { x ->
                                if (captchaBusy || busy) return@SmsSliderCaptchaBox
                                captchaBusy = true
                                busy = true
                                statusText = "正在验证滑块…"
                                scope.launch {
                                    val verifyRes = withContext(Dispatchers.IO) {
                                        ChannelSessionManager.verifySmsCaptcha(
                                            context = context,
                                            gameKey = gameKey,
                                            config = config,
                                            token = activeCaptcha.token,
                                            x = x,
                                        )
                                    }
                                    captchaBusy = false
                                    busy = false
                                    verifyRes.onSuccess { verificationToken ->
                                        captcha = null
                                        requestSendSms(verificationToken)
                                    }.onFailure { err ->
                                        captchaTip = err.message ?: "验证失败，请重试"
                                        statusText = "验证未通过，正在刷新滑块…"
                                        delay(550L)
                                        loadCaptchaChallenge()
                                    }
                                }
                            },
                        )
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
private fun SmsSliderCaptchaBox(
    captcha: SmsCaptchaChallenge,
    tipText: String,
    busy: Boolean,
    onReload: () -> Unit,
    onSubmit: (Double) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val bgBitmap = remember(captcha.bgBase64) { QrBitmapGenerator.decodeBase64Image(captcha.bgBase64) }
    val pieceBitmap = remember(captcha.pieceBase64) { QrBitmapGenerator.decodeBase64Image(captcha.pieceBase64) }
    var fraction by remember(captcha.token) { mutableFloatStateOf(0f) }

    val aspect = remember(captcha.bgWidth, captcha.bgHeight) {
        if (captcha.bgWidth > 0 && captcha.bgHeight > 0) {
            captcha.bgWidth.toFloat() / captcha.bgHeight.toFloat()
        } else {
            2f
        }
    }
    val pieceWidthRatio = remember(captcha.bgWidth, captcha.pieceWidth) {
        if (captcha.bgWidth > 0 && captcha.pieceWidth > 0) {
            (captcha.pieceWidth.toFloat() / captcha.bgWidth.toFloat()).coerceIn(0.05f, 0.5f)
        } else {
            47f / 310f
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = scheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = tipText,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onReload,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Text("换一张", style = MaterialTheme.typography.labelMedium)
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.surface),
            ) {
                val stageWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                val pieceWidthDp = maxWidth * pieceWidthRatio
                val maxPieceOffsetPx = (stageWidthPx * (1f - pieceWidthRatio)).coerceAtLeast(0f)
                if (bgBitmap != null) {
                    Image(
                        bitmap = bgBitmap.asImageBitmap(),
                        contentDescription = "滑块验证码背景图",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (pieceBitmap != null) {
                    Image(
                        bitmap = pieceBitmap.asImageBitmap(),
                        contentDescription = "滑块拼图",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .offset { IntOffset((maxPieceOffsetPx * fraction).roundToInt(), 0) }
                            .width(pieceWidthDp)
                            .fillMaxHeight(),
                    )
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.surface)
                    .border(1.dp, scheme.outlineVariant, RoundedCornerShape(20.dp))
                    .pointerInput(captcha.token, busy) {
                        if (busy) return@pointerInput
                        val thumbPx = 44.dp.toPx()
                        val padPx = 2.dp.toPx()
                        val maxTravelPx = (size.width - thumbPx - padPx * 2f).coerceAtLeast(1f)
                        detectHorizontalDragGestures(
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                fraction = (fraction + dragAmount / maxTravelPx).coerceIn(0f, 1f)
                            },
                            onDragEnd = {
                                val rawX = (captcha.bgWidth - captcha.pieceWidth) * fraction.toDouble()
                                val roundedX = round(rawX * 10.0) / 10.0
                                if (roundedX < 5.0) {
                                    fraction = 0f
                                } else {
                                    onSubmit(roundedX)
                                }
                            },
                            onDragCancel = {
                                fraction = 0f
                            },
                        )
                    },
            ) {
                val thumbWidth = 44.dp
                val pad = 2.dp
                val maxTravel = (maxWidth - thumbWidth - pad * 2).coerceAtLeast(0.dp)
                val thumbOffset = pad + maxTravel * fraction

                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width((thumbOffset + thumbWidth / 2).coerceAtLeast(0.dp))
                        .background(scheme.primaryContainer.copy(alpha = 0.65f)),
                )
                if (fraction <= 0.03f) {
                    Text(
                        text = "向右拖动滑块对齐缺口",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = scheme.primary,
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .offset(x = thumbOffset, y = pad)
                        .width(thumbWidth)
                        .height(36.dp)
                        .alpha(if (busy) 0.6f else 1f),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (busy) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = scheme.onPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Text(
                                text = "→",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onPrimary,
                            )
                        }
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
