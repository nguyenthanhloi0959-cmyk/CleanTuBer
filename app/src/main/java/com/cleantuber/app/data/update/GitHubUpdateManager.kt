package com.cleantuber.app.data.update

import android.content.Context
import com.cleantuber.app.BuildConfig
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.Path
import java.util.concurrent.TimeUnit

data class GitHubAssetDto(
    @SerializedName("name") val name: String = "",
    @SerializedName("size") val size: Long = 0L,
    @SerializedName("browser_download_url") val browserDownloadUrl: String = ""
)

data class GitHubReleaseDto(
    @SerializedName("tag_name") val tagName: String = "",
    @SerializedName("name") val name: String? = null,
    @SerializedName("body") val body: String? = null,
    @SerializedName("html_url") val htmlUrl: String = "",
    @SerializedName("assets") val assets: List<GitHubAssetDto> = emptyList()
)

data class AppUpdateInfo(
    val versionName: String,
    val releaseTitle: String,
    val changelog: String,
    val apkName: String,
    val apkSizeBytes: Long,
    val apkDownloadUrl: String,
    val releasePageUrl: String
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val info: AppUpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Unavailable(val reason: String) : UpdateCheckResult
}

private interface GitHubReleasesApi {
    @Headers(
        "Accept: application/vnd.github+json",
        "User-Agent: CleanTuber-Android"
    )
    @GET("repos/{owner}/{repo}/releases/latest")
    suspend fun getLatestRelease(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): retrofit2.Response<GitHubReleaseDto>
}

/**
 * Checks GitHub Releases for newer APK versions using Semantic Versioning.
 * Designed for smooth, zero-jank startup:
 * - Uses a fast-timeout client clone so slow networks never stall UI or video connections.
 * - Supports HTTP ETag caching (304 Not Modified) and falls back to the GitHub web redirect
 *   when shared IPs hit the REST API 60 req/hr rate limit.
 */
class GitHubUpdateManager(
    okHttpClient: OkHttpClient,
    context: Context? = null
) {

    private val updateHttpClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val noRedirectClient: OkHttpClient = updateHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val prefs = context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile private var lastCheckElapsedMs: Long = 0L
    @Volatile private var lastKnownResult: UpdateCheckResult? = null

    private val api: GitHubReleasesApi = Retrofit.Builder()
        .baseUrl(GITHUB_API_BASE_URL)
        .client(updateHttpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(GitHubReleasesApi::class.java)

    /**
     * Silent background check executed after the first frame / splash animation finishes.
     * Throttles repeat checks within [minIntervalMs] when returning from background,
     * while always running on a fresh cold launch.
     */
    suspend fun checkForUpdateSilently(
        force: Boolean = false,
        minIntervalMs: Long = AUTO_CHECK_MIN_INTERVAL_MS
    ): AppUpdateInfo? {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && lastCheckElapsedMs > 0L && now - lastCheckElapsedMs < minIntervalMs) {
            return (lastKnownResult as? UpdateCheckResult.UpdateAvailable)?.info
        }
        return when (val result = checkForUpdate()) {
            is UpdateCheckResult.UpdateAvailable -> result.info
            else -> null
        }
    }

    /**
     * Explicit update check returning structured status for manual UI triggers.
     */
    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val currentVersion = normalizeVersion(BuildConfig.VERSION_NAME)
        if (currentVersion.isBlank()) {
            return@withContext UpdateCheckResult.Unavailable("Phiên bản hiện tại không hợp lệ.")
        }

        val result = runCatching {
            val cachedEtag = prefs?.getString(KEY_ETAG, null)
            val response = api.getLatestRelease(GITHUB_OWNER, GITHUB_REPO, cachedEtag)
            when {
                response.code() == 304 -> {
                    val cachedTag = prefs?.getString(KEY_LATEST_TAG, "").orEmpty()
                    val remoteVersion = normalizeVersion(cachedTag)
                    if (remoteVersion.isNotBlank() && isNewerVersion(remoteVersion, currentVersion)) {
                        UpdateCheckResult.UpdateAvailable(
                            buildCachedUpdateInfo(remoteVersion, cachedTag)
                        )
                    } else {
                        UpdateCheckResult.UpToDate
                    }
                }
                response.isSuccessful -> {
                    val release = response.body()
                        ?: return@runCatching UpdateCheckResult.Unavailable("Phản hồi cập nhật rỗng.")
                    val etag = response.headers()["ETag"]
                    val remoteVersion = normalizeVersion(release.tagName)
                    if (remoteVersion.isBlank()) {
                        return@runCatching UpdateCheckResult.Unavailable("Tag phiên bản GitHub không hợp lệ.")
                    }
                    prefs?.edit()?.apply {
                        if (!etag.isNullOrBlank()) putString(KEY_ETAG, etag)
                        putString(KEY_LATEST_TAG, release.tagName)
                        putString(KEY_LATEST_TITLE, release.name.orEmpty())
                        putString(KEY_LATEST_BODY, release.body.orEmpty())
                        val firstApk = release.assets.firstOrNull {
                            it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank()
                        }
                        if (firstApk != null) {
                            putString(KEY_LATEST_APK_NAME, firstApk.name)
                            putLong(KEY_LATEST_APK_SIZE, firstApk.size)
                            putString(KEY_LATEST_APK_URL, firstApk.browserDownloadUrl)
                        }
                        putString(KEY_LATEST_PAGE_URL, release.htmlUrl)
                    }?.apply()

                    if (!isNewerVersion(remoteVersion, currentVersion)) {
                        return@runCatching UpdateCheckResult.UpToDate
                    }

                    val apkAsset = release.assets.firstOrNull { asset ->
                        asset.name.endsWith(".apk", ignoreCase = true) &&
                            asset.browserDownloadUrl.isNotBlank()
                    } ?: return@runCatching UpdateCheckResult.Unavailable(
                        "Bản phát hành v$remoteVersion chưa có tệp APK đính kèm."
                    )

                    val releasePageUrl = release.htmlUrl
                        .takeIf { it.startsWith("https://github.com/", ignoreCase = true) }
                        ?: "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/tag/${release.tagName}"

                    UpdateCheckResult.UpdateAvailable(
                        AppUpdateInfo(
                            versionName = remoteVersion,
                            releaseTitle = release.name?.takeIf { it.isNotBlank() } ?: "v$remoteVersion",
                            changelog = release.body?.takeIf { it.isNotBlank() }
                                ?: "Cải thiện hiệu năng và sửa lỗi.",
                            apkName = apkAsset.name,
                            apkSizeBytes = apkAsset.size,
                            apkDownloadUrl = apkAsset.browserDownloadUrl,
                            releasePageUrl = releasePageUrl
                        )
                    )
                }
                response.code() == 403 || response.code() == 429 -> {
                    // Fallback to GitHub web redirect (not subject to REST API 60 req/hr IP cap).
                    checkViaWebRedirect(currentVersion)
                        ?: UpdateCheckResult.Unavailable("Tạm thời đạt giới hạn GitHub API (${response.code()}).")
                }
                else -> {
                    UpdateCheckResult.Unavailable("GitHub HTTP ${response.code()}")
                }
            }
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            checkViaWebRedirect(currentVersion)
                ?: UpdateCheckResult.Unavailable(err.message ?: "Không thể kiểm tra cập nhật")
        }

        lastCheckElapsedMs = android.os.SystemClock.elapsedRealtime()
        lastKnownResult = result
        result
    }

    private fun checkViaWebRedirect(currentVersion: String): UpdateCheckResult? {
        val request = Request.Builder()
            .url("https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest")
            .header("User-Agent", "CleanTuber-Android")
            .get()
            .build()
        return runCatching {
            noRedirectClient.newCall(request).execute().use { resp ->
                if (resp.code !in 300..399) return@use null
                val location = resp.header("Location").orEmpty()
                val rawTag = location.substringAfter("/releases/tag/", "").substringBefore("?").trim()
                val remoteVersion = normalizeVersion(rawTag)
                if (remoteVersion.isBlank()) return@use null
                if (!isNewerVersion(remoteVersion, currentVersion)) {
                    UpdateCheckResult.UpToDate
                } else {
                    val releaseUrl = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/tag/$rawTag"
                    UpdateCheckResult.UpdateAvailable(
                        AppUpdateInfo(
                            versionName = remoteVersion,
                            releaseTitle = "CleanTuber $rawTag",
                            changelog = "Đã có phiên bản mới $rawTag với các bản sửa lỗi và tối ưu hiệu năng. Nhấn Cập nhật ngay để tải về từ GitHub Releases.",
                            apkName = "CleanTuber-$rawTag.apk",
                            apkSizeBytes = 0L,
                            apkDownloadUrl = releaseUrl,
                            releasePageUrl = releaseUrl
                        )
                    )
                }
            }
        }.getOrNull()
    }

    private fun buildCachedUpdateInfo(remoteVersion: String, rawTag: String): AppUpdateInfo {
        val fallbackUrl = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/tag/$rawTag"
        val pageUrl = prefs?.getString(KEY_LATEST_PAGE_URL, "").orEmpty()
            .takeIf { it.startsWith("https://github.com/", ignoreCase = true) }
            ?: fallbackUrl
        return AppUpdateInfo(
            versionName = remoteVersion,
            releaseTitle = prefs?.getString(KEY_LATEST_TITLE, "").orEmpty().ifBlank { "v$remoteVersion" },
            changelog = prefs?.getString(KEY_LATEST_BODY, "").orEmpty()
                .ifBlank { "Cải thiện hiệu năng và sửa lỗi." },
            apkName = prefs?.getString(KEY_LATEST_APK_NAME, "").orEmpty().ifBlank { "CleanTuber-$rawTag.apk" },
            apkSizeBytes = prefs?.getLong(KEY_LATEST_APK_SIZE, 0L) ?: 0L,
            apkDownloadUrl = prefs?.getString(KEY_LATEST_APK_URL, "").orEmpty().ifBlank { pageUrl },
            releasePageUrl = pageUrl
        )
    }

    companion object {
        const val GITHUB_OWNER = "nguyenthanhloi0959-cmyk"
        const val GITHUB_REPO = "CleanTuBer"
        private const val GITHUB_API_BASE_URL = "https://api.github.com/"
        private const val AUTO_CHECK_MIN_INTERVAL_MS = 30L * 60L * 1_000L
        private const val PREFS_NAME = "cleantuber_update_cache"
        private const val KEY_ETAG = "etag"
        private const val KEY_LATEST_TAG = "latest_tag"
        private const val KEY_LATEST_TITLE = "latest_title"
        private const val KEY_LATEST_BODY = "latest_body"
        private const val KEY_LATEST_APK_NAME = "latest_apk_name"
        private const val KEY_LATEST_APK_SIZE = "latest_apk_size"
        private const val KEY_LATEST_APK_URL = "latest_apk_url"
        private const val KEY_LATEST_PAGE_URL = "latest_page_url"

        fun normalizeVersion(raw: String): String {
            val normalized = raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore("-")
                .trim()
            return normalized.takeIf { it.matches(Regex("\\d+(\\.\\d+)*")) }.orEmpty()
        }

        fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
            val normalizedRemote = normalizeVersion(remoteVersion)
            val normalizedCurrent = normalizeVersion(currentVersion)
            if (normalizedRemote.isBlank() || normalizedCurrent.isBlank()) return false

            val remoteParts = normalizedRemote
                .split(".")
                .map { it.toIntOrNull() ?: 0 }
            val currentParts = normalizedCurrent
                .split(".")
                .map { it.toIntOrNull() ?: 0 }

            val maxLen = maxOf(remoteParts.size, currentParts.size)
            for (i in 0 until maxLen) {
                val r = remoteParts.getOrElse(i) { 0 }
                val c = currentParts.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }
    }
}
