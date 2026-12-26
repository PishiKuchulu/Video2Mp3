package com.v2m.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the updater's trust boundaries: redirect-host allowlist (the
 * Anvex 4.11.x lesson — GitHub serves release assets from
 * release-assets.githubusercontent.com), release-URL guard, and the
 * release-selection rules (strict vX.Y.Z, no draft/prerelease, highest
 * newer wins, exact universal APK name, .sha256 sidecar picked up).
 */
class AppUpdateCheckerTest {

    @Test
    fun allowsGithubAndItsReleaseAssetCdnHosts() {
        assertTrue(AppUpdateChecker.isAllowedUpdateRedirectHost("github.com"))
        assertTrue(AppUpdateChecker.isAllowedUpdateRedirectHost("objects.githubusercontent.com"))
        assertTrue(AppUpdateChecker.isAllowedUpdateRedirectHost("release-assets.githubusercontent.com"))
    }

    @Test
    fun rejectsLookalikeAndUnrelatedHosts() {
        assertFalse(
            AppUpdateChecker.isAllowedUpdateRedirectHost(
                "release-assets.githubusercontent.com.evil.example",
            ),
        )
        assertFalse(AppUpdateChecker.isAllowedUpdateRedirectHost("evil-release-assets.githubusercontent.com"))
        assertFalse(AppUpdateChecker.isAllowedUpdateRedirectHost("githubusercontent.com"))
        assertFalse(AppUpdateChecker.isAllowedUpdateRedirectHost("raw.githubusercontent.com"))
        assertFalse(AppUpdateChecker.isAllowedUpdateRedirectHost("github.com.evil.example"))
        assertFalse(AppUpdateChecker.isAllowedUpdateRedirectHost("example.com"))
        assertFalse(AppUpdateChecker.isAllowedUpdateRedirectHost(""))
        assertFalse(AppUpdateChecker.isAllowedUpdateRedirectHost(null))
    }

    @Test
    fun releaseUrlGuardAcceptsOnlyOwnRepoDownloads() {
        assertTrue(
            AppUpdateChecker.isAllowedReleaseUrl(
                "https://github.com/PishiKuchulu/Video2Mp3/releases/download/v1.1.0/Video2Mp3-1.1.0.apk",
            ),
        )
        // Old repo name, other repos, http, lookalike hosts: all refused.
        assertFalse(
            AppUpdateChecker.isAllowedReleaseUrl(
                "https://github.com/PishiKuchulu/f2m/releases/download/v1.1.0/Video2Mp3-1.1.0.apk",
            ),
        )
        assertFalse(
            AppUpdateChecker.isAllowedReleaseUrl(
                "https://github.com/SomeoneElse/Video2Mp3/releases/download/v1.1.0/Video2Mp3-1.1.0.apk",
            ),
        )
        assertFalse(
            AppUpdateChecker.isAllowedReleaseUrl(
                "http://github.com/PishiKuchulu/Video2Mp3/releases/download/v1.1.0/Video2Mp3-1.1.0.apk",
            ),
        )
        assertFalse(
            AppUpdateChecker.isAllowedReleaseUrl(
                "https://github.com.evil.example/PishiKuchulu/Video2Mp3/releases/download/v1.1.0/x.apk",
            ),
        )
        assertFalse(AppUpdateChecker.isAllowedReleaseUrl("not a url"))
        assertFalse(AppUpdateChecker.isAllowedReleaseUrl(""))
    }

    private fun release(
        tag: String,
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: List<AppUpdateChecker.ReleaseAsset> = emptyList(),
    ) = AppUpdateChecker.ReleaseCandidate(tag, draft, prerelease, assets)

    private fun apkAsset(version: String, withSha: Boolean = true): List<AppUpdateChecker.ReleaseAsset> {
        val base = "https://github.com/PishiKuchulu/Video2Mp3/releases/download/v$version"
        val assets = mutableListOf(
            AppUpdateChecker.ReleaseAsset("Video2Mp3-$version.apk", "$base/Video2Mp3-$version.apk", 12_345L),
        )
        if (withSha) {
            assets += AppUpdateChecker.ReleaseAsset(
                "Video2Mp3-$version.apk.sha256",
                "$base/Video2Mp3-$version.apk.sha256",
                90L,
            )
        }
        return assets
    }

    @Test
    fun selectsHighestNewerStrictReleaseWithSidecar() {
        val releases = listOf(
            release("v1.1.0", assets = apkAsset("1.1.0")),
            release("v1.3.0", assets = apkAsset("1.3.0")),
            release("v1.2.0", assets = apkAsset("1.2.0")),
            release("latest", assets = apkAsset("9.9.9")),
        )
        val info = AppUpdateChecker.selectBestUpdate(releases, "1.0.0")
        assertEquals("1.3.0", info?.version)
        assertEquals("v1.3.0", info?.tag)
        assertEquals("Video2Mp3-1.3.0.apk", info?.apkName)
        assertEquals(
            "https://github.com/PishiKuchulu/Video2Mp3/releases/download/v1.3.0/Video2Mp3-1.3.0.apk.sha256",
            info?.sha256Url,
        )
    }

    @Test
    fun skipsDraftPrereleaseAndNonStrictTags() {
        val releases = listOf(
            release("v2.0.0", draft = true, assets = apkAsset("2.0.0")),
            release("v1.9.0", prerelease = true, assets = apkAsset("1.9.0")),
            release("v1.8.0-beta.1", assets = apkAsset("1.8.0")),
            release("1.7.0", assets = apkAsset("1.7.0")),
            release("v1.6.0", assets = apkAsset("1.6.0")),
        )
        assertEquals("1.6.0", AppUpdateChecker.selectBestUpdate(releases, "1.0.0")?.version)
    }

    @Test
    fun returnsNullWhenNothingNewer() {
        val releases = listOf(
            release("v1.0.0", assets = apkAsset("1.0.0")),
            release("v0.9.0", assets = apkAsset("0.9.0")),
        )
        assertNull(AppUpdateChecker.selectBestUpdate(releases, "1.0.0"))
        assertNull(AppUpdateChecker.selectBestUpdate(emptyList(), "1.0.0"))
    }

    @Test
    fun requiresExactUniversalApkNameNeverDebug() {
        val base = "https://github.com/PishiKuchulu/Video2Mp3/releases/download/v1.1.0"
        val debugOnly = listOf(
            release(
                "v1.1.0",
                assets = listOf(
                    AppUpdateChecker.ReleaseAsset("Video2Mp3-1.1.0-debug.apk", "$base/x.apk", 1L),
                    AppUpdateChecker.ReleaseAsset("app-debug.apk", "$base/y.apk", 1L),
                ),
            ),
        )
        assertNull(AppUpdateChecker.selectBestUpdate(debugOnly, "1.0.0"))
    }

    @Test
    fun missingSidecarYieldsNullShaUrlSoDownloadRefuses() {
        val releases = listOf(release("v1.1.0", assets = apkAsset("1.1.0", withSha = false)))
        val info = AppUpdateChecker.selectBestUpdate(releases, "1.0.0")
        assertEquals("1.1.0", info?.version)
        assertNull(info?.sha256Url)
    }

    @Test
    fun newerReleaseWithoutApkDoesNotShadowOlderInstallableOne() {
        val releases = listOf(
            release("v1.2.0", assets = emptyList()),
            release("v1.1.0", assets = apkAsset("1.1.0")),
        )
        assertEquals("1.1.0", AppUpdateChecker.selectBestUpdate(releases, "1.0.0")?.version)
    }
}
