package me.naptila.neteaseios.channel

import android.content.Context
import me.naptila.neteaseios.channel.net.ChannelHttp
import me.naptila.neteaseios.channel.provider.AppleChannelProvider
import me.naptila.neteaseios.channel.provider.BaiduChannelProvider
import me.naptila.neteaseios.channel.provider.BilibiliChannelProvider
import me.naptila.neteaseios.channel.provider.EwanChannelProvider
import me.naptila.neteaseios.channel.provider.GuopanChannelProvider
import me.naptila.neteaseios.channel.provider.HonorChannelProvider
import me.naptila.neteaseios.channel.provider.HuaweiChannelProvider
import me.naptila.neteaseios.channel.provider.QQChannelProvider
import me.naptila.neteaseios.channel.provider.KuaishouChannelProvider
import me.naptila.neteaseios.channel.provider.M233ChannelProvider
import me.naptila.neteaseios.channel.provider.M4399ChannelProvider
import me.naptila.neteaseios.channel.provider.MyAppQqChannelProvider
import me.naptila.neteaseios.channel.provider.MyAppWeChatChannelProvider
import me.naptila.neteaseios.channel.provider.OppoChannelProvider
import me.naptila.neteaseios.channel.provider.UcChannelProvider
import me.naptila.neteaseios.channel.provider.VivoChannelProvider

internal object ChannelSessionManager {
    fun prepareSession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
    ): ChannelSession? = when (config.channel) {
        ChannelType.M4399 -> M4399ChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.BILIBILI -> BilibiliChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.HUAWEI -> HuaweiChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.HONOR -> HonorChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.VIVO -> VivoChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.OPPO -> OppoChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.MYAPP -> MyAppWeChatChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.MYAPP_QQ -> MyAppQqChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.UC -> UcChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.BAIDU -> BaiduChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.EWAN -> EwanChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.M233 -> M233ChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.GUOPAN -> GuopanChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.KUAISHOU -> KuaishouChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.APPLE -> AppleChannelProvider.prepareSession(context, gameKey, config)
        ChannelType.IOS_QQ -> QQChannelProvider.prepareSession(context, gameKey, config)
    }

    fun sendSms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
        countryCode: String = "86",
        verificationToken: String? = null,
    ): SmsSendResult = when (config.channel) {
        ChannelType.UC -> UcChannelProvider.sendSms(context, gameKey, config, mobile, countryCode, authCode = verificationToken)
        ChannelType.EWAN -> EwanChannelProvider.sendSms(context, gameKey, config, mobile).toSmsSendResult()
        ChannelType.GUOPAN -> GuopanChannelProvider.sendSms(context, gameKey, config, mobile).toSmsSendResult()
        ChannelType.M233 -> M233ChannelProvider.sendSms(context, gameKey, mobile, verificationToken)
        else -> SmsSendResult.Error("渠道 ${config.channel.displayName} 不支持短信登录")
    }

    fun createSmsCaptcha(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
    ): Result<SmsCaptchaChallenge> = when (config.channel) {
        ChannelType.M233 -> M233ChannelProvider.createCaptcha(context, gameKey)
        else -> Result.failure(IllegalStateException("渠道 ${config.channel.displayName} 不支持滑块验证"))
    }

    fun verifySmsCaptcha(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        token: String,
        x: Double,
    ): Result<String> = when (config.channel) {
        ChannelType.M233 -> M233ChannelProvider.verifyCaptcha(context, gameKey, token, x)
        else -> Result.failure(IllegalStateException("渠道 ${config.channel.displayName} 不支持滑块验证"))
    }

    private fun Result<Unit>.toSmsSendResult(): SmsSendResult = fold(
        onSuccess = { SmsSendResult.Sent() },
        onFailure = { SmsSendResult.Error(it.message ?: "发送失败") },
    )

    fun loginBySms(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        mobile: String,
        smsCode: String,
        countryCode: String = "86",
        sessionToken: String? = null,
        accountId: String? = null,
        authCode: String? = null,
    ): SmsLoginResult = when (config.channel) {
        ChannelType.UC -> UcChannelProvider.loginBySms(
            context = context,
            gameKey = gameKey,
            config = config,
            mobile = mobile,
            smsCode = smsCode,
            countryCode = countryCode,
            serviceTicket = sessionToken,
            accountId = accountId,
            authCode = authCode,
        )
        ChannelType.EWAN -> EwanChannelProvider.loginBySms(
            context = context,
            gameKey = gameKey,
            config = config,
            mobile = mobile,
            smsCode = smsCode,
            multiAccountToken = accountId,
        )
        ChannelType.GUOPAN -> GuopanChannelProvider.loginBySms(
            context = context,
            gameKey = gameKey,
            config = config,
            mobile = mobile,
            smsCode = smsCode,
        )
        ChannelType.M233 -> M233ChannelProvider.loginBySms(
            context = context,
            gameKey = gameKey,
            config = config,
            mobile = mobile,
            smsCode = smsCode,
        )
        else -> SmsLoginResult.Error("渠道 ${config.channel.displayName} 不支持短信登录")
    }

    fun startQr(context: Context, gameKey: String, config: ChannelConfig): QrStartResult = when (config.channel) {
        ChannelType.IOS_QQ -> QQChannelProvider.startQr(gameKey, config)
        ChannelType.BILIBILI -> BilibiliChannelProvider.startQr(gameKey, config)
        ChannelType.HUAWEI -> HuaweiChannelProvider.startQr(context, gameKey)
        ChannelType.HONOR -> HonorChannelProvider.startQr(context, gameKey)
        ChannelType.VIVO -> VivoChannelProvider.startQr(gameKey, config)
        ChannelType.OPPO -> OppoChannelProvider.startQr(context, gameKey, config)
        ChannelType.MYAPP -> MyAppWeChatChannelProvider.startQr(gameKey, config)
        ChannelType.MYAPP_QQ -> MyAppQqChannelProvider.startQr(gameKey, config)
        else -> error("渠道 ${config.channel.displayName} 不支持二维码登录")
    }

    fun pollQr(context: Context, gameKey: String, config: ChannelConfig): QrPollResult = when (config.channel) {
        ChannelType.IOS_QQ -> QQChannelProvider.pollQr(context, gameKey, config)
        ChannelType.BILIBILI -> BilibiliChannelProvider.pollQr(context, gameKey, config)
        ChannelType.HUAWEI -> HuaweiChannelProvider.pollQr(context, gameKey)
        ChannelType.HONOR -> HonorChannelProvider.pollQr(context, gameKey, config)
        ChannelType.VIVO -> VivoChannelProvider.pollQr(context, gameKey, config)
        ChannelType.OPPO -> OppoChannelProvider.pollQr(context, gameKey, config)
        ChannelType.MYAPP -> MyAppWeChatChannelProvider.pollQr(context, gameKey, config)
        ChannelType.MYAPP_QQ -> MyAppQqChannelProvider.pollQr(context, gameKey, config)
        else -> QrPollResult.Error("渠道 ${config.channel.displayName} 不支持二维码轮询")
    }

    fun submitOppoQrStep(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
        captchaCode: String = "",
        verifyTicket: String = "",
        verifyProcessToken: String = "",
    ): QrPollResult = OppoChannelProvider.pollQr(
        context = context,
        gameKey = gameKey,
        config = config,
        captchaCode = captchaCode,
        verifyTicket = verifyTicket,
        verifyProcessToken = verifyProcessToken,
    )

    fun confirmQrGrant(context: Context, gameKey: String, config: ChannelConfig): QrPollResult = when (config.channel) {
        ChannelType.HONOR -> HonorChannelProvider.confirmGrant(context, gameKey, config)
        else -> QrPollResult.Error("渠道 ${config.channel.displayName} 不支持二次授权确认")
    }

    fun cancelQr(gameKey: String, channel: ChannelType) {
        when (channel) {
            ChannelType.IOS_QQ -> QQChannelProvider.cancelQr(gameKey)
            ChannelType.BILIBILI -> BilibiliChannelProvider.cancelQr(gameKey)
            ChannelType.HUAWEI -> HuaweiChannelProvider.cancelQr(gameKey)
            ChannelType.HONOR -> HonorChannelProvider.cancelQr(gameKey)
            ChannelType.VIVO -> VivoChannelProvider.cancelQr(gameKey)
            ChannelType.OPPO -> OppoChannelProvider.cancelQr(gameKey)
            ChannelType.MYAPP -> MyAppWeChatChannelProvider.cancelQr(gameKey)
            ChannelType.MYAPP_QQ -> MyAppQqChannelProvider.cancelQr(gameKey)
            else -> Unit
        }
    }

    fun verifySession(
        context: Context,
        gameKey: String,
        config: ChannelConfig,
    ): ChannelVerifyResult {
        if (config.channel == ChannelType.MYAPP_QQ) {
            return MyAppQqChannelProvider.verifySession(context, gameKey, config)
        }
        return ChannelHttp.withIoRecorder { io ->
            val session = runCatching {
                when (config.channel) {
                    ChannelType.UC -> UcChannelProvider.prepareSession(context, gameKey, config, forceRefresh = true)
                    ChannelType.MYAPP -> MyAppWeChatChannelProvider.prepareSession(context, gameKey, config, forceRefresh = true)
                    ChannelType.VIVO -> VivoChannelProvider.prepareSession(context, gameKey, config, forceRefresh = true)
                    ChannelType.HUAWEI -> HuaweiChannelProvider.prepareSession(context, gameKey, config, forceRefresh = true)
                    else -> prepareSession(context, gameKey, config)
                }
            }.getOrNull()

            val liveVerified = session != null && isLiveRefreshDiag(config.channel, session.diag)
            when {
                liveVerified -> ChannelVerifyResult.Valid(session.nick)
                io.httpResponses == 0 && io.ioErrors > 0 ->
                    ChannelVerifyResult.NetworkError("网络连接异常，请检查网络后重试")
                else ->
                    ChannelVerifyResult.Expired("凭证已过期或失效，请重新登录")
            }
        }
    }

    private fun isLiveRefreshDiag(channel: ChannelType, diag: String): Boolean {
        if (channel == ChannelType.OPPO) return true
        return diag.isNotBlank() && diag != "cached" && !diag.endsWith("_cached")
    }
}
