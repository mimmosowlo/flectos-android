package com.flectos.domain.update

import androidx.annotation.StringRes
import com.google.gson.JsonParser
import java.net.URI
import java.util.Locale

data class AvailableUpdate(
    val versionCode: Int,
    val versionName: String,
    val required: Boolean,
    val notes: String?,
    val apkFilename: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val update: AvailableUpdate, val dismissed: Boolean = false) : UpdateState
    data class Downloading(val update: AvailableUpdate, val progress: Float) : UpdateState
    data class Verifying(val update: AvailableUpdate) : UpdateState
    data class ReadyToInstall(val update: AvailableUpdate, val filePath: String) : UpdateState
    data class PermissionRequired(val update: AvailableUpdate, val filePath: String) : UpdateState
    data class Error(@StringRes val messageRes: Int, val detail: String? = null) : UpdateState
}

sealed interface ManifestParseResult {
    data class UpdateAvailable(val update: AvailableUpdate) : ManifestParseResult
    data object UpToDate : ManifestParseResult
    data class Invalid(val reason: String) : ManifestParseResult
}

/**
 * Parser e validatore puro per `/api/android/latest`.
 *
 * Applica tutte le garanzie di sicurezza prima di accettare un aggiornamento:
 * - anti-downgrade: `versionCode` deve essere strettamente maggiore di quello installato;
 * - coerenza variante: seleziona solo l'artefatto corrispondente a `expectedVariant`
 *   (`directPlay` o `directFoss`), evitando che una build FCM venga sovrascritta da FOSS;
 * - pinning host: l'URL dell'APK deve puntare esclusivamente a `https://flectos.com/api/android/apk/<filename>`;
 * - integrità dichiarata: `sha256` 64 hex lowercase e taglia compresa in `(0, 150 MiB]`.
 */
object UpdateManifestParser {
    const val MAX_APK_BYTES: Long = 150L * 1024L * 1024L
    const val ALLOWED_HOST = "flectos.com"
    const val ALLOWED_APK_PATH_PREFIX = "/api/android/apk/"

    private val VERSION_NAME_RE = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+\\.[a-z]$")
    private val APK_FILENAME_RE =
        Regex("^flectos-v[0-9]+\\.[0-9]+\\.[0-9]+\\.[a-z]-direct-(play|foss)\\.apk$")
    private val HEX64_RE = Regex("^[0-9a-f]{64}$")

    fun parse(
        rawJson: String,
        currentVersionCode: Int,
        expectedVariant: String,
        languageTag: String = Locale.getDefault().language,
    ): ManifestParseResult {
        if (expectedVariant != "directPlay" && expectedVariant != "directFoss") {
            return ManifestParseResult.Invalid("unsupported variant: $expectedVariant")
        }

        val root = try {
            JsonParser.parseString(rawJson).asJsonObject
        } catch (e: Exception) {
            return ManifestParseResult.Invalid("malformed json")
        }

        val versionCode = root.get("versionCode")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asInt ?: return ManifestParseResult.Invalid("missing versionCode")
        if (versionCode <= 0) return ManifestParseResult.Invalid("invalid versionCode")

        val versionName = root.get("versionName")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString ?: return ManifestParseResult.Invalid("missing versionName")
        if (!VERSION_NAME_RE.matches(versionName)) {
            return ManifestParseResult.Invalid("invalid versionName")
        }

        val minVersionCode = root.get("minVersionCode")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asInt ?: 0
        if (minVersionCode < 0) return ManifestParseResult.Invalid("invalid minVersionCode")

        val apks = root.getAsJsonObject("apks")
            ?: return ManifestParseResult.Invalid("missing apks")
        val artifact = apks.getAsJsonObject(expectedVariant)
            ?: return ManifestParseResult.Invalid("missing variant $expectedVariant")

        val filename = artifact.get("filename")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString ?: return ManifestParseResult.Invalid("missing filename")
        val expectedSuffix = if (expectedVariant == "directPlay") "-direct-play.apk" else "-direct-foss.apk"
        if (!APK_FILENAME_RE.matches(filename) || !filename.endsWith(expectedSuffix)) {
            return ManifestParseResult.Invalid("invalid filename")
        }

        val sha256 = artifact.get("sha256")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.lowercase(Locale.ROOT) ?: return ManifestParseResult.Invalid("missing sha256")
        if (!HEX64_RE.matches(sha256)) {
            return ManifestParseResult.Invalid("invalid sha256")
        }

        val sizeBytes = artifact.get("size")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asLong ?: return ManifestParseResult.Invalid("missing size")
        if (sizeBytes <= 0L || sizeBytes > MAX_APK_BYTES) {
            return ManifestParseResult.Invalid("invalid size")
        }

        val url = artifact.get("url")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString ?: return ManifestParseResult.Invalid("missing url")
        if (!isTrustedApkUrl(url, filename)) {
            return ManifestParseResult.Invalid("untrusted apk url")
        }

        // Anti-downgrade: se la versione remota non è più recente della nostra, siamo aggiornati.
        if (versionCode <= currentVersionCode) {
            return ManifestParseResult.UpToDate
        }

        val notesObj = root.get("notes")?.takeIf { it.isJsonObject }?.asJsonObject
        val preferIt = languageTag.lowercase(Locale.ROOT).startsWith("it")
        val primaryNote = notesObj?.get(if (preferIt) "it" else "en")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim()
        val fallbackNote = notesObj?.get(if (preferIt) "en" else "it")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim()
        val notes = primaryNote?.takeIf { it.isNotEmpty() } ?: fallbackNote?.takeIf { it.isNotEmpty() }

        return ManifestParseResult.UpdateAvailable(
            AvailableUpdate(
                versionCode = versionCode,
                versionName = versionName,
                required = minVersionCode > currentVersionCode,
                notes = notes?.take(1000),
                apkFilename = filename,
                apkUrl = url,
                sha256 = sha256,
                sizeBytes = sizeBytes,
            ),
        )
    }

    fun isTrustedApkUrl(url: String, expectedFilename: String): Boolean {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        return uri.scheme == "https" &&
            uri.host?.lowercase(Locale.ROOT) == ALLOWED_HOST &&
            (uri.port == -1 || uri.port == 443) &&
            uri.rawPath == "$ALLOWED_APK_PATH_PREFIX$expectedFilename" &&
            uri.rawQuery == null &&
            uri.rawFragment == null &&
            uri.userInfo == null
    }

    fun shouldThrottleAutoCheck(nowMs: Long, lastCheckMs: Long, intervalMs: Long): Boolean =
        lastCheckMs > 0L && nowMs >= lastCheckMs && (nowMs - lastCheckMs) < intervalMs

    fun verifyArchiveMetadata(
        archivePackageName: String?,
        archiveVersionCode: Long,
        expectedPackageName: String,
        targetVersionCode: Int,
        installedVersionCode: Long,
        archiveCertDigests: Set<String>,
        installedCertDigests: Set<String>,
    ): Boolean {
        if (archivePackageName != expectedPackageName) return false
        if (archiveVersionCode < targetVersionCode.toLong()) return false
        if (archiveVersionCode <= installedVersionCode) return false
        if (archiveCertDigests.isEmpty() || installedCertDigests.isEmpty()) return false
        return archiveCertDigests.intersect(installedCertDigests).isNotEmpty()
    }
}
