package com.cleantuber.app.ui.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.hardware.SensorManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.LayoutInflater
import android.view.OrientationEventListener
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.cleantuber.app.R
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.data.repository.RelatedVideoItem
import com.cleantuber.app.data.repository.VideoQualityOption
import com.cleantuber.app.data.repository.VideoStreamRepository
import com.cleantuber.app.data.repository.YouTubeFeedRepository
import com.cleantuber.app.player.CleanTuberPlayerManager
import com.cleantuber.app.player.PlaybackProgress
import com.cleantuber.app.player.PlayerUiState
import com.cleantuber.app.ui.components.VideoCard
import com.cleantuber.app.ui.theme.LiquidGlassBackground
import com.cleantuber.app.ui.theme.liquidGlass
import com.cleantuber.app.ui.theme.liquidGlassCard
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay

private val YOUTUBE_RED = Color(0xFFFF0033)
private val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@OptIn(UnstableApi::class)
@Composable
fun PlayerOverlayScreen(
    playerManager: CleanTuberPlayerManager,
    uiState: PlayerUiState,
    hazeState: HazeState,
    isExpanded: Boolean,
    isInPipMode: Boolean,
    onExpandChange: (Boolean) -> Unit,
    onEnterPip: () -> Unit,
    onRelatedVideoClick: (String) -> Unit,
    onChannelClick: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    val hapticFeedback = LocalHapticFeedback.current
    val exoPlayer = remember(playerManager) { playerManager.getOrCreatePlayer() }

    var isFullscreen by remember { mutableStateOf(false) }
    var userLockedPortrait by remember { mutableStateOf(false) }
    var userLockedFullscreen by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showDescription by remember { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(true) }
    var seekFeedbackText by remember { mutableStateOf<String?>(null) }
    var showLandscapeSuggestions by remember { mutableStateOf(false) }
    var zoomToFill by remember { mutableStateOf(false) }
    var zoomFeedbackText by remember { mutableStateOf<String?>(null) }
    var collapseDragDistance by remember { mutableFloatStateOf(0f) }
    val configuration = LocalConfiguration.current

    // Auto-hide OSD after 3.2s when playing
    LaunchedEffect(showControls, uiState.isPlaying, uiState.isLoading) {
        if (showControls && uiState.isPlaying && !uiState.isLoading) {
            delay(3200L)
            showControls = false
        }
    }

    LaunchedEffect(seekFeedbackText) {
        if (seekFeedbackText != null) {
            delay(700L)
            seekFeedbackText = null
        }
    }

    LaunchedEffect(zoomFeedbackText) {
        if (zoomFeedbackText != null) {
            delay(900L)
            zoomFeedbackText = null
        }
    }

    LaunchedEffect(isFullscreen) {
        if (!isFullscreen) {
            showLandscapeSuggestions = false
            zoomToFill = false
        }
    }

    LaunchedEffect(isExpanded, configuration.orientation, userLockedPortrait, userLockedFullscreen) {
        if (isExpanded && !userLockedPortrait && !userLockedFullscreen) {
            isFullscreen = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
    }

    val exitFullscreenToPortrait = {
        if (isFullscreen) {
            userLockedPortrait = true
            userLockedFullscreen = false
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            isFullscreen = false
            showControls = true
        }
    }
    val enterFullscreen = {
        userLockedPortrait = false
        userLockedFullscreen = true
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        isFullscreen = true
        showControls = true
    }

    val currentIsFullscreen by rememberUpdatedState(isFullscreen)
    val currentUserLockedPortrait by rememberUpdatedState(userLockedPortrait)
    val currentUserLockedFullscreen by rememberUpdatedState(userLockedFullscreen)

    // Allow only 3 standard orientations (portrait, landscape left/right); ignore 180° ± 45°
    // with ~500ms debounce, and stop the accelerometer sensor when the activity enters background.
    DisposableEffect(activity, lifecycleOwner, isExpanded, isInPipMode) {
        if (activity == null || !isExpanded || isInPipMode) {
            return@DisposableEffect onDispose {}
        }
        val listener = object : OrientationEventListener(activity, SensorManager.SENSOR_DELAY_UI) {
            private var candidateZone = 0 // 0=ignored, 1=upright portrait, 2=landscape left/right
            private var candidateSinceMs = 0L

            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                if (orientation in 135..225) {
                    // Block reverse portrait (180° ± 45°) completely.
                    candidateZone = 0
                    candidateSinceMs = 0L
                    return
                }
                val zone = when {
                    orientation <= 35 || orientation >= 325 -> 1
                    orientation in 55..125 || orientation in 235..305 -> 2
                    else -> 0
                }
                if (zone == 0) {
                    // Keep the existing timer when tilted slightly between thresholds.
                    return
                }
                val now = SystemClock.elapsedRealtime()
                if (zone != candidateZone) {
                    candidateZone = zone
                    candidateSinceMs = now
                    return
                }
                if (now - candidateSinceMs < ORIENTATION_DEBOUNCE_MS) return

                if (zone == 1) {
                    if (currentUserLockedPortrait) {
                        userLockedPortrait = false
                    } else if (currentIsFullscreen && !currentUserLockedFullscreen) {
                        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        isFullscreen = false
                        showControls = true
                    }
                } else if (zone == 2) {
                    if (currentUserLockedFullscreen) {
                        userLockedFullscreen = false
                    } else if (!currentIsFullscreen && !currentUserLockedPortrait) {
                        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        isFullscreen = true
                        showControls = true
                    }
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> listener.enable()
                Lifecycle.Event.ON_STOP -> listener.disable()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            listener.enable()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            listener.disable()
        }
    }

    DisposableEffect(activity, isExpanded, isInPipMode) {
        if (isExpanded && !isInPipMode) {
            activity?.requestedOrientation = if (currentIsFullscreen) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
        onDispose {
            if (activity != null) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                activity.window?.let { win ->
                    WindowCompat.getInsetsController(win, win.decorView)
                        .show(WindowInsetsCompat.Type.systemBars())
                }
            }
        }
    }

    LaunchedEffect(activity, isExpanded, isFullscreen) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (isExpanded && isFullscreen) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.captionBar())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    BackHandler(enabled = isExpanded && !isInPipMode) {
        if (isFullscreen) {
            exitFullscreenToPortrait()
        } else {
            onExpandChange(false)
        }
    }

    if (isInPipMode) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            ExoPlayerSurface(
                exoPlayer = exoPlayer,
                zoomToFill = false,
                keepScreenOn = uiState.isPlaying,
                modifier = Modifier.fillMaxSize()
            )
        }
        return
    }

    if (!isExpanded) {
        FloatingGlassMiniPlayer(
            uiState = uiState,
            hazeState = hazeState,
            onExpand = { onExpandChange(true) },
            onTogglePlayPause = { playerManager.togglePlayPause() },
            onClose = { playerManager.stopAndClear() },
            modifier = modifier
        )
        return
    }

    LiquidGlassBackground(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Solid black status bar backdrop in portrait so background feed never peeks through
            if (!isFullscreen) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black)
                        .statusBarsPadding()
                )
            }

            var dragOffsetY by remember { mutableFloatStateOf(0f) }

            val videoBoxModifier = if (isFullscreen) {
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dragOffsetY > 140f) {
                                    exitFullscreenToPortrait()
                                } else if (dragOffsetY < -100f) {
                                    showLandscapeSuggestions = true
                                }
                                dragOffsetY = 0f
                            },
                            onDragCancel = { dragOffsetY = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                dragOffsetY += dragAmount
                            }
                        )
                    }
            } else {
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dragOffsetY > 120f) {
                                    onExpandChange(false)
                                }
                                dragOffsetY = 0f
                            },
                            onDragCancel = { dragOffsetY = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                if (dragAmount > 0) dragOffsetY += dragAmount
                            }
                        )
                    }
            }

            Box(
                modifier = videoBoxModifier
                    .background(Color.Black)
                    .pointerInput(isFullscreen) {
                        if (isFullscreen) {
                            var gestureScale = 1f
                            detectTransformGestures { _, _, zoom, _ ->
                                gestureScale *= zoom
                                when {
                                    !zoomToFill && gestureScale > 1.035f -> {
                                        zoomToFill = true
                                        zoomFeedbackText = "Đã thu phóng để lấp đầy màn hình"
                                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    zoomToFill && gestureScale < 0.965f -> {
                                        zoomToFill = false
                                        zoomFeedbackText = "Đã thu phóng về vừa màn hình"
                                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                }
                            }
                        }
                    }
                    .pointerInput(playerManager) {
                        detectTapGestures(
                            onTap = { showControls = !showControls },
                            onDoubleTap = { offset ->
                                val isLeftHalf = offset.x < size.width / 2f
                                val deltaMs = if (isLeftHalf) -10_000L else 10_000L
                                playerManager.seekBy(deltaMs)
                                seekFeedbackText = if (isLeftHalf) "-10 giây" else "+10 giây"
                            }
                        )
                    }
            ) {
                ExoPlayerSurface(
                    exoPlayer = exoPlayer,
                    zoomToFill = isFullscreen && zoomToFill,
                    keepScreenOn = uiState.isPlaying,
                    modifier = Modifier.fillMaxSize()
                )

                if (isFullscreen && showLandscapeSuggestions) {
                    LandscapeSuggestions(
                        videos = uiState.currentVideo?.relatedVideos.orEmpty(),
                        onClose = { showLandscapeSuggestions = false },
                        onVideoClick = { url ->
                            showLandscapeSuggestions = false
                            onRelatedVideoClick(url)
                        },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                // Always-visible thin bottom red line when OSD is hidden (YouTube style)
                if (!isFullscreen && !showControls && !uiState.isLoading) {
                    CollapsedProgressLine(
                        playerManager = playerManager,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                    )
                }

                // Custom YouTube-style OSD overlay
                androidx.compose.animation.AnimatedVisibility(
                    visible = showControls || uiState.isLoading,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.matchParentSize()
                ) {
                    YouTubePlayerOsd(
                        playerManager = playerManager,
                        uiState = uiState,
                        isFullscreen = isFullscreen,
                        onCollapseOrExitFullscreen = {
                            if (isFullscreen) exitFullscreenToPortrait() else onExpandChange(false)
                        },
                        onToggleFullscreen = {
                            if (isFullscreen) exitFullscreenToPortrait() else enterFullscreen()
                        },
                        onOpenQuality = { showQualitySheet = true },
                        onOpenSpeed = { showSpeedSheet = true },
                        onEnterPip = onEnterPip,
                        onPlayNext = { playerManager.playNextRelated() },
                        onPlayPrevious = { playerManager.playPrevious() }
                    )
                }

                seekFeedbackText?.let { label ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .liquidGlass(
                                shape = RoundedCornerShape(20.dp),
                                containerAlpha = 0.72f,
                                forceDarkOverlay = true
                            )
                            .padding(horizontal = 18.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = label,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }
                }

                zoomFeedbackText?.let { label ->
                    Text(
                        text = label,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 28.dp)
                            .liquidGlass(
                                shape = RoundedCornerShape(10.dp),
                                containerAlpha = 0.78f,
                                forceDarkOverlay = true
                            )
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    )
                }
            }

            if (!isFullscreen) {
                val details = uiState.currentVideo
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .navigationBarsPadding()
                ) {
                    if (uiState.isMadeForKids) {
                        val kidsVideoId = uiState.lastVideoUrl
                            ?.let(VideoStreamRepository::extractVideoId)
                            .orEmpty()
                        item(key = "made_for_kids_notice") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp)
                                    .liquidGlassCard(RoundedCornerShape(16.dp))
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Nội dung dành cho trẻ em",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                uiState.madeForKidsTitle?.let { title ->
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "Video dạng này khuyến khích xem trực tiếp trên ứng dụng YouTube để có trải nghiệm tốt nhất.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(
                                        enabled = kidsVideoId.isNotBlank(),
                                        onClick = { openInYouTubeApp(context, kidsVideoId) }
                                    ) {
                                        Text("Mở bằng YouTube")
                                    }
                                    OutlinedButton(onClick = {
                                        playerManager.stopAndClear()
                                        onExpandChange(false)
                                    }) {
                                        Text("Đóng")
                                    }
                                }
                            }
                        }
                    } else if (uiState.errorMessage != null) {
                        val fallbackVideoId = uiState.currentVideo?.videoId
                            ?.takeIf(String::isNotBlank)
                            ?: uiState.lastVideoUrl?.let(VideoStreamRepository::extractVideoId).orEmpty()
                        val showOpenInYouTube = fallbackVideoId.isNotBlank() &&
                            !isOfflineNetworkError(uiState.errorMessage)
                        item(key = "player_error") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp)
                                    .liquidGlassCard(RoundedCornerShape(16.dp))
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Không thể phát video",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = uiState.errorMessage.toPlayerErrorMessage(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (showOpenInYouTube) {
                                    Button(
                                        onClick = { openInYouTubeApp(context, fallbackVideoId) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Mở bằng YouTube")
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (!showOpenInYouTube) {
                                        Button(onClick = { playerManager.retry() }) {
                                            Text("Thử lại")
                                        }
                                    }
                                    OutlinedButton(onClick = {
                                        playerManager.stopAndClear()
                                        onExpandChange(false)
                                    }) {
                                        Text("Đóng")
                                    }
                                }
                            }
                        }
                    }

                    if (details != null) {
                        item(key = "video_header") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Text(
                                    text = details.title,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 18.sp,
                                        lineHeight = 24.sp
                                    ),
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = if (showDescription) 6 else 2,
                                    overflow = TextOverflow.Ellipsis
                                )

                                Spacer(modifier = Modifier.height(6.dp))

                                val viewsText = YouTubeFeedRepository.formatViewCount(details.viewCount)
                                val durText = YouTubeFeedRepository.formatDuration(details.durationSeconds)
                                val metaLine = listOf(viewsText, durText)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" • ")

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable {
                                        if (details.description.isNotBlank()) {
                                            showDescription = !showDescription
                                        }
                                    }
                                ) {
                                    Text(
                                        text = metaLine,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (details.description.isNotBlank()) {
                                        Text(
                                            text = if (showDescription) "  • Thu gọn" else "  ...thêm",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onBackground
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(12.dp))

                                // Channel row (YouTube portrait style)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (details.channelUrl.isNotBlank()) {
                                                onChannelClick(details.channelUrl, details.channelName)
                                            }
                                        },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (details.channelAvatarUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = details.channelAvatarUrl,
                                            contentDescription = details.channelName,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF1E2436))
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                    }
                                    Text(
                                        text = details.channelName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Spacer(modifier = Modifier.height(12.dp))

                                // Horizontal scrollable Liquid Glass player action chips
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    PlayerActionChip(
                                        icon = Icons.Default.Settings,
                                        label = uiState.selectedQuality?.label ?: "Chất lượng",
                                        enabled = uiState.availableQualityOptions.ifEmpty { details.qualityOptions }.isNotEmpty(),
                                        onClick = { showQualitySheet = true }
                                    )
                                    PlayerActionChip(
                                        icon = Icons.Default.Speed,
                                        label = "Tốc độ ${formatSpeed(uiState.playbackSpeed)}",
                                        onClick = { showSpeedSheet = true }
                                    )
                                    PlayerActionChip(
                                        icon = Icons.Default.PictureInPictureAlt,
                                        label = "Cửa sổ nổi",
                                        onClick = onEnterPip
                                    )
                                }

                                androidx.compose.animation.AnimatedVisibility(
                                    visible = showDescription && details.description.isNotBlank()
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .padding(top = 12.dp)
                                            .fillMaxWidth()
                                            .liquidGlassCard(RoundedCornerShape(16.dp))
                                            .padding(12.dp)
                                    ) {
                                        Text(
                                            text = "Mô tả",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onBackground
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = HtmlCompat.fromHtml(
                                                details.description,
                                                HtmlCompat.FROM_HTML_MODE_COMPACT
                                            ).toString().trim(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)
                            )

                            Text(
                                text = "Video tiếp theo",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            )
                        }

                        if (details.relatedVideos.isEmpty()) {
                            item(key = "related_loading_state") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (uiState.isRelatedLoading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = "Đang tải video gợi ý…",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        Text(
                                            text = "Chưa tìm thấy video gợi ý.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        itemsIndexed(
                            items = details.relatedVideos,
                            key = { index, related -> "rel_${related.id}_$index" }
                        ) { _, related ->
                            VideoCard(
                                video = FeedVideoItem(
                                    id = related.id,
                                    url = related.url,
                                    title = related.title,
                                    channelName = related.channelName,
                                    channelAvatarUrl = related.channelAvatarUrl,
                                    thumbnailUrl = related.thumbnailUrl,
                                    durationText = YouTubeFeedRepository.formatDuration(related.durationSeconds),
                                    durationMs = related.durationSeconds.coerceAtLeast(0L) * 1_000L,
                                    viewCountText = YouTubeFeedRepository.formatViewCount(related.viewCount),
                                    publishedTimeText = related.publishedTimeText,
                                    publishedAtMillis = related.publishedAtMillis,
                                    isLive = related.isLive,
                                    isPremiere = related.isPremiere
                                ),
                                onClick = { onRelatedVideoClick(related.url) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showQualitySheet) {
        val qualities = uiState.currentVideo?.let { details ->
            uiState.availableQualityOptions.ifEmpty { details.qualityOptions }
        }.orEmpty()
        ModalBottomSheet(
            onDismissRequest = { showQualitySheet = false },
            containerColor = Color.Transparent,
            dragHandle = null
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .liquidGlass(
                        hazeState = null,
                        shape = RoundedCornerShape(24.dp),
                        containerAlpha = 0.94f
                    )
            ) {
                QualitySelectorSheetContent(
                    qualities = qualities,
                    selectedQuality = uiState.selectedQuality,
                    onSelect = { option ->
                        playerManager.switchQuality(option)
                        showQualitySheet = false
                    }
                )
            }
        }
    }

    if (showSpeedSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSpeedSheet = false },
            containerColor = Color.Transparent,
            dragHandle = null
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .liquidGlass(
                        hazeState = null,
                        shape = RoundedCornerShape(24.dp),
                        containerAlpha = 0.94f
                    )
            ) {
                SpeedSelectorSheetContent(
                    currentSpeed = uiState.playbackSpeed,
                    onSelect = { speed ->
                        playerManager.setPlaybackSpeed(speed)
                        showSpeedSheet = false
                    }
                )
            }
        }
    }
}

private fun String.toPlayerErrorMessage(): String {
    val normalized = lowercase()
    return when {
        "unplayable" in normalized || "contentnotavailableexception" in normalized ||
            "this video is not available" in normalized ->
            "Video này không khả dụng hoặc bị giới hạn khu vực/bản quyền. Bạn có thể thử lại sau."
        "geographicrestriction" in normalized || "country" in normalized ->
            "Video này không khả dụng tại khu vực hiện tại."
        "agerestricted" in normalized || "age-restricted" in normalized ->
            "Video này yêu cầu xác minh độ tuổi hoặc đăng nhập YouTube."
        "login_required" in normalized || "login required" in normalized ->
            "Video này yêu cầu đăng nhập YouTube để phát."
        "403" in normalized || "forbidden" in normalized || "bad_http_status" in normalized ->
            "Luồng phát bị từ chối hoặc đã hết hạn. Hãy thử tải lại video."
        "timeout" in normalized || "timed out" in normalized || "quá lâu" in normalized ->
            "Kết nối tải video quá lâu. Hãy kiểm tra mạng rồi thử lại."
        "không lấy được luồng" in normalized || "no streams" in normalized || "null stream" in normalized ->
            "YouTube không cung cấp luồng phát khả dụng cho video này."
        "exception:" in normalized || normalized.startsWith("lỗi phát video:") || "player http" in normalized ->
            "Không thể tải luồng phát video lúc này. Hãy thử lại hoặc chọn video khác."
        else -> this
    }
}

@Composable
private fun YouTubePlayerOsd(
    playerManager: CleanTuberPlayerManager,
    uiState: PlayerUiState,
    isFullscreen: Boolean,
    onCollapseOrExitFullscreen: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onOpenQuality: () -> Unit,
    onOpenSpeed: () -> Unit,
    onEnterPip: () -> Unit,
    onPlayNext: () -> Unit,
    onPlayPrevious: () -> Unit
) {
    val progress by playerManager.progressState.collectAsState()
    val hasNext = uiState.currentVideo?.relatedVideos?.isNotEmpty() == true
    val qualityText = uiState.selectedQuality?.label ?: "Auto"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.Black.copy(alpha = 0.62f),
                        Color.Black.copy(alpha = 0.30f),
                        Color.Black.copy(alpha = 0.70f)
                    )
                )
            )
            .then(if (isFullscreen) Modifier.safeDrawingPadding() else Modifier)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        // TOP BAR
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassCircleButton(
                    icon = Icons.Default.KeyboardArrowDown,
                    contentDescription = if (isFullscreen) "Thoát toàn màn hình" else "Thu nhỏ",
                    forceDarkOverlay = true,
                    onClick = onCollapseOrExitFullscreen
                )

                if (isFullscreen && uiState.currentVideo != null) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiState.currentVideo.title,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (uiState.currentVideo.channelName.isNotBlank()) {
                            Text(
                                text = uiState.currentVideo.channelName,
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (uiState.playbackSpeed != 1.0f || isFullscreen) {
                    Row(
                        modifier = Modifier
                            .height(34.dp)
                            .liquidGlass(
                                shape = RoundedCornerShape(17.dp),
                                containerAlpha = 0.52f,
                                forceDarkOverlay = true
                            )
                            .clickable(onClick = onOpenSpeed)
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatSpeed(uiState.playbackSpeed),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .liquidGlass(
                            shape = RoundedCornerShape(17.dp),
                            containerAlpha = 0.52f,
                            forceDarkOverlay = true
                        )
                        .clickable(enabled = (uiState.currentVideo?.let { details ->
                            uiState.availableQualityOptions.ifEmpty { details.qualityOptions }.isNotEmpty()
                        } == true)) {
                            onOpenQuality()
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Chất lượng",
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = qualityText,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                GlassCircleButton(
                    icon = Icons.Default.PictureInPictureAlt,
                    contentDescription = "PiP",
                    forceDarkOverlay = true,
                    onClick = onEnterPip
                )
            }
        }

        // CENTER PLAYBACK CONTROLS (YouTube style)
        Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(if (isFullscreen) 32.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.SkipPrevious,
                contentDescription = "Video trước",
                tint = if (uiState.hasPrevious) Color.White else Color.White.copy(alpha = 0.35f),
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(enabled = uiState.hasPrevious, onClick = onPlayPrevious)
                    .padding(4.dp)
            )

            Icon(
                imageVector = Icons.Default.Replay10,
                contentDescription = "Tua lại 10 giây",
                tint = Color.White,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable { playerManager.seekBy(-10_000L) }
                    .padding(4.dp)
            )

            Box(
                modifier = Modifier
                    .size(if (isFullscreen) 64.dp else 54.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable(enabled = !uiState.isLoading) {
                        playerManager.togglePlayPause()
                    },
                contentAlignment = Alignment.Center
            ) {
                if (uiState.isLoading) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(30.dp)
                    )
                } else {
                    Icon(
                        imageVector = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (uiState.isPlaying) "Tạm dừng" else "Phát",
                        tint = Color.White,
                        modifier = Modifier.size(if (isFullscreen) 38.dp else 32.dp)
                    )
                }
            }

            Icon(
                imageVector = Icons.Default.Forward10,
                contentDescription = "Tua tới 10 giây",
                tint = Color.White,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable { playerManager.seekBy(10_000L) }
                    .padding(4.dp)
            )

            Icon(
                imageVector = Icons.Default.SkipNext,
                contentDescription = "Video tiếp theo",
                tint = if (hasNext) Color.White else Color.White.copy(alpha = 0.35f),
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(enabled = hasNext, onClick = onPlayNext)
                    .padding(4.dp)
            )
        }

        // BOTTOM TIMELINE + TIME + FULLSCREEN
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${formatMillis(progress.currentPositionMs)} / ${formatMillis(progress.durationMs)}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )

                Icon(
                    imageVector = if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDescription = "Toàn màn hình",
                    tint = Color.White,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onToggleFullscreen)
                        .padding(4.dp)
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            YouTubeSeekBar(
                progress = progress,
                onSeekTo = { targetMs -> playerManager.seekTo(targetMs) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
            )

            if (isFullscreen) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val nextItem = uiState.currentVideo?.relatedVideos?.firstOrNull()
                    if (nextItem != null) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .clickable(onClick = onPlayNext)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Tiếp theo",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            AsyncImage(
                                model = nextItem.thumbnailUrl,
                                contentDescription = nextItem.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 44.dp, height = 26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollapsedProgressLine(
    playerManager: CleanTuberPlayerManager,
    modifier: Modifier = Modifier
) {
    val progress by playerManager.progressState.collectAsState()
    val duration = progress.durationMs.coerceAtLeast(1L)
    val playedFraction = (progress.currentPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    val bufferedFraction = (progress.bufferedPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    Canvas(modifier = modifier.height(2.5.dp)) {
        val y = size.height / 2f
        drawLine(
            color = Color.White.copy(alpha = 0.25f),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = size.height
        )
        drawLine(
            color = Color.White.copy(alpha = 0.50f),
            start = Offset(0f, y),
            end = Offset(size.width * bufferedFraction, y),
            strokeWidth = size.height
        )
        drawLine(
            color = YOUTUBE_RED,
            start = Offset(0f, y),
            end = Offset(size.width * playedFraction, y),
            strokeWidth = size.height
        )
    }
}

@Composable
private fun YouTubeSeekBar(
    progress: PlaybackProgress,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val duration = progress.durationMs.coerceAtLeast(1L)
    val actualFraction = (progress.currentPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    val bufferedFraction = (progress.bufferedPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    val displayFraction = if (isDragging) dragFraction else actualFraction

    Box(
        modifier = modifier
            .pointerInput(duration) {
                detectTapGestures { offset ->
                    val fraction = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekTo((fraction * duration).toLong())
                }
            }
            .pointerInput(duration) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        dragFraction = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dragFraction = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        onSeekTo((dragFraction * duration).toLong())
                        isDragging = false
                    },
                    onDragCancel = { isDragging = false }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
        ) {
            val cy = size.height / 2f
            val trackHeight = 3.dp.toPx()
            val thumbRadius = if (isDragging) 8.dp.toPx() else 6.dp.toPx()

            // Background track
            drawLine(
                color = Color.White.copy(alpha = 0.28f),
                start = Offset(0f, cy),
                end = Offset(size.width, cy),
                strokeWidth = trackHeight,
                cap = StrokeCap.Round
            )
            // Buffered track
            drawLine(
                color = Color.White.copy(alpha = 0.52f),
                start = Offset(0f, cy),
                end = Offset(size.width * bufferedFraction, cy),
                strokeWidth = trackHeight,
                cap = StrokeCap.Round
            )
            // Played red track
            val thumbX = size.width * displayFraction
            drawLine(
                color = YOUTUBE_RED,
                start = Offset(0f, cy),
                end = Offset(thumbX, cy),
                strokeWidth = trackHeight,
                cap = StrokeCap.Round
            )
            // Thumb dot
            drawCircle(
                color = YOUTUBE_RED,
                radius = thumbRadius,
                center = Offset(thumbX, cy)
            )
        }
    }
}

@Composable
private fun PlayerActionChip(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .liquidGlassCard(RoundedCornerShape(20.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground
        )
    }
}

@Composable
private fun GlassCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    forceDarkOverlay: Boolean = false
) {
    Box(
        modifier = modifier
            .size(34.dp)
            .liquidGlass(
                shape = CircleShape,
                containerAlpha = 0.52f,
                forceDarkOverlay = forceDarkOverlay
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (forceDarkOverlay) Color.White else MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun FloatingGlassMiniPlayer(
    uiState: PlayerUiState,
    hazeState: HazeState,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(64.dp)
            .liquidGlass(
                hazeState = hazeState,
                shape = RoundedCornerShape(22.dp)
            )
            .clickable(onClick = onExpand)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = uiState.currentVideo?.thumbnailUrl,
            contentDescription = uiState.currentVideo?.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .width(86.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF1A1F2E))
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = uiState.currentVideo?.title ?: "Đang tải...",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                modifier = Modifier.basicMarquee()
            )
            Text(
                text = uiState.currentVideo?.channelName.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        GlassCircleButton(
            icon = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
            contentDescription = if (uiState.isPlaying) "Tạm dừng" else "Phát",
            onClick = onTogglePlayPause
        )

        Spacer(modifier = Modifier.width(6.dp))

        GlassCircleButton(
            icon = Icons.Default.Close,
            contentDescription = "Đóng trình phát",
            onClick = onClose
        )
    }
}

@Composable
private fun QualitySelectorSheetContent(
    qualities: List<VideoQualityOption>,
    selectedQuality: VideoQualityOption?,
    onSelect: (VideoQualityOption) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp, bottom = 20.dp)
    ) {
        Text(
            text = "Chất lượng video",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        LazyColumn {
            itemsIndexed(
                items = qualities,
                key = { index, option -> "${option.id}_$index" }
            ) { _, option ->
                val isSelected = option.id == selectedQuality?.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(option) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Đang chọn",
                            tint = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedSelectorSheetContent(
    currentSpeed: Float,
    onSelect: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp, bottom = 20.dp)
    ) {
        Text(
            text = "Tốc độ phát",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        PLAYBACK_SPEEDS.forEach { speed ->
            val isSelected = kotlin.math.abs(speed - currentSpeed) < 0.01f
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(speed) }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (speed == 1.0f) "Chuẩn (1x)" else formatSpeed(speed),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Đang chọn",
                        tint = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun LandscapeSuggestions(
    videos: List<RelatedVideoItem>,
    onClose: () -> Unit,
    onVideoClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.94f))
            .padding(vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Video khác", color = Color.White, fontWeight = FontWeight.Bold)
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Đóng video gợi ý",
                tint = Color.White,
                modifier = Modifier.clickable(onClick = onClose).padding(6.dp)
            )
        }
        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(videos, key = { index, item -> "landscape_${item.id}_$index" }) { _, item ->
                Column(
                    modifier = Modifier
                        .width(220.dp)
                        .clickable { onVideoClick(item.url) }
                ) {
                    AsyncImage(
                        model = item.thumbnailUrl,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(118.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Text(
                        text = item.title,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun ExoPlayerSurface(
    exoPlayer: ExoPlayer,
    zoomToFill: Boolean = false,
    keepScreenOn: Boolean = false,
    modifier: Modifier = Modifier
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.player_view_surface, null, false) as PlayerView).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                player = exoPlayer
                useController = false
                this.keepScreenOn = keepScreenOn
                resizeMode = if (zoomToFill) {
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
                Log.d(
                    "CleanTuberQuality",
                    "playerView created surface=SurfaceView resizeMode=${if (zoomToFill) "RESIZE_MODE_ZOOM" else "RESIZE_MODE_FIT"}"
                )
            }
        },
        update = { view ->
            if (view.player !== exoPlayer) {
                view.player = exoPlayer
            }
            view.useController = false
            view.keepScreenOn = keepScreenOn
            val targetResizeMode = if (zoomToFill) {
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            } else {
                AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            if (view.resizeMode != targetResizeMode) {
                view.resizeMode = targetResizeMode
                Log.d(
                    "CleanTuberQuality",
                    "playerView surface=SurfaceView resizeMode=${if (zoomToFill) "RESIZE_MODE_ZOOM" else "RESIZE_MODE_FIT"}"
                )
            }
        },
        onRelease = { view ->
            view.player = null
        }
    )
}

private const val ORIENTATION_DEBOUNCE_MS = 200L

private fun formatMillis(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        "%d:%02d:%02d".format(h, m, s)
    } else {
        "%d:%02d".format(m, s)
    }
}

private fun isOfflineNetworkError(message: String): Boolean {
    val normalized = message.lowercase()
    return "unknownhost" in normalized ||
        "connectexception" in normalized ||
        "no route to host" in normalized ||
        "network is unreachable" in normalized ||
        "failed to connect" in normalized ||
        "sockettimeout" in normalized ||
        "timed out" in normalized ||
        "timeout" in normalized ||
        "kiểm tra mạng" in normalized ||
        "quá lâu" in normalized
}

private fun openInYouTubeApp(context: Context, videoId: String) {
    if (videoId.isBlank()) return
    val watchUri = Uri.parse("https://www.youtube.com/watch?v=$videoId")
    val youtubeIntent = Intent(Intent.ACTION_VIEW, watchUri).apply {
        setPackage("com.google.android.youtube")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val browserIntent = Intent(Intent.ACTION_VIEW, watchUri).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(youtubeIntent)
    }.onFailure {
        runCatching { context.startActivity(browserIntent) }
    }
}

private fun formatSpeed(speed: Float): String {
    return if (speed % 1.0f == 0f) "${speed.toInt()}x" else "${speed}x"
}
