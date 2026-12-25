package me.naptila.neteaseios.proxy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelSessionManager
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.GameChannelCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

internal class MpayProxyServer(context: Context) {
    private val appContext = context.applicationContext
    private val qrPlaceholderPng: ByteArray = buildPlaceholderPng()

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

                val requestLine = readLine(input) ?: return
                if (requestLine.isEmpty()) return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeJson(out, 400, """{"error":"bad_request"}""")
                    return
                }
                val method = parts[0].uppercase(Locale.US)
                var target = parts[1]
                if (target.startsWith("http://") || target.startsWith("https://")) {
                    val u = URL(target)
                    target = u.path + if (u.query != null) "?${u.query}" else ""
                }

                val headers = LinkedHashMap<String, String>()
                var contentLength = 0
                var chunked = false
                var headerCount = 0
                while (headerCount < 128) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    headerCount++
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val k = line.substring(0, colon).trim()
                        val v = line.substring(colon + 1).trim()
                        headers[k] = v
                        if (k.equals("content-length", ignoreCase = true)) {
                            contentLength = v.toIntOrNull()?.coerceAtMost(MAX_REQ_BODY_BYTES) ?: 0
                        } else if (k.equals("transfer-encoding", ignoreCase = true) &&
                            v.lowercase(Locale.US).contains("chunked")
                        ) {
                            chunked = true
                        }
                    }
                }

                val reqBody = when {
                    chunked -> readChunked(input)
                    contentLength > 0 -> readExact(input, contentLength)
                    else -> ByteArray(0)
                }

                val qIdx = target.indexOf('?')
                val path = if (qIdx >= 0) target.substring(0, qIdx) else target
                val query = if (qIdx >= 0) target.substring(qIdx + 1) else ""

                dispatch(method, target, path, query, headers, reqBody, out)
            } catch (e: Exception) {
                ProxyLog.add("请求处理异常: ${e.message}")
            }
        }
    }

    private fun dispatch(
        method: String,
        target: String,
        path: String,
        query: String,
        headers: Map<String, String>,
        reqBody: ByteArray,
        out: OutputStream,
    ) {
        if (path == "/health") {
            val modeId = activeTarget?.mode?.id ?: "idle"
            writeJson(out, 200, """{"ok":true,"port":$port,"mode":"$modeId"}""")
            return
        }

        val current = activeTarget
        val mode = current?.mode ?: ProxyTargetMode.OfficialAndroid

        val channelMode = mode as? ProxyTargetMode.Channel
        val channel = channelMode?.channelType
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

        // ── Armed 3rd-party channel: QR auto-login bridge ───────────────
        if (channelArmed) {
            val armedChannel = checkNotNull(channel)
            val armedCurrent = checkNotNull(current)
            val armedConfig = checkNotNull(config)
            if (path.endsWith("/api/qrcode/create_login")) {
                val uuid = "bridge_${armedChannel.id}_${UUID.randomUUID().toString().replace("-", "").take(14)}"
                val resp = JSONObject().apply {
                    put("uuid", uuid)
                    put("qrcode_icon_url", "")
                    put("query_interval", 1)
                    put("scanner_guide_text", "正在自动注入 ${armedChannel.displayName}，无需扫码...")
                }
                ProxyLog.add("<< 拦截 create_login (${armedChannel.shortName} 自动秒登)")
                writeJson(out, 200, resp.toString())
                return
            }

            if (path.endsWith("/api/qrcode/image")) {
                ProxyLog.add("<< 拦截 qrcode/image (占位图)")
                writeResponse(out, 200, "image/png", qrPlaceholderPng)
                return
            }

            if (path.endsWith("/api/qrcode/query")) {
                val uuid = getQueryParam(query, "uuid").orEmpty().ifBlank { "bridge_${armedChannel.id}" }
                val qrcode = JSONObject().apply {
                    put("status", 2)
                    put("uuid", uuid)
                    put("valid", 1)
                }
                val effectiveLoginChannel = armedConfig.effectiveLoginChannel()
                val srcClientType = if (armedChannel == ChannelType.APPLE) 2 else 1
                val loginInfo = JSONObject().apply {
                    put("login_channel", effectiveLoginChannel)
                    put("src_client_type", srcClientType)
                    put("code", "bridge_${effectiveLoginChannel}_$uuid")
                }
                val resp = JSONObject().apply {
                    put("qrcode", qrcode)
                    put("login_info", loginInfo)
                }
                ProxyLog.add("<< 拦截 qrcode/query -> status=2 ($effectiveLoginChannel, src=$srcClientType)")
                writeJson(out, 200, resp.toString())
                return
            }

            if (path.endsWith("/api/users/login/qrcode/exchange_token")) {
                ProxyLog.add(">> 拦截 exchange_token，刷新 ${armedChannel.shortName} 会话...")
                val session = runCatching {
                    ChannelSessionManager.prepareSession(appContext, armedCurrent.gameKey, armedConfig)
                }.getOrElse { err ->
                    ProxyLog.add("!! ${armedChannel.shortName} 刷新会话异常: ${err.message}")
                    null
                }
                if (session == null) {
                    ProxyLog.add("!! ${armedChannel.shortName} 会话已失效，请回本工具重新登录该渠道")
                    writeJson(out, 500, """{"code":1001,"reason":"channel_session_expired"}""")
                    return
                }
                val userJson = if (armedChannel == ChannelType.APPLE) {
                    buildAppleExchangeUserJson(session, persistAccount = armedCurrent.persistQrLogin)
                } else {
                    buildChannelExchangeUserJson(session)
                }
                ProxyLog.add("<< 注入${armedChannel.shortName}凭据成功: ch=${session.loginChannel} (${session.diag})")
                writeJson(out, 200, userJson)
                return
            }
        }

        // ── Forward to real service.mkey.163.com ────────────────────────
        var forwardTarget = target
        var forwardBody = reqBody
        var rewriteNote = ""
        if (path.endsWith("/api/qrcode/create_login")) {
            val isFormPost = method.equals("POST", ignoreCase = true) &&
                reqBody.isNotEmpty() &&
                findHeader(headers, "content-type").orEmpty()
                    .contains("application/x-www-form-urlencoded", ignoreCase = true)
            val rawBodyStr = if (isFormPost) String(reqBody, StandardCharsets.UTF_8) else ""
            val reqGameId = current?.detectedGameId?.takeIf { it.isNotBlank() }
                ?: getQueryParam(query, "game_id")
                ?: getQueryParam(rawBodyStr, "game_id")
            val customParams = GameChannelCatalog.resolveQrCreateParams(
                context = appContext,
                packageName = current?.packageName.orEmpty(),
                detectedGameId = reqGameId,
            )
            val paramsToApply = customParams.ifEmpty { mapOf("cv" to MPAY_QR_CV) }
            if (isFormPost) {
                var bodyStr = rawBodyStr
                for ((k, v) in paramsToApply) {
                    bodyStr = replaceFormParam(bodyStr, k, v)
                }
                forwardBody = bodyStr.toByteArray(StandardCharsets.UTF_8)
            }
            if (!isFormPost || query.isNotEmpty()) {
                for ((k, v) in paramsToApply) {
                    forwardTarget = replaceQueryParam(forwardTarget, k, v)
                }
            }
            rewriteNote = " [${paramsToApply.entries.joinToString(", ") { "${it.key}=${it.value}" }}]"
        } else if (mode is ProxyTargetMode.OfficialIos && IOS_AUTH_BRIDGE_PATH_REGEX.matches(path)) {
            val isFormPost = method.equals("POST", ignoreCase = true) &&
                reqBody.isNotEmpty() &&
                findHeader(headers, "content-type").orEmpty()
                    .contains("application/x-www-form-urlencoded", ignoreCase = true)
            val rawBodyStr = if (isFormPost) String(reqBody, StandardCharsets.UTF_8) else ""
            val origCv = getQueryParam(rawBodyStr, "cv") ?: getQueryParam(query, "cv")
            val iosCv = toIosClientVersion(origCv)
            if (isFormPost) {
                var bodyStr = replaceFormParam(rawBodyStr, "cv", iosCv)
                bodyStr = replaceFormParam(bodyStr, "app_channel", IOS_APP_CHANNEL)
                forwardBody = bodyStr.toByteArray(StandardCharsets.UTF_8)
            }
            if (!isFormPost || getQueryParam(query, "cv") != null) {
                forwardTarget = replaceQueryParam(forwardTarget, "cv", iosCv)
            }
            if (!isFormPost || getQueryParam(query, "app_channel") != null) {
                forwardTarget = replaceQueryParam(forwardTarget, "app_channel", IOS_APP_CHANNEL)
            }
            rewriteNote = " [iOS登录: cv=$iosCv, app_channel=$IOS_APP_CHANNEL]"
        }
        val t0 = System.currentTimeMillis()
        val modeTag = mode.displayName
        ProxyLog.add(">> [$modeTag] $method $path$rewriteNote")
        val up = forwardToUpstream(method, forwardTarget, headers, forwardBody)
        val dt = System.currentTimeMillis() - t0
        val errHint = if (up.statusCode >= 400 && up.body.isNotEmpty() && path.contains("/qrcode/")) {
            runCatching {
                val obj = JSONObject(String(up.body, StandardCharsets.UTF_8))
                val c = obj.opt("code")?.toString().orEmpty()
                val r = obj.optString("reason").ifBlank { obj.optString("msg") }
                if (c.isNotBlank() || r.isNotBlank()) " [code=$c $r]" else ""
            }.getOrDefault("")
        } else {
            ""
        }
        ProxyLog.add("[$modeTag] $method $path$rewriteNote -> HTTP ${up.statusCode} (${up.body.size}B, ${dt}ms)$errHint")

        // Permanent QR code login entry in ALL modes (matches netease-android behavior)
        val isIosTarget = mode is ProxyTargetMode.OfficialIos || channel == ChannelType.APPLE
        if (up.statusCode == 200 && CONFIG_PATH_REGEX.matches(path)) {
            val configCv = getQueryParam(query, "cv")
                ?: extractCvFromUserAgent(findHeader(headers, "user-agent"))
            val patched = patchConfig(
                origBytes = up.body,
                legacyMuMuIosFallback = isIosTarget && isLegacyMpayVersion(configCv),
            )
            writeResponse(out, up.statusCode, "application/json; charset=utf-8", patched)
            return
        }

        if (up.statusCode == 200 && LOGIN_METHODS_PATH_REGEX.matches(path)) {
            val patched = patchLoginMethods(
                origBytes = up.body,
                channelBridgeActive = channelArmed,
                enableAppleWebLogin = mode is ProxyTargetMode.OfficialIos,
            )
            writeResponse(out, up.statusCode, "application/json; charset=utf-8", patched)
            return
        }

        // Official iOS / Android platform rewrite (allows same-account live switching without deleting account)
        if ((isIosTarget || mode is ProxyTargetMode.OfficialAndroid) &&
            (up.statusCode == 200 || up.statusCode == 201) &&
            up.body.isNotEmpty()
        ) {
            val isQrExchange = path.endsWith("/api/users/login/qrcode/exchange_token")
            val persistAccount = !isQrExchange || current?.persistQrLogin == true
            val targetClientType = if (isIosTarget) 2 else 1
            val tag = if (isIosTarget) "iOS" else "安卓"
            val maybePatched = patchOfficialPlatformIfPresent(
                origBytes = up.body,
                path = path,
                srcClientType = targetClientType,
                tag = tag,
                persistAccount = persistAccount,
            )
            writeResponse(out, up.statusCode, sanitizeContentType(up.contentType), maybePatched, up.location)
            return
        }

        writeResponse(out, up.statusCode, sanitizeContentType(up.contentType), up.body, up.location)
    }

    private fun patchOfficialPlatformIfPresent(
        origBytes: ByteArray,
        path: String,
        srcClientType: Int,
        tag: String,
        persistAccount: Boolean,
    ): ByteArray = runCatching {
        val text = String(origBytes, StandardCharsets.UTF_8).trim()
        if (!text.startsWith("{")) {
            return origBytes
        }
        val root = JSONObject(text)
        val user = root.optJSONObject("user")
        if (user == null) {
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                val keys = root.keys().asSequence().toList().joinToString(",")
                ProxyLog.add("[DBG] $path 无 user 对象 (keys=[$keys])")
            }
            return origBytes
        }
        val hasId = user.optString("id").isNotBlank()
        val loginCh = user.optString("login_channel")
        val loginType = user.optInt("login_type", -1)
        val existingPcExt = user.optJSONObject("pc_ext_info")
        val existingPcExtSummary = if (existingPcExt != null) {
            "src=${existingPcExt.opt("src_client_type")},rem=${existingPcExt.opt("is_remember")},tkt=${existingPcExt.opt("is_from_ticket_login")},keys=[${existingPcExt.keys().asSequence().joinToString(",")}]"
        } else {
            "null"
        }
        // Note: GET /mpay/games/.../devices/.../users/<uid> omits user.id in the JSON body
        // because the uid is already in the URL path, while still carrying login_channel / login_type.
        if (!hasId && loginCh.isBlank() && loginType < 0) {
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                ProxyLog.add("[DBG] $path 跳过: 非登录 user 对象 (pc_ext=$existingPcExtSummary)")
            }
            return origBytes
        }
        // Only rewrite official NetEase logins; do not corrupt a real 3rd-party channel QR scan
        if (loginCh.isNotBlank() && loginCh != "netease" && loginCh != "external_netease") {
            if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
                ProxyLog.add("[DBG] $path 跳过: 非官服 login_channel=$loginCh (type=$loginType, pc_ext=$existingPcExtSummary)")
            }
            return origBytes
        }
        val pcExt = existingPcExt ?: JSONObject().also {
            user.put("pc_ext_info", it)
        }
        pcExt.put("src_client_type", srcClientType)
        if (persistAccount) {
            pcExt.put("is_from_ticket_login", true)
        } else {
            pcExt.remove("is_from_ticket_login")
        }
        pcExt.put("is_remember", false)
        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
            val userKeys = user.keys().asSequence().toList().joinToString(",")
            ProxyLog.add("[DBG] $path 注入前: ch=$loginCh, type=$loginType, pc_ext=$existingPcExtSummary, userKeys=[$userKeys]")
        }
        val persistTag = if (persistAccount) "留号" else "不留号"
        ProxyLog.add("<< [$tag] 已注入 $path -> src_client_type=$srcClientType ($persistTag)")
        root.toString().toByteArray(StandardCharsets.UTF_8)
    }.getOrElse { err ->
        if (ProxyDebugFlags.ENABLE_DEBUG_SETTINGS) {
            ProxyLog.add("[DBG] $path 解析异常: ${err.message}")
        }
        origBytes
    }

    private fun buildAppleExchangeUserJson(session: ChannelSession, persistAccount: Boolean): String {
        val pcExt = JSONObject().apply {
            put("src_client_type", 2)
            put("is_remember", false)
            if (persistAccount) {
                put("is_from_ticket_login", true)
            }
        }
        val user = JSONObject().apply {
            put("id", session.uid)
            put("token", session.session)
            put("login_channel", "netease")
            put("login_type", 22)
            put("client_username", session.nick)
            put("display_username", session.nick)
            put("nickname", session.nick)
            put("need_mask", false)
            put("realname_status", session.extraSauth["realname_status"]?.toIntOrNull() ?: 1)
            put("realname_verify_status", session.extraSauth["realname_verify_status"]?.toIntOrNull() ?: 2)
            put("need_aas", false)
            put("mobile_bind_status", session.extraSauth["mobile_bind_status"]?.toIntOrNull() ?: 0)
            put("related_login_status", session.extraSauth["related_login_status"]?.toIntOrNull() ?: 0)
            put("force_realname", 0)
            put("pc_ext_info", pcExt)
        }
        return JSONObject().put("user", user).toString()
    }

    private fun buildChannelExchangeUserJson(session: ChannelSession): String {
        val extraSauth = JSONObject()
        for ((k, v) in session.extraSauth) {
            extraSauth.put(k, v)
        }
        val extraSauthB64 = Base64.encodeToString(
            extraSauth.toString().toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP,
        )
        val extraUnisdkData = JSONObject().apply {
            put("SAUTH_JSON", extraSauthB64)
        }

        val pcExt = JSONObject().apply {
            put("src_client_type", 1)
            put("src_app_channel", session.appChannel)
            put("src_pay_channel", session.appChannel)
            put("src_sdk_version", session.sdkVersion)
            put("src_udid", session.udid)
            put("src_device_id", session.udid)
            put("extra_unisdk_data", extraUnisdkData.toString())
        }

        val tokenB64 = Base64.encodeToString(
            session.session.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP,
        )

        val user = JSONObject().apply {
            put("id", session.uid)
            put("token", tokenB64)
            put("login_channel", session.loginChannel)
            put("login_type", 17)
            put("client_username", session.nick)
            put("display_username", session.nick)
            put("nickname", session.nick)
            put("need_mask", false)
            put("realname_status", 2)
            put("realname_verify_status", 2)
            put("need_aas", false)
            put("mobile_bind_status", 0)
            put("force_realname", 0)
            put("pc_ext_info", pcExt)
        }
        return JSONObject().put("user", user).toString()
    }

    private fun patchConfig(
        origBytes: ByteArray,
        legacyMuMuIosFallback: Boolean,
    ): ByteArray = runCatching {
        val root = JSONObject(String(origBytes, StandardCharsets.UTF_8))
        val cfg = root.optJSONObject("game")?.optJSONObject("config")
        if (cfg != null) {
            cfg.put("expire_time", 0)
            cfg.put("qrcode_login_allow_third_party_channel", true)
            val modules = cfg.optJSONObject("modules") ?: JSONObject().also { cfg.put("modules", it) }
            fun patchQrObj(qr: JSONObject) {
                qr.put("enabled", true)
                qr.put("allow_mobile", 1)
                qr.put("allow_third_party_channel", true)
                qr.put("allow_scan_mobile_qrcode", true)
                qr.put("only_allow_ios_scan", false)
                if (!qr.has("reason")) {
                    qr.put("reason", "")
                }
            }
            val flatQr = modules.optJSONObject("login.qrcode")
            val nestedQr = modules.optJSONObject("login")?.optJSONObject("qrcode")
            if (flatQr != null) patchQrObj(flatQr)
            if (nestedQr != null) patchQrObj(nestedQr)
            if (flatQr == null && nestedQr == null) {
                val created = JSONObject()
                patchQrObj(created)
                modules.put("login.qrcode", created)
            }
            // Legacy MPay (< 5.10, e.g. 5.6.0 in yysbwp) discards pc_ext_info.src_client_type when
            // login_channel == "netease" and needs MuMu force_use_platform via ad_platform_list.
            // Do NOT inject ad_platform_list on modern MPay (>= 5.10), otherwise MPay treats the phone
            // as an emulator (K.a() == true) and disables carrier one-click login (QuickLogin).
            if (legacyMuMuIosFallback) {
                val adPlatformList = cfg.optJSONObject("ad_platform_list")
                    ?: JSONObject().also { cfg.put("ad_platform_list", it) }
                val buildId = Build.ID.orEmpty().trim()
                if (buildId.isNotEmpty()) {
                    adPlatformList.put(buildId, "MuMu")
                }
                val propBuildId = readSystemProperty("ro.build.id")
                if (propBuildId.isNotEmpty()) {
                    adPlatformList.put(propBuildId, "MuMu")
                }
                adPlatformList.put("unknown", "MuMu")

                val loginModule = modules.optJSONObject("login")
                    ?: JSONObject().also { modules.put("login", it) }
                loginModule.put("force_use_platform", 2)
            }
        }
        ProxyLog.add(
            if (legacyMuMuIosFallback) "<< 常驻扫码已启用 (/config, 含旧版 iOS 平台兼容)"
            else "<< 常驻扫码已启用 (/config)",
        )
        root.toString().toByteArray(StandardCharsets.UTF_8)
    }.getOrElse { err ->
        ProxyLog.add("patchConfig 失败，原样透传: ${err.message}")
        origBytes
    }

    private fun readSystemProperty(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val get = cls.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")

    private fun patchLoginMethods(
        origBytes: ByteArray,
        channelBridgeActive: Boolean,
        enableAppleWebLogin: Boolean,
    ): ByteArray = runCatching {
        val root = JSONObject(String(origBytes, StandardCharsets.UTF_8))
        root.put("expire_time", 0)

        val entrance = root.optJSONArray("entrance") ?: JSONArray().also { root.put("entrance", it) }
        var hasAppleMethod = false
        for (g in 0 until entrance.length()) {
            val grp = entrance.optJSONArray(g) ?: continue
            for (i in 0 until grp.length()) {
                if (grp.optJSONObject(i)?.optInt("type", -1) == 22) {
                    hasAppleMethod = true
                    break
                }
            }
            if (hasAppleMethod) break
        }

        val firstGroup = if (entrance.length() > 0) entrance.optJSONArray(0) else null
        var existingQr: JSONObject? = null
        val others = ArrayList<Any>()
        if (firstGroup != null) {
            for (i in 0 until firstGroup.length()) {
                val item = firstGroup.optJSONObject(i)
                if (item != null && item.optInt("type", -1) == 17) {
                    existingQr = item
                } else {
                    others.add(firstGroup.get(i))
                }
            }
        }

        val qrMethod = (existingQr ?: JSONObject()).apply {
            if (!has("login_url")) put("login_url", "")
            put("name", if (channelBridgeActive) "渠道服秒登(扫码)" else "扫码登录")
            if (!has("icon_url")) put("icon_url", "")
            if (!has("text_color")) put("text_color", "")
            put("hot", channelBridgeActive)
            put("type", 17)
            if (!has("icon_url_large")) put("icon_url_large", "")
        }

        val rebuilt = JSONArray()
        if (channelBridgeActive) {
            rebuilt.put(qrMethod)
        }
        for (o in others) {
            rebuilt.put(o)
        }
        if (!channelBridgeActive) {
            rebuilt.put(qrMethod)
        }
        if (enableAppleWebLogin && !hasAppleMethod) {
            rebuilt.put(
                JSONObject().apply {
                    put("login_url", "")
                    put("name", "通过Apple登录")
                    put("icon_url", "")
                    put("text_color", "")
                    put("hot", false)
                    put("type", 22)
                    put("icon_url_large", "")
                },
            )
        }
        entrance.put(0, rebuilt)

        val config = root.optJSONObject("config") ?: JSONObject().also { root.put("config", it) }
        if (!config.has("17")) {
            config.put(
                "17",
                JSONObject().apply {
                    put("persistent", false)
                    put("permission_confirm", false)
                    put("binding", false)
                },
            )
        }
        if (enableAppleWebLogin && !config.has("22")) {
            config.put(
                "22",
                JSONObject().apply {
                    put("bind_guest", false)
                    put("binding", false)
                    put("select_platforms", JSONArray())
                    put("user_icon_url", "")
                    put("mobile_related_login", false)
                    put("welcome_icon_url", "")
                },
            )
        }
        ProxyLog.add(
            when {
                channelBridgeActive -> "<< 常驻扫码已置顶 (/login_methods: 渠道服秒登)"
                enableAppleWebLogin -> "<< 常驻扫码+Apple登录已注入 (/login_methods)"
                else -> "<< 常驻扫码已注入 (/login_methods: 扫码登录)"
            },
        )
        root.toString().toByteArray(StandardCharsets.UTF_8)
    }.getOrElse { err ->
        ProxyLog.add("patchLoginMethods 失败，原样透传: ${err.message}")
        origBytes
    }

    private data class UpstreamResult(
        val statusCode: Int,
        val contentType: String?,
        val location: String?,
        val body: ByteArray,
    )

    private fun forwardToUpstream(
        method: String,
        target: String,
        headers: Map<String, String>,
        reqBody: ByteArray,
    ): UpstreamResult {
        val conn = URL(UPSTREAM_ORIGIN + target).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = false
            conn.requestMethod = method
            for ((k, v) in headers) {
                if (k.equals("host", ignoreCase = true) ||
                    k.equals("connection", ignoreCase = true) ||
                    k.equals("content-length", ignoreCase = true) ||
                    k.equals("accept-encoding", ignoreCase = true) ||
                    k.equals("transfer-encoding", ignoreCase = true)
                ) {
                    continue
                }
                conn.setRequestProperty(k, v)
            }
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (method == "POST" || method == "PUT") {
                conn.doOutput = true
                conn.outputStream.use { os -> os.write(reqBody) }
            }
            val code = conn.responseCode
            val raw = if (code >= 400) conn.errorStream else conn.inputStream
            val body = if (raw != null) {
                val enc = conn.contentEncoding.orEmpty().lowercase(Locale.US)
                val stream = if (enc.contains("gzip")) GZIPInputStream(raw) else raw
                stream.use { input ->
                    val bos = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        bos.write(buf, 0, n)
                    }
                    bos.toByteArray()
                }
            } else {
                ByteArray(0)
            }
            UpstreamResult(code, conn.contentType, conn.getHeaderField("Location"), body)
        } finally {
            conn.disconnect()
        }
    }

    private fun sanitizeContentType(ct: String?): String {
        val clean = ct?.replace("\r", "")?.replace("\n", "")?.trim().orEmpty()
        return clean.ifEmpty { "application/json; charset=utf-8" }
    }

    private fun writeJson(out: OutputStream, code: Int, json: String) {
        writeResponse(out, code, "application/json; charset=utf-8", json.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeResponse(
        out: OutputStream,
        code: Int,
        contentType: String,
        body: ByteArray,
        location: String? = null,
    ) {
        val reason = when (code) {
            200 -> "OK"
            201 -> "Created"
            301 -> "Moved Permanently"
            302 -> "Found"
            400 -> "Bad Request"
            else -> "Error"
        }
        val cleanLocation = location?.replace("\r", "")?.replace("\n", "")?.trim().orEmpty()
        val locationHeader = if (cleanLocation.isNotEmpty()) "Location: $cleanLocation\r\n" else ""
        val header = "HTTP/1.1 $code $reason\r\n" +
            locationHeader +
            "Content-Type: ${sanitizeContentType(contentType)}\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val headerBytes = header.toByteArray(StandardCharsets.US_ASCII)
        val packet = ByteArray(headerBytes.size + body.size)
        System.arraycopy(headerBytes, 0, packet, 0, headerBytes.size)
        System.arraycopy(body, 0, packet, headerBytes.size, body.size)
        out.write(packet)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val bos = ByteArrayOutputStream()
        var b: Int
        var count = 0
        while (true) {
            b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) {
                bos.write(b)
                if (++count > MAX_HEADER_LINE_BYTES) break
            }
        }
        if (b == -1 && bos.size() == 0) return null
        return String(bos.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun readExact(input: InputStream, len: Int): ByteArray {
        val out = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(out, off, len - off)
            if (n == -1) break
            off += n
        }
        return if (off == len) out else out.copyOf(off)
    }

    private fun readChunked(input: InputStream): ByteArray {
        val bos = ByteArrayOutputStream()
        while (bos.size() < MAX_REQ_BODY_BYTES) {
            val sizeLine = readLine(input) ?: break
            val sizeHex = sizeLine.substringBefore(';').trim()
            val size = sizeHex.toIntOrNull(16) ?: break
            if (size <= 0) {
                readLine(input)
                break
            }
            val safeSize = size.coerceAtMost(MAX_REQ_BODY_BYTES - bos.size())
            bos.write(readExact(input, safeSize))
            readLine(input)
        }
        return bos.toByteArray()
    }

    private fun findHeader(headers: Map<String, String>, name: String): String? {
        for ((k, v) in headers) {
            if (k.equals(name, ignoreCase = true)) {
                return v
            }
        }
        return null
    }

    private fun extractCvFromUserAgent(userAgent: String?): String? {
        if (userAgent.isNullOrBlank()) return null
        return UA_CV_REGEX.find(userAgent)?.groupValues?.getOrNull(1)
    }

    private fun isLegacyMpayVersion(rawCv: String?): Boolean {
        val clean = rawCv?.trim().orEmpty().dropWhile { !it.isDigit() }
        if (clean.isEmpty()) return false
        val parts = clean.split('.')
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return false
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return major < 5 || (major == 5 && minor < 10)
    }

    private fun toIosClientVersion(rawCv: String?): String {
        val trimmed = rawCv?.trim().orEmpty()
        return when {
            trimmed.isEmpty() -> DEFAULT_IOS_MPAY_CV
            trimmed.startsWith("i", ignoreCase = true) -> "i" + trimmed.substring(1)
            trimmed.startsWith("a", ignoreCase = true) -> "i" + trimmed.substring(1)
            else -> DEFAULT_IOS_MPAY_CV
        }
    }

    private fun replaceFormParam(rawParams: String, key: String, value: String): String {
        val encodedValue = Uri.encode(value)
        val parts = if (rawParams.isEmpty()) mutableListOf() else rawParams.split('&').toMutableList()
        var replaced = false
        for (i in parts.indices) {
            val eq = parts[i].indexOf('=')
            val k = if (eq >= 0) parts[i].substring(0, eq) else parts[i]
            if (k == key) {
                parts[i] = "$key=$encodedValue"
                replaced = true
            }
        }
        if (!replaced) {
            parts.add("$key=$encodedValue")
        }
        return parts.joinToString("&")
    }

    private fun replaceQueryParam(target: String, key: String, value: String): String {
        val qIdx = target.indexOf('?')
        if (qIdx < 0) return "$target?$key=${Uri.encode(value)}"
        val base = target.substring(0, qIdx)
        val rawQuery = target.substring(qIdx + 1)
        return "$base?${replaceFormParam(rawQuery, key, value)}"
    }

    private fun getQueryParam(query: String, key: String): String? {
        if (query.isBlank()) return null
        return Uri.parse("http://localhost/?$query").getQueryParameter(key)
    }

    private fun buildPlaceholderPng(): ByteArray {
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.parseColor("#1D4ED8") }
        canvas.drawRect(16f, 16f, 112f, 112f, paint)
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
        bmp.recycle()
        return bos.toByteArray()
    }

    companion object {
        private const val UPSTREAM_ORIGIN = "https://service.mkey.163.com"
        private const val MPAY_QR_CV = "c3.15.0"
        private const val DEFAULT_IOS_MPAY_CV = "i5.19.2"
        private const val IOS_APP_CHANNEL = "app_store"
        private const val MAX_HEADER_LINE_BYTES = 8 * 1024
        private const val MAX_REQ_BODY_BYTES = 512 * 1024
        private val CONFIG_PATH_REGEX = Regex("^/mpay/games/[^/]+/config$")
        private val LOGIN_METHODS_PATH_REGEX = Regex("^/mpay/games/([^/]+)/login_methods$")
        private val IOS_AUTH_BRIDGE_PATH_REGEX =
            Regex("^/mpay/api/users/login/(mobile/(verify_sms|verify_one_click|finish)|apple/auth)$")
        private val UA_CV_REGEX = Regex("NeteaseMobileGame/([aAiIcC]?\\d+(?:\\.\\d+)*)")
    }
}
