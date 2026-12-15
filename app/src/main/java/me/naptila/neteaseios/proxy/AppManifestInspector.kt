package me.naptila.neteaseios.proxy

import android.content.Context
import android.content.res.XmlResourceParser
import me.naptila.neteaseios.channel.GameChannelCatalog
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

internal data class GameProxyInspection(
    val packageName: String,
    val detectedGameId: String? = null,
    val deepLinkActivityName: String? = null,
    val detectedDeepLinkUris: List<String> = emptyList(),
    val usesCleartextTraffic: Boolean? = null,
) {
    val primaryDeepLinkUri: String?
        get() = detectedDeepLinkUris.firstOrNull()

    val hasUniDeepLink: Boolean
        get() = !deepLinkActivityName.isNullOrBlank()
}

internal object AppManifestInspector {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val DEFAULT_DEEPLINK_CLASS = "com.netease.ntunisdk.base.deeplink.UniDeepLinkActivity"

    fun inspect(context: Context, packageName: String): GameProxyInspection {
        val pkgCtx = runCatching {
            context.applicationContext.createPackageContext(packageName, 0)
        }.getOrNull() ?: return GameProxyInspection(packageName = packageName)

        val (deepLinkActivity, deepLinkUris, cleartext) = parseManifest(pkgCtx, packageName)
        val detectedGameId = detectGameIdFromAssets(pkgCtx)

        return GameProxyInspection(
            packageName = packageName,
            detectedGameId = detectedGameId,
            deepLinkActivityName = deepLinkActivity,
            detectedDeepLinkUris = deepLinkUris,
            usesCleartextTraffic = cleartext,
        )
    }

    private fun parseManifest(pkgCtx: Context, packageName: String): Triple<String?, List<String>, Boolean?> {
        var foundActivity: String? = null
        var cleartext: Boolean? = null
        val uris = LinkedHashSet<String>()

        runCatching {
            val parser = pkgCtx.assets.openXmlResourceParser("AndroidManifest.xml")
            parser.use { xml ->
                var inTargetActivity = false
                var inIntentFilter = false
                val schemes = LinkedHashSet<String>()
                val hosts = LinkedHashSet<String>()
                val paths = LinkedHashSet<String>()

                fun flushFilter() {
                    if (schemes.isEmpty()) return
                    for (scheme in schemes) {
                        if (hosts.isEmpty()) {
                            uris.add("$scheme://game.mobile")
                        } else {
                            for (host in hosts) {
                                if (paths.isEmpty()) {
                                    uris.add("$scheme://$host")
                                } else {
                                    for (path in paths) {
                                        val normPath = if (path.startsWith("/")) path else "/$path"
                                        uris.add("$scheme://$host$normPath")
                                    }
                                }
                            }
                        }
                    }
                    schemes.clear()
                    hosts.clear()
                    paths.clear()
                }

                var event = xml.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            when (xml.name) {
                                "application" -> {
                                    val v = xml.getAttributeValue(ANDROID_NS, "usesCleartextTraffic")
                                    if (v != null) {
                                        cleartext = v.equals("true", ignoreCase = true) || v == "1"
                                    }
                                }
                                "activity", "activity-alias" -> {
                                    val rawName = xml.getAttributeValue(ANDROID_NS, "name").orEmpty()
                                    val resolved = resolveClassName(packageName, rawName)
                                    val targetAttr = xml.getAttributeValue(ANDROID_NS, "targetActivity").orEmpty()
                                    val resolvedTarget = resolveClassName(packageName, targetAttr)
                                    val isUniDeepLink = resolved == DEFAULT_DEEPLINK_CLASS ||
                                        resolved.endsWith(".UniDeepLinkActivity") ||
                                        resolvedTarget == DEFAULT_DEEPLINK_CLASS ||
                                        resolvedTarget.endsWith(".UniDeepLinkActivity")
                                    if (isUniDeepLink) {
                                        inTargetActivity = true
                                        if (foundActivity == null) {
                                            foundActivity = resolved
                                        }
                                    }
                                }
                                "intent-filter" -> {
                                    if (inTargetActivity) {
                                        inIntentFilter = true
                                        schemes.clear()
                                        hosts.clear()
                                        paths.clear()
                                    }
                                }
                                "data" -> {
                                    if (inTargetActivity && inIntentFilter) {
                                        readAttr(xml, "scheme")?.takeIf { it.isNotBlank() }?.let { schemes.add(it) }
                                        readAttr(xml, "host")?.takeIf { it.isNotBlank() }?.let { hosts.add(it) }
                                        val p = readAttr(xml, "path")
                                            ?: readAttr(xml, "pathPrefix")
                                            ?: readAttr(xml, "pathPattern")
                                        p?.takeIf { it.isNotBlank() }?.let { paths.add(it.replace(".*", "")) }
                                    }
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            when (xml.name) {
                                "intent-filter" -> {
                                    if (inTargetActivity && inIntentFilter) {
                                        flushFilter()
                                        inIntentFilter = false
                                    }
                                }
                                "activity", "activity-alias" -> {
                                    inTargetActivity = false
                                    inIntentFilter = false
                                }
                            }
                        }
                    }
                    event = xml.next()
                }
            }
        }

        // Prefer ntes:// URIs first, then others
        val ordered = uris.sortedWith(
            compareByDescending<String> { it.startsWith("ntes://") }
                .thenByDescending { !it.startsWith("http://") && !it.startsWith("https://") }
                .thenBy { it.length },
        )
        return Triple(foundActivity, ordered, cleartext)
    }

    private fun readAttr(xml: XmlResourceParser, name: String): String? {
        return xml.getAttributeValue(ANDROID_NS, name)
            ?: (0 until xml.attributeCount)
                .firstOrNull { xml.getAttributeName(it) == name }
                ?.let { xml.getAttributeValue(it) }
    }

    private fun resolveClassName(packageName: String, raw: String): String {
        if (raw.isBlank()) return ""
        return when {
            raw.startsWith(".") -> "$packageName$raw"
            !raw.contains(".") -> "$packageName.$raw"
            else -> raw
        }
    }

    private fun detectGameIdFromAssets(pkgCtx: Context): String? {
        val candidates = listOf("ntunisdk_common_data", "netease_data", "ntunisdk_data")
        for (assetName in candidates) {
            val content = runCatching {
                pkgCtx.assets.open(assetName).bufferedReader().use { it.readText() }
            }.getOrNull() ?: continue
            val extracted = extractGameId(content)
            if (!extracted.isNullOrBlank()) {
                return GameChannelCatalog.normalizeShortGameId(extracted)
            }
        }
        return null
    }

    private fun extractGameId(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            runCatching {
                val obj = JSONObject(trimmed)
                val id = obj.optString("JF_GAMEID")
                    .ifBlank { obj.optString("JF_OPEN_LOG_GAMEID") }
                    .ifBlank { obj.optString("GAME_ID") }
                if (id.isNotBlank()) return id
            }
        }
        val regex = Regex("""(?:JF_GAMEID|JF_OPEN_LOG_GAMEID|GAME_ID)\s*[:=]\s*["']?([a-zA-Z0-9_-]+)["']?""")
        return regex.find(trimmed)?.groupValues?.getOrNull(1)
    }
}
