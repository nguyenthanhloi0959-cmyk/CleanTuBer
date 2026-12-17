package com.cleantuber.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import com.cleantuber.app.ui.components.FeedListContent
import com.cleantuber.app.ui.viewmodel.TabFeedState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionsScreen(
    isLoggedIn: Boolean,
    state: TabFeedState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp,
    onLoginClick: () -> Unit,
    onVideoClick: (FeedVideoItem) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit
) {
    if (!isLoggedIn) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Đăng nhập YouTube để xem video mới từ các kênh bạn đã đăng ký.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onLoginClick) {
                Text("Đăng nhập YouTube")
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
            emptyMessage = "Chưa có video mới từ kênh đăng ký.",
            topContentPadding = topPadding,
            bottomContentPadding = bottomPadding,
            onVideoClick = onVideoClick,
            onLoadMore = onLoadMore,
            onRetry = onRefresh
        )
    }
}
