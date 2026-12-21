package com.danieldk.splatevpn.data

import android.content.Context
import android.util.Log
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.danieldk.splatevpn.di.SharedNetworkPools
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class UpdateInfo(
    val version: String,
    val changelog: String,
    val downloadUrl: String,
    val releaseUrl: String,
    val isDirectApk: Boolean = true,
    val apkFileName: String? = null,
    val apkSize: Long? = null,
    val apkSha256: String? = null,
    val fallbackDownloadUrl: String? = null,
    val extraFallbackDownloadUrls: List<String> = emptyList()
)

sealed interface UpdateCheckResult {
    data class Available(val info: UpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object WifiRequired : UpdateCheckResult
    data object Failed : UpdateCheckResult
}

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : UpdateDownloadState
    data class Completed(val file: File) : UpdateDownloadState
    data class Error(val message: String, val apkIssue: UpdateApkIssue? = null) : UpdateDownloadState
}

enum class UpdateApkIssue {
    INCOMPLETE, INTEGRITY, UNREADABLE, PACKAGE_OR_VERSION, SIGNATURE
}

private class UpdateApkException(val issue: UpdateApkIssue) : IOException(issue.name)

internal data class GithubRelease(
    @SerializedName("tag_name") val tagName: String,
    @SerializedName("body") val body: String,
    @SerializedName("html_url") val htmlUrl: String,
    @SerializedName("assets") val assets: List<GithubAsset>?
)

internal data class GithubAsset(
    @SerializedName("name") val name: String?,
    @SerializedName("browser_download_url") val browserDownloadUrl: String,
    @SerializedName("size") val size: Long? = null,
    @SerializedName("digest") val digest: String? = null
)

@Singleton
class UpdateManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val gson = Gson()
    private val versionPattern = Regex("[0-9]+(?:\\.[0-9]+)*(?:[-+][A-Za-z0-9.+_-]+)?")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private val downloadMutex = Mutex()
    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState.asStateFlow()

    private fun getInstalledVersionName(): String {
        val pInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        return pInfo.versionName?.removePrefix("v")?.trim() ?: ""
    }

    private val releaseClient by lazy {
        SharedNetworkPools.baseOkHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }

    suspend fun checkUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        if (!NetworkAccessPolicy.updatesAllowed(context)) return@withContext UpdateCheckResult.WifiRequired
        val currentVersion = getInstalledVersionName()
        if (!versionPattern.matches(currentVersion)) return@withContext UpdateCheckResult.Failed

        val result = try {
            NetworkAccessPolicy.withUpdates(context) {
                checkReleaseSources { apiUrl ->
                    NetworkAccessPolicy.requireUpdates(context)
                    fetchRelease(apiUrl, currentVersion)
                }
            }
        } catch (_: WifiRequiredException) {
            return@withContext UpdateCheckResult.WifiRequired
        }
        // Only the winning response may touch the APK cache. Never queue behind a download.
        if (result is UpdateCheckResult.Available && downloadMutex.tryLock()) {
            try {
                val info = result.info
                val existing = info.apkSha256?.let { getDownloadedApkFile(info.version, info.apkFileName, it) }
                if (existing != null && _downloadState.value !is UpdateDownloadState.Downloading) {
                    _downloadState.value = UpdateDownloadState.Completed(existing)
                } else if (existing == null && _downloadState.value is UpdateDownloadState.Completed) {
                    _downloadState.value = UpdateDownloadState.Idle
                }
            } finally {
                downloadMutex.unlock()
            }
        }
        result
    }

    private suspend fun fetchRelease(apiUrl: String, currentVersion: String): UpdateCheckResult {
        val request = Request.Builder().url(apiUrl)
            .header("Accept", "application/vnd.github.v3+json, application/json")
            .header("User-Agent", "SplateVPN-Client")
            .build()
        val started = System.nanoTime()
        fun elapsedMs() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        return try {
            val text = releaseClient.newAsyncCall(request).awaitConsumedResponse { response ->
                if (response.code != 200) throw IOException("HTTP ${response.code}")
                response.body?.string() ?: throw IOException("Empty release response")
            }
            val release = gson.fromJson(text, GithubRelease::class.java) ?: throw IOException("Empty release")
            val result = releaseResult(currentVersion, release)
            Log.i("UpdateManager", "Release check ${request.url.host} completed in ${elapsedMs()} ms")
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("UpdateManager", "Release check ${request.url.host} failed in ${elapsedMs()} ms: ${e.javaClass.simpleName}")
            UpdateCheckResult.Failed
        }
    }

    private fun releaseResult(currentVersion: String, release: GithubRelease): UpdateCheckResult {
        val rawTag = release.tagName.orEmpty()
        val remoteVersion = rawTag.removePrefix("v").trim()
        if (!versionPattern.matches(remoteVersion)) throw IOException("Invalid remote version")
        if (!isNewerVersion(currentVersion, remoteVersion)) return UpdateCheckResult.UpToDate

        val apkAsset = selectBestApkAsset(release.assets)
        val apkSha256 = UpdateFilePolicy.sha256FromAsset(apkAsset?.digest)
        val isApk = apkAsset != null && apkSha256 != null
        val apkFileName = apkAsset?.name ?: "splatevpn_${remoteVersion}.apk"
        val downloadUrl = if (isApk) apkAsset.browserDownloadUrl else release.htmlUrl
        val fallbackUrls = if (isApk) {
            UpdateFilePolicy.githubFallbackAssetUrls(rawTag, apkAsset.name, downloadUrl)
        } else {
            emptyList()
        }
        return UpdateCheckResult.Available(UpdateInfo(
            version = remoteVersion,
            changelog = release.body ?: "",
            downloadUrl = downloadUrl,
            releaseUrl = release.htmlUrl,
            isDirectApk = isApk,
            apkFileName = apkFileName,
            apkSize = apkAsset?.size?.takeIf { it > 0 },
            apkSha256 = apkSha256,
            fallbackDownloadUrl = fallbackUrls.firstOrNull(),
            extraFallbackDownloadUrls = fallbackUrls.drop(1)
        ))
    }

    private fun getUpdatesDir(): File = File(context.cacheDir, "updates").apply { mkdirs() }

    internal fun getDownloadedApkFile(version: String, fileName: String?, expectedSha256: String): File? {
        val file = runCatching { UpdateFilePolicy.cachedApk(getUpdatesDir(), version, fileName) }.getOrNull() ?: return null
        if (!file.isFile) return null
        val matches = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                var count = input.read(buffer)
                while (count >= 0) {
                    digest.update(buffer, 0, count)
                    count = input.read(buffer)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }.equals(expectedSha256, ignoreCase = true)
        }.getOrDefault(false)
        if (matches && inspectUpdateApk(file, version) == null) return file
        file.delete()
        return null
    }

    internal fun inspectUpdateApk(file: File, version: String): UpdateApkIssue? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            android.content.pm.PackageManager.GET_SIGNATURES
        }
        val archive = runCatching { context.packageManager.getPackageArchiveInfo(file.absolutePath, flags) }.getOrNull()
            ?: return UpdateApkIssue.UNREADABLE
        if (!UpdateFilePolicy.matchesApk(context.packageName, version, archive.packageName, archive.versionName)) {
            return UpdateApkIssue.PACKAGE_OR_VERSION
        }
        val currentInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(flags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, flags)
            }
        }.getOrNull() ?: return UpdateApkIssue.SIGNATURE

        val currentSignatures = getSignatures(currentInfo)
        val apkSignatures = getSignatures(archive)
        val matches = UpdateFilePolicy.hasMatchingCertificate(currentSignatures, apkSignatures)
        if (!matches) Log.w("UpdateManager", "Missing or mismatched update signing certificate")
        return if (matches) null else UpdateApkIssue.SIGNATURE
    }

    private fun getSignatures(info: android.content.pm.PackageInfo?): List<ByteArray> {
        if (info == null) return emptyList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptyList()
            val sigs = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory?.takeIf { it.isNotEmpty() }
                    ?: signingInfo.apkContentsSigners
            }
            return sigs?.map { it.toByteArray() } ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            return info.signatures?.map { it.toByteArray() } ?: emptyList()
        }
    }

    /**
     * Selects the best APK asset matching the device architecture.
     * Evaluates Build.SUPPORTED_ABIS in priority order (e.g. arm64-v8a, armeabi-v7a, x86_64).
     */
    internal fun selectBestApkAsset(
        assets: List<GithubAsset>?,
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS ?: emptyArray()
    ): GithubAsset? {
        if (assets.isNullOrEmpty()) return null
        val apkAssets = assets.filter {
            it.name?.endsWith(".apk", ignoreCase = true) == true ||
                    it.browserDownloadUrl.endsWith(".apk", ignoreCase = true)
        }
        if (apkAssets.isEmpty()) return null

        // 1. Try finding an exact match for each supported ABI in priority order
        for (abi in supportedAbis) {
            val normalizedAbi = abi.lowercase()
            val match = apkAssets.firstOrNull { asset ->
                val name = (asset.name ?: asset.browserDownloadUrl).lowercase()
                matchesAbi(name, normalizedAbi)
            }
            if (match != null) {
                Log.i("UpdateManager", "Выбран APK обновления для архитектуры $abi: ${match.name}")
                return match
            }
        }

        // Untagged APKs are also used for universal releases.
        val universalMatch = apkAssets.firstOrNull { asset ->
            val name = (asset.name ?: asset.browserDownloadUrl).lowercase()
            listOf("arm", "v7", "v8", "x86", "x64", "amd64", "i686", "i386", "riscv", "mips").none(name::contains)
        }
        if (universalMatch != null) {
            Log.i("UpdateManager", "Выбран универсальный APK обновления: ${universalMatch.name}")
            return universalMatch
        }

        Log.w("UpdateManager", "APK для поддерживаемой архитектуры не найден")
        return null
    }

    internal fun matchesAbi(fileName: String, targetAbi: String): Boolean {
        return when (targetAbi) {
            "arm64-v8a" -> {
                (fileName.contains("arm64-v8a") || fileName.contains("arm64") || fileName.contains("v8a") || fileName.contains("armv8")) &&
                        !fileName.contains("v7") && !fileName.contains("armeabi-v7a")
            }
            "armeabi-v7a" -> {
                (fileName.contains("armeabi-v7a") || fileName.contains("armv7") || fileName.contains("v7a") || fileName.contains("armeabi") || fileName.contains("arm32")) &&
                        !fileName.contains("arm64") && !fileName.contains("v8")
            }
            "x86_64" -> {
                fileName.contains("x86_64") || fileName.contains("x86-64") || fileName.contains("x64") || fileName.contains("amd64")
            }
            "x86" -> {
                fileName.contains("x86") && !fileName.contains("x86_64") && !fileName.contains("x86-64")
            }
            else -> fileName.contains(targetAbi)
        }
    }

    fun openReleasePage(info: UpdateInfo) {
        val uri = Uri.parse(info.releaseUrl)
        if (!uri.scheme.equals("https", ignoreCase = true) || !UpdateFilePolicy.isTrustedReleaseHost(uri.host)) return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (error: android.content.ActivityNotFoundException) {
            Log.w("UpdateManager", "No browser available to open release", error)
        }
    }

    private suspend fun CoroutineScope.downloadCandidate(
        candidate: UpdateDownloadCandidate,
        tempFile: File,
        expectedVersion: String,
        activeConnection: java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>
    ) {
        var connection: HttpURLConnection? = null
        var currentUrl = candidate.url
        try {
            _downloadState.value = UpdateDownloadState.Downloading(0f, 0L, candidate.expectedSize ?: -1L)

            // Follow redirects manually if needed (mirror or GitHub asset redirects to CDN)
            var redirects = 0
            var responseCode: Int
            while (true) {
                ensureActive()
                NetworkAccessPolicy.requireUpdates(context)
                val url = URL(currentUrl)
                if (url.protocol != "https") throw IOException("Update download requires HTTPS")
                if (!UpdateFilePolicy.isTrustedDownloadHost(url.host)) {
                    throw IOException("Untrusted update download host: ${url.host}")
                }
                connection = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = candidate.connectTimeoutMs
                    readTimeout = 30000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "SplateVPN-Client")
                    setRequestProperty("Accept", "application/octet-stream")
                }
                activeConnection.set(connection)
                connection.connect()
                responseCode = connection.responseCode
                if (responseCode in 301..308 && responseCode != 304) {
                    val newLocation = connection.getHeaderField("Location") ?: break
                    connection.disconnect()
                    currentUrl = URL(url, newLocation).toExternalForm()
                    redirects++
                    if (redirects > 5) break
                } else {
                    break
                }
            }

            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP $responseCode: ${connection?.responseMessage ?: "Download error"}")
            }

            val responseBytes = connection.contentLengthLong
            val totalBytes = candidate.expectedSize ?: responseBytes
            if (candidate.expectedSize != null && responseBytes >= 0 && responseBytes != candidate.expectedSize) {
                throw UpdateApkException(UpdateApkIssue.INTEGRITY)
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var downloadedBytes = 0L

            if (tempFile.exists()) tempFile.delete()

            connection.inputStream.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var bytesRead: Int
                    var lastEmitTime = 0L

                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        ensureActive()
                        NetworkAccessPolicy.requireUpdates(context)
                        downloadedBytes += bytesRead
                        if (totalBytes >= 0 && downloadedBytes > totalBytes) {
                            throw UpdateApkException(UpdateApkIssue.INTEGRITY)
                        }
                        digest.update(buffer, 0, bytesRead)
                        output.write(buffer, 0, bytesRead)

                        val now = System.currentTimeMillis()
                        if (now - lastEmitTime > 150 || downloadedBytes == totalBytes) {
                            val progress = if (totalBytes > 0) {
                                (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
                            } else {
                                -1f
                            }
                            _downloadState.value = UpdateDownloadState.Downloading(
                                progress = progress,
                                downloadedBytes = downloadedBytes,
                                totalBytes = totalBytes
                            )
                            lastEmitTime = now
                        }
                    }
                }
            }

            ensureActive()
            NetworkAccessPolicy.requireUpdates(context)
            if (downloadedBytes == 0L || (totalBytes >= 0 && downloadedBytes != totalBytes)) {
                throw UpdateApkException(UpdateApkIssue.INCOMPLETE)
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != candidate.expectedSha256) {
                throw UpdateApkException(UpdateApkIssue.INTEGRITY)
            }
            inspectUpdateApk(tempFile, expectedVersion)?.let { throw UpdateApkException(it) }
        } finally {
            activeConnection.compareAndSet(connection, null)
            connection?.disconnect()
        }
    }

    fun startDownload(info: UpdateInfo) {
        if (!info.isDirectApk) {
            if (!NetworkAccessPolicy.updatesAllowed(context)) {
                _downloadState.value = UpdateDownloadState.Error(WifiRequiredException().message.orEmpty())
                return
            }
            val uri = Uri.parse(info.downloadUrl)
            if (!uri.scheme.equals("https", ignoreCase = true) || !UpdateFilePolicy.isTrustedReleaseHost(uri.host)) {
                _downloadState.value = UpdateDownloadState.Error("Untrusted update release URL")
                return
            }
            try {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (error: android.content.ActivityNotFoundException) {
                Log.w("UpdateManager", "No browser available to open update URL", error)
            }
            return
        }

        val expectedSha256 = info.apkSha256?.takeIf { it.matches(Regex("[a-fA-F0-9]{64}")) }
        if (expectedSha256 == null) {
            _downloadState.value = UpdateDownloadState.Error("Missing APK SHA-256 digest", UpdateApkIssue.INTEGRITY)
            return
        }

        val destination = try { UpdateFilePolicy.cachedApk(getUpdatesDir(), info.version, info.apkFileName) }
        catch (error: Exception) {
            _downloadState.value = UpdateDownloadState.Error(error.message.orEmpty())
            return
        }
        downloadJob?.cancel()
        downloadJob = scope.launch {
            // Cancellation of blocking HTTP reads is not immediate. The previous job
            // must finish its cleanup before a new download touches the same .tmp file.
            downloadMutex.withLock {
            val existing = getDownloadedApkFile(info.version, info.apkFileName, expectedSha256)
            if (existing != null) {
                _downloadState.value = UpdateDownloadState.Completed(existing)
                withContext(Dispatchers.Main) { installApk(existing) }
                return@withLock
            }
            if (!NetworkAccessPolicy.updatesAllowed(context)) {
                _downloadState.value = UpdateDownloadState.Error(WifiRequiredException().message.orEmpty())
                return@withLock
            }
            val destFile = destination
            val tempFile = UpdateFilePolicy.stagedApk(destFile)

            val activeConnection = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>()
            val routeWatcher = scope.launch {
                while (isActive) {
                    delay(200)
                    if (!NetworkAccessPolicy.updatesAllowed(context)) { runCatching { activeConnection.get()?.disconnect() }; break }
                }
            }

            try {
                val candidates = UpdateFilePolicy.downloadCandidates(info)
                var lastError: Exception? = null
                var downloaded = false

                for ((index, candidate) in candidates.withIndex()) {
                    try {
                        downloadCandidate(candidate, tempFile, info.version, activeConnection)
                        downloaded = true
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: WifiRequiredException) {
                        throw e
                    } catch (e: Exception) {
                        if (tempFile.exists()) tempFile.delete()
                        if (!NetworkAccessPolicy.updatesAllowed(context)) throw WifiRequiredException()
                        lastError = e
                        if (index < candidates.lastIndex) {
                            Log.w("UpdateManager", "Primary update download failed (${candidate.url}), falling back to GitHub: ${e.message}")
                        }
                    }
                }

                if (!downloaded) {
                    throw lastError ?: IOException("Download failed")
                }

                if (destFile.exists()) destFile.delete()
                if (!tempFile.renameTo(destFile)) {
                    throw IOException("Failed to save downloaded update file")
                }

                _downloadState.value = UpdateDownloadState.Completed(destFile)

                withContext(Dispatchers.Main) {
                    installApk(destFile)
                }
            } catch (e: CancellationException) {
                if (tempFile.exists()) tempFile.delete()
                _downloadState.value = UpdateDownloadState.Idle
                throw e
            } catch (e: Exception) {
                Log.w("UpdateManager", "Update download failed: ${e.message}")
                if (tempFile.exists()) tempFile.delete()
                _downloadState.value = if (!NetworkAccessPolicy.updatesAllowed(context)) {
                    UpdateDownloadState.Error(WifiRequiredException().message.orEmpty())
                } else {
                    UpdateDownloadState.Error(e.localizedMessage ?: "Download failed", (e as? UpdateApkException)?.issue)
                }
            } finally {
                routeWatcher.cancel()
                activeConnection.getAndSet(null)?.disconnect()
            }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _downloadState.value = UpdateDownloadState.Idle
    }

    fun resetDownloadState() {
        _downloadState.value = UpdateDownloadState.Idle
    }

    /**
     * Checks if the app has permission to install unknown apps (Android 8.0+).
     */
    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    /**
     * Opens system settings to grant unknown apps installation permission for this app.
     */
    fun openInstallSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * Triggers the Android package installer to install the downloaded APK file.
     */
    private fun installApk(file: File) {
        try {
            if (!file.exists() || file.length() == 0L) {
                Toast.makeText(context, "Update file not found", Toast.LENGTH_SHORT).show()
                return
            }

            if (!canInstallPackages()) {
                Toast.makeText(context, "Please allow installing apps from this source", Toast.LENGTH_LONG).show()
                openInstallSettings()
                return
            }

            val apkUri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.provider",
                file
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(context, "Install error: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    internal fun isNewerVersion(current: String, remote: String): Boolean = UpdateFilePolicy.isNewerVersion(current, remote)
}
