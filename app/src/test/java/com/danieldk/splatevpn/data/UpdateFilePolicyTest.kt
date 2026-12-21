package com.danieldk.splatevpn.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UpdateFilePolicyTest {
    @Test fun releaseDigestAndStagedPathAreValidated() {
        val digest = "ABCDEF".repeat(10) + "1234"
        assertEquals(digest.lowercase(), UpdateFilePolicy.sha256FromAsset("sha256:$digest"))
        assertNull(UpdateFilePolicy.sha256FromAsset(digest))
        assertNull(UpdateFilePolicy.sha256FromAsset("sha256:short"))
        val target = File("updates", "splatevpn_1.3.0_release.APK")
        val staged = UpdateFilePolicy.stagedApk(target)
        assertEquals(target.parentFile, staged.parentFile)
        assertTrue(staged.name.endsWith(".apk"))
        assertNotEquals(target, staged)
    }
    @Test fun updateCertificatesMustBePresentAndMatchInstalledSigningHistory() {
        val known = byteArrayOf(1, 2, 3)
        val other = byteArrayOf(4, 5, 6)
        assertTrue(UpdateFilePolicy.hasMatchingCertificate(listOf(known), listOf(known.copyOf())))
        assertTrue(UpdateFilePolicy.hasMatchingCertificate(listOf(other, known), listOf(known)))
        assertFalse(UpdateFilePolicy.hasMatchingCertificate(emptyList(), listOf(known)))
        assertFalse(UpdateFilePolicy.hasMatchingCertificate(listOf(known), emptyList()))
        assertFalse(UpdateFilePolicy.hasMatchingCertificate(emptyList(), emptyList()))
        assertFalse(UpdateFilePolicy.hasMatchingCertificate(listOf(byteArrayOf()), listOf(byteArrayOf())))
        assertFalse(UpdateFilePolicy.hasMatchingCertificate(listOf(known), listOf(other)))
    }

    @Test fun apkIdentityMustMatchTheRequestedReleaseRatherThanOnlyItsFilename() {
        val app = "com.example.vpn"
        assertTrue(UpdateFilePolicy.matchesApk(app, "1.2.7", app, "1.2.7"))
        assertTrue(UpdateFilePolicy.matchesApk(app, "v1.2.7", app, "1.2.7"))
        assertTrue(UpdateFilePolicy.matchesApk(app, "1.2.7", app, "v1.2.7"))
        for (version in listOf(null, "", "1.2.6", "1.2.70", "1.2.7-rc.1", "1.2.7-core-compare")) {
            assertFalse("Unexpected APK version: $version", UpdateFilePolicy.matchesApk(app, "1.2.7", app, version))
        }
        assertFalse(UpdateFilePolicy.matchesApk(app, "1.2.7", "com.other.vpn", "1.2.7"))
        assertFalse(UpdateFilePolicy.matchesApk(app, "1.2.7", null, null))
        assertFalse(UpdateFilePolicy.matchesApk(app, "", app, ""))
    }

    @Test fun identicalAssetNamesDoNotReuseAnOlderRelease() {
        val directory = Files.createTempDirectory("update-cache").toFile()
        try {
            val old = UpdateFilePolicy.cachedApk(directory, "1.2.6", "app-universal-release.apk")
            old.writeText("already downloaded")
            val next = UpdateFilePolicy.cachedApk(directory, "1.2.7", "app-universal-release.apk")
            assertNotEquals(old, next)
            assertFalse(next.exists())
            assertEquals(old, UpdateFilePolicy.cachedApk(directory, "1.2.6", "app-universal-release.apk"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun defaultAndSplitAssetsStayInsideTheCache() {
        val directory = File(System.getProperty("java.io.tmpdir"), "update-cache-policy")
        for (asset in listOf(null, "", "app-arm64-v8a.apk", "Splate VPN (universal).apk")) {
            val file = UpdateFilePolicy.cachedApk(directory, "1.2.7-rc.1+build2", asset)
            assertEquals(directory.canonicalFile, file.canonicalFile.parentFile)
            assertTrue(file.name.endsWith(".apk"))
        }
    }

    @Test fun remoteMetadataCannotChooseAPathOutsideTheCache() {
        val directory = File(System.getProperty("java.io.tmpdir"), "update-cache-policy")
        for (asset in listOf("../other.apk", "..\\other.apk", "/tmp/other.apk", "C:\\other.apk", "bad\u0000.apk", "file.zip")) {
            assertTrue(asset, runCatching { UpdateFilePolicy.cachedApk(directory, "1.2.7", asset) }.isFailure)
        }
        for (version in listOf("../1.2.7", "..\\1.2.7", "v1\n", "", "x".repeat(65))) {
            assertTrue(version, runCatching { UpdateFilePolicy.cachedApk(directory, version, "app.apk") }.isFailure)
        }
    }

    @Test fun releaseAndDownloadHostAllowlistsRejectUntrustedDomains() {
        assertTrue(UpdateFilePolicy.isTrustedReleaseHost("github.com"))
        assertTrue(UpdateFilePolicy.isTrustedReleaseHost("GITHUB.COM"))
        assertTrue(UpdateFilePolicy.isTrustedReleaseHost("spl-project.cyou"))
        assertTrue(UpdateFilePolicy.isTrustedReleaseHost("SPL-PROJECT.CYOU"))
        assertFalse(UpdateFilePolicy.isTrustedReleaseHost("objects.githubusercontent.com"))
        assertFalse(UpdateFilePolicy.isTrustedReleaseHost("evil-github.com"))
        assertFalse(UpdateFilePolicy.isTrustedReleaseHost("github.com.evil.tld"))
        assertFalse(UpdateFilePolicy.isTrustedReleaseHost("spl-project.cyou.evil.tld"))
        assertFalse(UpdateFilePolicy.isTrustedReleaseHost(null))

        assertTrue(UpdateFilePolicy.isTrustedDownloadHost("spl-project.cyou"))
        assertTrue(UpdateFilePolicy.isTrustedDownloadHost("SPL-PROJECT.CYOU"))
        assertTrue(UpdateFilePolicy.isTrustedDownloadHost("cdn.spl-project.cyou"))
        assertTrue(UpdateFilePolicy.isTrustedDownloadHost("github.com"))
        assertTrue(UpdateFilePolicy.isTrustedDownloadHost("objects.githubusercontent.com"))
        assertTrue(UpdateFilePolicy.isTrustedDownloadHost("release-assets.githubusercontent.com"))
        assertFalse(UpdateFilePolicy.isTrustedDownloadHost("evil.com"))
        assertFalse(UpdateFilePolicy.isTrustedDownloadHost("evilspl-project.cyou"))
        assertFalse(UpdateFilePolicy.isTrustedDownloadHost("spl-project.cyou.evil.tld"))
        assertFalse(UpdateFilePolicy.isTrustedDownloadHost("evilgithub.com"))
        assertFalse(UpdateFilePolicy.isTrustedDownloadHost("githubusercontent.com.evil.tld"))
        assertFalse(UpdateFilePolicy.isTrustedDownloadHost(""))
    }

    @Test fun downloadCandidatesOnlyUseAssetsWithTheSelectedDigest() {
        val githubUrl = "https://github.com/splatedk-web/splatevpn-xray-client/releases/download/1.3.3/SplateVPN-1.3.3-arm64-v8a.apk"
        val digest = "a".repeat(64)
        val info = UpdateInfo(
            version = "1.3.3",
            changelog = "Fix",
            downloadUrl = githubUrl,
            releaseUrl = "https://github.com/splatedk-web/splatevpn-xray-client/releases/tag/1.3.3",
            isDirectApk = true,
            apkFileName = "SplateVPN-1.3.3-arm64-v8a.apk",
            apkSize = 42_000_000L,
            apkSha256 = digest
        )

        val candidates = UpdateFilePolicy.downloadCandidates(info)
        assertEquals(1, candidates.size)
        assertEquals(githubUrl, candidates.single().url)
        assertEquals(42_000_000L, candidates.single().expectedSize)
        assertEquals(digest, candidates.single().expectedSha256)
        assertTrue(UpdateFilePolicy.downloadCandidates(info.copy(apkSha256 = null)).isEmpty())
    }

    @Test fun releaseCheckPrioritizesSplProjectEndpointBeforeGithubFallback() {
        assertEquals(
            listOf(
                "https://spl-project.cyou/api/releases/android/latest",
                "https://api.github.com/repos/splatedk-web/splatevpn-xray-client/releases/latest"
            ),
            UpdateFilePolicy.RELEASE_API_URLS
        )
    }

    @Test fun splProjectApiMetadataBuildsGithubFallbackDownloadCandidate() {
        val mirrorAbiUrl = "https://spl-project.cyou/downloads/android/arm64-v8a/SplateVPN-1.3.4-arm64-v8a.apk"
        val githubFallback = UpdateFilePolicy.githubFallbackAssetUrl(
            tagName = "1.3.4",
            assetName = "SplateVPN-1.3.4-arm64-v8a.apk",
            currentDownloadUrl = mirrorAbiUrl
        )
        assertEquals(
            "https://github.com/splatedk-web/splatevpn-xray-client/releases/download/1.3.4/SplateVPN-1.3.4-arm64-v8a.apk",
            githubFallback
        )
        assertNull(
            UpdateFilePolicy.githubFallbackAssetUrl(
                tagName = "1.3.4",
                assetName = "SplateVPN-1.3.4-arm64-v8a.apk",
                currentDownloadUrl = githubFallback!!
            )
        )
        assertNull(UpdateFilePolicy.githubFallbackAssetUrl("../1.3.4", "app.apk", mirrorAbiUrl))
        assertNull(UpdateFilePolicy.githubFallbackAssetUrl("1.3.4", "app.zip", mirrorAbiUrl))

        val digest = "b".repeat(64)
        val info = UpdateInfo(
            version = "1.3.4",
            changelog = "Changelog",
            downloadUrl = mirrorAbiUrl,
            releaseUrl = "https://spl-project.cyou/releases/1.3.4",
            isDirectApk = true,
            apkFileName = "SplateVPN-1.3.4-arm64-v8a.apk",
            apkSize = 44_000_000L,
            apkSha256 = digest,
            fallbackDownloadUrl = githubFallback
        )

        val candidates = UpdateFilePolicy.downloadCandidates(info)
        assertEquals(listOf(mirrorAbiUrl, githubFallback), candidates.map { it.url })
        assertTrue(candidates.all { it.expectedSize == info.apkSize && it.expectedSha256 == digest })
    }

    @Test fun primaryUniversalDownloadFromMirrorKeepsIntegrityAndAddsGithubFallback() {
        val digest = "c".repeat(64)
        val githubUniversal = "https://github.com/splatedk-web/splatevpn-xray-client/releases/download/1.3.4/SplateVPN-universal.apk"
        val info = UpdateInfo(
            version = "1.3.4",
            changelog = "Changelog",
            downloadUrl = UpdateFilePolicy.PRIMARY_UNIVERSAL_APK_URL,
            releaseUrl = "https://github.com/splatedk-web/splatevpn-xray-client/releases/tag/1.3.4",
            isDirectApk = true,
            apkFileName = "SplateVPN-universal.apk",
            apkSize = 55_000_000L,
            apkSha256 = digest,
            fallbackDownloadUrl = githubUniversal
        )

        val candidates = UpdateFilePolicy.downloadCandidates(info)
        assertEquals(2, candidates.size)
        assertEquals(UpdateFilePolicy.PRIMARY_UNIVERSAL_APK_URL, candidates[0].url)
        assertEquals(55_000_000L, candidates[0].expectedSize)
        assertEquals(digest, candidates[0].expectedSha256)

        assertEquals(githubUniversal, candidates[1].url)
        assertEquals(55_000_000L, candidates[1].expectedSize)
        assertEquals(digest, candidates[1].expectedSha256)
    }

    @Test fun unversionedMirrorAssetAddsVersionedGithubFallbackCandidate() {
        val mirrorUrl = "https://spl-project.cyou/downloads/android/arm64-v8a/SplateVPN-arm64-v8a.apk"
        val fallbacks = UpdateFilePolicy.githubFallbackAssetUrls(
            tagName = "1.3.4",
            assetName = "SplateVPN-arm64-v8a.apk",
            currentDownloadUrl = mirrorUrl
        )
        assertEquals(
            listOf(
                "https://github.com/splatedk-web/splatevpn-xray-client/releases/download/1.3.4/SplateVPN-arm64-v8a.apk",
                "https://github.com/splatedk-web/splatevpn-xray-client/releases/download/1.3.4/SplateVPN-1.3.4-arm64-v8a.apk"
            ),
            fallbacks
        )
        val versionedFallbacks = UpdateFilePolicy.githubFallbackAssetUrls(
            tagName = "1.3.4",
            assetName = "SplateVPN-1.3.4-arm64-v8a.apk",
            currentDownloadUrl = mirrorUrl
        )
        assertEquals(
            listOf("https://github.com/splatedk-web/splatevpn-xray-client/releases/download/1.3.4/SplateVPN-1.3.4-arm64-v8a.apk"),
            versionedFallbacks
        )
    }

    @Test fun foregroundRecheckRespectsThrottleIntervalsAndAvailableState() {
        val t0 = 1_000_000_000L
        assertTrue(UpdateFilePolicy.shouldRecheckOnForeground(0L, null, hasAvailableUpdate = false, nowMs = t0))
        assertFalse(UpdateFilePolicy.shouldRecheckOnForeground(0L, null, hasAvailableUpdate = true, nowMs = t0))

        assertFalse(
            UpdateFilePolicy.shouldRecheckOnForeground(
                lastCheckedAtMs = t0,
                lastResult = UpdateCheckResult.UpToDate,
                hasAvailableUpdate = false,
                nowMs = t0 + UpdateFilePolicy.FOREGROUND_RECHECK_UP_TO_DATE_MS - 1
            )
        )
        assertTrue(
            UpdateFilePolicy.shouldRecheckOnForeground(
                lastCheckedAtMs = t0,
                lastResult = UpdateCheckResult.UpToDate,
                hasAvailableUpdate = false,
                nowMs = t0 + UpdateFilePolicy.FOREGROUND_RECHECK_UP_TO_DATE_MS
            )
        )

        assertFalse(
            UpdateFilePolicy.shouldRecheckOnForeground(
                lastCheckedAtMs = t0,
                lastResult = UpdateCheckResult.Failed,
                hasAvailableUpdate = false,
                nowMs = t0 + UpdateFilePolicy.FOREGROUND_RECHECK_RETRY_MS - 1
            )
        )
        assertTrue(
            UpdateFilePolicy.shouldRecheckOnForeground(
                lastCheckedAtMs = t0,
                lastResult = UpdateCheckResult.Failed,
                hasAvailableUpdate = false,
                nowMs = t0 + UpdateFilePolicy.FOREGROUND_RECHECK_RETRY_MS
            )
        )
        assertTrue(
            UpdateFilePolicy.shouldRecheckOnForeground(
                lastCheckedAtMs = t0,
                lastResult = UpdateCheckResult.WifiRequired,
                hasAvailableUpdate = false,
                nowMs = t0 + UpdateFilePolicy.FOREGROUND_RECHECK_RETRY_MS
            )
        )
    }
}
