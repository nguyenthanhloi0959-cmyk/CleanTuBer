package com.cleantuber.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.data.settings.SavedChannel
import com.cleantuber.app.ui.components.FeedListContent
import com.cleantuber.app.ui.viewmodel.TabFeedState
import coil.compose.AsyncImage
import com.cleantuber.app.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionsScreen(
    isLoggedIn: Boolean,
    localChannels: List<SavedChannel>,
    state: TabFeedState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp,
    onLoginClick: () -> Unit,
    onVideoClick: (FeedVideoItem) -> Unit,
    onVideoChannelClick: (FeedVideoItem) -> Unit = {},
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onChannelClick: (String) -> Unit
) {
    if (!isLoggedIn) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(top = topPadding, bottom = bottomPadding)) {
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Đăng nhập CleanTuber để đồng bộ video mới. Các kênh đã lưu trên thiết bị vẫn có thể mở bên dưới.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = onLoginClick) { Text("Đăng nhập CleanTuber") }
                }
            }
            items(localChannels, key = { it.id }) { channel ->
                Text(
                    text = channel.title,
                    modifier = Modifier.fillMaxWidth().clickable { onChannelClick(channel.id) }.padding(vertical = 16.dp),
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
        return
    }

    PullToRefreshBox(
        isRefreshing = state.isLoading && state.items.isNotEmpty(),
        onRefresh = onRefresh
    ) {
        FeedListContent(
            state = state,
            emptyMessage = "Chưa có video gần đây từ kênh đăng ký.",
            topContentPadding = topPadding,
            bottomContentPadding = bottomPadding,
            onVideoClick = onVideoClick,
            onChannelClick = onVideoChannelClick,
            onLoadMore = onLoadMore,
            onRetry = onRefresh,
            loadingMessage = "Đang tải video từ kênh đăng ký…",
            headerContent = {
                if (localChannels.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text("Kênh của bạn", style = MaterialTheme.typography.titleMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 10.dp)) {
                            items(localChannels, key = { it.id }) { channel ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.clickable { onChannelClick(channel.id) }.padding(4.dp)
                                ) {
                                    AsyncImage(
                                        model = channel.thumbnailUrl.takeIf(String::isNotBlank)?.let {
                                            if (it.startsWith("//")) "https:$it" else it
                                        },
                                        contentDescription = channel.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(52.dp).clip(CircleShape),
                                        error = painterResource(R.drawable.default_avatar_01),
                                        fallback = painterResource(R.drawable.default_avatar_01)
                                    )
                                    Text(channel.title, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        )
    }
}
