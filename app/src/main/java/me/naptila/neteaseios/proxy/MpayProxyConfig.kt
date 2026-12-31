package me.naptila.neteaseios.proxy

import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.SavedQrChannelAccount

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

    data class SavedQr(
        val recordId: String,
        val loginChannel: String,
        val label: String,
    ) : ProxyTargetMode {
        override val id: String = "$SAVED_QR_PREFIX$recordId"
        override val displayName: String = label
    }

    companion object {
        const val SAVED_QR_PREFIX = "qr:"

        fun fromId(
            id: String?,
            savedQrAccounts: List<SavedQrChannelAccount> = emptyList(),
        ): ProxyTargetMode = when {
            id.isNullOrBlank() || id == OfficialAndroid.id -> OfficialAndroid
            id == OfficialIos.id -> OfficialIos
            id.startsWith(SAVED_QR_PREFIX) -> {
                val recId = id.removePrefix(SAVED_QR_PREFIX)
                savedQrAccounts.firstOrNull { it.id == recId }?.let {
                    SavedQr(recordId = it.id, loginChannel = it.loginChannel, label = it.displayLabel)
                } ?: OfficialAndroid
            }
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
