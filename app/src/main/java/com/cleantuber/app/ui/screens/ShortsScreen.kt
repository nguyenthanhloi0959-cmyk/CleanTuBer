package com.cleantuber.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.player.CleanTuberPlayerManager
import com.cleantuber.app.player.PlayerUiState
import com.cleantuber.app.ui.player.ExoPlayerSurface
import com.cleantuber.app.ui.viewmodel.TabFeedState

@Composable
fun ShortsScreen(
    state: TabFeedState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp,
    onEnsureLoaded: () -> Unit,
    onVideoClick: (FeedVideoItem) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit
) {
    LaunchedEffect(Unit) {
        onEnsureLoaded()
    }

    when {
        state.isLoading && state.items.isEmpty() -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        state.error != null && state.items.isEmpty() -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(text = state.error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.height(12.dp))
                Button(onClick = onRetry) {
                    Text("Thử lại")
                }
            }
        }

        else -> {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 8.dp,
                    end = 8.dp,
                    top = topPadding + 8.dp,
                    bottom = bottomPadding + 8.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(
                    items = state.items,
                    key = { index, item -> "short_${item.id}_$index" }
                ) { index, item ->
                    if (index >= state.items.size - 4) {
                        LaunchedEffect(state.items.size) {
                            onLoadMore()
                        }
                    }
                    ShortGridCard(item = item, onClick = { onVideoClick(item) })
                }
            }
        }
    }
}

@Composable
private fun ShortGridCard(
    item: FeedVideoItem,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(9f / 16f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1E1E1E))
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = item.thumbnailUrl,
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize()
        )

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(44.dp)
                .clip(CircleShape)
                .background(Color(0x88000000)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(28.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color(0xCC000000))
                    )
                )
                .padding(10.dp)
        ) {
            Column {
                Text(
                    text = item.title,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.viewCountText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = item.viewCountText,
                        color = Color(0xFFCCCCCC),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun ShortsViewerScreen(
    items: List<FeedVideoItem>,
    initialIndex: Int,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    feedError: String?,
    playerManager: CleanTuberPlayerManager,
    playerState: PlayerUiState,
    isLoggedIn: Boolean,
    onRequireLogin: () -> Unit,
    onClose: () -> Unit,
    onShare: (FeedVideoItem) -> Unit,
    onLoadMore: () -> Unit,
    onVideoSelected: (FeedVideoItem) -> Unit
) {
    if (items.isEmpty()) return
    // Keep the selected short as pages are appended to the feed.
    var selectedIndex by rememberSaveable { mutableStateOf(initialIndex.coerceAtLeast(0)) }
    val index = selectedIndex.coerceAtMost(items.lastIndex)
    var liked by rememberSaveable(index) { mutableStateOf(false) }
    var saved by rememberSaveable(index) { mutableStateOf(false) }
    var following by rememberSaveable(index) { mutableStateOf(false) }
    var lastAutoLoadKey by remember { mutableStateOf<String?>(null) }
    val item = items[index]
    val isCurrentItemLoaded = playerState.currentVideo?.videoId == item.id ||
        playerState.lastVideoUrl?.contains(item.id) == true
    val hasPlayableStream = playerState.currentVideo?.videoId == item.id &&
        playerState.errorMessage == null

    LaunchedEffect(item.id) { onVideoSelected(item) }

    LaunchedEffect(index, items.size, hasMore, isLoadingMore) {
        val loadKey = "$index:${items.size}"
        if (index >= items.lastIndex - 2 && hasMore && !isLoadingMore && lastAutoLoadKey != loadKey) {
            lastAutoLoadKey = loadKey
            onLoadMore()
        }
    }

    LaunchedEffect(item.id, items.size, playerState.errorMessage, isCurrentItemLoaded) {
        if (playerState.errorMessage == null || !isCurrentItemLoaded) return@LaunchedEffect
        if (index >= items.lastIndex && hasMore) {
            if (!isLoadingMore) onLoadMore()
            return@LaunchedEffect
        }
        if (index < items.lastIndex) {
            kotlinx.coroutines.delay(450L)
            if (items.getOrNull(index)?.id == item.id) selectedIndex++
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(index, items.size) {
                var drag = 0f
                detectVerticalDragGestures(
                    onVerticalDrag = { _, amount -> drag += amount },
                    onDragEnd = {
                        val threshold = size.height * 0.12f
                        if (drag < -threshold && index < items.lastIndex) selectedIndex++
                        else if (drag > threshold && index > 0) selectedIndex--
                        drag = 0f
                    },
                    onDragCancel = { drag = 0f }
                )
            }
    ) {
        if (hasPlayableStream) {
            ExoPlayerSurface(playerManager.getOrCreatePlayer(), modifier = Modifier.fillMaxSize())
        } else {
            AsyncImage(
                model = item.thumbnailUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0x66000000), Color.Transparent, Color(0xCC000000))))
                .pointerInput(item.id) {
                    detectTapGestures(onDoubleTap = {
                        if (isLoggedIn) liked = true else onRequireLogin()
                    })
                }
        )

        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).padding(top = 12.dp, start = 12.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Đóng Shorts", tint = Color.White)
        }

        if ((playerState.isLoading && isCurrentItemLoaded) || !isCurrentItemLoaded ||
            (playerState.errorMessage != null && isCurrentItemLoaded && isLoadingMore)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).size(34.dp),
                color = Color.White,
                strokeWidth = 3.dp
            )
        }

        if (playerState.errorMessage != null && isCurrentItemLoaded &&
            (index == items.lastIndex && (!hasMore || feedError != null))
        ) {
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
                shape = RoundedCornerShape(18.dp),
                color = Color(0xEE11151D)
            ) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Không thể phát Short", color = Color.White, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("Video có thể bị giới hạn hoặc đã bị gỡ.", color = Color(0xFFCDD2DC))
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { playerManager.retry() }) { Text("Thử lại") }
                        if (hasMore) {
                            Button(onClick = onLoadMore, enabled = !isLoadingMore) {
                                Text(if (isLoadingMore) "Đang tải…" else "Tải tiếp")
                            }
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 8.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.Bottom,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ShortActionButton(
                icon = if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                label = if (liked) "Đã thích" else "Thích",
                active = liked,
                onClick = { if (isLoggedIn) liked = !liked else onRequireLogin() }
            )
            Spacer(Modifier.height(16.dp))
            ShortActionButton(
                icon = if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                label = if (saved) "Đã lưu" else "Lưu",
                active = saved,
                onClick = { if (isLoggedIn) saved = !saved else onRequireLogin() }
            )
            Spacer(Modifier.height(16.dp))
            ShortActionButton(Icons.Default.Share, "Chia sẻ", onClick = { onShare(item) })
        }

        Column(
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(0.78f)
                .padding(start = 18.dp, end = 8.dp, bottom = 32.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = item.channelAvatarUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(38.dp).clip(CircleShape).background(Color.DarkGray)
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    text = item.channelName.ifBlank { "Kênh YouTube" },
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    modifier = Modifier.clickable { if (isLoggedIn) following = !following else onRequireLogin() },
                    shape = RoundedCornerShape(50),
                    color = if (following) Color(0x55FFFFFF) else Color.White
                ) {
                    Text(
                        text = if (following) "Đã đăng ký" else "Đăng ký",
                        color = if (following) Color.White else Color.Black,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(item.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (item.viewCountText.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(item.viewCountText, color = Color(0xFFDADADA), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ShortActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onClick, modifier = Modifier.size(50.dp)) {
            Icon(icon, contentDescription = label, tint = if (active) Color(0xFFFF1744) else Color.White, modifier = Modifier.size(30.dp))
        }
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}
