package me.naptila.neteaseios.channel.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSessionManager
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog
import me.naptila.neteaseios.channel.QrPollResult
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.channel.provider.AppleChannelProvider
import me.naptila.neteaseios.channel.provider.BaiduChannelProvider
import me.naptila.neteaseios.channel.provider.QQChannelProvider
import me.naptila.neteaseios.channel.provider.KuaishouChannelProvider
import me.naptila.neteaseios.channel.provider.M4399ChannelProvider
import me.naptila.neteaseios.channel.provider.MyAppQqChannelProvider
import me.naptila.neteaseios.channel.provider.OppoChannelProvider
import me.naptila.neteaseios.channel.provider.VivoChannelProvider
import me.naptila.neteaseios.proxy.ProxyDebugFlags
import me.naptila.neteaseios.proxy.ProxyLog
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

internal class ChannelWebLoginActivity : ComponentActivity() {
    private var webView: WebView? = null
    private var webContainer: FrameLayout? = null
    private var popupContainer: LinearLayout? = null
    private var popupWebView: WebView? = null
    private lateinit var statusView: TextView
    private val handled = AtomicBoolean(false)
    private val pollingActive = AtomicBoolean(false)

    private lateinit var channel: ChannelType
    private lateinit var packageNameTarget: String
    private lateinit var gameKey: String
    private lateinit var config: ChannelConfig
    private var qrWebUrl: String? = null

    // OPPO JSBridge popup state
    private var oppoDevState: OppoChannelProvider.OppoDeviceState? = null
    private var pendingObservedCallbackId: String? = null
    private var pendingCallExecutorCallbackId: String? = null
    private var pendingCallExecutorBusinessId: String = ""

    // Apple MPay WebView login state
    private var appleDevState: AppleChannelProvider.AppleDeviceState? = null
    private var appleGameId: String = ""
    private var appleJfGameId: String = ""

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        val chId = intent.getStringExtra(EXTRA_CHANNEL_ID)
        val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        val detectedGameId = intent.getStringExtra(EXTRA_GAME_ID)
        qrWebUrl = intent.getStringExtra(EXTRA_QR_WEB_URL)

        val parsedChannel = ChannelType.fromId(chId)
        if (parsedChannel == null || pkg.isBlank()) {
            finish()
            return
        }
        channel = parsedChannel
        packageNameTarget = pkg
        gameKey = GameChannelCatalog.resolveGameIdForPackage(this, pkg, detectedGameId)
        val resolvedConfig = GameChannelCatalog.resolveConfig(this, pkg, detectedGameId, channel)
        if (resolvedConfig == null || !resolvedConfig.isConfigured()) {
            Toast.makeText(this, "${channel.displayName} 未配置渠道参数", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        config = resolvedConfig

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }

        val headerPadH = dp(16)
        val headerPadV = dp(10)
        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1D4ED8"))
            setPadding(headerPadH, headerPadV, headerPadH, headerPadV)
        }

        statusView = TextView(this).apply {
            text = "正在加载 ${channel.displayName} 登录页..."
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, 0, dp(12), 0)
        }
        headerBar.addView(
            statusView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val closeBtn = TextView(this).apply {
            text = "关闭"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.argb(56, 255, 255, 255))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { finish() }
        }
        headerBar.addView(
            closeBtn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        root.addView(
            headerBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        val container = FrameLayout(this)
        webContainer = container

        val wv = WebView(this)
        webView = wv
        configureWebView(wv, isPopup = false)

        container.addView(
            wv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        root.addView(
            container,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sysBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            headerBar.setPadding(
                headerPadH + sysBars.left,
                headerPadV + sysBars.top,
                headerPadH + sysBars.right,
                headerPadV,
            )
            container.setPadding(
                sysBars.left,
                0,
                sysBars.right,
                maxOf(sysBars.bottom, ime.bottom),
            )
            insets
        }

        setContentView(root)
        ViewCompat.requestApplyInsets(root)

        val freshSession = intent.getBooleanExtra(EXTRA_FRESH_SESSION, true)
        if (freshSession) {
            runCatching { WebStorage.getInstance().deleteAllData() }
            val cm = CookieManager.getInstance()
            cm.removeAllCookies {
                cm.flush()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        startLoading()
                    }
                }
            }
        } else {
            startLoading()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(wv: WebView, isPopup: Boolean) {
        val ws = wv.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.useWideViewPort = true
        ws.loadWithOverviewMode = true
        when (channel) {
            ChannelType.M4399 -> ws.userAgentString = M4399ChannelProvider.USER_AGENT
            ChannelType.VIVO -> ws.userAgentString = VivoChannelProvider.USER_AGENT
            ChannelType.OPPO -> {
                ws.userAgentString = OppoChannelProvider.WEBVIEW_UA
                val dev = oppoDevState ?: OppoChannelProvider.ensureDevice(this, gameKey).also { oppoDevState = it }
                wv.addJavascriptInterface(OppoNativeBridge(dev, isPopup), "HeytapNativeApi")
            }
            ChannelType.APPLE -> {
                wv.addJavascriptInterface(AppleMpayBridge(), "NeteaseAppleWebBridge")
            }
            else -> Unit
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if (!isPopup && channel == ChannelType.APPLE && view != null && newProgress >= 80) {
                    maybeInjectAppleMpayBridge(view, view.url)
                }
            }

            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                if (!isPopup && channel == ChannelType.APPLE && isNetEaseMkeyUrl(url) && !message.isNullOrBlank()) {
                    if (handleAppleMpayAlertPayload(message)) {
                        result?.confirm()
                        return true
                    }
                }
                return super.onJsAlert(view, url, message, result)
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (isPopup) return false
                val url = request.url.toString()
                return handleNavigationUrl(url)
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (isPopup) return super.shouldInterceptRequest(view, request)
                val url = request.url.toString()
                if (channel == ChannelType.M4399 && url.startsWith(M4399ChannelProvider.CALLBACK_PREFIX)) {
                    complete4399(url)
                    val html = "<html><body>正在完成 4399 授权...</body></html>".toByteArray(StandardCharsets.UTF_8)
                    return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html))
                }
                if (channel == ChannelType.VIVO && isVivoCallback(url)) {
                    completeVivo(url)
                    val html = "<html><body>正在读取 VIVO 小号...</body></html>".toByteArray(StandardCharsets.UTF_8)
                    return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html))
                }
                if (channel == ChannelType.KUAISHOU && KuaishouChannelProvider.isCallbackUrl(config, url)) {
                    completeKuaishou(url)
                    val html = "<html><body>正在完成快手授权...</body></html>".toByteArray(StandardCharsets.UTF_8)
                    return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (isPopup) return
                val u = url ?: return
                if (channel == ChannelType.BAIDU) {
                    checkBaiduCookies(u)
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (isPopup) return
                val u = url ?: return
                if (channel == ChannelType.VIVO && isVivoCallback(u)) {
                    completeVivo(u)
                } else if (channel == ChannelType.MYAPP_QQ || channel == ChannelType.IOS_QQ) {
                    handleNavigationUrl(u)
                } else if (channel == ChannelType.BAIDU) {
                    checkBaiduCookies(u)
                } else if (channel == ChannelType.APPLE) {
                    maybeInjectAppleMpayBridge(view, u)
                }
            }
        }
    }

    private fun startLoading() {
        val wv = webView ?: return
        val externalQrWebUrl = qrWebUrl
        if (!externalQrWebUrl.isNullOrBlank() && (channel == ChannelType.HUAWEI || channel == ChannelType.HONOR)) {
            statusView.text = "请在下方登录并确认授权（完成后自动返回）"
            wv.loadUrl(externalQrWebUrl)
            startQrWebPolling()
            return
        }
        when (channel) {
            ChannelType.M4399 -> {
                Thread {
                    runCatching {
                        ProxyLog.add("[4399] 请求登录页...")
                        M4399ChannelProvider.requestLoginUrl(this, gameKey, config)
                    }.onSuccess { loginUrl ->
                        runOnUiThread {
                            statusView.text = "请在下方完成 4399 账号登录"
                            wv.loadUrl(loginUrl)
                        }
                    }.onFailure { err ->
                        ProxyLog.add("[4399] 获取登录页失败: ${err.message}")
                        runOnUiThread {
                            statusView.text = "获取失败: ${err.message}"
                            Toast.makeText(this, err.message ?: "获取失败", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            ChannelType.VIVO -> {
                statusView.text = "请在下方登录 VIVO 账号"
                wv.loadUrl(VivoChannelProvider.LOGIN_URL)
            }
            ChannelType.OPPO -> {
                statusView.text = "请在下方登录 OPPO 欢太账号"
                wv.loadUrl(OppoChannelProvider.LOGIN_URL)
            }
            ChannelType.MYAPP_QQ -> {
                statusView.text = "请在下方完成 QQ 账号授权"
                wv.loadUrl(MyAppQqChannelProvider.buildLoginUrl(config))
            }
            ChannelType.IOS_QQ -> {
                statusView.text = "请在下方完成 iOS QQ 账号授权"
                wv.loadUrl(QQChannelProvider.buildLoginUrl(config))
            }
            ChannelType.BAIDU -> {
                statusView.text = "请在下方登录百度账号"
                wv.loadUrl(BaiduChannelProvider.LOGIN_URL)
            }
            ChannelType.KUAISHOU -> {
                statusView.text = "请在下方完成快手账号登录与授权"
                wv.loadUrl(KuaishouChannelProvider.buildLoginUrl(config))
            }
            ChannelType.APPLE -> {
                statusView.text = "正在初始化 Apple ID 网页登录..."
                val gid = config.get("game_id").ifBlank { gameKey }
                val jfGid = config.get("jf_game_id").ifBlank { GameChannelCatalog.normalizeShortGameId(gid) }
                appleGameId = gid
                appleJfGameId = jfGid
                Thread {
                    runCatching {
                        val dev = AppleChannelProvider.ensureDevice(this, gameKey, gid, jfGid)
                        appleDevState = dev
                        AppleChannelProvider.buildWebLoginUrl(gid, jfGid, dev.deviceId)
                    }.onSuccess { loginUrl ->
                        runOnUiThread {
                            statusView.text = "请在下方使用 Apple ID 登录（完成后自动返回）"
                            wv.loadUrl(loginUrl)
                        }
                    }.onFailure { err ->
                        ProxyLog.add("[Apple] 初始化网页登录失败: ${err.message}")
                        runOnUiThread {
                            statusView.text = "初始化失败: ${err.message}"
                            Toast.makeText(this, err.message ?: "初始化失败", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            else -> finish()
        }
    }

    // ── OPPO HeytapNativeApi JSBridge ───────────────────────────────────

    private inner class OppoNativeBridge(
        private val dev: OppoChannelProvider.OppoDeviceState,
        private val isPopup: Boolean,
    ) {
        @JavascriptInterface
        fun getNavBarType(): Int = 0

        @JavascriptInterface
        fun invoke(method: String?, paramStr: String?, callbackId: String?): Boolean {
            val m = method.orEmpty()
            val cb = callbackId?.takeIf { it.isNotBlank() && it != "null" && it != "undefined" }
            val paramObj = runCatching {
                if (!paramStr.isNullOrBlank()) JSONObject(paramStr) else JSONObject()
            }.getOrDefault(JSONObject())

            if (m == "vip.makeToast") {
                val content = paramObj.optString("content")
                if (content.isNotBlank()) {
                    runOnUiThread { Toast.makeText(this@ChannelWebLoginActivity, content, Toast.LENGTH_LONG).show() }
                }
                sendJsCallback(isPopup, cb, JSONObject().put("code", 0).put("msg", "success!").put("data", JSONObject()))
                return true
            }

            if (m == "vip.openAndObserveWebview") {
                val url = paramObj.optString("content")
                if (url.isBlank()) {
                    sendJsCallback(
                        isPopup,
                        cb,
                        JSONObject().put("code", 5999).put("msg", "content is empty").put("data", JSONObject()),
                    )
                    return true
                }
                pendingObservedCallbackId = cb
                runOnUiThread { openOppoPopupWebView(url) }
                return true
            }

            if (m == "account.CallMethodExecutor") {
                pendingCallExecutorCallbackId = cb
                pendingCallExecutorBusinessId = paramObj.optString("businessId")
                runOnUiThread { statusView.text = "正在拉起 OPPO 安全校验..." }
                Thread {
                    runCatching {
                        OppoChannelProvider.buildVerifyUrlFromCallExecutor(dev, paramObj)
                    }.onSuccess { verifyUrl ->
                        runOnUiThread { openOppoPopupWebView(verifyUrl) }
                    }.onFailure { err ->
                        ProxyLog.add("[OPPO] 安全校验初始化失败: ${err.message}")
                        runOnUiThread {
                            statusView.text = "安全校验失败: ${err.message}"
                            Toast.makeText(this@ChannelWebLoginActivity, err.message ?: "安全校验失败", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
                return true
            }

            if (m == "vip.onFinish" && isPopup) {
                val obsCb = pendingObservedCallbackId
                if (obsCb != null) {
                    pendingObservedCallbackId = null
                    sendJsCallback(
                        targetPopup = false,
                        callbackId = obsCb,
                        payload = JSONObject().put("code", 0).put("msg", "success!").put("data", paramObj),
                    )
                    runOnUiThread { closeOppoPopupWebView(triggerRefresh = false) }
                    return true
                }
                val ticket = paramObj.optJSONObject("data")?.optString("ticket").orEmpty()
                val execCb = pendingCallExecutorCallbackId
                if (paramObj.optString("code") == "200" && ticket.isNotBlank() && !execCb.isNullOrBlank()) {
                    val cbPayload = JSONObject().apply {
                        put("code", 0)
                        put("msg", "success!")
                        put(
                            "data",
                            JSONObject().apply {
                                put("businessId", pendingCallExecutorBusinessId)
                                put("code", "VERIFY_RESULT_CODE_SUCCESS")
                                put("msg", "success")
                                put("requestCode", "")
                                put("ticket", ticket)
                            },
                        )
                    }
                    pendingCallExecutorCallbackId = null
                    pendingCallExecutorBusinessId = ""
                    sendJsCallback(targetPopup = false, callbackId = execCb, payload = cbPayload)
                    runOnUiThread { closeOppoPopupWebView(triggerRefresh = true) }
                    return true
                }
                val operate = paramObj.optJSONObject("data")?.optJSONObject("operate")
                if (operate?.optString("operateType") == "loginVerify" &&
                    operate.optBoolean("operateSuccess", false) &&
                    paramObj.optJSONObject("data")?.optBoolean("needResult", false) == true
                ) {
                    runOnUiThread { closeOppoPopupWebView(triggerRefresh = true) }
                }
                return true
            }

            if ((m == "vip.onFinish" || m == "accountExternalSdk.setToken") && !isPopup) {
                val loginResp = paramObj.optJSONObject("loginResp") ?: paramObj
                val hasIdToken = loginResp.optJSONObject("accountToken")?.optString("idToken")?.isNotBlank() == true
                val secMap = loginResp.optJSONObject("secondaryTokenMap")
                var hasSecMap = false
                if (secMap != null) {
                    val keys = secMap.keys()
                    while (keys.hasNext()) {
                        if (secMap.optString(keys.next()).isNotBlank()) {
                            hasSecMap = true
                            break
                        }
                    }
                }
                if (loginResp.optString("ssoid").isNotBlank() && (hasIdToken || hasSecMap)) {
                    completeOppo(loginResp)
                }
                sendJsCallback(isPopup, cb, JSONObject().put("code", 0).put("msg", "success!").put("data", JSONObject()))
                return true
            }

            val result = OppoChannelProvider.buildMockMethodResult(m, dev)
            sendJsCallback(isPopup, cb, result)
            return true
        }
    }

    private fun sendJsCallback(targetPopup: Boolean, callbackId: String?, payload: JSONObject) {
        if (callbackId.isNullOrBlank()) return
        val cbLiteral = JSONObject.quote(callbackId)
        val payloadLiteral = JSONObject.quote(payload.toString())
        val script =
            "(function(){try{if(window.HeytapJsApi&&typeof window.HeytapJsApi.callback==='function'){" +
                "window.HeytapJsApi.callback($cbLiteral,$payloadLiteral);" +
                "}}catch(e){}})();"
        runOnUiThread {
            val target = if (targetPopup) popupWebView else webView
            target?.evaluateJavascript(script, null)
        }
    }

    private fun openOppoPopupWebView(url: String) {
        closeOppoPopupWebView(triggerRefresh = false)
        val container = webContainer ?: return
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val title = TextView(this).apply {
            text = "OPPO 安全校验"
            textSize = 13f
            setTextColor(Color.WHITE)
        }
        val backBtn = TextView(this).apply {
            text = "返回"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.argb(56, 255, 255, 255))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener {
                val obsCb = pendingObservedCallbackId
                pendingObservedCallbackId = null
                if (obsCb != null) {
                    sendJsCallback(
                        targetPopup = false,
                        callbackId = obsCb,
                        payload = JSONObject().put("code", 0).put("msg", "success!").put("data", JSONObject()),
                    )
                    closeOppoPopupWebView(triggerRefresh = false)
                } else {
                    closeOppoPopupWebView(triggerRefresh = true)
                }
            }
        }
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(backBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val child = WebView(this)
        configureWebView(child, isPopup = true)
        wrapper.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        wrapper.addView(child, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        container.addView(
            wrapper,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        popupContainer = wrapper
        popupWebView = child
        child.loadUrl(url)
    }

    private fun closeOppoPopupWebView(triggerRefresh: Boolean) {
        popupWebView?.destroy()
        popupWebView = null
        popupContainer?.let { webContainer?.removeView(it) }
        popupContainer = null
        if (triggerRefresh) {
            webView?.evaluateJavascript("if(window.onRefresh){window.onRefresh();}", null)
        }
    }

    private fun completeOppo(loginResp: JSONObject) {
        if (!handled.compareAndSet(false, true)) return
        runOnUiThread {
            closeOppoPopupWebView(triggerRefresh = false)
            statusView.text = "已捕获 OPPO 授权，正在获取账号角色..."
        }
        Thread {
            runCatching {
                OppoChannelProvider.completeWebLogin(this, gameKey, config, loginResp)
            }.onSuccess { nick ->
                ProxyLog.add("[OPPO] 登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[OPPO] 授权失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "OPPO 授权失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "OPPO 授权失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // ── Huawei / Honor Same-Device QR Web Polling ───────────────────────

    private fun startQrWebPolling() {
        pollingActive.set(true)
        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
            ProxyLog.add("[DBG][${channel.shortName}] 本机网页开始轮询授权状态 (gameKey=$gameKey)")
        }
        Thread {
            while (pollingActive.get() && !handled.get() && !isFinishing) {
                try {
                    Thread.sleep(600L)
                } catch (_: InterruptedException) {
                    break
                }
                if (!pollingActive.get() || handled.get() || isFinishing) break
                val poll = runCatching {
                    ChannelSessionManager.pollQr(this, gameKey, config)
                }.getOrElse { err ->
                    if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                        ProxyLog.add("[DBG][${channel.shortName}] 轮询异常: ${err.message}")
                    }
                    null
                } ?: continue
                when (poll) {
                    is QrPollResult.Success -> {
                        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                            ProxyLog.add("[DBG][${channel.shortName}] 本机网页轮询成功")
                        }
                        if (handled.compareAndSet(false, true)) {
                            pollingActive.set(false)
                            runOnUiThread { finishWithSuccess(poll.nick) }
                        }
                        break
                    }
                    is QrPollResult.Expired -> {
                        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                            ProxyLog.add("[DBG][${channel.shortName}] 轮询过期: ${poll.message}")
                        }
                        pollingActive.set(false)
                        runOnUiThread { statusView.text = poll.message }
                        break
                    }
                    is QrPollResult.Error -> {
                        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                            ProxyLog.add("[DBG][${channel.shortName}] 轮询错误: ${poll.message}")
                        }
                        pollingActive.set(false)
                        runOnUiThread { statusView.text = poll.message }
                        break
                    }
                    is QrPollResult.NeedGrant -> {
                        pollingActive.set(false)
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                statusView.text = poll.message
                                showHonorGrantConfirmDialog(poll.message, poll.tip)
                            }
                        }
                        break
                    }
                    is QrPollResult.Scanned -> {
                        runOnUiThread { statusView.text = poll.message }
                    }
                    is QrPollResult.Pending,
                    is QrPollResult.NeedCaptcha,
                    is QrPollResult.NeedVerify -> Unit
                }
            }
        }.start()
    }

    private fun showHonorGrantConfirmDialog(message: String, tip: String) {
        val body = if (tip.isNotBlank()) "$message\n$tip" else message
        AlertDialog.Builder(this)
            .setTitle("确认授权登录")
            .setMessage(body)
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ ->
                ChannelSessionManager.cancelQr(gameKey, channel)
                finish()
            }
            .setPositiveButton("确认授权并登录") { _, _ ->
                statusView.text = "正在授权并登录…"
                Thread {
                    val res = runCatching {
                        ChannelSessionManager.confirmQrGrant(this, gameKey, config)
                    }.getOrElse { QrPollResult.Error(it.message ?: "授权异常") }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when (res) {
                            is QrPollResult.Success -> {
                                if (handled.compareAndSet(false, true)) {
                                    finishWithSuccess(res.nick)
                                }
                            }
                            is QrPollResult.Expired -> {
                                statusView.text = res.message
                                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                            }
                            is QrPollResult.Error -> {
                                statusView.text = res.message
                                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                            }
                            else -> {
                                statusView.text = "授权失败，请重试"
                            }
                        }
                    }
                }.start()
            }
            .show()
    }

    // ── 4399 / VIVO / MyApp QQ URL Navigation Interception ──────────────

    private fun handleNavigationUrl(url: String): Boolean {
        when (channel) {
            ChannelType.M4399 -> {
                if (url.startsWith(M4399ChannelProvider.CALLBACK_PREFIX)) {
                    complete4399(url)
                    return true
                }
            }
            ChannelType.VIVO -> {
                if (isVivoCallback(url)) {
                    completeVivo(url)
                    return true
                }
            }
            ChannelType.MYAPP_QQ -> {
                if (url.contains("tauth.qq.com") && url.contains("code=")) {
                    val query = ChannelHttp.parseQuery(url.substringAfter('?', ""))
                    val code = query["code"].orEmpty()
                    if (code.isNotBlank()) {
                        completeMyAppQqCode(code, query["pf"].orEmpty(), query["pfkey"].orEmpty())
                        return true
                    }
                }
                val parsed = Uri.parse(url)
                if (parsed.host == "imgcache.qq.com" && parsed.path == "/open/connect/widget/mobile/login/proxy.htm") {
                    val frag = ChannelHttp.parseQuery(parsed.fragment.orEmpty())
                    val at = frag["access_token"].orEmpty()
                    val openid = frag["openid"].orEmpty()
                    if (at.isNotBlank() && openid.isNotBlank()) {
                        completeMyAppQqImplicit(
                            accessToken = at,
                            openid = openid,
                            payToken = frag["pay_token"].orEmpty(),
                            expiresIn = frag["expires_in"]?.toLongOrNull() ?: 7200L,
                        )
                        return true
                    }
                }
                if (url.startsWith("auth://")) {
                    return true
                }
            }
            ChannelType.IOS_QQ -> {
                val parsed = Uri.parse(url)
                val isQqCallback = url.contains("tauth.qq.com") ||
                    (parsed.host == "imgcache.qq.com" &&
                        parsed.path == "/open/connect/widget/mobile/login/proxy.htm")
                if (isQqCallback) {
                    val queryMap = ChannelHttp.parseQuery(url.substringAfter('?', "").substringBefore('#'))
                    val fragMap = ChannelHttp.parseQuery(parsed.fragment.orEmpty())
                    val at = fragMap["access_token"].orEmpty().ifBlank { queryMap["access_token"].orEmpty() }
                    val openid = fragMap["openid"].orEmpty().ifBlank { queryMap["openid"].orEmpty() }
                    if (at.isNotBlank()) {
                        completeIosQqToken(at, openid)
                        return true
                    }
                }
                if (url.startsWith("auth://")) {
                    return true
                }
            }
            ChannelType.BAIDU -> {
                if (checkBaiduCookies(url)) {
                    return true
                }
                val lower = url.lowercase()
                if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                    return true
                }
            }
            ChannelType.KUAISHOU -> {
                if (KuaishouChannelProvider.isCallbackUrl(config, url)) {
                    completeKuaishou(url)
                    return true
                }
                val lower = url.lowercase()
                if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                    return true
                }
            }
            else -> Unit
        }
        return false
    }

    private fun isVivoCallback(url: String): Boolean {
        if (!url.startsWith(VivoChannelProvider.CALLBACK_PREFIX)) return false
        return Uri.parse(url).getQueryParameter("openid")?.isNotBlank() == true
    }

    private fun complete4399(callbackUrl: String) {
        if (!handled.compareAndSet(false, true)) return
        val cookies = CookieManager.getInstance().getCookie(callbackUrl)
        runOnUiThread { statusView.text = "已捕获 4399 回调，正在换取凭据..." }
        Thread {
            runCatching {
                M4399ChannelProvider.handleCallback(this, gameKey, config, callbackUrl, cookies)
            }.onSuccess { nick ->
                ProxyLog.add("[4399] 登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[4399] 回调失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "回调失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "回调失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun completeVivo(callbackUrl: String) {
        if (!handled.compareAndSet(false, true)) return
        CookieManager.getInstance().flush()
        val cookies = CookieManager.getInstance().getCookie(callbackUrl)
            ?: CookieManager.getInstance().getCookie("https://joint.vivo.com.cn")
        runOnUiThread { statusView.text = "已捕获 VIVO 回调，正在拉取小号列表..." }
        Thread {
            runCatching {
                VivoChannelProvider.handleCallback(this, gameKey, config, callbackUrl, cookies)
            }.onSuccess { nick ->
                ProxyLog.add("[VIVO] 登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[VIVO] 回调失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "拉取失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "拉取失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun completeMyAppQqCode(code: String, pf: String, pfKey: String) {
        if (!handled.compareAndSet(false, true)) return
        runOnUiThread { statusView.text = "正在交换 QQ 授权码..." }
        Thread {
            runCatching {
                MyAppQqChannelProvider.handleCodeCallback(this, gameKey, config, code, pf, pfKey)
            }.onSuccess { nick ->
                ProxyLog.add("[应用宝QQ] 登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[应用宝QQ] 交换失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "登录失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "登录失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun completeMyAppQqImplicit(accessToken: String, openid: String, payToken: String, expiresIn: Long) {
        if (!handled.compareAndSet(false, true)) return
        runOnUiThread { statusView.text = "正在校验 QQ 凭据..." }
        Thread {
            runCatching {
                MyAppQqChannelProvider.handleImplicitCallback(this, gameKey, config, accessToken, openid, payToken, expiresIn)
            }.onSuccess { nick ->
                ProxyLog.add("[应用宝QQ] 登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[应用宝QQ] 校验失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "登录失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "登录失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun completeIosQqToken(accessToken: String, openid: String) {
        if (!handled.compareAndSet(false, true)) return
        runOnUiThread { statusView.text = "已捕获 iOS QQ 授权，正在登录网易 iOS 官服..." }
        Thread {
            runCatching {
                QQChannelProvider.completeOAuthToken(this, gameKey, config, accessToken, openid)
            }.onSuccess { nick ->
                ProxyLog.add("[iOS QQ] 登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[iOS QQ] 登录失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "登录失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "登录失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun checkBaiduCookies(url: String): Boolean {
        if (handled.get()) return true
        val cm = CookieManager.getInstance()
        cm.flush()
        val urls = listOf(
            url,
            "https://baidu.com",
            "https://wappass.baidu.com",
            "https://passport.baidu.com",
        )
        var bduss = ""
        var ptoken = ""
        for (target in urls) {
            if (!target.startsWith("http://") && !target.startsWith("https://")) continue
            val parsed = ChannelHttp.parseCookieString(cm.getCookie(target))
            val b = parsed["BDUSS"].orEmpty().trim()
            if (b.isNotBlank() && !b.equals("deleted", ignoreCase = true)) {
                bduss = b
            }
            val p = parsed["PTOKEN"].orEmpty().trim()
            if (p.isNotBlank() && !p.equals("deleted", ignoreCase = true)) {
                ptoken = p
            }
            if (bduss.isNotBlank() && ptoken.isNotBlank()) break
        }
        if (bduss.isBlank()) return false
        completeBaidu(bduss, ptoken)
        return true
    }

    private fun completeBaidu(bduss: String, ptoken: String) {
        if (!handled.compareAndSet(false, true)) return
        runOnUiThread { statusView.text = "已捕获百度登录态，正在换取渠道凭据..." }
        Thread {
            runCatching {
                BaiduChannelProvider.completeWebLogin(this, gameKey, config, bduss, ptoken)
            }.onSuccess { nick ->
                ProxyLog.add("[百度] 登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[百度] 换取凭据失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "百度授权失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "百度授权失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun completeKuaishou(callbackUrl: String) {
        if (!handled.compareAndSet(false, true)) return
        runOnUiThread { statusView.text = "已捕获快手授权，正在换取渠道凭据..." }
        Thread {
            runCatching {
                KuaishouChannelProvider.handleCallback(this, gameKey, config, callbackUrl)
            }.onSuccess { nick ->
                ProxyLog.add("[快手] 登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[快手] 换取凭据失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "快手授权失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "快手授权失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // ── Apple ID (NetEase MPay WebView JSBridge) ────────────────────────

    private fun isNetEaseMkeyUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
        return host.equals("service.mkey.163.com", ignoreCase = true)
    }

    private fun maybeInjectAppleMpayBridge(view: WebView, url: String?) {
        if (!isNetEaseMkeyUrl(url)) return
        view.evaluateJavascript(APPLE_MPAY_JS_BRIDGE_SHIM, null)
    }

    private fun handleAppleMpayAlertPayload(raw: String): Boolean {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        val method = obj.optString("method")
        val arg1 = obj.optString("arg1")
        return when (method) {
            "onUserLogin", "onVerify" -> {
                if (arg1.isNotBlank()) completeApple(arg1)
                true
            }
            "onError" -> {
                runOnUiThread {
                    statusView.text = "Apple 授权异常 (code=$arg1)"
                }
                true
            }
            "closeWindow" -> {
                runOnUiThread { if (!handled.get()) finish() }
                true
            }
            "toast", "alert" -> {
                if (arg1.isNotBlank()) {
                    runOnUiThread { Toast.makeText(this, arg1, Toast.LENGTH_SHORT).show() }
                }
                true
            }
            else -> false
        }
    }

    private inner class AppleMpayBridge {
        @JavascriptInterface
        fun onUserLogin(userJson: String?) {
            if (!userJson.isNullOrBlank()) {
                completeApple(userJson)
            }
        }

        @JavascriptInterface
        fun onVerify(userJson: String?) {
            if (!userJson.isNullOrBlank()) {
                completeApple(userJson)
            }
        }

        @JavascriptInterface
        fun onError(code: String?) {
            runOnUiThread {
                statusView.text = "Apple 授权异常 (code=${code.orEmpty()})"
            }
        }

        @JavascriptInterface
        fun onToast(msg: String?) {
            if (!msg.isNullOrBlank()) {
                runOnUiThread { Toast.makeText(this@ChannelWebLoginActivity, msg, Toast.LENGTH_SHORT).show() }
            }
        }

        @JavascriptInterface
        fun closeWindow() {
            runOnUiThread { if (!handled.get()) finish() }
        }
    }

    private fun completeApple(rawUserJson: String) {
        val dev = appleDevState ?: return
        if (!handled.compareAndSet(false, true)) return
        runOnUiThread { statusView.text = "已捕获 Apple ID 授权，正在保存账号..." }
        Thread {
            runCatching {
                AppleChannelProvider.completeWebLogin(
                    context = this,
                    gameKey = gameKey,
                    gameId = appleGameId,
                    jfGameId = appleJfGameId,
                    device = dev,
                    rawUserJson = rawUserJson,
                )
            }.onSuccess { nick ->
                ProxyLog.add("[Apple] 网页登录成功: $nick")
                runOnUiThread { finishWithSuccess(nick) }
            }.onFailure { err ->
                handled.set(false)
                ProxyLog.add("[Apple] 解析授权结果失败: ${err.message}")
                runOnUiThread {
                    statusView.text = "Apple 授权失败: ${err.message}"
                    Toast.makeText(this, err.message ?: "Apple 授权失败", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun finishWithSuccess(nick: String) {
        Toast.makeText(this, "${channel.displayName} 登录成功：$nick", Toast.LENGTH_SHORT).show()
        setResult(
            RESULT_OK,
            Intent().apply {
                putExtra(EXTRA_CHANNEL_ID, channel.id)
                putExtra(EXTRA_NICK, nick)
            },
        )
        finish()
    }

    override fun onDestroy() {
        pollingActive.set(false)
        if (!qrWebUrl.isNullOrBlank() && !handled.get() && isFinishing) {
            ChannelSessionManager.cancelQr(gameKey, channel)
        }
        closeOppoPopupWebView(triggerRefresh = false)
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    companion object {
        private val APPLE_MPAY_JS_BRIDGE_SHIM = """
            (function(){
              if (window.__neteaseAppleBridgeInjected) return;
              window.__neteaseAppleBridgeInjected = true;
              var toStr = function(v){ return (typeof v === 'string') ? v : JSON.stringify(v); };
              window.NeteaseMpayJSBridge = window.NeteaseMpayJSBridge || {};
              window.NeteaseMpayJSBridge.Common = {
                getConfig: function(cb){
                  try { if (cb && cb.success) cb.success('{"orientation":0,"version":"5.19.2","debug_mode":false,"app_type":"ios"}'); } catch(e){}
                },
                onUserLogin: function(u){ try { window.NeteaseAppleWebBridge.onUserLogin(toStr(u)); } catch(e){} },
                onVerify: function(u){ try { window.NeteaseAppleWebBridge.onVerify(toStr(u)); } catch(e){} },
                onError: function(c){ try { window.NeteaseAppleWebBridge.onError(String(c)); } catch(e){} },
                closeWindow: function(){ try { window.NeteaseAppleWebBridge.closeWindow(); } catch(e){} },
                toast: function(m){ try { window.NeteaseAppleWebBridge.onToast(String(m)); } catch(e){} },
                alert: function(m){ try { window.NeteaseAppleWebBridge.onToast(String(m)); } catch(e){} },
                changeNavigationTitle: function(){},
                setBackButton: function(){},
                onReady: function(){}
              };
              try {
                var ev = document.createEvent('Events');
                ev.initEvent('NeteaseMpayJSBridgeReady', true, true);
                document.dispatchEvent(ev);
              } catch(e){}
            })();
        """.trimIndent()

        const val EXTRA_CHANNEL_ID = "extra_channel_id"
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
        const val EXTRA_GAME_ID = "extra_game_id"
        const val EXTRA_QR_WEB_URL = "extra_qr_web_url"
        const val EXTRA_FRESH_SESSION = "extra_fresh_session"
        const val EXTRA_NICK = "extra_nick"

        fun createIntent(
            context: Context,
            channel: ChannelType,
            packageName: String,
            detectedGameId: String?,
            qrWebUrl: String? = null,
            freshSession: Boolean = true,
        ): Intent = Intent(context, ChannelWebLoginActivity::class.java).apply {
            putExtra(EXTRA_CHANNEL_ID, channel.id)
            putExtra(EXTRA_PACKAGE_NAME, packageName)
            if (!detectedGameId.isNullOrBlank()) putExtra(EXTRA_GAME_ID, detectedGameId)
            if (!qrWebUrl.isNullOrBlank()) putExtra(EXTRA_QR_WEB_URL, qrWebUrl)
            putExtra(EXTRA_FRESH_SESSION, freshSession)
        }
    }
}
