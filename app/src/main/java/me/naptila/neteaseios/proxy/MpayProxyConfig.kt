package me.naptila.neteaseios.proxy

import me.naptila.neteaseios.channel.ChannelType

internal object ProxyDebugFlags {
    /** Flip to true in source code to enable manual channel config, deeplink override, and live proxy logs. */
    const val ENABLE_DEBUG_SETTINGS: Boolean = false
}

internal sealed interface ProxyTargetMode {
    val id: String
    val displayName: String

    data object OfficialIos : ProxyTargetMode {
        override val id: String = "ios"
        override val displayName: String = "iOS 官服"
    }

    data object OfficialAndroid : ProxyTargetMode {
        override val id: String = "official"
        override val displayName: String = "安卓官服"
    }

    data class Channel(val channelType: ChannelType) : ProxyTargetMode {
        override val id: String = channelType.id
        override val displayName: String = channelType.displayName
    }

    companion object {
        fun fromId(id: String?): ProxyTargetMode = when (id) {
            null, "", OfficialAndroid.id -> OfficialAndroid
            OfficialIos.id -> OfficialIos
            else -> ChannelType.fromId(id)?.let { Channel(it) } ?: OfficialAndroid
        }
    }
}

internal data class ActiveProxyTarget(
    val packageName: String,
    val gameKey: String,
    val detectedGameId: String?,
    val mode: ProxyTargetMode,
    val persistQrLogin: Boolean = false,
)

internal data class ProxyRuntimeState(
    val running: Boolean = false,
    val port: Int = -1,
    val target: ActiveProxyTarget? = null,
    val accountRevision: Long = 0L,
)
