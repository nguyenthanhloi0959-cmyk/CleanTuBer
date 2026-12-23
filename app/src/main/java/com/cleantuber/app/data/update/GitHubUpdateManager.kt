package com.cleantuber.app.data.update

import com.cleantuber.app.BuildConfig
import kotlinx.coroutines.CancellationException
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.Path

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
        @Path("repo") repo: String
    ): GitHubReleaseDto
}

/**
 * Checks GitHub Releases API for newer APK versions using Semantic Versioning.
 */
class GitHubUpdateManager(okHttpClient: OkHttpClient) {

    private val api: GitHubReleasesApi = Retrofit.Builder()
        .baseUrl(GITHUB_API_BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(GitHubReleasesApi::class.java)

    /**
     * Silent startup check: returns AppUpdateInfo if a newer APK release is available,
     * or null on any network error, rate limit, or 404 (no releases published yet).
     */
    suspend fun checkForUpdateSilently(): AppUpdateInfo? {
        return when (val result = checkForUpdate()) {
            is UpdateCheckResult.UpdateAvailable -> result.info
            else -> null
        }
    }

    /**
     * Explicit update check returning structured status for manual UI triggers.
     */
    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        runCatching {
            val release = api.getLatestRelease(GITHUB_OWNER, GITHUB_REPO)
            val remoteVersion = normalizeVersion(release.tagName)
            val currentVersion = normalizeVersion(BuildConfig.VERSION_NAME)
            if (remoteVersion.isBlank() || currentVersion.isBlank()) {
                return@withContext UpdateCheckResult.Unavailable("Tag phiên bản GitHub không hợp lệ.")
            }

            if (!isNewerVersion(remoteVersion, currentVersion)) {
                return@withContext UpdateCheckResult.UpToDate
            }

            val apkAsset = release.assets.firstOrNull { asset ->
                asset.name.endsWith(".apk", ignoreCase = true) &&
                    asset.browserDownloadUrl.isNotBlank()
            } ?: return@withContext UpdateCheckResult.Unavailable(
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
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            UpdateCheckResult.Unavailable(err.message ?: "Không thể kiểm tra cập nhật")
        }
    }

    companion object {
        const val GITHUB_OWNER = "nguyenthanhloi0959-cmyk"
        const val GITHUB_REPO = "CleanTuBer"
        private const val GITHUB_API_BASE_URL = "https://api.github.com/"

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
