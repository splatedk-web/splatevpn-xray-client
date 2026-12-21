package com.danieldk.splatevpn.data

import java.io.File

internal data class UpdateDownloadCandidate(
    val url: String,
    val expectedSize: Long?,
    val expectedSha256: String,
    val connectTimeoutMs: Int = 15000
)

internal object UpdateFilePolicy {
    const val PRIMARY_RELEASE_API_URL =
        "https://spl-project.cyou/api/releases/android/latest"
    const val FALLBACK_GITHUB_RELEASE_API_URL =
        "https://api.github.com/repos/splatedk-web/splatevpn-xray-client/releases/latest"
    val RELEASE_API_URLS: List<String> = listOf(
        PRIMARY_RELEASE_API_URL,
        FALLBACK_GITHUB_RELEASE_API_URL
    )
    const val PRIMARY_UNIVERSAL_APK_URL =
        "https://spl-project.cyou/downloads/android/universal/SplateVPN-universal.apk"
    const val FOREGROUND_RECHECK_UP_TO_DATE_MS = 6L * 60L * 60L * 1000L
    const val FOREGROUND_RECHECK_RETRY_MS = 15L * 60L * 1000L

    fun shouldRecheckOnForeground(
        lastCheckedAtMs: Long,
        lastResult: UpdateCheckResult?,
        hasAvailableUpdate: Boolean,
        nowMs: Long
    ): Boolean {
        if (hasAvailableUpdate) return false
        if (lastCheckedAtMs <= 0L) return true
        val elapsedMs = (nowMs - lastCheckedAtMs).coerceAtLeast(0L)
        return when (lastResult) {
            is UpdateCheckResult.Available -> false
            UpdateCheckResult.UpToDate -> elapsedMs >= FOREGROUND_RECHECK_UP_TO_DATE_MS
            UpdateCheckResult.Failed, UpdateCheckResult.WifiRequired, null -> elapsedMs >= FOREGROUND_RECHECK_RETRY_MS
        }
    }

    fun githubFallbackAssetUrl(tagName: String, assetName: String?, currentDownloadUrl: String): String? {
        val host = runCatching { java.net.URI(currentDownloadUrl).host }.getOrNull()
        if (host?.equals("github.com", ignoreCase = true) == true) return null
        val cleanTag = tagName.trim().takeIf {
            it.isNotEmpty() && it.none { ch -> ch.isISOControl() || ch in "/\\?#" }
        } ?: return null
        val cleanAsset = assetName?.trim()?.takeIf {
            it.endsWith(".apk", ignoreCase = true) && it.none { ch -> ch.isISOControl() || ch in "/\\?#" }
        } ?: return null
        return "https://github.com/splatedk-web/splatevpn-xray-client/releases/download/$cleanTag/$cleanAsset"
    }

    fun githubFallbackAssetUrls(tagName: String, assetName: String?, currentDownloadUrl: String): List<String> = buildList {
        val primary = githubFallbackAssetUrl(tagName, assetName, currentDownloadUrl) ?: return@buildList
        add(primary)
        val cleanTag = tagName.trim()
        val cleanVersion = cleanTag.removePrefix("v").removePrefix("V")
        val cleanAsset = assetName?.trim().orEmpty()
        if (cleanVersion.isNotEmpty() &&
            cleanAsset.startsWith("SplateVPN-", ignoreCase = true) &&
            !cleanAsset.contains("-$cleanVersion-", ignoreCase = true)
        ) {
            val suffix = cleanAsset.substring("SplateVPN-".length)
            val versionedName = "SplateVPN-$cleanVersion-$suffix"
            githubFallbackAssetUrl(cleanTag, versionedName, currentDownloadUrl)?.let {
                if (it != primary) add(it)
            }
        }
    }

    fun downloadCandidates(info: UpdateInfo): List<UpdateDownloadCandidate> = buildList {
        val digest = info.apkSha256?.takeIf { it.matches(Regex("[a-fA-F0-9]{64}")) } ?: return@buildList
        val urls = (listOfNotNull(info.downloadUrl, info.fallbackDownloadUrl) + info.extraFallbackDownloadUrls)
            .filter { it.isNotBlank() }
            .distinct()
        for (url in urls) {
            add(UpdateDownloadCandidate(url, info.apkSize, digest.lowercase()))
        }
    }

    fun stagedApk(destination: File): File = File(destination.parentFile, ".${destination.name}.download.apk")

    fun sha256FromAsset(digest: String?): String? =
        digest?.removePrefix("sha256:")?.takeIf {
            digest.startsWith("sha256:") && it.matches(Regex("[0-9a-fA-F]{64}"))
        }?.lowercase()

    fun hasMatchingCertificate(installed: List<ByteArray>, downloaded: List<ByteArray>): Boolean =
        installed.any { current -> downloaded.any { it.isNotEmpty() && current.contentEquals(it) } }

    fun matchesApk(expectedPackage: String, expectedVersion: String, actualPackage: String?, actualVersion: String?): Boolean {
        fun normalized(version: String?): String? = version?.trim()?.removePrefix("v")
            ?.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}")) }
        val version = normalized(expectedVersion) ?: return false
        return expectedPackage.isNotBlank() && actualPackage == expectedPackage && normalized(actualVersion) == version
    }

    fun cachedApk(directory: File, version: String, assetName: String?): File {
        require(version.matches(Regex("[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}"))) { "Invalid update version" }
        val asset = assetName?.takeIf(String::isNotBlank) ?: "app.apk"
        require(asset.length <= 160 && asset.endsWith(".apk", ignoreCase = true) &&
            asset.none { it.isISOControl() || it in "/\\:" }) { "Invalid update filename" }
        // Release assets often keep the same basename across versions.
        val file = File(directory, "splatevpn_${version}_$asset")
        require(file.canonicalFile.parentFile == directory.canonicalFile) { "Update file is outside its cache directory" }
        return file
    }

    fun isTrustedReleaseHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase()?.removeSuffix(".") ?: return false
        return normalized == "github.com" || normalized == "spl-project.cyou"
    }

    fun isTrustedDownloadHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase()?.removeSuffix(".") ?: return false
        return normalized == "spl-project.cyou" ||
            normalized.endsWith(".spl-project.cyou") ||
            normalized == "github.com" ||
            normalized.endsWith(".github.com") ||
            normalized == "githubusercontent.com" ||
            normalized.endsWith(".githubusercontent.com")
    }

    fun isNewerVersion(current: String, remote: String): Boolean {
        fun parse(v: String): List<Long> {
            val clean = v.trim().let {
                if (it.startsWith("v", ignoreCase = true)) it.substring(1) else it
            }.substringBefore("-").substringBefore("+")
            return clean.split(".")
                .map { segment -> segment.takeWhile { it.isDigit() }.toLongOrNull() ?: 0L }
        }

        val currParts = parse(current)
        val remoteParts = parse(remote)
        val maxLen = maxOf(currParts.size, remoteParts.size)

        for (i in 0 until maxLen) {
            val c = currParts.getOrElse(i) { 0L }
            val r = remoteParts.getOrElse(i) { 0L }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }
}
