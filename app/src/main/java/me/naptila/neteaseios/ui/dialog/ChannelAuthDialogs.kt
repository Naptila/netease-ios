package me.naptila.neteaseios.ui.dialog

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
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
import androidx.compose.foundation.layout.safeDrawingPadding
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.viewinterop.AndroidView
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
import me.naptila.neteaseios.channel.provider.UcChannelProvider
import me.naptila.neteaseios.channel.provider.VivoChannelProvider
import org.json.JSONObject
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
    var oppoCaptcha by remember { mutableStateOf<QrPollResult.NeedCaptcha?>(null) }
    var oppoCaptchaNonce by remember { mutableIntStateOf(0) }
    var oppoVerify by remember { mutableStateOf<QrPollResult.NeedVerify?>(null) }
    var oppoStepBusy by remember { mutableStateOf(false) }

    fun submitOppoStep(
        captchaCode: String = "",
        verifyTicket: String = "",
        verifyProcessToken: String = "",
        busyMsg: String,
    ) {
        if (channel != ChannelType.OPPO || oppoStepBusy) return
        oppoStepBusy = true
        terminalError = false
        statusText = busyMsg
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    ChannelSessionManager.submitOppoQrStep(
                        context = context,
                        gameKey = gameKey,
                        config = config,
                        captchaCode = captchaCode,
                        verifyTicket = verifyTicket,
                        verifyProcessToken = verifyProcessToken,
                    )
                }.getOrElse { QrPollResult.Error(it.message ?: "提交验证异常") }
            }
            oppoStepBusy = false
            when (res) {
                is QrPollResult.Success -> {
                    oppoCaptcha = null
                    oppoVerify = null
                    statusText = "登录成功：${res.nick}"
                    onSuccess(res.nick)
                }
                is QrPollResult.NeedCaptcha -> {
                    oppoVerify = null
                    oppoCaptcha = res
                    oppoCaptchaNonce++
                    statusText = res.message
                    tipText = res.tip
                }
                is QrPollResult.NeedVerify -> {
                    oppoCaptcha = null
                    oppoVerify = res
                    statusText = res.message
                    tipText = res.tip
                }
                is QrPollResult.Expired -> {
                    oppoCaptcha = null
                    oppoVerify = null
                    terminalError = true
                    statusText = res.message
                }
                is QrPollResult.Error -> {
                    oppoCaptcha = null
                    oppoVerify = null
                    terminalError = true
                    statusText = res.message
                }
                else -> {
                    oppoCaptcha = null
                    oppoVerify = null
                    terminalError = true
                    statusText = "OPPO 登录失败，请改用「网页登录」"
                }
            }
        }
    }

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
        oppoCaptcha = null
        oppoVerify = null
        oppoStepBusy = false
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

        val pollIntervalMs = when (channel) {
            ChannelType.HUAWEI, ChannelType.HONOR -> 600L
            ChannelType.MYAPP, ChannelType.MYAPP_QQ, ChannelType.IOS_QQ -> 1200L
            else -> 1800L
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
                is QrPollResult.NeedCaptcha -> {
                    oppoCaptcha = poll
                    oppoCaptchaNonce++
                    statusText = poll.message
                    tipText = poll.tip
                    return@LaunchedEffect
                }
                is QrPollResult.NeedVerify -> {
                    oppoVerify = poll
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

                val activeOppoCaptcha = oppoCaptcha
                if (!needGrant && activeOppoCaptcha != null && oppoVerify == null) {
                    key(oppoCaptchaNonce) {
                        OppoQrCaptchaWebView(
                            captchaDomain = activeOppoCaptcha.captchaDomain,
                            captchaAppId = activeOppoCaptcha.captchaAppId,
                            onSuccess = { token ->
                                val resultJson = JSONObject()
                                    .put("ret", 0)
                                    .put("ticket", token)
                                    .toString()
                                val code = JSONObject()
                                    .put("success", true)
                                    .put("provider", "DINGXIANG")
                                    .put("result", resultJson)
                                    .toString()
                                submitOppoStep(
                                    captchaCode = code,
                                    busyMsg = "滑块已通过，正在完成 OPPO 登录…",
                                )
                            },
                            onFail = {
                                statusText = "滑块验证未通过，请重试"
                            },
                            onLoadError = { errMsg ->
                                oppoCaptcha = null
                                terminalError = true
                                statusText = "$errMsg，请改用下方「网页登录」"
                            },
                        )
                    }
                } else if (!needGrant && oppoVerify == null) {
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

    val activeOppoVerify = oppoVerify
    if (activeOppoVerify != null) {
        OppoQrVerifyDialog(
            verifyUrl = activeOppoVerify.verifyUrl,
            verifyOrigin = activeOppoVerify.verifyOrigin,
            onSuccess = { ticket, procToken ->
                oppoVerify = null
                submitOppoStep(
                    verifyTicket = ticket,
                    verifyProcessToken = procToken,
                    busyMsg = "二次验证已通过，正在完成 OPPO 登录…",
                )
            },
            onCancel = {
                oppoVerify = null
                statusText = "已取消二次安全校验，可重新扫码或改用「网页登录」"
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun OppoQrCaptchaWebView(
    captchaDomain: String,
    captchaAppId: String,
    onSuccess: (String) -> Unit,
    onFail: () -> Unit,
    onLoadError: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                removeJavascriptInterface("OppoQrBridge")
                destroy()
            }
            webViewRef = null
        }
    }

    val domain = remember(captchaDomain) {
        captchaDomain.ifBlank { "https://captcha-sec.heytapmobi.com" }.trimEnd('/')
    }
    val html = remember(domain, captchaAppId) {
        val domainLit = JSONObject.quote(domain)
        val appIdLit = JSONObject.quote(captchaAppId.ifBlank { "4060aaa7cc8011b8664cb83cf655c3c0" })
        """
        <!doctype html>
        <html>
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <style>
            html,body{margin:0;padding:0;background:#fff;width:100%;height:100%;overflow:hidden;font-family:-apple-system,sans-serif;}
            #wrap{display:flex;align-items:center;justify-content:center;width:100%;min-height:240px;padding:8px;box-sizing:border-box;}
            #msg{color:#6b7280;font-size:13px;text-align:center;}
          </style>
        </head>
        <body>
          <div id="wrap"><div id="msg">正在加载 OPPO 安全滑块...</div></div>
          <script>
            (function(){
              var d = $domainLit;
              var aid = $appIdLit;
              var settled = false;
              var sc = document.createElement('script');
              sc.src = d + '/dx-captcha/index.js';
              sc.crossOrigin = 'anonymous';
              var timer = setTimeout(function(){
                if (!settled) {
                  settled = true;
                  if (window.OppoQrBridge) window.OppoQrBridge.onLoadError('滑块组件加载超时');
                }
              }, 12000);
              sc.onload = function(){
                if (settled) return;
                settled = true;
                clearTimeout(timer);
                if (!window._dx || typeof window._dx.Captcha !== 'function') {
                  if (window.OppoQrBridge) window.OppoQrBridge.onLoadError('滑块组件初始化失败');
                  return;
                }
                var wrap = document.getElementById('wrap');
                wrap.innerHTML = '';
                var host = document.createElement('div');
                wrap.appendChild(host);
                var w = Math.min(280, Math.max(220, (document.body.clientWidth || 296) - 16));
                window._dx.Captcha(host, {
                  appId: aid,
                  language: 'zh_CN',
                  width: w,
                  isSaaS: false,
                  apiServer: d,
                  constIDServer: d + '/udid/c1',
                  constID_js: d + '/dx-captcha/libs/const-id.js',
                  ua_js: d + '/dx-captcha/libs/greenseer.js',
                  publicPath: d + '/dx-captcha/',
                  style: 'embed',
                  constID_options: { iframeUrl: false },
                  success: function(token) {
                    if (window.OppoQrBridge) window.OppoQrBridge.onCaptchaSuccess(String(token || ''));
                  },
                  fail: function() {
                    if (window.OppoQrBridge) window.OppoQrBridge.onCaptchaFail();
                  }
                });
              };
              sc.onerror = function(){
                if (settled) return;
                settled = true;
                clearTimeout(timer);
                if (window.OppoQrBridge) window.OppoQrBridge.onLoadError('滑块组件加载失败');
              };
              document.body.appendChild(sc);
            })();
          </script>
        </body>
        </html>
        """.trimIndent()
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.White,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                    webViewClient = WebViewClient()
                    webChromeClient = WebChromeClient()
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onCaptchaSuccess(token: String?) {
                                mainHandler.post { onSuccess(token.orEmpty()) }
                            }

                            @JavascriptInterface
                            fun onCaptchaFail() {
                                mainHandler.post { onFail() }
                            }

                            @JavascriptInterface
                            fun onLoadError(msg: String?) {
                                mainHandler.post { onLoadError(msg.orEmpty().ifBlank { "滑块加载失败" }) }
                            }
                        },
                        "OppoQrBridge",
                    )
                    loadDataWithBaseURL("$domain/", html, "text/html", "UTF-8", null)
                    webViewRef = this
                }
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun OppoQrVerifyDialog(
    verifyUrl: String,
    verifyOrigin: String,
    onSuccess: (ticket: String, processToken: String) -> Unit,
    onCancel: () -> Unit,
) {
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                removeJavascriptInterface("OppoQrBridge")
                destroy()
            }
            webViewRef = null
        }
    }

    val origin = remember(verifyOrigin) {
        verifyOrigin.ifBlank { "https://id.heytap.com" }.trimEnd('/')
    }
    val wrapperHtml = remember(verifyUrl, origin) {
        val urlLit = JSONObject.quote(verifyUrl)
        val originLit = JSONObject.quote(origin)
        """
        <!doctype html>
        <html>
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <style>
            html,body,#fr{margin:0;padding:0;width:100%;height:100%;border:0;background:#fff;overflow:hidden;}
          </style>
        </head>
        <body>
          <iframe id="fr" allow="clipboard-read; clipboard-write"></iframe>
          <script>
            (function(){
              var origin = $originLit;
              var fr = document.getElementById('fr');
              var port = null;
              var msgFn = null;
              function bindChannel(){
                if (msgFn) { window.removeEventListener('message', msgFn); msgFn = null; }
                if (port) { try { port.onmessage = null; port.close(); } catch (_) {} port = null; }
                var mc = new MessageChannel();
                port = mc.port1;
                mc.port1.onmessage = function(ev) {
                  var d = ev && ev.data;
                  if (!d || typeof d !== 'object') return;
                  if (d.type === 'validate_success' && d.ticket) {
                    if (window.OppoQrBridge) {
                      window.OppoQrBridge.onVerifySuccess(String(d.ticket), d.processToken ? String(d.processToken) : '');
                    }
                  } else if (d.type === 'close') {
                    if (window.OppoQrBridge) window.OppoQrBridge.onVerifyClose();
                  }
                };
                msgFn = function(ev) {
                  if (ev.origin !== origin) return;
                  if (ev.data === '[MessageChannelDelegator-name]: identify${"$$"}channel_loaded${"$$"}') {
                    if (fr.contentWindow) {
                      try {
                        fr.contentWindow.postMessage(
                          '[MessageChannelDelegator-name]: identify${"$$"}message_channel_port_passed${"$$"}',
                          origin,
                          [mc.port2]
                        );
                      } catch (_) {}
                    }
                    window.removeEventListener('message', msgFn);
                    msgFn = null;
                  }
                };
                window.addEventListener('message', msgFn);
              }
              bindChannel();
              var firstLoad = true;
              fr.addEventListener('load', function(){
                if (firstLoad) { firstLoad = false; return; }
                bindChannel();
              });
              fr.src = $urlLit;
            })();
          </script>
        </body>
        </html>
        """.trimIndent()
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            color = Color.White,
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF111827))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "OPPO 二次安全校验",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                    )
                    TextButton(onClick = onCancel) {
                        Text(text = "取消", color = Color.White)
                    }
                }
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            webViewClient = WebViewClient()
                            webChromeClient = WebChromeClient()
                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onVerifySuccess(ticket: String?, processToken: String?) {
                                        mainHandler.post { onSuccess(ticket.orEmpty(), processToken.orEmpty()) }
                                    }

                                    @JavascriptInterface
                                    fun onVerifyClose() {
                                        mainHandler.post { onCancel() }
                                    }
                                },
                                "OppoQrBridge",
                            )
                            loadDataWithBaseURL("https://id-cn.heytap.com/", wrapperHtml, "text/html", "UTF-8", null)
                            webViewRef = this
                        }
                    },
                )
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
    var pendingUcRecheck by remember(channel) { mutableStateOf<Pair<String, String>?>(null) }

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
                is SmsSendResult.NeedRecheck -> {
                    statusText = "触发九游安全验证，请在弹出的页面中完成验证…"
                    pendingUcRecheck = "send_sms" to res.authUrl
                }
                is SmsSendResult.Error -> {
                    statusText = res.message
                }
            }
        }
    }

    fun requestSubmitLogin(authCode: String? = null) {
        if (busy) return
        busy = true
        statusText = if (authCode.isNullOrBlank()) "正在登录…" else "验证通过，正在登录…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ChannelSessionManager.loginBySms(
                    context = context,
                    gameKey = gameKey,
                    config = config,
                    mobile = mobile,
                    smsCode = smsCode,
                    countryCode = countryCode,
                    authCode = authCode,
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
                is SmsLoginResult.NeedRecheck -> {
                    statusText = "触发九游安全验证，请在弹出的页面中完成验证…"
                    pendingUcRecheck = "login" to res.authUrl
                }
                is SmsLoginResult.Error -> statusText = res.message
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
                        onClick = { requestSubmitLogin() },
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
                                                is SmsLoginResult.NeedRecheck -> {
                                                    statusText = "触发九游安全验证，请在弹出的页面中完成验证…"
                                                    pendingUcRecheck = "login" to res.authUrl
                                                }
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

    val activeUcRecheck = pendingUcRecheck
    if (activeUcRecheck != null) {
        val (recheckAction, recheckUrl) = activeUcRecheck
        UcRecheckWebDialog(
            authUrl = recheckUrl,
            onSuccess = { authCode ->
                pendingUcRecheck = null
                if (recheckAction == "send_sms") {
                    requestSendSms(verificationToken = authCode)
                } else {
                    requestSubmitLogin(authCode = authCode)
                }
            },
            onCancel = {
                pendingUcRecheck = null
                statusText = "已取消九游安全验证"
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun UcRecheckWebDialog(
    authUrl: String,
    onSuccess: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val doneFlag = remember(authUrl) { AtomicBoolean(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    fun tryComplete(url: String?): Boolean {
        if (!UcChannelProvider.isRecheckCallbackUrl(url)) return false
        val code = UcChannelProvider.extractRecheckAuthCode(url.orEmpty())
        if (code.isNotBlank() && doneFlag.compareAndSet(false, true)) {
            mainHandler.post { onSuccess(code) }
        }
        return true
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            color = Color.White,
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF111827))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "九游安全验证",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                    )
                    TextButton(onClick = onCancel) {
                        Text(text = "取消", color = Color.White)
                    }
                }
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    val url = request.url.toString()
                                    if (tryComplete(url)) return true
                                    val lower = url.lowercase()
                                    return !lower.startsWith("http://") && !lower.startsWith("https://")
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): WebResourceResponse? {
                                    val url = request.url.toString()
                                    if (tryComplete(url)) {
                                        val html = "<html><body>安全验证已通过，正在返回...</body></html>"
                                            .toByteArray(StandardCharsets.UTF_8)
                                        return WebResourceResponse(
                                            "text/html",
                                            "UTF-8",
                                            ByteArrayInputStream(html),
                                        )
                                    }
                                    return super.shouldInterceptRequest(view, request)
                                }

                                override fun onPageStarted(
                                    view: WebView,
                                    url: String?,
                                    favicon: Bitmap?,
                                ) {
                                    super.onPageStarted(view, url, favicon)
                                    tryComplete(url)
                                }
                            }
                            loadUrl(authUrl)
                            webViewRef = this
                        }
                    },
                )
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
