package com.cleantuber.app.data.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import java.io.File

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val progress: Float) : DownloadState
    data class Completed(val apkFile: File) : DownloadState
    data class Failed(val message: String) : DownloadState
}

/**
 * Directs update actions to the official GitHub Releases page in an external browser
 * instead of downloading or installing APKs in-app (avoids REQUEST_INSTALL_PACKAGES warnings).
 */
class ApkInstaller(
    context: Context,
    @Suppress("UNUSED_PARAMETER") okHttpClient: OkHttpClient
) {
    private val appContext = context.applicationContext

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    fun resetState() {
        _downloadState.value = DownloadState.Idle
    }

    /**
     * Opens the verified GitHub Releases page in an external browser.
     */
    fun openReleasePage(context: Context = appContext, releaseUrl: String): Boolean {
        val parsed = runCatching { Uri.parse(releaseUrl) }.getOrNull()
        val host = parsed?.host?.lowercase()
        val isSafeGitHubUrl = parsed?.scheme == "https" &&
            (host == "github.com" || host == "www.github.com")
        val targetUri = if (isSafeGitHubUrl) {
            parsed!!
        } else {
            Uri.parse(DEFAULT_RELEASES_URL)
        }
        val browserIntent = Intent(Intent.ACTION_VIEW, targetUri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(browserIntent)
            _downloadState.value = DownloadState.Idle
            true
        } catch (_: ActivityNotFoundException) {
            _downloadState.value = DownloadState.Failed("Không tìm thấy trình duyệt để mở trang tải về.")
            false
        }
    }

    companion object {
        const val DEFAULT_RELEASES_URL =
            "https://github.com/${GitHubUpdateManager.GITHUB_OWNER}/${GitHubUpdateManager.GITHUB_REPO}/releases/latest"
    }
}
