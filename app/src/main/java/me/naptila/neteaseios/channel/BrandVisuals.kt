package me.naptila.neteaseios.channel

import androidx.annotation.DrawableRes
import me.naptila.neteaseios.R
import me.naptila.neteaseios.proxy.ProxyTargetMode

internal data class BrandVisual(
    @param:DrawableRes val drawableRes: Int,
    val fullColorBitmap: Boolean,
    val accentLightArgb: Int,
    val accentDarkArgb: Int,
    val iconPaddingDp: Int = 7,
) {
    fun accentArgb(dark: Boolean): Int = if (dark) accentDarkArgb else accentLightArgb

    val overlayTintArgb: Int?
        get() = if (fullColorBitmap) null else accentDarkArgb
}

internal object BrandVisuals {
    val OFFICIAL_ANDROID = BrandVisual(
        drawableRes = R.drawable.ic_brand_android,
        fullColorBitmap = false,
        accentLightArgb = 0xFF16A34A.toInt(),
        accentDarkArgb = 0xFF4ADE80.toInt(),
    )

    val OFFICIAL_IOS = BrandVisual(
        drawableRes = R.drawable.ic_brand_apple,
        fullColorBitmap = false,
        accentLightArgb = 0xFF1E293B.toInt(),
        accentDarkArgb = 0xFFFFFFFF.toInt(),
    )

    fun forChannel(channel: ChannelType): BrandVisual = when (channel) {
        ChannelType.M4399 -> BrandVisual(R.drawable.ic_brand_4399, true, 0xFF16A34A.toInt(), 0xFF4ADE80.toInt(), 0)
        ChannelType.BILIBILI -> BrandVisual(R.drawable.ic_brand_bilibili, false, 0xFFFB7299.toInt(), 0xFFFF85AD.toInt(), 7)
        ChannelType.HUAWEI -> BrandVisual(R.drawable.ic_brand_huawei, false, 0xFFCF0A2C.toInt(), 0xFFF87171.toInt(), 7)
        ChannelType.HONOR -> BrandVisual(R.drawable.ic_brand_honor, false, 0xFF2563EB.toInt(), 0xFF60A5FA.toInt(), 4)
        ChannelType.VIVO -> BrandVisual(R.drawable.ic_brand_vivo, false, 0xFF415FFF.toInt(), 0xFF818CF8.toInt(), 4)
        ChannelType.OPPO -> BrandVisual(R.drawable.ic_brand_oppo, false, 0xFF059669.toInt(), 0xFF34D399.toInt(), 4)
        ChannelType.MYAPP -> BrandVisual(R.drawable.ic_brand_wechat, false, 0xFF07C160.toInt(), 0xFF4ADE80.toInt(), 7)
        ChannelType.MYAPP_QQ -> BrandVisual(R.drawable.ic_brand_qq, false, 0xFF0EA5E9.toInt(), 0xFF38BDF8.toInt(), 7)
        ChannelType.UC -> BrandVisual(R.drawable.ic_brand_uc, true, 0xFFEA580C.toInt(), 0xFFFB923C.toInt(), 0)
        ChannelType.BAIDU -> BrandVisual(R.drawable.ic_brand_baidu, false, 0xFF2932E1.toInt(), 0xFF60A5FA.toInt(), 6)
        ChannelType.EWAN -> BrandVisual(R.drawable.ic_brand_ewan, true, 0xFFCA8A04.toInt(), 0xFFFACC15.toInt(), 0)
        ChannelType.M233 -> BrandVisual(R.drawable.ic_brand_233, true, 0xFFFF6600.toInt(), 0xFFFB923C.toInt(), 0)
        ChannelType.GUOPAN -> BrandVisual(R.drawable.ic_brand_guopan, true, 0xFF00B894.toInt(), 0xFF34D399.toInt(), 0)
        ChannelType.KUAISHOU -> BrandVisual(R.drawable.ic_brand_kuaishou, false, 0xFFFF4906.toInt(), 0xFFFF6B35.toInt(), 7)
        ChannelType.APPLE -> OFFICIAL_IOS
        ChannelType.IOS_QQ -> BrandVisual(R.drawable.ic_brand_qq, false, 0xFF0EA5E9.toInt(), 0xFF38BDF8.toInt(), 7)
    }

    fun forMode(mode: ProxyTargetMode): BrandVisual = when (mode) {
        ProxyTargetMode.OfficialAndroid -> OFFICIAL_ANDROID
        ProxyTargetMode.OfficialIos -> OFFICIAL_IOS
        is ProxyTargetMode.Channel -> forChannel(mode.channelType)
        is ProxyTargetMode.SavedQr ->
            ChannelType.entries.firstOrNull { it.loginChannel == mode.loginChannel && !it.isOfficialIosChannel }
                ?.let(::forChannel)
                ?: OFFICIAL_ANDROID
    }
}
