package com.cleantuber.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cleantuber.app.data.update.AppUpdateInfo
import com.cleantuber.app.data.update.DownloadState
import com.cleantuber.app.ui.theme.liquidGlass
import dev.chrisbanes.haze.HazeState

@Composable
fun UpdateGlassDialog(
    updateInfo: AppUpdateInfo,
    downloadState: DownloadState,
    hazeState: HazeState,
    onUpdateNow: () -> Unit,
    onInstallDownloaded: (java.io.File) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = {
            if (downloadState !is DownloadState.Downloading) {
                onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .liquidGlass(
                    hazeState = null,
                    shape = RoundedCornerShape(24.dp),
                    containerAlpha = 0.92f
                )
                .padding(20.dp)
        ) {
            Text(
                text = "Bản cập nhật mới v${updateInfo.versionName}",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )

            Spacer(modifier = Modifier.height(4.dp))

            val sizeText = formatApkSize(updateInfo.apkSizeBytes)
            Text(
                text = "${updateInfo.apkName} • $sizeText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )

            Spacer(modifier = Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = updateInfo.changelog,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            when (downloadState) {
                is DownloadState.Downloading -> {
                    Spacer(modifier = Modifier.height(16.dp))
                    val percent = (downloadState.progress * 100).toInt().coerceIn(0, 100)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Đang tải APK...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "$percent%",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { downloadState.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = MaterialTheme.colorScheme.secondary,
                        trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                    )
                }

                is DownloadState.Failed -> {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = downloadState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                is DownloadState.Completed -> {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Đã tải xong! Nếu chưa cấp quyền cài đặt từ nguồn không xác định, hãy cấp quyền rồi bấm Cài đặt ngay.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                DownloadState.Idle -> Unit
            }

            Spacer(modifier = Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = downloadState !is DownloadState.Downloading,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Để sau")
                }

                Button(
                    onClick = {
                        when (downloadState) {
                            is DownloadState.Completed -> onInstallDownloaded(downloadState.apkFile)
                            else -> onUpdateNow()
                        }
                    },
                    enabled = downloadState !is DownloadState.Downloading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (downloadState is DownloadState.Completed) {
                            "Cài đặt ngay"
                        } else {
                            "Cập nhật ngay"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

private fun formatApkSize(bytes: Long): String {
    if (bytes <= 0L) return "APK"
    val mb = bytes / (1024.0 * 1024.0)
    return String.format("%.1f MB", mb)
}
