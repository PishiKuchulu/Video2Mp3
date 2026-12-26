package com.v2m.app.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/** A newer signed release published on GitHub, with its universal APK. */
data class AppUpdateInfo(
    val version: String,
    val tag: String,
    val apkName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    /** The release's published `<apk>.sha256` asset, when present.
     * Mandatory at download time: without it the update is refused. */
    val sha256Url: String? = null,
    /** The expected hash value, fetched best-effort so the update
     * dialog can display it for out-of-band comparison. */
    val expectedSha256: String? = null,
)

/**
 * In-app update check against this app's own distribution channel —
 * the versioned GitHub releases of PishiKuchulu/Video2Mp3. Deliberately
 * NOT the `/releases/latest` endpoint: a rolling debug release could
 * shadow a versioned release, so the list is scanned for strict
 * `vX.Y.Z` tags and the highest newer one wins. Only the exact
 * universal asset `Video2Mp3-<version>.apk` is accepted (never a debug
 * APK). No token needed (public repo), no data leaves the device
 * beyond the request itself. Ported from Anvex's AppUpdateChecker,
 * keeping its security properties.
 */
object AppUpdateChecker {

    private const val RELEASES_URL =
        "https://api.github.com/repos/PishiKuchulu/Video2Mp3/releases?per_page=20"
    private const val USER_AGENT = "Video2Mp3-Updater"
    private val STRICT_TAG = Regex("""^v\d+\.\d+\.\d+$""")

    /** Plain-data view of one release, so selection logic is JVM-testable
     * without org.json (local unit tests stub the Android JSON classes). */
    internal data class ReleaseAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
    )

    internal data class ReleaseCandidate(
        val tag: String,
        val draft: Boolean,
        val prerelease: Boolean,
        val assets: List<ReleaseAsset>,
    )

    /**
     * The only hosts a release-download redirect may land on: github.com
     * itself (no redirect) and GitHub's release-asset CDN hosts — today
     * release-assets.githubusercontent.com serves every release asset;
     * objects… is the legacy host. Exact matches only, so lookalike
     * suffix domains fail. (Anvex's 4.11.x updater omitted
     * release-assets… and so refused every real download — this set is
     * pinned by AppUpdateCheckerTest.)
     */
    internal fun isAllowedUpdateRedirectHost(host: String?): Boolean =
        host == "github.com" ||
            host == "objects.githubusercontent.com" ||
            host == "release-assets.githubusercontent.com"

    /**
     * The download URL must be one of this app's own release assets.
     * The release list comes from api.github.com, but its
     * `browser_download_url` fields are data, not trust — a tampered or
     * mirrored listing must not redirect the updater to an arbitrary
     * host or repository.
     */
    internal fun isAllowedReleaseUrl(url: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        return u.protocol == "https" && u.host == "github.com" &&
            u.path.startsWith("/PishiKuchulu/Video2Mp3/releases/download/")
    }

    private fun requireVideo2Mp3ReleaseUrl(url: String) {
        require(isAllowedReleaseUrl(url)) { "Unexpected update URL host or path: $url" }
    }

    /**
     * Fetch the expected SHA-256 text for [info] (best-effort; null on
     * any failure). The URL passes the same release-URL guard the
     * download itself uses, and the value is shape-validated.
     */
    suspend fun fetchExpectedSha256(info: AppUpdateInfo): String? = withContext(Dispatchers.IO) {
        val url = info.sha256Url?.takeIf { it.isNotBlank() } ?: return@withContext null
        runCatching {
            requireVideo2Mp3ReleaseUrl(url)
            httpGet(url).trim().split(Regex("\\s+")).firstOrNull()?.lowercase()
                ?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
        }.getOrNull()
    }

    /** The newest release strictly newer than [currentVersion], or null. */
    suspend fun fetchLatestNewerThan(currentVersion: String): AppUpdateInfo? =
        withContext(Dispatchers.IO) {
            val releases = JSONArray(httpGet(RELEASES_URL))
            val candidates = buildList {
                for (i in 0 until releases.length()) {
                    val rel = releases.optJSONObject(i) ?: continue
                    val assetsJson = rel.optJSONArray("assets")
                    val assets = buildList {
                        if (assetsJson != null) {
                            for (j in 0 until assetsJson.length()) {
                                val asset = assetsJson.optJSONObject(j) ?: continue
                                add(
                                    ReleaseAsset(
                                        name = asset.optString("name"),
                                        downloadUrl = asset.optString("browser_download_url"),
                                        sizeBytes = asset.optLong("size"),
                                    ),
                                )
                            }
                        }
                    }
                    add(
                        ReleaseCandidate(
                            tag = rel.optString("tag_name"),
                            draft = rel.optBoolean("draft"),
                            prerelease = rel.optBoolean("prerelease"),
                            assets = assets,
                        ),
                    )
                }
            }
            selectBestUpdate(candidates, currentVersion)
        }

    /**
     * Pure selection: strict `vX.Y.Z` tags only, drafts/prereleases
     * skipped, highest version strictly newer than [currentVersion]
     * wins, and only a release carrying the exact universal APK
     * `Video2Mp3-<version>.apk` counts (a newer release without it does
     * not shadow an older installable one).
     */
    internal fun selectBestUpdate(
        releases: List<ReleaseCandidate>,
        currentVersion: String,
    ): AppUpdateInfo? {
        var best: AppUpdateInfo? = null
        for (rel in releases) {
            if (rel.draft || rel.prerelease) continue
            if (!STRICT_TAG.matches(rel.tag)) continue
            val version = VersionNumbers.parse(rel.tag)?.joinToString(".") ?: continue
            if (!VersionNumbers.isNewer(version, currentVersion)) continue
            val current = best
            if (current != null && !VersionNumbers.isNewer(version, current.version)) continue
            val apkName = "Video2Mp3-$version.apk"
            val asset = rel.assets.firstOrNull { it.name == apkName } ?: continue
            val shaAsset = rel.assets.firstOrNull { it.name == "$apkName.sha256" }
            best = AppUpdateInfo(
                version = version,
                tag = rel.tag,
                apkName = asset.name,
                downloadUrl = asset.downloadUrl,
                sizeBytes = asset.sizeBytes,
                sha256Url = shaAsset?.downloadUrl?.takeIf { it.isNotBlank() },
            )
        }
        return best
    }

    /**
     * Downloads [url] to [dest] (via a `.part` sibling, renamed on
     * success), reporting (downloaded, total) progress. Cancellation
     * lands between chunks; a cancelled or failed attempt only leaves
     * the `.part` file, which the caller removes.
     *
     * The checksum is MANDATORY (a release without a published
     * `.sha256` asset is refused — every signed Video2Mp3 release
     * ships one), both URLs must be Video2Mp3 release-download URLs,
     * and the hash is computed in the same pass as the download.
     */
    suspend fun download(
        url: String,
        dest: File,
        sha256Url: String? = null,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ) {
        requireVideo2Mp3ReleaseUrl(url)
        require(!sha256Url.isNullOrBlank()) { "Update has no published checksum — refusing to install." }
        requireVideo2Mp3ReleaseUrl(sha256Url)
        withContext(Dispatchers.IO) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 30_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/octet-stream")
            }
            try {
                val code = conn.responseCode
                check(code in 200..299) { "Download failed (HTTP $code)" }
                // Redirects from github.com release downloads land on
                // GitHub's asset CDN (release-assets.githubusercontent.com
                // today); anything outside the allowlist is suspect.
                val finalHost = conn.url.host
                check(isAllowedUpdateRedirectHost(finalHost)) {
                    "Update download redirected to an unexpected host: $finalHost"
                }
                val total = conn.contentLengthLong
                dest.parentFile?.mkdirs()
                val part = File(dest.parentFile, dest.name + ".part")
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var downloaded = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            downloaded += n
                            onProgress(downloaded, if (total > 0) total else downloaded)
                        }
                        // A truncated download must never be renamed
                        // into place and handed to the installer.
                        // Completeness comes from the same pass's counter.
                        if (total > 0) {
                            check(downloaded == total) { "Download incomplete ($downloaded of $total bytes)." }
                        }
                    }
                }
                val expected = httpGet(sha256Url).trim().split(Regex("\\s+")).firstOrNull()?.lowercase()
                check(!expected.isNullOrBlank() && expected.matches(Regex("[0-9a-f]{64}"))) {
                    "Could not read a valid update checksum."
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                check(actual == expected) { "Update checksum mismatch — refusing to install a corrupted or tampered file." }
                if (dest.exists()) dest.delete()
                check(part.renameTo(dest)) { "Could not finalize the downloaded update" }
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Android itself verifies the installer signature, but only against
     * the INSTALLED app's key at install time — and for a debug build
     * that check is meaningless (public debug key). Compare the
     * downloaded APK's signers with the running app's signers BEFORE
     * firing the installer, so a mismatched APK never reaches it.
     * Returns false (refuse) when either side's signers cannot be read.
     */
    fun verifySameSigner(context: Context, apkFile: File): Boolean {
        return runCatching {
            val pm = context.packageManager
            // GET_SIGNING_CERTIFICATES exists only from API 28; older
            // devices use the (deprecated) GET_SIGNATURES path.
            @Suppress("DEPRECATION")
            val flag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, flag)
                ?: return false
            val archiveCerts = signerCertBytes(archive)
            val installed = pm.getPackageInfo(context.packageName, flag)
            val installedCerts = signerCertBytes(installed)
            archiveCerts.isNotEmpty() && archiveCerts == installedCerts
        }.getOrDefault(false)
    }

    private fun signerCertBytes(info: android.content.pm.PackageInfo): Set<List<Byte>> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signers = info.signingInfo?.apkContentsSigners
            if (!signers.isNullOrEmpty()) return signers.map { it.toByteArray().toList() }.toSet()
        }
        @Suppress("DEPRECATION")
        val legacy = info.signatures
        if (!legacy.isNullOrEmpty()) return legacy.map { it.toByteArray().toList() }.toSet()
        return emptySet()
    }

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            val code = conn.responseCode
            check(code in 200..299) { "Update check failed (HTTP $code)" }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
