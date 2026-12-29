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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Sensors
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import com.cleantuber.app.BuildConfig
import com.cleantuber.app.R
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.data.repository.RelatedVideoItem
import com.cleantuber.app.data.repository.VideoQualityOption
import com.cleantuber.app.data.repository.VideoStreamRepository
import com.cleantuber.app.data.repository.YouTubeFeedRepository
import com.cleantuber.app.player.CleanTuberPlayerManager
import com.cleantuber.app.player.Phase1DebugLane
import com.cleantuber.app.player.PlaybackProgress
import com.cleantuber.app.player.PlayerUiState
import com.cleantuber.app.ui.components.VideoCard
import com.cleantuber.app.ui.theme.LiquidGlassBackground
import com.cleantuber.app.ui.theme.LocalIsDarkTheme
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
    showDebugStatsOverlay: Boolean = false,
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
    var doubleTapSide by remember { mutableIntStateOf(0) } // -1=left, 1=right, 0=none
    var doubleTapSeconds by remember { mutableIntStateOf(0) }
    var doubleTapTrigger by remember { mutableIntStateOf(0) }
    var osdSeekDeltaSeconds by remember { mutableIntStateOf(0) }
    var osdSeekTrigger by remember { mutableIntStateOf(0) }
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

    LaunchedEffect(doubleTapTrigger) {
        if (doubleTapTrigger > 0) {
            delay(750L)
            doubleTapSide = 0
            doubleTapSeconds = 0
        }
    }

    LaunchedEffect(osdSeekTrigger) {
        if (osdSeekTrigger > 0) {
            delay(850L)
            osdSeekDeltaSeconds = 0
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
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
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
        when {
            isFullscreen && showLandscapeSuggestions -> showLandscapeSuggestions = false
            isFullscreen -> exitFullscreenToPortrait()
            else -> onExpandChange(false)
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
                    .pointerInput(showLandscapeSuggestions, zoomToFill) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var totalDx = 0f
                            var totalDy = 0f
                            var lockedVertical = false
                            var isPinch = false
                            var gestureScale = 1f
                            var zoomTriggered = false

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                if (pressed.size >= 2) {
                                    isPinch = true
                                    val zoom = event.calculateZoom()
                                    if (zoom.isFinite() && zoom != 1f) {
                                        gestureScale *= zoom
                                        if (!zoomTriggered) {
                                            when {
                                                !zoomToFill && gestureScale > 1.035f -> {
                                                    zoomToFill = true
                                                    zoomTriggered = true
                                                    zoomFeedbackText = "Đã thu phóng để lấp đầy màn hình"
                                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                                }
                                                zoomToFill && gestureScale < 0.965f -> {
                                                    zoomToFill = false
                                                    zoomTriggered = true
                                                    zoomFeedbackText = "Đã thu phóng về vừa màn hình"
                                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                                }
                                            }
                                        }
                                        pressed.forEach { it.consume() }
                                    }
                                    continue
                                }

                                if (isPinch) continue
                                val change = pressed.first()
                                if (change.isConsumed) continue
                                val delta = change.position - change.previousPosition
                                totalDx += delta.x
                                totalDy += delta.y

                                if (!lockedVertical && kotlin.math.abs(totalDy) > touchSlop &&
                                    kotlin.math.abs(totalDy) > kotlin.math.abs(totalDx) * 1.25f
                                ) {
                                    lockedVertical = true
                                }
                                if (lockedVertical) {
                                    change.consume()
                                }
                            }

                            if (!isPinch && lockedVertical) {
                                if (totalDy < -90f && !showLandscapeSuggestions) {
                                    showLandscapeSuggestions = true
                                    showControls = false
                                } else if (totalDy > 140f) {
                                    if (showLandscapeSuggestions) {
                                        showLandscapeSuggestions = false
                                    } else {
                                        exitFullscreenToPortrait()
                                    }
                                }
                            }
                        }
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
                    .pointerInput(playerManager, showLandscapeSuggestions) {
                        detectTapGestures(
                            onTap = {
                                if (showLandscapeSuggestions) {
                                    showLandscapeSuggestions = false
                                } else {
                                    showControls = !showControls
                                }
                            },
                            onDoubleTap = { offset ->
                                if (showLandscapeSuggestions) return@detectTapGestures
                                val leftLimit = size.width * 0.38f
                                val rightLimit = size.width * 0.62f
                                when {
                                    offset.x < leftLimit -> {
                                        playerManager.seekBy(-10_000L)
                                        doubleTapSeconds = if (doubleTapSide == -1) doubleTapSeconds + 10 else 10
                                        doubleTapSide = -1
                                        doubleTapTrigger++
                                    }
                                    offset.x > rightLimit -> {
                                        playerManager.seekBy(10_000L)
                                        doubleTapSeconds = if (doubleTapSide == 1) doubleTapSeconds + 10 else 10
                                        doubleTapSide = 1
                                        doubleTapTrigger++
                                    }
                                    else -> {
                                        playerManager.togglePlayPause()
                                    }
                                }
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

                // Always-visible thin bottom red line when OSD is hidden (YouTube style)
                if (!isFullscreen && !showControls && !uiState.isLoading) {
                    CollapsedProgressLine(
                        playerManager = playerManager,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                    )
                }

                // Custom YouTube-style OSD overlay (auto-hidden while swipe-up suggestions sheet is open)
                androidx.compose.animation.AnimatedVisibility(
                    visible = (showControls || uiState.isLoading) && !(isFullscreen && showLandscapeSuggestions),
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
                        onPlayPrevious = { playerManager.playPrevious() },
                        onOpenSuggestions = {
                            showLandscapeSuggestions = true
                            showControls = false
                        },
                        onOsdSeek = { deltaSec ->
                            osdSeekDeltaSeconds = if (osdSeekDeltaSeconds != 0 && (osdSeekDeltaSeconds > 0) == (deltaSec > 0)) {
                                osdSeekDeltaSeconds + deltaSec
                            } else {
                                deltaSec
                            }
                            osdSeekTrigger++
                        }
                    )
                }

                // Fullscreen swipe-up related videos shelf (YouTube-style horizontal carousel with Liquid Glass finish)
                androidx.compose.animation.AnimatedVisibility(
                    visible = isFullscreen && showLandscapeSuggestions,
                    enter = slideInVertically(
                        initialOffsetY = { it / 2 },
                        animationSpec = tween(durationMillis = 260)
                    ) + fadeIn(animationSpec = tween(durationMillis = 220)),
                    exit = slideOutVertically(
                        targetOffsetY = { it / 2 },
                        animationSpec = tween(durationMillis = 200)
                    ) + fadeOut(animationSpec = tween(durationMillis = 180)),
                    modifier = Modifier.matchParentSize()
                ) {
                    LandscapeSuggestions(
                        videos = uiState.currentVideo?.relatedVideos.orEmpty(),
                        onClose = { showLandscapeSuggestions = false },
                        onVideoClick = { url ->
                            showLandscapeSuggestions = false
                            onRelatedVideoClick(url)
                        }
                    )
                }

                // Pure Compose YouTube-style double-tap arc ripple + 3 animated chevrons (NO Haze, does NOT block center).
                if (doubleTapSide != 0 && doubleTapSeconds > 0) {
                    YouTubeDoubleTapSeekOverlay(
                        isLeft = doubleTapSide == -1,
                        seconds = doubleTapSeconds,
                        trigger = doubleTapTrigger,
                        modifier = Modifier.matchParentSize()
                    )
                }

                // Compact red pill placed low above the seekbar for OSD -10/+10 button feedback (never covers center).
                if (osdSeekDeltaSeconds != 0) {
                    val isForward = osdSeekDeltaSeconds > 0
                    Box(
                        modifier = Modifier
                            .align(if (isForward) Alignment.BottomEnd else Alignment.BottomStart)
                            .padding(
                                start = 18.dp,
                                end = 18.dp,
                                bottom = if (isFullscreen) 78.dp else 46.dp
                            )
                            .clip(RoundedCornerShape(14.dp))
                            .background(YOUTUBE_RED)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (isForward) "+${osdSeekDeltaSeconds}s" else "${osdSeekDeltaSeconds}s",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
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

                uiState.fallbackNotice?.let { notice ->
                    Text(
                        text = notice,
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black.copy(alpha = 0.78f))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                if (BuildConfig.DEBUG && showDebugStatsOverlay) {
                    Phase1StatsForNerdsOverlay(
                        playerManager = playerManager,
                        isFullscreen = isFullscreen,
                        modifier = Modifier.align(Alignment.BottomEnd)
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
                                    val chipQualityLabel = uiState.activeQualityLabel?.takeIf { it.isNotBlank() }
                                        ?: formatUiQualityLabel(uiState.selectedQuality, uiState.activeFormatIsHdr, fallback = "Chất lượng")
                                    PlayerActionChip(
                                        icon = Icons.Default.Settings,
                                        label = chipQualityLabel,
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
        val isDarkTheme = LocalIsDarkTheme.current
        val isAdaptiveAutoSelected = uiState.selectedQuality == null ||
            uiState.selectedQuality.id == "hls_auto" ||
            uiState.selectedQuality.id == "dash_auto" ||
            uiState.selectedQuality.id == "adaptive_auto"
        // Guarantee identical label across header, checked row, and button chip.
        // For Auto/adaptive and livestream modes, prefer the real Media3 format label.
        val currentQualityDisplay = if (isAdaptiveAutoSelected || uiState.currentVideo?.isLive == true) {
            uiState.activeQualityLabel?.takeIf { it.isNotBlank() }
                ?: formatUiQualityLabel(uiState.selectedQuality, uiState.activeFormatIsHdr, fallback = "Auto")
        } else {
            formatUiQualityLabel(uiState.selectedQuality, uiState.activeFormatIsHdr, fallback = "Auto")
        }
        if (isFullscreen) {
            // Centered theme-aware card over fullscreen video: NO Haze over SurfaceView, high opacity + subtle border.
            Dialog(
                onDismissRequest = { showQualitySheet = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 380.dp)
                        .heightIn(max = 360.dp)
                        .liquidGlass(
                            hazeState = null,
                            shape = RoundedCornerShape(20.dp),
                            containerAlpha = if (isDarkTheme) 0.95f else 0.97f
                        )
                ) {
                    QualitySelectorSheetContent(
                        qualities = qualities,
                        selectedQuality = uiState.selectedQuality,
                        currentQualityLabel = currentQualityDisplay,
                        activeFormatIsHdr = uiState.activeFormatIsHdr,
                        onSelect = { option ->
                            playerManager.switchQuality(option)
                            showQualitySheet = false
                        }
                    )
                }
            }
        } else {
            // Portrait Liquid Glass bottom sheet (SurfaceView stays completely outside hazeSource).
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
                            shape = RoundedCornerShape(20.dp),
                            containerAlpha = if (isDarkTheme) 0.94f else 0.96f
                        )
                ) {
                    QualitySelectorSheetContent(
                        qualities = qualities,
                        selectedQuality = uiState.selectedQuality,
                        currentQualityLabel = currentQualityDisplay,
                        activeFormatIsHdr = uiState.activeFormatIsHdr,
                        onSelect = { option ->
                            playerManager.switchQuality(option)
                            showQualitySheet = false
                        }
                    )
                }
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
    onPlayPrevious: () -> Unit,
    onOpenSuggestions: () -> Unit = {},
    onOsdSeek: (Int) -> Unit = {}
) {
    val progress by playerManager.progressState.collectAsState()
    val hasNext = uiState.currentVideo?.relatedVideos?.isNotEmpty() == true
    val qualityText = uiState.activeQualityLabel?.takeIf { it.isNotBlank() }
        ?: formatUiQualityLabel(uiState.selectedQuality, uiState.activeFormatIsHdr, fallback = "Auto")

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
                    .clickable {
                        playerManager.seekBy(-10_000L)
                        onOsdSeek(-10)
                    }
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
                    .clickable {
                        playerManager.seekBy(10_000L)
                        onOsdSeek(10)
                    }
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
                val isLivePlayback = progress.isLive || uiState.currentVideo?.isLive == true
                if (isLivePlayback) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!progress.isAtLiveEdge && progress.liveOffsetMs > 0L) {
                            Text(
                                text = "-${formatMillis(progress.liveOffsetMs)}",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { playerManager.seekToLiveEdge() }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (progress.isAtLiveEdge) YOUTUBE_RED else Color(0xFFAAAAAA)
                                    )
                            )
                            Text(
                                text = "Trực tiếp",
                                color = if (progress.isAtLiveEdge) Color.White else Color(0xFFD0D0D0),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                } else {
                    Text(
                        text = "${formatMillis(progress.currentPositionMs)} / ${formatMillis(progress.durationMs)}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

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
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.Black.copy(alpha = 0.62f))
                                .border(
                                    width = 0.75.dp,
                                    color = Color.White.copy(alpha = 0.22f),
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .clickable(onClick = onOpenSuggestions)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowUp,
                                contentDescription = "Vuốt lên xem video khác",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = "Tiếp theo",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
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
    val hasValidDuration = progress.durationMs > 0L
    val safeDuration = progress.durationMs.coerceAtLeast(1L)
    val playedFraction = when {
        progress.isLive && progress.isAtLiveEdge -> 1f
        !hasValidDuration -> if (progress.isLive) 1f else 0f
        else -> (progress.currentPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    }
    val bufferedFraction = when {
        progress.isLive && progress.isAtLiveEdge -> 1f
        !hasValidDuration -> if (progress.isLive) 1f else 0f
        else -> (progress.bufferedPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    }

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
    var barWidthPx by remember { mutableIntStateOf(0) }
    var pillWidthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    val duration = progress.durationMs
    val hasValidDuration = duration > 0L
    val safeDuration = duration.coerceAtLeast(1L)
    val actualFraction = when {
        progress.isLive && progress.isAtLiveEdge -> 1f
        !hasValidDuration -> if (progress.isLive) 1f else 0f
        else -> (progress.currentPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    }
    val bufferedFraction = when {
        progress.isLive && progress.isAtLiveEdge -> 1f
        !hasValidDuration -> if (progress.isLive) 1f else 0f
        else -> (progress.bufferedPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    }
    val displayFraction = (if (isDragging) dragFraction else actualFraction).let {
        if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
    }

    Box(
        modifier = modifier
            .onSizeChanged { barWidthPx = it.width }
            .pointerInput(safeDuration, hasValidDuration) {
                if (!hasValidDuration) return@pointerInput
                detectTapGestures { offset ->
                    val fraction = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekTo((fraction * safeDuration).toLong())
                }
            }
            .pointerInput(safeDuration, hasValidDuration) {
                if (!hasValidDuration) return@pointerInput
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
                        onSeekTo((dragFraction * safeDuration).toLong())
                        isDragging = false
                    },
                    onDragCancel = { isDragging = false }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        if (isDragging && hasValidDuration) {
            val targetMs = (dragFraction * safeDuration).toLong().coerceIn(0L, safeDuration)
            val targetTimeText = formatMillis(targetMs)
            val deltaSeconds = (((dragFraction - actualFraction) * safeDuration) / 1000f).roundToInt()
            val deltaText = when {
                deltaSeconds > 0 -> "+${deltaSeconds}s"
                deltaSeconds < 0 -> "${deltaSeconds}s"
                else -> null
            }
            val liftPx = with(density) { 42.dp.roundToPx() }
            val maxOffsetX = (barWidthPx - pillWidthPx).coerceAtLeast(0)
            val desiredX = (barWidthPx * displayFraction - pillWidthPx / 2f).roundToInt()
            val clampedX = desiredX.coerceIn(0, maxOffsetX)

            Row(
                modifier = Modifier
                    .onSizeChanged { pillWidthPx = it.width }
                    .offset { IntOffset(x = clampedX, y = -liftPx) }
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.80f))
                    .border(
                        width = 0.75.dp,
                        color = Color.White.copy(alpha = 0.22f),
                        shape = RoundedCornerShape(14.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = targetTimeText,
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum"
                    ),
                    maxLines = 1
                )
                if (deltaText != null) {
                    Text(
                        text = deltaText,
                        style = TextStyle(
                            color = YOUTUBE_RED,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        ),
                        maxLines = 1
                    )
                }
            }
        }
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
    currentQualityLabel: String,
    activeFormatIsHdr: Boolean,
    onSelect: (VideoQualityOption) -> Unit
) {
    val isDarkTheme = LocalIsDarkTheme.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 14.dp)
    ) {
        // Drag handle (36dp x 4dp) adapting to Light/Dark theme
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .width(36.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(
                        alpha = if (isDarkTheme) 0.40f else 0.35f
                    )
                )
        )
        Spacer(modifier = Modifier.height(14.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Chất lượng video hiện tại",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = " • $currentQualityLabel",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            itemsIndexed(
                items = qualities,
                key = { index, option -> "${option.id}_$index" }
            ) { _, option ->
                val isSelected = option.id == selectedQuality?.id
                val rowLabel = formatUiQualityLabel(
                    option = option,
                    activeFormatIsHdr = if (isSelected) activeFormatIsHdr else option.isHdr,
                    fallback = option.label
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onSelect(option) }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = rowLabel,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        fontSize = 15.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Đang chọn",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Single shared UI quality label formatter used across menu rows, header, OSD pill, and video action chip.
 * Ensures zero raw keys (hd1440, large, medium, small, tiny) ever leak to the UI and HDR matches real output.
 */
private fun formatUiQualityLabel(
    option: VideoQualityOption?,
    activeFormatIsHdr: Boolean,
    fallback: String = "Auto"
): String {
    if (option == null) return fallback
    val effectiveHdr = option.isHdr && activeFormatIsHdr
    return option.displayLabelWithHdr(effectiveHdr)
}

/**
 * Pure Compose YouTube-style double-tap seek feedback (arc ripple + 3 animated chevrons + accumulated seconds).
 * Does NOT use Haze over SurfaceView and stays strictly on the tapped side without covering center controls.
 */
@Composable
private fun YouTubeDoubleTapSeekOverlay(
    isLeft: Boolean,
    seconds: Int,
    trigger: Int,
    modifier: Modifier = Modifier
) {
    val rippleProgress = remember { Animatable(0f) }
    val chevronPhase = remember { Animatable(0f) }

    LaunchedEffect(trigger) {
        rippleProgress.snapTo(0f)
        rippleProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 550, easing = LinearEasing)
        )
    }
    LaunchedEffect(trigger) {
        chevronPhase.snapTo(0f)
        chevronPhase.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 650, easing = LinearEasing)
        )
    }

    Box(modifier = modifier.clipToBounds()) {
        // Translucent curved half-moon arc ripple clipped strictly inside the player box.
        Canvas(modifier = Modifier.fillMaxSize()) {
            val arcWidth = size.width * 0.44f
            val arcHeight = size.height * 1.45f
            val topY = (size.height - arcHeight) / 2f
            val startX = if (isLeft) -arcWidth * 0.16f else size.width - arcWidth * 0.84f

            drawOval(
                color = Color.White.copy(alpha = 0.22f * (1f - rippleProgress.value * 0.35f)),
                topLeft = Offset(startX, topY),
                size = Size(arcWidth, arcHeight)
            )
            // Expanding inner ripple ring
            val centerX = if (isLeft) size.width * 0.18f else size.width * 0.82f
            val maxRadius = size.width * 0.28f
            drawCircle(
                color = Color.White.copy(alpha = (0.18f * (1f - rippleProgress.value)).coerceAtLeast(0f)),
                radius = maxRadius * (0.25f + 0.75f * rippleProgress.value),
                center = Offset(centerX, size.height / 2f)
            )
        }

        Column(
            modifier = Modifier
                .align(if (isLeft) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // 3 sequentially animated chevrons pointing in seek direction
            Canvas(modifier = Modifier.width(56.dp).height(20.dp)) {
                val count = 3
                val stepW = size.width / count
                val cy = size.height / 2f
                val arrowH = size.height * 0.42f
                val arrowW = stepW * 0.46f
                val phase = chevronPhase.value * 3f
                val stroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

                for (i in 0 until count) {
                    val order = if (isLeft) (count - 1 - i) else i
                    val dist = kotlin.math.abs((phase % 3f) - order)
                    val alpha = (1f - dist * 0.55f).coerceIn(0.28f, 1f)
                    val cx = stepW * (i + 0.5f)
                    val path = Path().apply {
                        if (isLeft) {
                            moveTo(cx + arrowW / 2f, cy - arrowH)
                            lineTo(cx - arrowW / 2f, cy)
                            lineTo(cx + arrowW / 2f, cy + arrowH)
                        } else {
                            moveTo(cx - arrowW / 2f, cy - arrowH)
                            lineTo(cx + arrowW / 2f, cy)
                            lineTo(cx - arrowW / 2f, cy + arrowH)
                        }
                    }
                    drawPath(path = path, color = Color.White.copy(alpha = alpha), style = stroke)
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "$seconds giây",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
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
    var sheetDragY by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.Black.copy(alpha = 0.72f),
                        Color.Black.copy(alpha = 0.68f),
                        Color.Black.copy(alpha = 0.90f)
                    )
                )
            )
            .pointerInput(onClose) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (sheetDragY > 110f) onClose()
                        sheetDragY = 0f
                    },
                    onDragCancel = { sheetDragY = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        if (dragAmount > 0f || sheetDragY > 0f) {
                            sheetDragY = (sheetDragY + dragAmount).coerceAtLeast(0f)
                        }
                    }
                )
            }
            .pointerInput(onClose) {
                detectTapGestures(onTap = { onClose() })
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top bar: "Video khác" + subtle drag pill + Close button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Video khác",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.35f))
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Đóng video gợi ý",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (videos.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Chưa có video đề xuất tiếp theo",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    itemsIndexed(videos, key = { index, item -> "landscape_${item.id}_$index" }) { _, item ->
                        Column(
                            modifier = Modifier
                                .width(248.dp)
                                .clickable { onVideoClick(item.url) }
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1A1F2B))
                                    .border(
                                        width = 0.75.dp,
                                        color = Color.White.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(12.dp)
                                    )
                            ) {
                                AsyncImage(
                                    model = item.thumbnailUrl,
                                    contentDescription = item.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )

                                when {
                                    item.isLive -> {
                                        Row(
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(8.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color(0xFFE1002D))
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Sensors,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Text(
                                                text = "TRỰC TIẾP",
                                                color = Color.White,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                    item.durationSeconds > 0L -> {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(8.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color(0xCC000000))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = YouTubeFeedRepository.formatDuration(item.durationSeconds),
                                                color = Color.White,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top
                            ) {
                                val avatarModifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .then(
                                        if (item.isLive) {
                                            Modifier.border(1.5.dp, Color(0xFFE1002D), CircleShape)
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .background(Color(0xFF1F2633))
                                if (item.channelAvatarUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = item.channelAvatarUrl,
                                        contentDescription = item.channelName,
                                        contentScale = ContentScale.Crop,
                                        modifier = avatarModifier
                                    )
                                } else {
                                    Box(
                                        modifier = avatarModifier,
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Person,
                                            contentDescription = null,
                                            tint = Color.White.copy(alpha = 0.7f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(10.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        lineHeight = 17.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val viewsText = if (item.isLive && item.viewCount > 0L) {
                                        YouTubeFeedRepository.formatViewCount(item.viewCount)
                                            .replace("lượt xem", "đang xem")
                                    } else {
                                        YouTubeFeedRepository.formatViewCount(item.viewCount)
                                    }
                                    val meta = listOf(
                                        item.channelName,
                                        viewsText,
                                        item.publishedTimeText
                                    )
                                        .map(String::trim)
                                        .filter(String::isNotBlank)
                                        .joinToString(" • ")
                                    if (meta.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = meta,
                                            color = Color.White.copy(alpha = 0.72f),
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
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

/**
 * Phase 1 temporary Stats for nerds overlay (BuildConfig.DEBUG only).
 * Uses plain semi-transparent scrim (no Haze over SurfaceView) and does not alter main UI controls.
 */
@Composable
private fun Phase1StatsForNerdsOverlay(
    playerManager: CleanTuberPlayerManager,
    isFullscreen: Boolean,
    modifier: Modifier = Modifier
) {
    val stats by playerManager.debugStats.collectAsState()
    val safeMod = if (isFullscreen) modifier.safeDrawingPadding() else modifier

    if (!stats.overlayExpanded) {
        Box(
            modifier = safeMod
                .padding(end = 12.dp, bottom = if (isFullscreen) 72.dp else 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.65f))
                .clickable { playerManager.setPhase1OverlayExpanded(true) }
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            val tag = buildString {
                append("DBG")
                if (stats.lane != Phase1DebugLane.OFF) append(" ${stats.lane.shortLabel}")
                if (stats.renderedSize != "-") append(" ${stats.renderedSize}")
                if (stats.videoFormatIsHdr) append(" HDR")
            }
            Text(
                text = tag,
                color = if (stats.laneStatus.startsWith("NOT FOUND") || stats.laneStatus.startsWith("FAIL")) {
                    Color(0xFFFF6B6B)
                } else if (stats.videoFormatIsHdr) {
                    Color(0xFFFFD166)
                } else {
                    Color(0xFF80ED99)
                },
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        return
    }

    Column(
        modifier = safeMod
            .padding(start = 6.dp, top = 6.dp, end = 6.dp, bottom = 6.dp)
            .fillMaxWidth(if (isFullscreen) 0.58f else 0.96f)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.84f))
            .verticalScroll(rememberScrollState())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Phase 1 Stats [${stats.laneStatus}]",
                color = when {
                    stats.laneStatus.startsWith("NOT FOUND") || stats.laneStatus.startsWith("FAIL") || stats.laneStatus.startsWith("STALL") -> Color(0xFFFF6B6B)
                    stats.laneStatus == "MATCHED" -> Color(0xFF80ED99)
                    else -> Color(0xFFE0E0E0)
                },
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "[X]",
                color = Color.White,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { playerManager.setPhase1OverlayExpanded(false) }
                    .padding(horizontal = 4.dp)
            )
        }

        // Isolated debug lanes (strict: no fallback between tiers or HDR/SDR)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Phase1DebugLane.entries.forEach { lane ->
                val selected = stats.lane == lane
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) Color(0xFF1E88E5) else Color(0xFF2C313A))
                        .clickable { playerManager.setPhase1DebugLane(lane) }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = lane.shortLabel,
                        color = Color.White,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (stats.preferDirectInnerTube) Color(0xFF8E24AA) else Color(0xFF2C313A))
                    .clickable { playerManager.setPhase1PreferDirectInnerTube(!stats.preferDirectInnerTube) }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (stats.preferDirectInnerTube) "Src:IT" else "Src:NP",
                    color = Color.White,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (stats.simulateHttp403) Color(0xFFD32F2F) else Color(0xFF2C313A))
                    .clickable { playerManager.setPhase1SimulateHttp403(!stats.simulateHttp403) }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (stats.simulateHttp403) "403:ON" else "403:OFF",
                    color = Color.White,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        DebugStatLine(
            "SRC",
            "${stats.sourceTag} itag=${stats.sourceItag} ${stats.sourceManifest} ${stats.sourceSize}@${stats.sourceFps} ${stats.sourceBitrateKbps}k hr=${stats.rawHighResCount}"
        )
        DebugStatLine("SRC-C", "${stats.sourceMime} | ${stats.sourceCodecs} | ${stats.sourceHdrSummary}")
        DebugStatLine("AUD", stats.sourceAudioSummary)
        DebugStatLine(
            "VFMT",
            "${stats.videoFormatSize}@${"%.1f".format(stats.videoFormatFps)} ${stats.videoFormatBitrateKbps}k ${stats.videoFormatCodecs} [${stats.videoFormatColorInfo}] hdr=${stats.videoFormatIsHdr}"
        )
        DebugStatLine(
            "DOWN",
            "${stats.downstreamSize}@${"%.1f".format(stats.downstreamFps)} ${stats.downstreamBitrateKbps}k ${stats.downstreamCodecs} [${stats.downstreamColorInfo}]"
        )
        DebugStatLine(
            "DEC",
            "${stats.decoderName} hw=${stats.isDecoderHardware ?: "?"} bw=${stats.bandwidthEstimateKbps}k rx=${"%.1f".format(stats.bytesTransferredBytes / (1024f * 1024f))}MB"
        )
        DebugStatLine(
            "REND",
            "${stats.renderedSize} r=${"%.2f".format(stats.pixelRatio)} drop=${stats.droppedFramesTotal}(${stats.lastDroppedWindow}) ${stats.playbackState} rebuf=${stats.rebufferCount} seek=${stats.seekCount}"
        )
        DebugStatLine("DISP", "HDR=[${stats.displayHdrTypes}] ${stats.hwProbeSummary}")
        if (stats.lastHttpCode != null || stats.lastError != "-") {
            DebugStatLine("ERR", "http=${stats.lastHttpCode ?: "-"} ${stats.lastError}", color = Color(0xFFFF8A80))
        }
    }
}

@Composable
private fun DebugStatLine(
    label: String,
    value: String,
    color: Color = Color(0xFFE6EDF3)
) {
    Text(
        text = "$label: $value",
        color = color,
        fontSize = 9.sp,
        lineHeight = 11.sp,
        fontFamily = FontFamily.Monospace
    )
}
