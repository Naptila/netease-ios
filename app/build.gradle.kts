import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val releaseStoreFile = System.getenv("RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }
val releaseStorePassword = System.getenv("RELEASE_STORE_PASSWORD")
val releaseKeyAlias = System.getenv("RELEASE_KEY_ALIAS")
val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD")
val hasReleaseKeystore = releaseStoreFile != null &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

abstract class SyncCatalogMetadataTask : DefaultTask() {
    @get:Input
    abstract val targetVersion: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val changelogFile: RegularFileProperty

    @get:Internal
    abstract val catalogFile: RegularFileProperty

    @TaskAction
    fun sync() {
        val catalog = catalogFile.get().asFile
        if (!catalog.isFile) return

        val version = targetVersion.get().trim().removePrefix("v").removePrefix("V")
        var updated = catalog.readText(Charsets.UTF_8)
        val original = updated

        updated = replaceJsonStringField(updated, "version", version)
        updated = replaceJsonStringField(updated, "mirror_url", "https://dl.naptila.cc/netease-ios-v$version.apk")

        val clFile = changelogFile.get().asFile
        if (clFile.isFile) {
            val parsed = parseChangelogSection(clFile.readText(Charsets.UTF_8), version)
            if (parsed != null) {
                if (parsed.date.isNotBlank()) {
                    updated = replaceJsonStringField(updated, "updated_at", parsed.date)
                }
                if (parsed.body.isNotBlank()) {
                    updated = replaceJsonStringField(updated, "changelog", parsed.body)
                }
            }
        }

        if (updated != original) {
            catalog.writeText(updated, Charsets.UTF_8)
        }
    }

    private data class ChangelogEntry(val date: String, val body: String)

    private fun parseChangelogSection(markdown: String, version: String): ChangelogEntry? {
        val headerRegex = Regex(
            pattern = """^##\s+v?${Regex.escape(version)}(?:\s+\(([^)]+)\))?\s*$""",
            options = setOf(RegexOption.MULTILINE),
        )
        val match = headerRegex.find(markdown) ?: return null
        val date = match.groupValues.getOrNull(1)?.trim().orEmpty()
        val afterHeader = markdown.substring(match.range.last + 1)
        val nextHeader = Regex("""^##\s+""", setOf(RegexOption.MULTILINE)).find(afterHeader)
        val rawBody = if (nextHeader != null) afterHeader.substring(0, nextHeader.range.first) else afterHeader
        val body = rawBody.trim().replace("\r\n", "\n")
        return ChangelogEntry(date = date, body = body)
    }

    private fun replaceJsonStringField(json: String, field: String, value: String): String {
        val escaped = escapeJsonString(value)
        val regex = Regex("""("${Regex.escape(field)}"\s*:\s*")((?:\\.|[^"\\])*)(")""")
        val match = regex.find(json) ?: return json
        return json.replaceRange(match.range, "${match.groupValues[1]}$escaped${match.groupValues[3]}")
    }

    private fun escapeJsonString(value: String): String = buildString(value.length + 16) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> Unit
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}

fun semverToVersionCode(version: String): Int {
    val parts = version.removePrefix("v").removePrefix("V")
        .split(".")
        .mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
    val major = parts.getOrElse(0) { 1 }
    val minor = parts.getOrElse(1) { 0 }
    val patch = parts.getOrElse(2) { 0 }
    return major * 10000 + minor * 100 + patch
}

val configuredAppVersion = providers.gradleProperty("app.version")
    .map { it.trim() }
    .orNull
    ?.takeIf { it.isNotBlank() }
    ?: error("Missing app.version in gradle.properties")

val resolvedVersionName = System.getenv("APP_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: configuredAppVersion
val resolvedVersionCode = System.getenv("APP_VERSION_CODE")?.toIntOrNull() ?: semverToVersionCode(resolvedVersionName)

val syncCatalogMetadata = tasks.register<SyncCatalogMetadataTask>("syncCatalogMetadata") {
    targetVersion.set(resolvedVersionName)
    changelogFile.set(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
    catalogFile.set(layout.projectDirectory.file("src/main/assets/channel_catalog.json"))
}

tasks.configureEach {
    if (name == "preBuild") {
        dependsOn(syncCatalogMetadata)
    }
}

android {
    namespace = "me.naptila.neteaseios"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "me.naptila.neteaseios"
        minSdk = 28
        targetSdk = 37
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
