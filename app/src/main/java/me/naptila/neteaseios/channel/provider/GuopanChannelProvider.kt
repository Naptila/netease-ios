package me.naptila.neteaseios.channel.provider

import android.content.Context
import android.util.Base64
import me.naptila.neteaseios.channel.ChannelConfig
import me.naptila.neteaseios.channel.ChannelSession
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.SmsLoginResult
import me.naptila.neteaseios.channel.net.ChannelCrypto
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.proxy.ProxyLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

internal object GuopanChannelProvider {
    private const val API_BASE = "https://userapi.guopan.cn/gamesdk/"
    private const val PLUGIN_VERSION = "sdk_5.5.4.4"
    private const val PRODUCT_ID = 104
    private const val CHANNEL_ID = 100
    private const val PLATFORM_ANDROID = 102
    private const val SUB_PLATFORM_ANDROID_GENERAL = 1004
    private const val CONNECT_WIFI = 2
    private const val REQ_TYPE_USER = 1
    private const val CMD_USER_CENTER = 1205

    private const val SUB_CMD_SEND_SMS = 3
    private const val SUB_CMD_GET_USER_INFO = 13
    private const val SUB_CMD_LOGIN = 15
    private const val SUB_CMD_LIST_SMALL_ACCOUNTS = 37

    private const val SMS_REQ_TYPE_LOGIN = 108
    private const val LOGIN_TYPE_TOKEN = 104
    private const val LOGIN_TYPE_SMS = 105

    private data class RpcResponse(
        val outerErrCode: Int,
        val outerErrMsg: String,
        val resultCode: Int,
        val errMsg: String,
        val t0Fields: Map<Int, List<ProtoField>>,
    )

    private data class ProtoField(
        val wireType: Int,
        val varint: Long = 0L,
        val bytes: ByteArray = ByteArray(0),
    )

    private fun ensureDevice(context: Context, gameKey: String): JSONObject {
        val prev = ChannelStore.loadDeviceJson(context, gameKey, "guopan")
        if (prev.optString("udid").isNotBlank() && prev.optString("imei").isNotBlank()) {
            return prev
        }
        val dev = JSONObject().apply {
            put("udid", UUID.randomUUID().toString())
            put("imei", "86${ChannelCrypto.randomDigits(13)}")
            put("randomId", ChannelCrypto.randomHex(32))
            put("androidId", ChannelCrypto.randomHex(16))
            put("model", "ALN-AL00")
            put("brand", "huawei")
            put("osVersion", "12")
        }
        ChannelStore.saveDeviceJson(context, gameKey, "guopan", dev)
        return dev
    }

    fun sendSms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
    ): Result<Unit> = runCatching {
        val phone = mobile.trim()
        require(phone.length >= 6 && phone.all { it.isDigit() }) { "请输入正确的手机号" }
        val appId = config.get("app_id").trim()
        val appKey = config.get("app_key").trim()
        require(appId.isNotBlank() && appKey.length == 16) { "缺少果盘 App ID 或 16 位 App Key" }

        val dev = ensureDevice(context, gameKey)
        val devBytes = encodeDeviceInfo(dev, appId.toIntOrNull() ?: 0, config.get("package_name"), "")
        val q2 = ProtoWriter().apply {
            writeBytes(1, devBytes)
            writeString(2, phone)
            writeVarint(3, SMS_REQ_TYPE_LOGIN.toLong())
        }.toByteArray()
        val t0 = ProtoWriter().apply {
            writeVarint(1, 1L)
            writeVarint(2, SUB_CMD_SEND_SMS.toLong())
            writeBytes(5, q2)
        }.toByteArray()

        val resp = rpc(appId, appKey, 0L, "", devBytes, t0)
        if (resp.outerErrCode != 0) {
            error(resp.outerErrMsg.ifBlank { "发送验证码失败 (${resp.outerErrCode})" })
        }
        if (resp.resultCode != 0) {
            error(resp.errMsg.ifBlank { "发送验证码失败 (${resp.resultCode})" })
        }
    }

    fun loginBySms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
        smsCode: String,
    ): SmsLoginResult = runCatching {
        val phone = mobile.trim()
        val code = smsCode.trim()
        if (phone.length < 6 || !phone.all { it.isDigit() }) {
            return SmsLoginResult.Error("请输入正确的手机号")
        }
        if (code.isBlank()) {
            return SmsLoginResult.Error("请输入短信验证码")
        }
        val appId = config.get("app_id").trim()
        val appKey = config.get("app_key").trim()
        if (appId.isBlank() || appKey.length != 16) {
            return SmsLoginResult.Error("缺少果盘 App ID 或 16 位 App Key")
        }

        val dev = ensureDevice(context, gameKey)
        val appIdInt = appId.toIntOrNull() ?: 0
        val devBytes = encodeDeviceInfo(dev, appIdInt, config.get("package_name"), "")
        val a3 = ProtoWriter().apply {
            writeVarint(1, LOGIN_TYPE_SMS.toLong())
            writeBytes(2, devBytes)
            writeString(3, phone)
            writeString(5, code)
        }.toByteArray()
        val t0 = ProtoWriter().apply {
            writeVarint(1, 1L)
            writeVarint(2, SUB_CMD_LOGIN.toLong())
            writeBytes(17, a3)
        }.toByteArray()

        val resp = rpc(appId, appKey, 0L, "", devBytes, t0)
        if (resp.outerErrCode != 0) {
            return SmsLoginResult.Error(resp.outerErrMsg.ifBlank { "果盘登录失败 (${resp.outerErrCode})" })
        }
        if (resp.resultCode != 0) {
            return SmsLoginResult.Error(resp.errMsg.ifBlank { "果盘登录失败 (${resp.resultCode})" })
        }

        val c3Bytes = resp.t0Fields[18]?.lastOrNull()?.bytes
            ?: return SmsLoginResult.Error("果盘未返回登录凭据")
        val c3 = parseProto(c3Bytes)
        val token = c3[2]?.lastOrNull()?.bytes?.toString(StandardCharsets.UTF_8).orEmpty()
        val uin = c3[3]?.lastOrNull()?.varint ?: 0L
        if (token.isBlank() || uin <= 0L) {
            return SmsLoginResult.Error("果盘返回凭据无效")
        }

        val uinStr = uin.toString()
        val prev = ChannelStore.loadCredJsonForAccount(context, gameKey, ChannelType.GUOPAN, uinStr)

        val fetchedNick = runCatching {
            fetchUserNick(appId, appKey, uin, token, devBytes)
        }.getOrDefault("")
        val subAccounts = runCatching {
            fetchSmallAccounts(appId, appKey, uin, token, devBytes)
        }.getOrDefault(emptyList())

        val prevSubUid = prev?.optString("gameUid").orEmpty()
        val selectedSubUid = when {
            subAccounts.isNotEmpty() && subAccounts.any { it.first == prevSubUid } -> prevSubUid
            subAccounts.isNotEmpty() -> subAccounts.first().first
            else -> uinStr
        }

        val maskedPhone = if (phone.length >= 7) {
            "${phone.take(3)}****${phone.takeLast(4)}"
        } else {
            phone
        }
        val nick = fetchedNick.ifBlank { maskedPhone }
        val subArr = JSONArray()
        for ((subUid, subName) in subAccounts) {
            subArr.put(
                JSONObject().apply {
                    put("gameUid", subUid)
                    put("name", subName)
                },
            )
        }

        val cred = JSONObject().apply {
            put("uin", uinStr)
            put("token", token)
            put("nick", nick)
            put("gameUid", selectedSubUid)
            put("subAccounts", subArr)
            put("updatedAt", System.currentTimeMillis())
        }
        ChannelStore.saveCredJson(context, gameKey, ChannelType.GUOPAN, cred)
        SmsLoginResult.Success(nick)
    }.getOrElse { err -> SmsLoginResult.Error(err.message ?: "果盘登录异常") }

    fun selectSubAccount(context: Context, gameKey: String, subGameUid: String): Boolean {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.GUOPAN) ?: return false
        val subs = cred.optJSONArray("subAccounts") ?: return false
        var matched = false
        for (i in 0 until subs.length()) {
            val item = subs.optJSONObject(i) ?: continue
            if (item.optString("gameUid") == subGameUid) {
                matched = true
                break
            }
        }
        if (!matched) return false
        cred.put("gameUid", subGameUid)
        cred.put("updatedAt", System.currentTimeMillis())
        ChannelStore.saveCredJson(context, gameKey, ChannelType.GUOPAN, cred)
        return true
    }

    fun prepareSession(context: Context, gameKey: String, config: ChannelConfig): ChannelSession? {
        val cred = ChannelStore.loadCredJson(context, gameKey, ChannelType.GUOPAN) ?: return null
        val uinStr = cred.optString("uin")
        val uin = uinStr.toLongOrNull() ?: 0L
        var token = cred.optString("token")
        if (uin <= 0L || token.isBlank()) return null

        val appId = config.get("app_id").trim()
        val appKey = config.get("app_key").trim()
        if (appId.isBlank() || appKey.length != 16) return null

        val dev = ensureDevice(context, gameKey)
        val devBytes = encodeDeviceInfo(dev, appId.toIntOrNull() ?: 0, config.get("package_name"), "")
        var diag = "gp_cached"

        // Match official SDK m19280 (e.m22552): cold-start token login sends y0.uin = 0L with y0.token = token.
        val refreshOutcome = runCatching {
            val a3 = ProtoWriter().apply {
                writeVarint(1, LOGIN_TYPE_TOKEN.toLong())
                writeBytes(2, devBytes)
                writeString(3, "")
            }.toByteArray()
            val t0 = ProtoWriter().apply {
                writeVarint(1, 1L)
                writeVarint(2, SUB_CMD_LOGIN.toLong())
                writeBytes(17, a3)
            }.toByteArray()
            val first = rpc(appId, appKey, 0L, token, devBytes, t0)
            if (first.outerErrCode == 0 && first.resultCode == 0) {
                first
            } else {
                rpc(appId, appKey, uin, token, devBytes, t0)
            }
        }.getOrNull()

        if (refreshOutcome != null) {
            if (refreshOutcome.outerErrCode == 0 && refreshOutcome.resultCode == 0) {
                val c3Bytes = refreshOutcome.t0Fields[18]?.lastOrNull()?.bytes
                if (c3Bytes != null) {
                    val c3 = parseProto(c3Bytes)
                    val newToken = c3[2]?.lastOrNull()?.bytes?.toString(StandardCharsets.UTF_8).orEmpty()
                    if (newToken.isNotBlank()) {
                        token = newToken
                        cred.put("token", token)
                        cred.put("updatedAt", System.currentTimeMillis())
                        diag = "gp_refresh_ok"
                    }
                }
                if (cred.optJSONArray("subAccounts")?.length() == 0 || cred.optString("gameUid").isBlank()) {
                    val subs = runCatching { fetchSmallAccounts(appId, appKey, uin, token, devBytes) }.getOrNull()
                    if (!subs.isNullOrEmpty()) {
                        val subArr = JSONArray()
                        for ((subUid, subName) in subs) {
                            subArr.put(JSONObject().put("gameUid", subUid).put("name", subName))
                        }
                        cred.put("subAccounts", subArr)
                        if (cred.optString("gameUid").isBlank() || subs.none { it.first == cred.optString("gameUid") }) {
                            cred.put("gameUid", subs.first().first)
                        }
                    }
                }
                ChannelStore.saveCredJson(context, gameKey, ChannelType.GUOPAN, cred)
            } else {
                // Verify whether the current token is still valid via GET_USER_INFO before declaring expiry.
                val verifyOutcome = runCatching {
                    val l2 = ProtoWriter().apply {
                        writeBytes(1, devBytes)
                    }.toByteArray()
                    val t0 = ProtoWriter().apply {
                        writeVarint(1, 1L)
                        writeVarint(2, SUB_CMD_GET_USER_INFO.toLong())
                        writeBytes(15, l2)
                    }.toByteArray()
                    rpc(appId, appKey, uin, token, devBytes, t0)
                }.getOrNull()

                if (verifyOutcome != null && verifyOutcome.outerErrCode == 0 && verifyOutcome.resultCode == 0) {
                    diag = "gp_token_ok"
                } else {
                    val isRefreshExpired = refreshOutcome.outerErrCode in setOf(1001, 1002) ||
                        refreshOutcome.resultCode in setOf(1001, 1002, 1004, 1032)
                    val isVerifyExpired = verifyOutcome != null && (
                        verifyOutcome.outerErrCode in setOf(1001, 1002) ||
                            verifyOutcome.resultCode in setOf(1001, 1002, 1004, 1032)
                        )
                    if (isRefreshExpired || isVerifyExpired) {
                        ProxyLog.add(
                            "果盘会话校验失效: refresh=(${refreshOutcome.outerErrCode}/${refreshOutcome.resultCode}) " +
                                "verify=(${verifyOutcome?.outerErrCode}/${verifyOutcome?.resultCode})",
                        )
                        return null
                    }
                }
            }
        }

        val activeUid = cred.optString("gameUid").ifBlank { uinStr }
        val nick = cred.optString("nick").ifBlank { activeUid }
        return ChannelSession(
            channel = ChannelType.GUOPAN,
            loginChannel = ChannelType.GUOPAN.loginChannel,
            appChannel = ChannelType.GUOPAN.loginChannel,
            sdkVersion = config.sdkVersion,
            uid = activeUid,
            session = token,
            udid = dev.optString("udid"),
            nick = nick,
            extraSauth = mapOf(
                "realname" to ChannelSession.REALNAME_ADULT_JSON,
            ),
            diag = diag,
        )
    }

    private fun fetchUserNick(
        appId: String,
        appKey: String,
        uin: Long,
        token: String,
        devBytes: ByteArray,
    ): String {
        val l2 = ProtoWriter().apply {
            writeBytes(1, devBytes)
        }.toByteArray()
        val t0 = ProtoWriter().apply {
            writeVarint(1, 1L)
            writeVarint(2, SUB_CMD_GET_USER_INFO.toLong())
            writeBytes(15, l2)
        }.toByteArray()
        val resp = rpc(appId, appKey, uin, token, devBytes, t0)
        if (resp.outerErrCode != 0 || resp.resultCode != 0) return ""
        val n2Bytes = resp.t0Fields[16]?.lastOrNull()?.bytes ?: return ""
        val n2 = parseProto(n2Bytes)
        val nickName = n2[2]?.lastOrNull()?.bytes?.toString(StandardCharsets.UTF_8).orEmpty().trim()
        val userName = n2[1]?.lastOrNull()?.bytes?.toString(StandardCharsets.UTF_8).orEmpty().trim()
        return nickName.ifBlank { userName }
    }

    private fun fetchSmallAccounts(
        appId: String,
        appKey: String,
        uin: Long,
        token: String,
        devBytes: ByteArray,
    ): List<Pair<String, String>> {
        val appIdLong = appId.toLongOrNull() ?: return emptyList()
        val u = ProtoWriter().apply {
            writeVarint(1, appIdLong)
            writeVarint(2, uin)
        }.toByteArray()
        val t0 = ProtoWriter().apply {
            writeVarint(1, 1L)
            writeVarint(2, SUB_CMD_LIST_SMALL_ACCOUNTS.toLong())
            writeBytes(40, u)
        }.toByteArray()
        val resp = rpc(appId, appKey, uin, token, devBytes, t0)
        if (resp.outerErrCode != 0 || resp.resultCode != 0) return emptyList()
        val wBytes = resp.t0Fields[41]?.lastOrNull()?.bytes ?: return emptyList()
        val w = parseProto(wBytes)
        val items = w[1] ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        for ((idx, item) in items.withIndex()) {
            val o = parseProto(item.bytes)
            val gameUid = o[3]?.lastOrNull()?.bytes?.toString(StandardCharsets.UTF_8).orEmpty().trim()
            if (gameUid.isBlank() || !seen.add(gameUid)) continue
            val name = o[6]?.lastOrNull()?.bytes?.toString(StandardCharsets.UTF_8).orEmpty().trim()
                .ifBlank { "小号 ${idx + 1}" }
            out.add(gameUid to name)
        }
        return out
    }

    private fun encodeDeviceInfo(
        dev: JSONObject,
        appId: Int,
        packageName: String,
        userName: String,
    ): ByteArray {
        val imei = dev.optString("imei")
        return ProtoWriter().apply {
            writeString(1, imei)
            writeVarint(2, PRODUCT_ID.toLong())
            writeString(3, PLUGIN_VERSION)
            writeVarint(5, CHANNEL_ID.toLong())
            writeVarint(6, PLATFORM_ANDROID.toLong())
            writeVarint(7, SUB_PLATFORM_ANDROID_GENERAL.toLong())
            writeString(8, dev.optString("osVersion", "12"))
            writeString(9, imei)
            writeVarint(12, 0L)
            writeString(13, userName)
            writeVarint(14, 0L)
            writeVarint(15, CONNECT_WIFI.toLong())
            writeString(20, imei)
            writeVarint(21, appId.toLong())
            writeString(22, dev.optString("model", "ALN-AL00"))
            writeVarint(23, 31L)
            writeVarint(26, 0L)
            writeString(28, "")
            writeString(29, dev.optString("randomId"))
            writeString(30, "")
            writeVarint(32, 0L)
            writeString(33, "")
            writeString(34, "")
            writeString(35, dev.optString("androidId"))
            writeString(36, packageName)
            writeString(37, dev.optString("brand", "huawei"))
        }.toByteArray()
    }

    @Throws(IOException::class)
    private fun rpc(
        appId: String,
        appKey: String,
        uin: Long,
        token: String,
        devBytes: ByteArray,
        t0Bytes: ByteArray,
    ): RpcResponse {
        val y0 = ProtoWriter().apply {
            writeVarint(1, CMD_USER_CENTER.toLong())
            writeVarint(2, uin)
            writeString(3, token)
            writeVarint(4, REQ_TYPE_USER.toLong())
            writeBytes(7, devBytes)
        }.toByteArray()
        val x0 = ProtoWriter().apply {
            writeVarint(1, 0L)
            writeBytes(2, y0)
            writeBytes(3, t0Bytes)
        }.toByteArray()

        val keyBytes = appKey.toByteArray(StandardCharsets.UTF_8)
        val encrypted = ChannelCrypto.xxteaEncrypt(x0, keyBytes)
        val payload = Base64.encode(encrypted, Base64.DEFAULT)

        val httpResp = ChannelHttp.requestRaw(
            urlStr = "$API_BASE$appId",
            method = "POST",
            headers = mapOf("Accept-Encoding" to "identity"),
            body = payload,
            connectTimeoutMs = 10_000,
            readTimeoutMs = 15_000,
        )
        if (httpResp.statusCode !in 200..299) {
            throw IOException("果盘接口返回 HTTP ${httpResp.statusCode}")
        }
        val decodedB64 = runCatching { Base64.decode(httpResp.bodyBytes, Base64.DEFAULT) }.getOrNull()
            ?: throw IOException("果盘响应 Base64 解码失败")
        val decrypted = ChannelCrypto.xxteaDecrypt(decodedB64, keyBytes)
            ?: throw IOException("果盘响应解密失败")

        val x0Fields = parseProto(decrypted)
        val outerErrCode = x0Fields[1]?.lastOrNull()?.varint?.toInt() ?: -1
        val outerErrMsg = x0Fields[4]?.lastOrNull()?.bytes?.toString(StandardCharsets.UTF_8).orEmpty()
        if (outerErrCode != 0) {
            return RpcResponse(outerErrCode, outerErrMsg, outerErrCode, outerErrMsg, emptyMap())
        }
        val bodyBytes = x0Fields[3]?.lastOrNull()?.bytes
            ?: throw IOException("果盘响应缺少协议体")
        val t0Fields = parseProto(bodyBytes)
        val resultCode = t0Fields[1]?.lastOrNull()?.varint?.toInt() ?: -1
        val errMsg = t0Fields[29]?.lastOrNull()?.bytes?.toString(StandardCharsets.UTF_8).orEmpty()
        return RpcResponse(0, "", resultCode, errMsg, t0Fields)
    }

    // ── Minimal Protobuf Wire Encoder / Decoder ─────────────────────────────

    private class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarint(fieldNumber: Int, value: Long) {
            writeRawVarint(((fieldNumber shl 3) or 0).toLong())
            writeRawVarint(value)
        }

        fun writeBytes(fieldNumber: Int, data: ByteArray) {
            writeRawVarint(((fieldNumber shl 3) or 2).toLong())
            writeRawVarint(data.size.toLong())
            out.write(data)
        }

        fun writeString(fieldNumber: Int, value: String) {
            writeBytes(fieldNumber, value.toByteArray(StandardCharsets.UTF_8))
        }

        private fun writeRawVarint(raw: Long) {
            var v = raw
            while ((v and -128L) != 0L) {
                out.write(((v.toInt() and 0x7F) or 0x80))
                v = v ushr 7
            }
            out.write(v.toInt() and 0x7F)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun parseProto(data: ByteArray): Map<Int, List<ProtoField>> {
        val fields = LinkedHashMap<Int, MutableList<ProtoField>>()
        var pos = 0
        fun readVarint(): Long {
            var shift = 0
            var result = 0L
            while (pos < data.size && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IOException("Protobuf varint truncated")
        }
        while (pos < data.size) {
            val tag = readVarint().toInt()
            val fieldNumber = tag ushr 3
            val wireType = tag and 7
            if (fieldNumber <= 0) break
            when (wireType) {
                0 -> {
                    val v = readVarint()
                    fields.getOrPut(fieldNumber) { ArrayList() }.add(ProtoField(0, varint = v))
                }
                1 -> {
                    if (pos + 8 > data.size) break
                    pos += 8
                }
                2 -> {
                    val len = readVarint().toInt()
                    if (len < 0 || pos + len > data.size) break
                    val slice = data.copyOfRange(pos, pos + len)
                    pos += len
                    fields.getOrPut(fieldNumber) { ArrayList() }.add(ProtoField(2, bytes = slice))
                }
                5 -> {
                    if (pos + 4 > data.size) break
                    pos += 4
                }
                else -> break
            }
        }
        return fields
    }
}
