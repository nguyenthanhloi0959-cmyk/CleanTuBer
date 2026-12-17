package com.cleantuber.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.cleantuber.app.R
import com.cleantuber.app.data.repository.ChannelHeaderData
import com.cleantuber.app.data.repository.ChannelPlaylistItem
import com.cleantuber.app.data.repository.FeedPage
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.data.repository.YouTubeFeedRepository
import com.cleantuber.app.ui.components.FeedListContent
import com.cleantuber.app.ui.theme.liquidGlass
import com.cleantuber.app.ui.theme.liquidGlassCard
import com.cleantuber.app.ui.viewmodel.TabFeedState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class ChannelTab(val label: String, val apiKey: String) {
    HOME("Trang chủ", "home"),
    VIDEOS("Video", "videos"),
    LIVE("Video phát trực tiếp", "streams"),
    PLAYLISTS("Danh sách phát", "playlists")
}

@Composable
fun ChannelScreen(
    channelId: String,
    channelTitle: String,
    repository: YouTubeFeedRepository,
    isSubscribed: Boolean,
    onSubscribeToggle: (Boolean, String) -> Unit,
    onBack: () -> Unit,
    onVideoClick: (FeedVideoItem) -> Unit,
    bottomPadding: Dp
) {
    var selectedTab by remember(channelId) { mutableStateOf(ChannelTab.HOME) }
    var selectedPlaylist by remember(channelId) { mutableStateOf<ChannelPlaylistItem?>(null) }
    var videoState by remember(channelId) { mutableStateOf(TabFeedState(isLoading = true)) }
    var channelHeader by remember(channelId) { mutableStateOf<ChannelHeaderData?>(null) }
    var playlistItems by remember(channelId) { mutableStateOf<List<ChannelPlaylistItem>>(emptyList()) }
    var playlistContinuation by remember(channelId) { mutableStateOf<String?>(null) }
    var playlistLoading by remember(channelId) { mutableStateOf(false) }
    var playlistError by remember(channelId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(channelId, selectedTab, selectedPlaylist?.id) {
        val playlist = selectedPlaylist
        if (playlist != null) {
            videoState = TabFeedState(isLoading = true)
            try {
                val page = repository.getPlaylistVideos(playlist.id)
                videoState = page.toTabState()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                videoState = TabFeedState(error = error.message ?: "Không tải được danh sách phát.", hasLoadedOnce = true)
            }
        } else if (selectedTab == ChannelTab.PLAYLISTS) {
            playlistItems = emptyList()
            playlistContinuation = null
            playlistError = null
            playlistLoading = true
            try {
                val page = repository.getChannelPlaylists(channelId)
                playlistItems = page.items
                playlistContinuation = page.continuationToken
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                playlistError = error.message ?: "Không tải được danh sách phát của kênh."
            } finally {
                playlistLoading = false
            }
        } else {
            videoState = TabFeedState(isLoading = true)
            try {
                val page = repository.getChannelFeedForTab(channelId, selectedTab.apiKey, fallbackChannelName = channelTitle)
                channelHeader = page.channelHeader ?: channelHeader
                videoState = page.toTabState()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                videoState = TabFeedState(error = error.message ?: "Không tải được kênh.", hasLoadedOnce = true)
            }
        }
    }

    val loadMore: () -> Unit = {
        val playlist = selectedPlaylist
        if (playlist != null) {
            val token = videoState.continuationToken
            if (!token.isNullOrBlank() && !videoState.isLoadingMore) {
                videoState = videoState.copy(isLoadingMore = true)
                scope.launch {
                    try {
                        val page = repository.getPlaylistVideos(playlist.id, token)
                        videoState = videoState.append(page)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        videoState = videoState.copy(isLoadingMore = false, error = error.message)
                    }
                }
            }
        } else if (selectedTab == ChannelTab.PLAYLISTS) {
            val token = playlistContinuation
            if (!token.isNullOrBlank() && !playlistLoading) {
                playlistLoading = true
                scope.launch {
                    try {
                        val page = repository.getChannelPlaylists(channelId, token)
                        playlistItems = (playlistItems + page.items).distinctBy { it.id }
                        playlistContinuation = page.continuationToken
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        playlistError = error.message ?: "Không tải thêm được danh sách phát."
                    } finally {
                        playlistLoading = false
                    }
                }
            }
        } else {
            val token = videoState.continuationToken
            if (!token.isNullOrBlank() && !videoState.isLoadingMore) {
                videoState = videoState.copy(isLoadingMore = true)
                scope.launch {
                    try {
                        val page = repository.getChannelFeedForTab(
                            channelId,
                            selectedTab.apiKey,
                            token,
                            fallbackChannelName = channelTitle
                        )
                        if (page.channelHeader != null) channelHeader = page.channelHeader
                        videoState = videoState.append(page)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        videoState = videoState.copy(isLoadingMore = false, error = error.message)
                    }
                }
            }
        }
    }

    val retryCurrent: () -> Unit = {
        val playlist = selectedPlaylist
        if (playlist != null) {
            videoState = TabFeedState(isLoading = true)
            scope.launch {
                try {
                    videoState = repository.getPlaylistVideos(playlist.id).toTabState()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    videoState = TabFeedState(error = error.message ?: "Không tải được danh sách phát.", hasLoadedOnce = true)
                }
            }
        } else if (selectedTab == ChannelTab.PLAYLISTS) {
            playlistError = null
            playlistLoading = true
            scope.launch {
                try {
                    val page = repository.getChannelPlaylists(channelId)
                    playlistItems = page.items
                    playlistContinuation = page.continuationToken
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    playlistError = error.message ?: "Không tải được danh sách phát của kênh."
                } finally {
                    playlistLoading = false
                }
            }
        } else {
            videoState = TabFeedState(isLoading = true)
            scope.launch {
                try {
                    val page = repository.getChannelFeedForTab(channelId, selectedTab.apiKey, fallbackChannelName = channelTitle)
                    channelHeader = page.channelHeader ?: channelHeader
                    videoState = page.toTabState()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    videoState = TabFeedState(error = error.message ?: "Không tải được kênh.", hasLoadedOnce = true)
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                .height(54.dp).liquidGlass(shape = RoundedCornerShape(24.dp)).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = if (selectedPlaylist != null) ({ selectedPlaylist = null }) else onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = if (selectedPlaylist != null) "Danh sách phát" else "Quay lại")
            }
            Text(
                text = selectedPlaylist?.title ?: channelTitle,
                maxLines = 1,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        if (selectedTab == ChannelTab.PLAYLISTS && selectedPlaylist == null) {
            val currentPlaylistError = playlistError
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = bottomPadding)
            ) {
                item {
                    ChannelHeader(
                        title = channelTitle,
                        avatarUrl = channelHeader?.avatarUrl.orEmpty().ifBlank { videoState.items.firstOrNull()?.channelAvatarUrl.orEmpty() },
                        bannerUrl = channelHeader?.bannerUrl.orEmpty(),
                        description = channelHeader?.description.orEmpty(),
                        isSubscribed = isSubscribed,
                        onSubscribeToggle = onSubscribeToggle,
                        selectedTab = selectedTab,
                        onTabSelected = { selectedTab = it }
                    )
                }
                when {
                    playlistLoading && playlistItems.isEmpty() -> item { LoadingIndicator() }
                    currentPlaylistError != null && playlistItems.isEmpty() -> item { ChannelMessage(currentPlaylistError) }
                    playlistItems.isEmpty() -> item { ChannelMessage("Kênh chưa có danh sách phát.") }
                    else -> items(playlistItems, key = { it.id }) { playlist ->
                        PlaylistCard(playlist) { selectedPlaylist = playlist }
                    }
                }
                if (!playlistContinuation.isNullOrBlank()) {
                    item { LoadMoreButton(playlistLoading, onClick = loadMore) }
                }
            }
        } else {
            FeedListContent(
                state = videoState,
                emptyMessage = if (selectedTab == ChannelTab.LIVE) "Kênh hiện không có video phát trực tiếp." else "Kênh chưa có video để hiển thị.",
                topContentPadding = 4.dp,
                bottomContentPadding = bottomPadding,
                onVideoClick = onVideoClick,
                onLoadMore = loadMore,
                onRetry = retryCurrent,
                loadingMessage = "Đang tải video của kênh…",
                headerContent = {
                    val playlist = selectedPlaylist
                    if (playlist == null) {
                        ChannelHeader(
                            title = channelTitle,
                            avatarUrl = channelHeader?.avatarUrl.orEmpty().ifBlank { videoState.items.firstOrNull()?.channelAvatarUrl.orEmpty() },
                            bannerUrl = channelHeader?.bannerUrl.orEmpty(),
                            description = channelHeader?.description.orEmpty(),
                            isSubscribed = isSubscribed,
                            onSubscribeToggle = onSubscribeToggle,
                            selectedTab = selectedTab,
                            onTabSelected = { selectedTab = it }
                        )
                    } else {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(playlist.videoCountText, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun ChannelHeader(
    title: String,
    avatarUrl: String?,
    bannerUrl: String,
    description: String,
    isSubscribed: Boolean,
    onSubscribeToggle: (Boolean, String) -> Unit,
    selectedTab: ChannelTab,
    onTabSelected: (ChannelTab) -> Unit
) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Column(Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(20.dp)).padding(16.dp)) {
            if (bannerUrl.isNotBlank()) {
                AsyncImage(
                    model = bannerUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(14.dp))
                )
                Spacer(Modifier.height(12.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = avatarUrl?.takeIf(String::isNotBlank),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(52.dp).clip(CircleShape),
                    error = painterResource(R.drawable.default_avatar_01),
                    fallback = painterResource(R.drawable.default_avatar_01)
                )
                Spacer(Modifier.width(12.dp))
                Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            if (description.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(description, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(12.dp))
            Button(onClick = { onSubscribeToggle(!isSubscribed, avatarUrl.orEmpty()) }) {
                Text(if (isSubscribed) "ĐÃ ĐĂNG KÝ" else "ĐĂNG KÝ")
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ChannelTab.entries.forEach { tab ->
                Text(
                    tab.label,
                    modifier = Modifier.liquidGlass(shape = RoundedCornerShape(18.dp)).clickable { onTabSelected(tab) }.padding(horizontal = 8.dp, vertical = 10.dp),
                    color = if (tab == selectedTab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = if (tab == selectedTab) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun PlaylistCard(item: ChannelPlaylistItem, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .liquidGlassCard(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = item.thumbnailUrl,
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(width = 132.dp, height = 76.dp).clip(RoundedCornerShape(12.dp))
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(item.title, maxLines = 2, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (item.videoCountText.isNotBlank()) Text(item.videoCountText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LoadingIndicator() {
    Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator() }
}

@Composable
private fun ChannelMessage(message: String) {
    Text(message, modifier = Modifier.fillMaxWidth().padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LoadMoreButton(loading: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center) {
        Button(onClick = onClick, enabled = !loading) { Text(if (loading) "Đang tải…" else "Tải thêm") }
    }
}

private fun FeedPage.toTabState() = TabFeedState(items = items, continuationToken = continuationToken, hasLoadedOnce = true)

private fun TabFeedState.append(page: FeedPage) = copy(
    items = (items + page.items).distinctBy { it.id },
    continuationToken = page.continuationToken,
    isLoadingMore = false,
    error = null
)

fun channelBrowseIdFromUrl(url: String): String? {
    val path = runCatching { android.net.Uri.parse(url).path.orEmpty() }.getOrDefault("")
    return path.substringAfter("/channel/", "").substringBefore('/').takeIf { it.startsWith("UC") }
}
