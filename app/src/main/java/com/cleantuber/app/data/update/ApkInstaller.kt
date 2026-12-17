package com.cleantuber.app.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val progress: Float) : DownloadState
    data class Completed(val apkFile: File) : DownloadState
    data class Failed(val message: String) : DownloadState
}

/**
 * Downloads APK updates via OkHttp with real-time progress and launches Android's package installer.
 */
class ApkInstaller(
    context: Context,
    private val okHttpClient: OkHttpClient
) {
    private val appContext = context.applicationContext

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    fun resetState() {
        _downloadState.value = DownloadState.Idle
    }

    suspend fun downloadApk(downloadUrl: String, fileName: String) = withContext(Dispatchers.IO) {
        _downloadState.value = DownloadState.Downloading(0f)
        var partialFile: File? = null
        try {
            val parsedUrl = Uri.parse(downloadUrl)
            require(
                parsedUrl.scheme == "https" && parsedUrl.host?.lowercase()?.let { host -> host in setOf(
                    "github.com",
                    "release-assets.githubusercontent.com",
                    "objects.githubusercontent.com"
                ) } == true
            ) {
                "Đường dẫn tải APK không an toàn."
            }
            val downloadsDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: throw IllegalStateException("Không truy cập được thư mục tải xuống.")

            if (!downloadsDir.exists()) {
                check(downloadsDir.mkdirs() || downloadsDir.isDirectory) {
                    "Không tạo được thư mục tải xuống."
                }
            }

            val safeName = fileName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .takeIf { it.endsWith(".apk", ignoreCase = true) && it != ".apk" }
                ?: "CleanTuber-update.apk"
            val targetFile = File(downloadsDir, safeName)
            val tempFile = File(downloadsDir, "$safeName.part")
            partialFile = tempFile
            tempFile.delete()

            val request = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "CleanTuber-Android")
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Tải APK thất bại (HTTP ${response.code})")
                }
                val body = response.body ?: throw IllegalStateException("Phản hồi tải APK trống.")
                val totalBytes = body.contentLength()

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(8 * 1024)
                        var downloaded = 0L
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                val progress = (downloaded.toFloat() / totalBytes.toFloat())
                                    .coerceIn(0f, 1f)
                                _downloadState.value = DownloadState.Downloading(progress)
                            }
                        }
                        output.flush()
                    }
                }
                if (tempFile.length() == 0L || (totalBytes > 0L && tempFile.length() != totalBytes)) {
                    throw IllegalStateException("Tệp APK tải về không đầy đủ.")
                }
            }
            val apkSignature = ByteArray(4)
            FileInputStream(tempFile).use { input ->
                if (input.read(apkSignature) != apkSignature.size ||
                    !apkSignature.contentEquals(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
                ) {
                    throw IllegalStateException("Tệp tải xuống không phải APK hợp lệ.")
                }
            }

            if (targetFile.exists() && !targetFile.delete()) {
                throw IllegalStateException("Không thể thay thế APK cũ.")
            }
            if (!tempFile.renameTo(targetFile)) {
                throw IllegalStateException("Không thể hoàn tất lưu tệp APK.")
            }
            partialFile = null
            _downloadState.value = DownloadState.Completed(targetFile)
        } catch (cancelled: CancellationException) {
            partialFile?.delete()
            _downloadState.value = DownloadState.Idle
            throw cancelled
        } catch (err: Exception) {
            partialFile?.delete()
            _downloadState.value = DownloadState.Failed(
                err.message ?: "Không thể tải bản cập nhật."
            )
        }
    }

    /**
     * Checks install-packages permission on Android 8+ and launches the system APK installer.
     * Returns true if installer intent was launched, false if user was redirected to permission settings.
     */
    fun installApk(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(settingsIntent)
            return false
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }
}
