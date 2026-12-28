package me.naptila.neteaseios.channel

import android.content.Context
import android.util.Base64
import me.naptila.neteaseios.proxy.ProxyLog
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream

internal enum class CatalogSource {
    BUNDLED,
    CLOUD,
}

internal data class CatalogMeta(
    val version: String,
    val minAppVersion: String = "",
    val configVersion: Int,
    val updatedAt: String,
    val mirrorUrl: String = "",
    val changelog: String,
    val gameCount: Int,
    val source: CatalogSource,
) {
    val displayVersion: String
        get() {
            val trimmed = version.trim()
            return when {
                trimmed.isEmpty() -> "v0"
                trimmed.startsWith("v", ignoreCase = true) -> trimmed
                else -> "v$trimmed"
            }
        }
}

internal sealed interface CatalogSyncResult {
    data class Updated(
        val previousConfigVersion: Int,
        val meta: CatalogMeta,
        val sourceLabel: String,
    ) : CatalogSyncResult

    data class UpToDate(val meta: CatalogMeta) : CatalogSyncResult

    data class Failed(val reason: String) : CatalogSyncResult
}

internal data class AppUpdateOffer(
    val currentVersion: String,
    val latestVersion: String,
    val changelog: String,
    val releaseUrl: String,
    val mirrorUrl: String = "",
    val forceUpdate: Boolean = false,
)

internal object GameChannelCatalog {
    private const val ASSET_FILE_NAME = "channel_catalog.json"
    private const val CLOUD_CACHE_FILE_NAME = "channel_catalog_cloud.json"
    private const val MAX_REMOTE_BYTES = 2 * 1024 * 1024
    private const val DEFAULT_GITHUB_RELEASES_URL = "https://github.com/Naptila/netease-ios/releases/latest"

    private val GITHUB_LATEST_RELEASE_ENDPOINT = RemoteEndpoint(
        label = "GitHub Releases",
        url = "https://api.github.com/repos/Naptila/netease-ios/releases/latest",
        headers = mapOf(
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
        ),
        connectTimeoutMs = 5_000,
        readTimeoutMs = 8_000,
    )

    private data class RemoteEndpoint(
        val label: String,
        val url: String,
        val headers: Map<String, String>,
        val connectTimeoutMs: Int,
        val readTimeoutMs: Int,
    )

    private val REMOTE_ENDPOINTS = listOf(
        RemoteEndpoint(
            label = "GitHub API",
            url = "https://api.github.com/repos/Naptila/netease-ios/contents/app/src/main/assets/channel_catalog.json?ref=main",
            headers = mapOf(
                "Accept" to "application/vnd.github.raw+json",
                "X-GitHub-Api-Version" to "2022-11-28",
            ),
            connectTimeoutMs = 5_000,
            readTimeoutMs = 8_000,
        ),
        RemoteEndpoint(
            label = "GitHub Raw",
            url = "https://raw.githubusercontent.com/Naptila/netease-ios/main/app/src/main/assets/channel_catalog.json",
            headers = mapOf(
                "Accept" to "application/json",
            ),
            connectTimeoutMs = 5_000,
            readTimeoutMs = 8_000,
        ),
        RemoteEndpoint(
            label = "dl.naptila.cc",
            url = "https://dl.naptila.cc/netease-ios/channel_catalog.json",
            headers = mapOf(
                "Accept" to "application/json",
            ),
            connectTimeoutMs = 6_000,
            readTimeoutMs = 10_000,
        ),
    )

    private data class CatalogGameEntry(
        val gameId: String,
        val name: String,
        val packages: Set<String>,
        val channels: Map<String, JSONObject>,
        val qrCreateParams: Map<String, String> = emptyMap(),
    )

    private data class LoadedCatalog(
        val meta: CatalogMeta,
        val games: Map<String, CatalogGameEntry>,
    )

    @Volatile
    private var cachedCatalog: LoadedCatalog? = null

    private fun cloudCacheFile(context: Context): File =
        File(context.applicationContext.filesDir, CLOUD_CACHE_FILE_NAME)

    internal fun formatVersionLabel(version: String): String {
        val trimmed = version.trim()
        return when {
            trimmed.isEmpty() -> "v0"
            trimmed.startsWith("v", ignoreCase = true) -> trimmed
            else -> "v$trimmed"
        }
    }

    private data class ParsedVersion(
        val numbers: List<Int>,
        val suffix: String,
    )

    private fun parseVersion(raw: String): ParsedVersion? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").trim()
        if (cleaned.isEmpty()) return null
        val dashIdx = cleaned.indexOf('-')
        val core = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val suffix = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).trim() else ""
        val parts = core.split('.')
        val numbers = ArrayList<Int>(parts.size)
        for (part in parts) {
            val n = part.trim().toIntOrNull() ?: return null
            if (n < 0) return null
            numbers.add(n)
        }
        if (numbers.isEmpty()) return null
        return ParsedVersion(numbers, suffix)
    }

    internal fun isValidVersion(raw: String): Boolean = parseVersion(raw) != null

    /**
     * Semantic version comparison (e.g. "2.0.1" > "2.0", "2.10" > "2.2", "2.0" > "2.0-beta1").
     */
    internal fun compareVersion(a: String, b: String): Int {
        val pa = parseVersion(a)
        val pb = parseVersion(b)
        if (pa == null && pb == null) return a.compareTo(b)
        if (pa == null) return -1
        if (pb == null) return 1

        val maxLen = maxOf(pa.numbers.size, pb.numbers.size)
        for (i in 0 until maxLen) {
            val na = pa.numbers.getOrElse(i) { 0 }
            val nb = pb.numbers.getOrElse(i) { 0 }
            if (na != nb) return na.compareTo(nb)
        }
        return when {
            pa.suffix.isEmpty() && pb.suffix.isEmpty() -> 0
            pa.suffix.isEmpty() -> 1
            pb.suffix.isEmpty() -> -1
            else -> pa.suffix.compareTo(pb.suffix, ignoreCase = true)
        }
    }

    private fun unwrapIfGitHubContentsEnvelope(rawText: String): String {
        val obj = runCatching { JSONObject(rawText) }.getOrNull() ?: return rawText
        if (obj.has("games")) return rawText
        val encoding = obj.optString("encoding", "")
        val content = obj.optString("content", "")
        if (encoding.equals("base64", ignoreCase = true) && content.isNotBlank()) {
            val decoded = runCatching {
                val cleaned = content.replace("\n", "").replace("\r", "").trim()
                String(Base64.decode(cleaned, Base64.DEFAULT), StandardCharsets.UTF_8)
            }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        return rawText
    }

    private fun parseCatalog(rawJson: String, source: CatalogSource): LoadedCatalog? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val gamesObj = root.optJSONObject("games") ?: return null
        val games = LinkedHashMap<String, CatalogGameEntry>()
        val keys = gamesObj.keys()
        while (keys.hasNext()) {
            val gid = keys.next()
            val gObj = gamesObj.optJSONObject(gid) ?: continue
            val pkgs = LinkedHashSet<String>()
            gObj.optString("package", "").takeIf { it.isNotBlank() }?.let { pkgs.add(it) }
            val pkgArr = gObj.optJSONArray("packages")
            if (pkgArr != null) {
                for (i in 0 until pkgArr.length()) {
                    pkgArr.optString(i).takeIf { it.isNotBlank() }?.let { pkgs.add(it) }
                }
            }
            val chMap = LinkedHashMap<String, JSONObject>()
            val chObj = gObj.optJSONObject("channels")
            if (chObj != null) {
                val ck = chObj.keys()
                while (ck.hasNext()) {
                    val chId = ck.next()
                    chObj.optJSONObject(chId)?.let { cfg ->
                        chMap[chId] = cfg
                        for (pkgKey in listOf("package_name", "packageName", "gamePackage", "bid")) {
                            cfg.optString(pkgKey, "").takeIf { it.isNotBlank() }?.let { pkgs.add(it) }
                        }
                    }
                }
            }
            val qrParams = LinkedHashMap<String, String>()
            val qrObj = gObj.optJSONObject("qr_code_params")
            if (qrObj != null) {
                val qk = qrObj.keys()
                while (qk.hasNext()) {
                    val k = qk.next()
                    val v = qrObj.opt(k)
                    if (k.isNotBlank() && v != null && v != JSONObject.NULL) {
                        qrParams[k] = v.toString()
                    }
                }
            }
            games[gid] = CatalogGameEntry(
                gameId = gid,
                name = gObj.optString("name", ""),
                packages = pkgs,
                channels = chMap,
                qrCreateParams = qrParams,
            )
        }
        if (games.isEmpty()) return null
        val rawVersion = root.opt("version")?.toString()?.trim().orEmpty()
        val version = if (isValidVersion(rawVersion)) rawVersion else ""
        val rawMinAppVersion = root.opt("min_app_version")?.toString()?.trim().orEmpty()
        val minAppVersion = if (isValidVersion(rawMinAppVersion)) rawMinAppVersion else ""
        val configVersion = root.optInt("config_version", 0)
        val mirrorUrl = root.optString("mirror_url", "").trim().takeIf {
            it.startsWith("https://", ignoreCase = true)
        }.orEmpty()
        val meta = CatalogMeta(
            version = version,
            minAppVersion = minAppVersion,
            configVersion = configVersion,
            updatedAt = root.optString("updated_at", ""),
            mirrorUrl = mirrorUrl,
            changelog = root.optString("changelog", ""),
            gameCount = games.size,
            source = source,
        )
        return LoadedCatalog(meta = meta, games = games)
    }

    private fun loadBundled(context: Context): LoadedCatalog {
        val raw = runCatching {
            context.applicationContext.assets.open(ASSET_FILE_NAME).bufferedReader(StandardCharsets.UTF_8).use {
                it.readText()
            }
        }.getOrNull()
        return raw?.let { parseCatalog(it, CatalogSource.BUNDLED) }
            ?: LoadedCatalog(
                meta = CatalogMeta(
                    version = "",
                    configVersion = 0,
                    updatedAt = "",
                    changelog = "",
                    gameCount = 0,
                    source = CatalogSource.BUNDLED,
                ),
                games = emptyMap(),
            )
    }

    private fun loadCachedCloud(context: Context): LoadedCatalog? {
        val file = cloudCacheFile(context)
        if (!file.isFile) return null
        val raw = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return null
        return parseCatalog(raw, CatalogSource.CLOUD)
    }

    private fun loadCatalog(context: Context): LoadedCatalog {
        cachedCatalog?.let { return it }
        synchronized(this) {
            cachedCatalog?.let { return it }
            val bundled = loadBundled(context)
            val cloud = loadCachedCloud(context)
            val chosen = if (
                cloud != null &&
                cloud.meta.configVersion > bundled.meta.configVersion &&
                cloud.meta.configVersion > 0
            ) {
                cloud
            } else {
                bundled
            }
            cachedCatalog = chosen
            return chosen
        }
    }

    fun currentMeta(context: Context): CatalogMeta = loadCatalog(context).meta

    /**
     * Checks remote catalog endpoints (GitHub Contents API -> GitHub Raw -> dl.naptila.cc).
     * When a newer numeric config_version is found, validates and immediately overwrites the local cached copy.
     */
    fun syncFromCloud(context: Context): CatalogSyncResult {
        val appCtx = context.applicationContext
        val appVersion = installedAppVersion(appCtx)
        val current = loadCatalog(appCtx)
        var lastError = "网络不可用"

        for (endpoint in REMOTE_ENDPOINTS) {
            try {
                val raw = unwrapIfGitHubContentsEnvelope(downloadRemoteJson(endpoint, appVersion))
                val parsed = parseCatalog(raw, CatalogSource.CLOUD)
                if (parsed == null || parsed.meta.configVersion <= 0) {
                    lastError = "${endpoint.label} 返回配置格式无效"
                    continue
                }
                if (parsed.meta.configVersion > current.meta.configVersion) {
                    writeCloudCacheAtomically(appCtx, raw)
                    synchronized(this) {
                        cachedCatalog = parsed
                    }
                    ProxyLog.add(
                        "渠道配置已静默更新: cfg v${current.meta.configVersion} -> v${parsed.meta.configVersion} (${endpoint.label}, ${parsed.meta.gameCount} 款)",
                    )
                    return CatalogSyncResult.Updated(
                        previousConfigVersion = current.meta.configVersion,
                        meta = parsed.meta,
                        sourceLabel = endpoint.label,
                    )
                }
                return CatalogSyncResult.UpToDate(
                    if (parsed.meta.configVersion < current.meta.configVersion) current.meta else parsed.meta,
                )
            } catch (e: Exception) {
                lastError = "${endpoint.label}: ${e.message ?: "请求失败"}"
            }
        }
        return CatalogSyncResult.Failed(lastError)
    }

    /**
     * Checks whether a newer app release is available on GitHub (with synced catalog version as fallback).
     * Always reads changelog from channel_catalog.json instead of GitHub Release body.
     */
    fun checkAppUpdate(context: Context, syncedCatalogMeta: CatalogMeta? = null): AppUpdateOffer? {
        val currentAppVersion = installedAppVersion(context)
        if (!isValidVersion(currentAppVersion)) return null

        val meta = syncedCatalogMeta ?: loadCatalog(context.applicationContext).meta
        val hasNewerCatalogVersion =
            isValidVersion(meta.version) && compareVersion(meta.version, currentAppVersion) > 0
        val forceUpdate =
            isValidVersion(meta.minAppVersion) && compareVersion(meta.minAppVersion, currentAppVersion) > 0
        val catalogChangelog = meta.changelog.trim().takeIf {
            hasNewerCatalogVersion || forceUpdate
        }.orEmpty()

        val releaseOffer = runCatching {
            val raw = downloadRemoteJson(GITHUB_LATEST_RELEASE_ENDPOINT, currentAppVersion)
            val root = JSONObject(raw)
            if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
                return@runCatching null
            }
            val tag = root.optString("tag_name", "").trim()
            if (!isValidVersion(tag) || compareVersion(tag, currentAppVersion) <= 0) {
                return@runCatching null
            }
            val htmlUrl = root.optString("html_url", "").trim().takeIf {
                it.startsWith("https://github.com/")
            } ?: DEFAULT_GITHUB_RELEASES_URL
            AppUpdateOffer(
                currentVersion = currentAppVersion,
                latestVersion = tag,
                changelog = catalogChangelog,
                releaseUrl = htmlUrl,
                mirrorUrl = meta.mirrorUrl,
                forceUpdate = forceUpdate,
            )
        }.getOrNull()
        if (
            releaseOffer != null &&
            (!hasNewerCatalogVersion || compareVersion(releaseOffer.latestVersion, meta.version) >= 0)
        ) {
            return releaseOffer
        }

        if (hasNewerCatalogVersion || forceUpdate) {
            val targetVersion = if (hasNewerCatalogVersion) meta.version else meta.minAppVersion
            return AppUpdateOffer(
                currentVersion = currentAppVersion,
                latestVersion = targetVersion,
                changelog = catalogChangelog,
                releaseUrl = DEFAULT_GITHUB_RELEASES_URL,
                mirrorUrl = meta.mirrorUrl,
                forceUpdate = forceUpdate,
            )
        }
        return null
    }

    private fun installedAppVersion(context: Context): String = runCatching {
        context.applicationContext.packageManager
            .getPackageInfo(context.packageName, 0)
            .versionName
            .orEmpty()
            .trim()
    }.getOrDefault("")

    @Throws(IOException::class)
    private fun downloadRemoteJson(endpoint: RemoteEndpoint, appVersion: String): String {
        val url = URL(endpoint.url)
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw IOException("仅允许 HTTPS 远程配置源")
        }
        val uaVersion = appVersion.ifBlank { "0" }
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = endpoint.connectTimeoutMs
            readTimeout = endpoint.readTimeoutMs
            instanceFollowRedirects = true
            useCaches = false
            for ((k, v) in endpoint.headers) {
                setRequestProperty(k, v)
            }
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "netease-ios/$uaVersion")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            val rawStream = conn.inputStream ?: throw IOException("空响应")
            val enc = conn.contentEncoding.orEmpty().lowercase(Locale.US)
            val stream = if (enc.contains("gzip")) GZIPInputStream(rawStream) else rawStream
            stream.use { input ->
                val bos = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > MAX_REMOTE_BYTES) {
                        throw IOException("配置文件超过大小限制")
                    }
                    bos.write(buf, 0, n)
                }
                String(bos.toByteArray(), StandardCharsets.UTF_8)
            }
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    private fun writeCloudCacheAtomically(context: Context, rawJson: String) {
        val target = cloudCacheFile(context)
        val tmp = File(target.parentFile, "${CLOUD_CACHE_FILE_NAME}.tmp")
        tmp.writeText(rawJson, StandardCharsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(rawJson, StandardCharsets.UTF_8)
            tmp.delete()
        }
    }

    fun normalizeShortGameId(rawGameId: String?): String {
        val trimmed = rawGameId.orEmpty().trim()
        if (trimmed.isEmpty()) return ""
        val dash = trimmed.lastIndexOf('-')
        return if (dash >= 0 && dash + 1 < trimmed.length) trimmed.substring(dash + 1) else trimmed
    }

    fun resolveGameIdForPackage(context: Context, packageName: String, detectedGameId: String?): String {
        val shortDetected = normalizeShortGameId(detectedGameId)
        val catalog = loadCatalog(context).games
        if (shortDetected.isNotEmpty() && catalog.containsKey(shortDetected)) {
            return shortDetected
        }
        val byPkg = catalog.values.firstOrNull { entry ->
            entry.packages.contains(packageName) ||
                entry.packages.any { packageName.startsWith("$it.") || it.startsWith("$packageName.") }
        }
        return byPkg?.gameId ?: shortDetected.ifEmpty { packageName }
    }

    fun resolveConfig(
        context: Context,
        packageName: String,
        detectedGameId: String?,
        channel: ChannelType,
    ): ChannelConfig? {
        val gameId = resolveGameIdForPackage(context, packageName, detectedGameId)
        val custom = ChannelStore.loadCustomConfig(context, packageName, channel)
        if (custom != null) {
            return enrichOfficialIosChannelConfig(custom, gameId, detectedGameId)
        }

        val catalog = loadCatalog(context).games
        val entry = catalog[gameId]
            ?: catalog.values.firstOrNull { packageName.isNotBlank() && it.packages.contains(packageName) }
            ?: return null
        val raw = entry.channels[channel.catalogKey] ?: return null
        val parsed = ChannelConfig.fromJson(channel, raw, isCustom = false)
        return enrichOfficialIosChannelConfig(parsed, entry.gameId, detectedGameId)
    }

    private fun enrichOfficialIosChannelConfig(
        config: ChannelConfig,
        catalogGameId: String,
        detectedGameId: String?,
    ): ChannelConfig? {
        if (!config.channel.isOfficialIosChannel) return config
        if (!config.getBoolean("enabled", true)) return null
        val shortId = config.get("jf_game_id").ifBlank { normalizeShortGameId(catalogGameId) }
        val effectiveGameId = config.get("game_id")
            .ifBlank { detectedGameId?.trim().orEmpty() }
            .ifBlank { catalogGameId }
        if (effectiveGameId.isBlank()) return null
        val merged = LinkedHashMap(config.params)
        merged["enabled"] = "true"
        merged["game_id"] = effectiveGameId
        if (shortId.isNotBlank()) {
            merged["jf_game_id"] = shortId
        }
        return config.copy(params = merged)
    }

    fun resolveQrCreateParams(
        context: Context,
        packageName: String,
        detectedGameId: String?,
    ): Map<String, String> {
        val catalog = loadCatalog(context).games
        val gameId = resolveGameIdForPackage(context, packageName, detectedGameId)
        val entry = catalog[gameId]
            ?: catalog.values.firstOrNull { packageName.isNotBlank() && it.packages.contains(packageName) }
            ?: return emptyMap()
        return entry.qrCreateParams
    }

    fun supportedChannelsFor(
        context: Context,
        packageName: String,
        detectedGameId: String?,
    ): Set<ChannelType> {
        val supported = LinkedHashSet<ChannelType>()
        for (channel in ChannelType.entries) {
            val cfg = resolveConfig(context, packageName, detectedGameId, channel)
            if (cfg != null && cfg.isConfigured()) {
                supported.add(channel)
            }
        }
        return supported
    }
}
