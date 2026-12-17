package com.cleantuber.app.ui.screens

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.ui.components.FeedListContent
import com.cleantuber.app.ui.viewmodel.TabFeedState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: TabFeedState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp,
    onVideoClick: (FeedVideoItem) -> Unit,
    onChannelClick: (FeedVideoItem) -> Unit = {},
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit
) {
    PullToRefreshBox(
        isRefreshing = state.isLoading && state.items.isNotEmpty(),
        onRefresh = onRefresh
    ) {
        FeedListContent(
            state = state,
            emptyMessage = "Chưa có video nào để hiển thị.",
            topContentPadding = topPadding,
            bottomContentPadding = bottomPadding,
            onVideoClick = onVideoClick,
            onChannelClick = onChannelClick,
            onLoadMore = onLoadMore,
            onRetry = onRefresh
        )
    }
}
