package com.flectos.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.flectos.util.leggiCorpoConTetto
import com.flectos.BuildConfig
import com.flectos.R
import com.flectos.domain.update.AppUpdater
import com.flectos.domain.update.AvailableUpdate
import com.flectos.domain.update.ManifestParseResult
import com.flectos.domain.update.UpdateManifestParser
import com.flectos.domain.update.UpdateState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Self-updater per le sole varianti `directPlay` e `directFoss`.
 *
 * Garanzie di sicurezza e privacy:
 * - Richiesta GET anonima su `https://flectos.com/api/android/latest` (TLS pinnato
 *   via `network_security_config.xml`), nessun identificativo utente o dispositivo;
 * - Supporto `If-None-Match` (`ETag`) + throttle di 12h per i controlli automatici;
 * - Nessun redirect automatico sul download dell'APK (evita deviazioni fuori dominio);
 * - Download in cache privata (`cacheDir/updates/`, mai in `Downloads` condivisi),
 *   calcolo SHA-256 in streaming e confronto esatto prima di esporre via `FileProvider`;
 * - Pulizia automatica degli APK vecchi all'avvio.
 */
@Singleton
class DirectAppUpdater @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val baseHttpClient: OkHttpClient,
) : AppUpdater {

    companion object {
        private const val LATEST_URL = "https://flectos.com/api/android/latest"
        private const val PREFS_NAME = "flectos_updates"
        private const val KEY_AUTO_CHECK = "auto_check"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_ETAG = "etag"
        private const val KEY_CACHED_MANIFEST = "cached_manifest"
        private const val AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
        private const val APK_MIME = "application/vnd.android.package-archive"
        private const val UPDATES_DIR = "updates"
        private const val APK_FILE_NAME = "flectos-update.apk"
        private const val TMP_FILE_NAME = "flectos-update.tmp"
        private const val MAX_MANIFEST_BYTES = 512L * 1024L
    }

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val opMutex = Mutex()

    private val httpClient: OkHttpClient by lazy {
        baseHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _autoCheckEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CHECK, true))
    override val autoCheckEnabled: StateFlow<Boolean> = _autoCheckEnabled.asStateFlow()

    override val isSupported: Boolean = BuildConfig.HAS_SELF_UPDATE
    override val variantLabel: String = BuildConfig.UPDATE_VARIANT

    override fun setAutoCheckEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK, enabled).apply()
        _autoCheckEnabled.value = enabled
    }

    override fun dismissBanner() {
        val current = _state.value
        if (current is UpdateState.Available && !current.update.required) {
            _state.value = current.copy(dismissed = true)
        }
    }

    override fun cleanupOldApks() {
        val cur = _state.value
        if (cur is UpdateState.Downloading || cur is UpdateState.Verifying ||
            cur is UpdateState.ReadyToInstall || cur is UpdateState.PermissionRequired
        ) {
            return
        }
        val dir = File(appContext.cacheDir, UPDATES_DIR)
        if (dir.exists()) {
            dir.listFiles()?.forEach { runCatching { it.delete() } }
        }
    }

    override suspend fun checkForUpdates(force: Boolean) {
        if (!isSupported) return
        if (!force) {
            if (!_autoCheckEnabled.value) return
            val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
            if (UpdateManifestParser.shouldThrottleAutoCheck(System.currentTimeMillis(), lastCheck, AUTO_CHECK_INTERVAL_MS)) return
        }
        if (!opMutex.tryLock()) return
        try {
            val previous = _state.value
            if (force || previous is UpdateState.Idle || previous is UpdateState.UpToDate || previous is UpdateState.Error) {
                _state.value = UpdateState.Checking
            }
            val result = withContext(Dispatchers.IO) { fetchLatestManifest(force) }
            _state.value = when (result) {
                is FetchResult.Parsed -> when (val parsed = result.result) {
                    is ManifestParseResult.UpdateAvailable -> UpdateState.Available(parsed.update)
                    ManifestParseResult.UpToDate -> {
                        cleanupOldApks()
                        if (force) UpdateState.UpToDate else UpdateState.Idle
                    }
                    is ManifestParseResult.Invalid -> {
                        if (force) UpdateState.Error(R.string.update_error_invalid_manifest) else UpdateState.Idle
                    }
                }
                is FetchResult.Failed -> {
                    if (force) UpdateState.Error(result.messageRes, result.detail) else previous
                }
            }
        } finally {
            opMutex.unlock()
        }
    }

    private sealed interface FetchResult {
        data class Parsed(val result: ManifestParseResult) : FetchResult
        data class Failed(val messageRes: Int, val detail: String? = null) : FetchResult
    }

    private fun fetchLatestManifest(force: Boolean): FetchResult {
        val reqBuilder = Request.Builder()
            .url(LATEST_URL)
            .get()
        val cachedEtag = prefs.getString(KEY_ETAG, null)
        val cachedBody = prefs.getString(KEY_CACHED_MANIFEST, null)
        if (!force && !cachedEtag.isNullOrBlank() && !cachedBody.isNullOrBlank()) {
            reqBuilder.header("If-None-Match", cachedEtag)
        }

        var newEtag: String? = null
        val rawBody: String = try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                when (resp.code) {
                    304 -> cachedBody ?: return FetchResult.Failed(R.string.update_error_network)
                    404, 503 -> return FetchResult.Parsed(ManifestParseResult.UpToDate)
                    200 -> {
                        val body = leggiCorpoConTetto(resp.body, MAX_MANIFEST_BYTES, "Update manifest").toString(Charsets.UTF_8)
                        newEtag = resp.header("ETag")
                        body
                    }
                    else -> return FetchResult.Failed(R.string.update_error_server, "HTTP ${resp.code}")
                }
            }
        } catch (e: Exception) {
            return FetchResult.Failed(R.string.update_error_network)
        }

        prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
        val parsed = UpdateManifestParser.parse(
            rawJson = rawBody,
            currentVersionCode = BuildConfig.VERSION_CODE,
            expectedVariant = BuildConfig.UPDATE_VARIANT,
            languageTag = Locale.getDefault().language,
        )
        if (parsed is ManifestParseResult.UpdateAvailable || parsed is ManifestParseResult.UpToDate) {
            if (newEtag != null || rawBody != cachedBody) {
                prefs.edit()
                    .putString(KEY_CACHED_MANIFEST, rawBody)
                    .apply { if (!newEtag.isNullOrBlank()) putString(KEY_ETAG, newEtag) }
                    .apply()
            }
        }
        return FetchResult.Parsed(parsed)
    }

    override suspend fun downloadUpdate() {
        val target: AvailableUpdate = when (val cur = _state.value) {
            is UpdateState.Available -> cur.update
            is UpdateState.ReadyToInstall -> {
                if (File(cur.filePath).exists()) return
                cur.update
            }
            is UpdateState.PermissionRequired -> {
                if (File(cur.filePath).exists()) return
                cur.update
            }
            else -> return
        }
        if (!opMutex.tryLock()) return
        try {
            if (!UpdateManifestParser.isTrustedApkUrl(target.apkUrl, target.apkFilename)) {
                _state.value = UpdateState.Error(R.string.update_error_invalid_manifest)
                return
            }
            _state.value = UpdateState.Downloading(target, 0f)
            val outcome = withContext(Dispatchers.IO) { downloadAndVerify(target) }
            _state.value = outcome
        } finally {
            opMutex.unlock()
        }
    }

    private fun downloadAndVerify(target: AvailableUpdate): UpdateState {
        val dir = File(appContext.cacheDir, UPDATES_DIR).apply { mkdirs() }
        val tmpFile = File(dir, TMP_FILE_NAME)
        val finalFile = File(dir, APK_FILE_NAME)
        if (tmpFile.exists()) tmpFile.delete()
        if (finalFile.exists()) finalFile.delete()

        val digest = MessageDigest.getInstance("SHA-256")
        var totalRead = 0L

        try {
            val req = Request.Builder().url(target.apkUrl).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code != 200) {
                    return UpdateState.Error(R.string.update_error_server, "HTTP ${resp.code}")
                }
                val body = resp.body
                val expectedLength = body.contentLength().takeIf { it > 0L } ?: target.sizeBytes
                if (expectedLength > UpdateManifestParser.MAX_APK_BYTES) {
                    return UpdateState.Error(R.string.update_error_invalid_manifest)
                }

                body.byteStream().use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var lastProgress = -1f
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            totalRead += n
                            if (totalRead > UpdateManifestParser.MAX_APK_BYTES) {
                                tmpFile.delete()
                                return UpdateState.Error(R.string.update_error_invalid_manifest)
                            }
                            digest.update(buf, 0, n)
                            output.write(buf, 0, n)
                            val progress = (totalRead.toFloat() / expectedLength.toFloat()).coerceIn(0f, 1f)
                            if (progress - lastProgress >= 0.02f || progress >= 1f) {
                                lastProgress = progress
                                _state.value = UpdateState.Downloading(target, progress)
                            }
                        }
                        output.flush()
                    }
                }
            }
        } catch (_: Exception) {
            tmpFile.delete()
            return UpdateState.Error(R.string.update_error_network)
        }

        _state.value = UpdateState.Verifying(target)
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (actualSha != target.sha256 || totalRead <= 0L || (target.sizeBytes > 0L && totalRead != target.sizeBytes)) {
            tmpFile.delete()
            return UpdateState.Error(R.string.update_error_checksum)
        }

        if (!verifyDownloadedApk(tmpFile, target)) {
            tmpFile.delete()
            return UpdateState.Error(R.string.update_error_checksum)
        }

        if (!tmpFile.renameTo(finalFile)) {
            tmpFile.delete()
            return UpdateState.Error(R.string.update_error_storage)
        }

        return if (appContext.packageManager.canRequestPackageInstalls()) {
            UpdateState.ReadyToInstall(target, finalFile.absolutePath)
        } else {
            UpdateState.PermissionRequired(target, finalFile.absolutePath)
        }
    }

    private fun verifyDownloadedApk(apkFile: File, target: AvailableUpdate): Boolean = runCatching {
        val pm = appContext.packageManager
        val archiveInfo = getArchivePackageInfo(pm, apkFile.absolutePath) ?: return false
        val installedInfo = getInstalledPackageInfo(pm, appContext.packageName) ?: return false
        UpdateManifestParser.verifyArchiveMetadata(
            archivePackageName = archiveInfo.packageName,
            archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo),
            expectedPackageName = appContext.packageName,
            targetVersionCode = target.versionCode,
            installedVersionCode = PackageInfoCompat.getLongVersionCode(installedInfo),
            archiveCertDigests = signingCertDigests(archiveInfo),
            installedCertDigests = signingCertDigests(installedInfo),
        )
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, path: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)
        }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(pm: PackageManager, packageName: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }

    @Suppress("DEPRECATION")
    private fun signingCertDigests(info: PackageInfo): Set<String> {
        val certs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            buildList {
                signingInfo.apkContentsSigners?.let { addAll(it) }
                signingInfo.signingCertificateHistory?.let { addAll(it) }
            }
        } else {
            info.signatures?.toList().orEmpty()
        }
        return certs.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    override fun installDownloadedUpdate(context: Context): Boolean {
        val (update, path) = when (val cur = _state.value) {
            is UpdateState.ReadyToInstall -> cur.update to cur.filePath
            is UpdateState.PermissionRequired -> cur.update to cur.filePath
            else -> return false
        }
        val apkFile = File(path)
        if (!apkFile.exists()) {
            _state.value = UpdateState.Available(update)
            return false
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            _state.value = UpdateState.PermissionRequired(update, path)
            return false
        }
        _state.value = UpdateState.ReadyToInstall(update, path)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            _state.value = UpdateState.Error(R.string.update_error_install_launch)
            false
        }
    }

    override fun openUnknownSourcesSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}
