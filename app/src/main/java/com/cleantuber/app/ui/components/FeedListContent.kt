package com.cleantuber.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.ui.viewmodel.TabFeedState

/**
 * Shared paginated LazyColumn for Home, Subscriptions, History, and Search results.
 */
@Composable
fun FeedListContent(
    state: TabFeedState,
    emptyMessage: String,
    topContentPadding: androidx.compose.ui.unit.Dp = 0.dp,
    bottomContentPadding: androidx.compose.ui.unit.Dp,
    onVideoClick: (FeedVideoItem) -> Unit,
    onChannelClick: (FeedVideoItem) -> Unit = {},
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    loadingMessage: String? = null,
    modifier: Modifier = Modifier,
    headerContent: (@Composable () -> Unit)? = null
) {
    when {
        state.isLoading && state.items.isEmpty() -> {
            Column(
                modifier = modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator()
                if (!loadingMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = loadingMessage,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        state.error != null && state.items.isEmpty() -> {
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = state.error,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(onClick = onRetry) {
                    Text("Thử lại")
                }
            }
        }

        else -> {
            LazyColumn(
                modifier = modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = topContentPadding, bottom = bottomContentPadding)
            ) {
                if (headerContent != null) {
                    item(key = "header") {
                        headerContent()
                    }
                }

                if (state.items.isEmpty() && state.hasLoadedOnce) {
                    item(key = "empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = emptyMessage,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = state.items,
                        key = { index, item -> "${item.id}_$index" }
                    ) { index, item ->
                        if (index >= state.items.size - 3) {
                            LaunchedEffect(state.items.size) {
                                onLoadMore()
                            }
                        }
                        VideoCard(
                            video = item,
                            onClick = { onVideoClick(item) },
                            onChannelClick = onChannelClick
                        )
                    }

                    if (state.isLoadingMore) {
                        item(key = "loading_more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                }
            }
        }
    }
}
