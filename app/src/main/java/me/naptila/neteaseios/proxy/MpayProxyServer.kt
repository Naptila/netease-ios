package me.naptila.neteaseios.proxy

import android.content.Context
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSessionManager
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog
import me.naptila.neteaseios.channel.SavedQrChannelAccount
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal class MpayProxyServer(context: Context) {
    private val appContext = context.applicationContext
    private val qrPlaceholderPng: ByteArray = MpayResponsePatchers.buildQrPlaceholderPng()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var port: Int = -1

    @Volatile
    var activeTarget: ActiveProxyTarget? = null
        private set

    private var pool: ExecutorService? = null

    private data class CallContext(
        val current: ActiveProxyTarget?,
        val mode: ProxyTargetMode,
        val channel: ChannelType?,
        val config: ChannelConfig?,
        val savedQr: SavedQrChannelAccount?,
        val channelArmed: Boolean,
        val qrBridgeArmed: Boolean,
        val isIosTarget: Boolean,
    )

    private val router: ProxyRouter<CallContext> = proxyRouter {
        get("/health") { ctx, _ ->
            val modeId = ctx.current?.mode?.id ?: "idle"
            ProxyHttpResponse.json(200, """{"ok":true,"port":$port,"mode":"$modeId"}""")
        }

        // Armed 3rd-party / Apple / cached-QR channel: automatic QR login bridge
        group({ it.qrBridgeArmed }) {
            route("*/api/qrcode/create_login", handler = ::handleArmedCreateLogin)
            get("*/api/qrcode/image", handler = ::handleArmedQrImage)
            get("*/api/qrcode/query", handler = ::handleArmedQrQuery)
            post("*/api/users/login/qrcode/exchange_token", handler = ::handleArmedExchangeToken)
        }

        // Request rewrites before forwarding to upstream MPay
        beforeForward("*/api/qrcode/create_login", handler = ::rewriteQrCreateLogin)
        beforeForward(IOS_AUTH_BRIDGE_PATH_REGEX, handler = ::rewriteIosAuthRequest)

        // Response transforms after forwarding from upstream MPay
        afterForward(CONFIG_PATH_REGEX, handler = ::transformConfigResponse)
        afterForward(LOGIN_METHODS_PATH_REGEX, handler = ::transformLoginMethodsResponse)
        afterForward("*", handler = ::transformUserResponse)
    }

    fun updateTarget(target: ActiveProxyTarget) {
        activeTarget = target
        ProxyLog.add("代理目标已更新: ${target.mode.displayName} (${target.packageName})")
    }

    @Synchronized
    @Throws(IOException::class)
    fun start(preferredPort: Int): Int {
        val existing = serverSocket
        if (running && existing != null && !existing.isClosed) {
            return port
        }
        val loopback = InetAddress.getByName("127.0.0.1")
        val ss = try {
            ServerSocket(preferredPort, 32, loopback)
        } catch (_: IOException) {
            ServerSocket(0, 32, loopback)
        }
        serverSocket = ss
        port = ss.localPort
        running = true
        pool = Executors.newCachedThreadPool()
        Thread(::acceptLoop, "mpay-proxy-accept").start()
        ProxyLog.add("本地 MPay 代理已监听: http://127.0.0.1:$port")
        return port
    }

    @Synchronized
    fun stop() {
        running = false
        val ss = serverSocket
        serverSocket = null
        if (ss != null) {
            runCatching { ss.close() }
        }
        pool?.shutdownNow()
        pool = null
        port = -1
        ProxyLog.add("本地 MPay 代理已停止")
    }

    fun isRunning(): Boolean = running && port > 0

    fun getPort(): Int = port

    private fun acceptLoop() {
        while (running) {
            try {
                val ss = serverSocket ?: break
                val client = ss.accept()
                val exec = pool
                if (exec != null && !exec.isShutdown) {
                    exec.submit { handleClient(client) }
                } else {
                    client.close()
                }
            } catch (e: IOException) {
                if (running) {
                    ProxyLog.add("accept 异常: ${e.message}")
                }
                break
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                if (!s.inetAddress.isLoopbackAddress) {
                    return
                }
                s.soTimeout = 20_000
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()

                when (val outcome = ProxyHttpTransport.readRequest(input)) {
                    ProxyHttpTransport.ReadOutcome.Eof -> return
                    ProxyHttpTransport.ReadOutcome.BadRequest -> {
                        ProxyHttpTransport.writeResponse(
                            out,
                            ProxyHttpResponse.json(400, """{"error":"bad_request"}"""),
                        )
                    }
                    is ProxyHttpTransport.ReadOutcome.Ok -> {
                        val response = dispatch(outcome.request)
                        ProxyHttpTransport.writeResponse(out, response)
                    }
                }
            } catch (e: Exception) {
                ProxyLog.add("请求处理异常: ${e.message}")
            }
        }
    }

    private fun buildCallContext(): CallContext {
        val current = activeTarget
        val mode = current?.mode ?: ProxyTargetMode.OfficialAndroid
        val channel = (mode as? ProxyTargetMode.Channel)?.channelType
        val config = if (current != null && channel != null) {
            GameChannelCatalog.resolveConfig(
                appContext,
                current.packageName,
                current.detectedGameId,
                channel,
            )
        } else {
            null
        }
        val channelArmed = current != null &&
            channel != null &&
            config != null &&
            config.isConfigured() &&
            ChannelStore.summarizeAccount(appContext, current.gameKey, channel).loggedIn
        val savedQr = if (current != null && mode is ProxyTargetMode.SavedQr) {
            ChannelStore.findSavedQrAccount(appContext, current.gameKey, mode.recordId)
        } else {
            null
        }
        val qrBridgeArmed = channelArmed || savedQr != null
        val isIosTarget = mode is ProxyTargetMode.OfficialIos || channel?.isOfficialIosChannel == true
        return CallContext(
            current = current,
            mode = mode,
            channel = channel,
            config = config,
            savedQr = savedQr,
            channelArmed = channelArmed,
            qrBridgeArmed = qrBridgeArmed,
            isIosTarget = isIosTarget,
        )
    }

    private fun dispatch(request: ProxyHttpRequest): ProxyHttpResponse {
        val ctx = buildCallContext()
        router.matchIntercept(ctx, request)?.let { return it }

        val forward = router.rewriteBeforeForward(ctx, request)
        val t0 = System.currentTimeMillis()
        val modeTag = ctx.mode.displayName
        ProxyLog.add(">> [$modeTag] ${request.method} ${request.path}${forward.rewriteNote}")
        val upstream = ProxyHttpTransport.forwardToUpstream(
            upstreamOrigin = UPSTREAM_ORIGIN,
            method = request.method,
            target = forward.target,
            headers = request.headers,
            reqBody = forward.body,
        )
        val dt = System.currentTimeMillis() - t0
        val errHint = buildQrErrorHint(request.path, upstream)
        ProxyLog.add(
            "[$modeTag] ${request.method} ${request.path}${forward.rewriteNote} -> " +
                "HTTP ${upstream.statusCode} (${upstream.body.size}B, ${dt}ms)$errHint",
        )
        return router.rewriteAfterForward(ctx, request, upstream)
    }

    // ── Armed channel intercept handlers ────────────────────────────────

    private fun handleArmedCreateLogin(ctx: CallContext, @Suppress("UNUSED_PARAMETER") req: ProxyHttpRequest): ProxyHttpResponse {
        val savedQr = ctx.savedQr
        if (savedQr != null) {
            val json = MpayResponsePatchers.buildArmedCreateLoginJson(
                idTag = savedQr.loginChannel,
                displayLabel = savedQr.displayLabel,
            )
            ProxyLog.add("<< 拦截 create_login (扫码缓存秒登: ch=${savedQr.loginChannel})")
            return ProxyHttpResponse.json(200, json)
        }
        val channel = checkNotNull(ctx.channel)
        val json = MpayResponsePatchers.buildArmedCreateLoginJson(channel)
        ProxyLog.add("<< 拦截 create_login (${channel.shortName} 自动秒登)")
        return ProxyHttpResponse.json(200, json)
    }

    private fun handleArmedQrImage(
        @Suppress("UNUSED_PARAMETER") ctx: CallContext,
        @Suppress("UNUSED_PARAMETER") req: ProxyHttpRequest,
    ): ProxyHttpResponse {
        ProxyLog.add("<< 拦截 qrcode/image (占位图)")
        return ProxyHttpResponse.bytes(200, "image/png", qrPlaceholderPng)
    }

    private fun handleArmedQrQuery(ctx: CallContext, req: ProxyHttpRequest): ProxyHttpResponse {
        val savedQr = ctx.savedQr
        if (savedQr != null) {
            val (json, srcClientType) = MpayResponsePatchers.buildArmedQueryJson(
                idTag = savedQr.loginChannel,
                effectiveLoginChannel = savedQr.loginChannel,
                srcClientType = savedQr.srcClientType,
                requestedUuid = req.queryParam("uuid"),
            )
            ProxyLog.add("<< 拦截 qrcode/query -> status=2 (扫码缓存 ${savedQr.loginChannel}, src=$srcClientType)")
            return ProxyHttpResponse.json(200, json)
        }
        val channel = checkNotNull(ctx.channel)
        val effectiveLoginChannel = checkNotNull(ctx.config).effectiveLoginChannel()
        val (json, srcClientType) = MpayResponsePatchers.buildArmedQueryJson(
            channel = channel,
            effectiveLoginChannel = effectiveLoginChannel,
            requestedUuid = req.queryParam("uuid"),
        )
        ProxyLog.add("<< 拦截 qrcode/query -> status=2 ($effectiveLoginChannel, src=$srcClientType)")
        return ProxyHttpResponse.json(200, json)
    }

    private fun handleArmedExchangeToken(ctx: CallContext, req: ProxyHttpRequest): ProxyHttpResponse {
        val current = checkNotNull(ctx.current)
        val savedQr = ctx.savedQr
        if (savedQr != null) {
            val userObj = runCatching {
                SavedQrRenewal.ensureFreshUserJson(
                    context = appContext,
                    packageName = current.packageName,
                    gameKey = current.gameKey,
                    recordId = savedQr.id,
                )
            }.getOrNull() ?: ChannelStore.loadSavedQrUserJson(appContext, current.gameKey, savedQr.id)
            if (userObj == null) {
                ProxyLog.add("!! 扫码缓存已失效或不存在 (ch=${savedQr.loginChannel})，请重新扫码")
                return ProxyHttpResponse.json(500, """{"code":1001,"reason":"channel_session_expired"}""")
            }
            val payload = JSONObject().put("user", userObj).toString()
            ProxyLog.add("<< 回放扫码缓存凭据成功: ch=${savedQr.loginChannel}")
            return ProxyHttpResponse.json(200, payload)
        }
        val channel = checkNotNull(ctx.channel)
        val config = checkNotNull(ctx.config)
        ProxyLog.add(">> 拦截 exchange_token，刷新 ${channel.shortName} 会话...")
        val session = runCatching {
            ChannelSessionManager.prepareSession(appContext, current.gameKey, config)
        }.getOrElse { err ->
            ProxyLog.add("!! ${channel.shortName} 刷新会话异常: ${err.message}")
            null
        }
        if (session == null) {
            ProxyLog.add("!! ${channel.shortName} 会话已失效，请回本工具重新登录该渠道")
            return ProxyHttpResponse.json(500, """{"code":1001,"reason":"channel_session_expired"}""")
        }
        val legacyMpay = MpayResponsePatchers.isLegacyMpayVersion(extractRequestCv(req))
        val userJson = if (channel.isOfficialIosChannel) {
            MpayResponsePatchers.buildOfficialIosExchangeUserJson(
                session = session,
                persistAccount = current.persistQrLogin,
                omitPcExtInfo = legacyMpay && current.persistQrLogin,
            )
        } else {
            MpayResponsePatchers.buildChannelExchangeUserJson(session)
        }
        ProxyLog.add("<< 注入${channel.shortName}凭据成功: ch=${session.loginChannel} (${session.diag})")
        return ProxyHttpResponse.json(200, userJson)
    }

    // ── Upstream request rewriters ──────────────────────────────────────

    private fun rewriteQrCreateLogin(
        ctx: CallContext,
        req: ProxyHttpRequest,
        forward: MutableForwardRequest,
    ) {
        val reqGameId = ctx.current?.detectedGameId?.takeIf { it.isNotBlank() }
            ?: req.queryParam("game_id")
            ?: req.param("game_id")
        val customParams = GameChannelCatalog.resolveQrCreateParams(
            context = appContext,
            packageName = ctx.current?.packageName.orEmpty(),
            detectedGameId = reqGameId,
        )
        val paramsToApply = customParams.ifEmpty { mapOf("cv" to MPAY_QR_CV) }
        forward.replaceParams(req, paramsToApply, onlyExistingQuery = false)
        forward.rewriteNote = " [${paramsToApply.entries.joinToString(", ") { "${it.key}=${it.value}" }}]"
    }

    private fun rewriteIosAuthRequest(
        ctx: CallContext,
        req: ProxyHttpRequest,
        forward: MutableForwardRequest,
    ) {
        if (ctx.mode !is ProxyTargetMode.OfficialIos) return
        val iosCv = MpayResponsePatchers.toIosClientVersion(req.param("cv"))
        forward.replaceParams(
            request = req,
            params = mapOf("cv" to iosCv, "app_channel" to IOS_APP_CHANNEL),
            onlyExistingQuery = true,
        )
        forward.rewriteNote = " [iOS登录: cv=$iosCv, app_channel=$IOS_APP_CHANNEL]"
    }

    // ── Upstream response transformers ──────────────────────────────────

    private fun extractRequestCv(req: ProxyHttpRequest): String? =
        req.param("cv")?.takeIf { it.isNotBlank() }
            ?: MpayResponsePatchers.extractCvFromUserAgent(req.header("user-agent"))

    private fun transformConfigResponse(
        ctx: CallContext,
        req: ProxyHttpRequest,
        resp: ProxyHttpResponse,
    ): ProxyHttpResponse? {
        if (resp.statusCode != 200) return null
        val legacyMpay = MpayResponsePatchers.isLegacyMpayVersion(extractRequestCv(req))
        val patched = MpayResponsePatchers.patchConfig(
            origBytes = resp.body,
            legacyMpayAdPlatform = legacyMpay,
            legacyForceIosPlatform = legacyMpay && ctx.isIosTarget,
        )
        return resp.withBody(patched, JSON_CONTENT_TYPE)
    }

    private fun transformLoginMethodsResponse(
        ctx: CallContext,
        @Suppress("UNUSED_PARAMETER") req: ProxyHttpRequest,
        resp: ProxyHttpResponse,
    ): ProxyHttpResponse? {
        if (resp.statusCode != 200) return null
        val patched = MpayResponsePatchers.patchLoginMethods(
            origBytes = resp.body,
            channelBridgeActive = ctx.qrBridgeArmed,
            enableAppleWebLogin = ctx.mode is ProxyTargetMode.OfficialIos,
        )
        return resp.withBody(patched, JSON_CONTENT_TYPE)
    }

    private fun transformUserResponse(
        ctx: CallContext,
        req: ProxyHttpRequest,
        resp: ProxyHttpResponse,
    ): ProxyHttpResponse? {
        if (!ctx.isIosTarget && ctx.mode !is ProxyTargetMode.OfficialAndroid) return null
        if ((resp.statusCode != 200 && resp.statusCode != 201) || resp.body.isEmpty()) return null
        val isQrExchange = req.path.endsWith("/api/users/login/qrcode/exchange_token")
        val persistAccount = !isQrExchange || ctx.current?.persistQrLogin == true
        val legacyMpay = MpayResponsePatchers.isLegacyMpayVersion(extractRequestCv(req))
        val current = ctx.current
        val patched = MpayResponsePatchers.patchUserResponseIfPresent(
            origBytes = resp.body,
            path = req.path,
            srcClientType = if (ctx.isIosTarget) 2 else 1,
            tag = if (ctx.isIosTarget) "iOS" else "安卓",
            persistAccount = persistAccount,
            skipOfficialPcExtInfo = legacyMpay,
            onThirdPartyQrExchange = if (current != null && isQrExchange && current.persistQrLogin) {
                { userObj ->
                    val saved = ChannelStore.saveScannedQrAccount(appContext, current.gameKey, userObj)
                    if (saved != null) {
                        ProxyLog.add("<< [扫码记住] 已缓存第三方扫码账号: ch=${saved.loginChannel}")
                        MpayProxyService.notifyAccountStoreChanged(appContext)
                        SavedQrRenewal.bootstrapRefreshTokenAsync(
                            context = appContext,
                            packageName = current.packageName,
                            gameKey = current.gameKey,
                            recordId = saved.id,
                        )
                    }
                }
            } else {
                null
            },
        )
        return resp.withBody(patched)
    }

    private fun buildQrErrorHint(path: String, response: ProxyHttpResponse): String {
        if (response.statusCode < 400 || response.body.isEmpty() || !path.contains("/qrcode/")) {
            return ""
        }
        return runCatching {
            val obj = JSONObject(String(response.body, StandardCharsets.UTF_8))
            val c = obj.opt("code")?.toString().orEmpty()
            val r = obj.optString("reason").ifBlank { obj.optString("msg") }
            if (c.isNotBlank() || r.isNotBlank()) " [code=$c $r]" else ""
        }.getOrDefault("")
    }

    companion object {
        private const val UPSTREAM_ORIGIN = "https://service.mkey.163.com"
        private const val MPAY_QR_CV = "c3.15.0"
        private const val IOS_APP_CHANNEL = "app_store"
        private const val JSON_CONTENT_TYPE = "application/json; charset=utf-8"
        private val CONFIG_PATH_REGEX = Regex("^/mpay/games/[^/]+/config$")
        private val LOGIN_METHODS_PATH_REGEX = Regex("^/mpay/games/([^/]+)/login_methods$")
        private val IOS_AUTH_BRIDGE_PATH_REGEX =
            Regex("^/mpay/api/users/login/(mobile/(verify_sms|verify_one_click|finish)|apple/auth)$")
    }
}
