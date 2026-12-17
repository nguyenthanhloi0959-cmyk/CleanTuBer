package com.cleantuber.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cleantuber.app.BuildConfig
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.ui.components.FeedListContent
import com.cleantuber.app.ui.theme.liquidGlassCard
import com.cleantuber.app.ui.viewmodel.TabFeedState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryHistoryScreen(
    isLoggedIn: Boolean,
    state: TabFeedState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp,
    updateStatusMessage: String? = null,
    onCheckUpdateClick: () -> Unit = {},
    onOpenSettingsClick: () -> Unit = {},
    onLoginClick: () -> Unit,
    onLogoutClick: () -> Unit,
    onVideoClick: (FeedVideoItem) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit
) {
    PullToRefreshBox(
        isRefreshing = state.isLoading && state.items.isNotEmpty(),
        onRefresh = onRefresh
    ) {
        FeedListContent(
            state = state,
            emptyMessage = if (isLoggedIn) {
                "Chưa tìm thấy video đã xem. Lịch sử YouTube sẽ xuất hiện nếu tính năng Lịch sử xem đang bật; video xem trong CleanTuBer được lưu trên thiết bị."
            } else {
                "Video xem trong CleanTuBer vẫn được lưu trên thiết bị. Đăng nhập YouTube để tải thêm lịch sử tài khoản."
            },
            topContentPadding = topPadding,
            bottomContentPadding = bottomPadding,
            onVideoClick = onVideoClick,
            onLoadMore = onLoadMore,
            onRetry = onRefresh,
            headerContent = {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassCard(RoundedCornerShape(18.dp))
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isLoggedIn) "Đã đăng nhập YouTube" else "Chưa đăng nhập YouTube",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (isLoggedIn) {
                                    "Lịch sử YouTube được tải về khi làm mới. Tiến độ xem trong CleanTuBer được lưu riêng trên thiết bị."
                                } else {
                                    "Đăng nhập để tải đề xuất, video từ kênh đăng ký và lịch sử YouTube."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isLoggedIn) {
                            OutlinedButton(onClick = onLogoutClick) {
                                Text("Đăng xuất")
                            }
                        } else {
                            Button(onClick = onLoginClick) {
                                Text("Đăng nhập")
                            }
                        }
                    }

                    state.error?.takeIf { state.items.isNotEmpty() }?.let { message ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Không làm mới được dữ liệu YouTube: $message",
                            modifier = Modifier.padding(horizontal = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassCard(RoundedCornerShape(16.dp))
                            .clickable(onClick = onOpenSettingsClick)
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Cài đặt",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Giao diện Sáng/Tối, chất lượng video & âm thanh",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Cài đặt",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassCard(RoundedCornerShape(16.dp))
                            .clickable(onClick = onCheckUpdateClick)
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Kiểm tra cập nhật (v${BuildConfig.VERSION_NAME})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            if (!updateStatusMessage.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = updateStatusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Default.SystemUpdate,
                            contentDescription = "Kiểm tra cập nhật",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Lịch sử xem",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        IconButton(onClick = onRefresh) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Làm mới lịch sử",
                                tint = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                }
            }
        )
    }
}
