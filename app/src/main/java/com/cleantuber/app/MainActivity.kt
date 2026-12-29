package com.cleantuber.app

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cleantuber.app.data.auth.YouTubeLoginScreen
import com.cleantuber.app.data.update.AppUpdateInfo
import com.cleantuber.app.data.update.UpdateCheckResult
import com.cleantuber.app.ui.components.CleanTuberSplashOverlay
import com.cleantuber.app.ui.components.CleanTuberTopBar
import com.cleantuber.app.ui.components.FloatingGlassBottomBar
import com.cleantuber.app.ui.components.GlassNavTabItem
import com.cleantuber.app.ui.components.UpdateGlassDialog
import com.cleantuber.app.ui.components.UnsubscribeConfirmationDialog
import com.cleantuber.app.ui.player.ExoPlayerSurface
import com.cleantuber.app.ui.player.PlayerOverlayScreen
import com.cleantuber.app.ui.screens.HomeScreen
import com.cleantuber.app.ui.screens.ChannelScreen
import com.cleantuber.app.ui.screens.LibraryHistoryScreen
import com.cleantuber.app.ui.screens.ProfileAvatar
import com.cleantuber.app.ui.screens.SearchScreen
import com.cleantuber.app.ui.screens.SettingsScreen
import com.cleantuber.app.ui.screens.channelBrowseIdFromUrl
import com.cleantuber.app.ui.screens.SubscriptionsScreen
import com.cleantuber.app.ui.theme.CleanTuberTheme
import com.cleantuber.app.ui.theme.LiquidGlassBackground
import com.cleantuber.app.ui.viewmodel.FeedViewModel
import com.cleantuber.app.data.settings.SavedChannel
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("Trang chủ", Icons.Default.Home),
    SUBSCRIPTIONS("Kênh đăng ký", Icons.Default.Subscriptions),
    LIBRARY("Bạn", Icons.Default.Person)
}

private data class PendingUnsubscribe(val channelId: String, val title: String, val avatarUrl: String)

class MainActivity : ComponentActivity() {

    private var isInPipModeState by mutableStateOf(false)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val app = application as CleanTuberApp
        if (app.settingsManager.settings.value.autoPipOnLeave) enterPipIfPlaying()
    }

    override fun onStart() {
        super.onStart()
        (application as CleanTuberApp).playerManager.onAppForegroundChanged(true)
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode && !isChangingConfigurations) {
            (application as CleanTuberApp).playerManager.onAppForegroundChanged(false)
        }
    }

    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations) {
            val playerManager = (application as CleanTuberApp).playerManager
            if (!playerManager.uiState.value.isPlaying) {
                playerManager.release()
            }
        }
        super.onDestroy()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeState = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            (application as CleanTuberApp).playerManager.onAppForegroundChanged(true)
        }
    }

    private fun enterPipIfPlaying() {
        val playerManager = (application as CleanTuberApp).playerManager
        val state = playerManager.uiState.value
        if (state.currentVideo != null && state.isPlaying && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            playerManager.buildPipParams()?.let { params ->
                // Switch to PiP full-bleed UI before the system captures its transition snapshot.
                isInPipModeState = true
                try {
                    val entered = enterPictureInPictureMode(params)
                    if (!entered) isInPipModeState = false
                } catch (_: Exception) {
                    isInPipModeState = false
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as CleanTuberApp

        setContent {
            val appSettings by app.settingsManager.settings.collectAsState()
            var showSplash by rememberSaveable { mutableStateOf(true) }
            CleanTuberTheme(themeMode = appSettings.themeMode) {
                Box(modifier = Modifier.fillMaxSize()) {
                    CleanTuberRoot(
                        app = app,
                        isInPipMode = isInPipModeState,
                        isSplashVisible = showSplash && !isInPipModeState,
                        onEnterPip = { enterPipIfPlaying() }
                    )
                    if (showSplash && !isInPipModeState) {
                        CleanTuberSplashOverlay(
                            onFinished = { showSplash = false }
                        )
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun CleanTuberRoot(
    app: CleanTuberApp,
    isInPipMode: Boolean,
    isSplashVisible: Boolean,
    onEnterPip: () -> Unit
) {
    val feedViewModel: FeedViewModel = viewModel(
        factory = FeedViewModel.Factory(
            app.authManager,
            app.feedRepository,
            app.searchHistoryManager,
            app.watchHistoryManager,
            app.settingsManager
        )
    )

    val isLoggedIn by app.authManager.isLoggedIn.collectAsState()
    val playerState by app.playerManager.uiState.collectAsState()
    val homeState by feedViewModel.homeState.collectAsState()
    val subscriptionsState by feedViewModel.subscriptionsState.collectAsState()
    val historyState by feedViewModel.historyState.collectAsState()
    val searchState by feedViewModel.searchState.collectAsState()
    val searchHistory by feedViewModel.searchHistory.collectAsState()

    var currentTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showLogin by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var isPlayerExpanded by rememberSaveable { mutableStateOf(false) }
    var channelBrowseId by rememberSaveable { mutableStateOf<String?>(null) }
    var channelTitle by rememberSaveable { mutableStateOf("") }
    var pendingUnsubscribe by remember { mutableStateOf<PendingUnsubscribe?>(null) }
    val pagerState = rememberPagerState(initialPage = currentTab.ordinal, pageCount = { MainTab.entries.size })

    val closeSearch = {
        showSearch = false
        feedViewModel.resetSearchScreen()
    }

    val appSettings by app.settingsManager.settings.collectAsState()
    val profile by app.settingsManager.profile.collectAsState()
    val subscribedIds by app.settingsManager.subscribedChannelIds.collectAsState()
    val savedChannels by app.settingsManager.subscribedChannels.collectAsState()
    val pendingChannelSyncIds by app.settingsManager.pendingChannelSyncIds.collectAsState()
    var subscriptionSnapshotLoaded by remember(isLoggedIn) { mutableStateOf(false) }

    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val scope = rememberCoroutineScope()

    LaunchedEffect(isPlayerExpanded, isInPipMode) {
        app.playerManager.onPlayerPresentationChanged(
            expanded = isPlayerExpanded,
            inPip = isInPipMode
        )
        // Lock portrait orientation on Home / Subscriptions / Library / Splash;
        // only allow normal rotation while watching in the expanded player.
        if (!isPlayerExpanded && !isInPipMode) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    // Reset window colorMode back to SDR default (API 26+ guarded) whenever not actively
    // displaying HDR in expanded player (stopping, switching to SDR, mini-player, or PiP SDR).
    val isActivelyRenderingHdr = isPlayerExpanded && !isInPipMode && playerState.activeFormatIsHdr
    LaunchedEffect(activity, isActivelyRenderingHdr) {
        val window = activity?.window ?: return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isActivelyRenderingHdr) {
            if (window.colorMode != ActivityInfo.COLOR_MODE_DEFAULT) {
                window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
            }
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collectLatest { page ->
            MainTab.entries.getOrNull(page)?.let { currentTab = it }
        }
    }

    val selectMainTab: (MainTab) -> Unit = { tab ->
        if (showSearch) feedViewModel.resetSearchScreen()
        showSearch = false
        showSettings = false
        channelBrowseId = null
        currentTab = tab
    }
    val downloadState by app.apkInstaller.downloadState.collectAsState()
    var pendingUpdateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var dismissedUpdateVersion by rememberSaveable { mutableStateOf<String?>(null) }
    var updateStatusMessage by remember { mutableStateOf<String?>(null) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    // Non-blocking startup update scan: runs cleanly on Dispatchers.IO AFTER the splash animation
    // settles so app launch and initial Home feed stay 100% smooth and responsive.
    LaunchedEffect(isSplashVisible) {
        if (isSplashVisible) return@LaunchedEffect
        kotlinx.coroutines.delay(700L)
        app.updateManager.checkForUpdateSilently(force = true)?.let { info ->
            if (dismissedUpdateVersion != info.versionName) {
                pendingUpdateInfo = info
            }
        }
    }

    // Re-check smoothly when returning from background after >= 30 minutes.
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, isSplashVisible) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && !isSplashVisible) {
                scope.launch {
                    app.updateManager.checkForUpdateSilently(force = false)?.let { info ->
                        if (dismissedUpdateVersion != info.versionName && pendingUpdateInfo == null) {
                            pendingUpdateInfo = info
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isLoggedIn) {
        subscriptionSnapshotLoaded = false
        if (isLoggedIn) {
            try {
                val allChannels = mutableListOf<SavedChannel>()
                var continuation: String? = null
                var pageCount = 0
                do {
                    val (page, next) = app.feedRepository.getSubscribedChannels(continuation)
                    allChannels += page.map { SavedChannel(it.id, it.title, it.thumbnailUrl) }
                    continuation = next
                    pageCount++
                } while (!continuation.isNullOrBlank() && pageCount < 50)
                if (allChannels.isNotEmpty() || app.settingsManager.subscribedChannelIds.value.isEmpty()) {
                    app.settingsManager.mergeRemoteSubscribedChannels(allChannels)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the local list and allow queued local changes to retry below.
            }
            val accountName = try {
                app.innerTubeService.getAccountDisplayName()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            accountName?.let { name ->
                if (app.settingsManager.profile.value.customName.isBlank()) {
                    app.settingsManager.setProfileName(name)
                }
            }
            subscriptionSnapshotLoaded = true
        }
    }

    LaunchedEffect(isLoggedIn, subscriptionSnapshotLoaded, pendingChannelSyncIds, subscribedIds) {
        if (isLoggedIn && subscriptionSnapshotLoaded) {
            pendingChannelSyncIds.toList().forEach { channelId ->
                val succeeded = try {
                    app.feedRepository.syncChannelSubscription(channelId, channelId in app.settingsManager.subscribedChannelIds.value)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (succeeded) app.settingsManager.markChannelSynced(channelId)
            }
        }
    }

    val hazeState = remember { HazeState() }
    val hasActivePlayer = playerState.currentVideo != null ||
        playerState.isLoading ||
        playerState.errorMessage != null ||
        playerState.isMadeForKids

    val navTabs = remember {
        MainTab.entries.map { GlassNavTabItem(it, it.label, it.icon) }
    }

    val playVideoAndExpand: (com.cleantuber.app.data.repository.FeedVideoItem) -> Unit = remember(app.playerManager) {
        { video ->
            app.playerManager.playVideo(video.url, resumePositionMs = video.resumePositionMs)
            isPlayerExpanded = true
        }
    }
    val playRelatedAndExpand: (String) -> Unit = remember(app.playerManager) {
        { videoUrl ->
            app.playerManager.playVideo(videoUrl)
            isPlayerExpanded = true
        }
    }
    val openChannelFromVideo: (com.cleantuber.app.data.repository.FeedVideoItem) -> Unit = { video ->
        if (video.channelBrowseId.isNotBlank()) {
            channelBrowseId = video.channelBrowseId
            channelTitle = video.channelName.ifBlank { "Kênh YouTube" }
            isPlayerExpanded = false
        }
    }

    BackHandler(enabled = showLogin && !isPlayerExpanded) {
        showLogin = false
    }

    BackHandler(enabled = showSettings && !showLogin && !isPlayerExpanded) {
        showSettings = false
    }

    BackHandler(enabled = channelBrowseId != null && !showLogin && !isPlayerExpanded) {
        channelBrowseId = null
    }

    BackHandler(enabled = showSearch && !showLogin && !showSettings && !isPlayerExpanded) {
        closeSearch()
    }

    if (isInPipMode) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (hasActivePlayer) {
                val exoPlayer = remember(app.playerManager) { app.playerManager.getOrCreatePlayer() }
                ExoPlayerSurface(
                    exoPlayer = exoPlayer,
                    zoomToFill = false,
                    keepScreenOn = playerState.isPlaying,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    } else LiquidGlassBackground {
        if (showLogin) {
            YouTubeLoginScreen(
                authManager = app.authManager,
                onLoginSuccess = { showLogin = false },
                onBack = { showLogin = false }
            )
        } else {
            val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val floatingTopPadding = statusBarTop + 72.dp
            val miniPlayerExtra = if (hasActivePlayer && !isPlayerExpanded) 72.dp else 0.dp
            val floatingBottomPadding = navBarBottom + 88.dp + miniPlayerExtra

            // Scrollable content registered as HazeSource only when visible behind floating bars
            val activeHazeState = if (isPlayerExpanded || isInPipMode) null else hazeState
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (activeHazeState != null) Modifier.hazeSource(state = activeHazeState) else Modifier)
            ) {
                if (channelBrowseId != null) {
                    ChannelScreen(
                        channelId = channelBrowseId.orEmpty(),
                        channelTitle = channelTitle,
                        repository = app.feedRepository,
                        isSubscribed = channelBrowseId?.let { it in subscribedIds } == true,
                        onSubscribeToggle = { subscribed, avatar ->
                            val id = channelBrowseId.orEmpty()
                            if (id.isNotBlank() && !subscribed && id in subscribedIds) {
                                pendingUnsubscribe = PendingUnsubscribe(id, channelTitle, avatar)
                            } else if (id.isNotBlank()) {
                                app.settingsManager.setChannelSubscribed(id, subscribed, channelTitle, avatar)
                            }
                        },
                        onBack = { channelBrowseId = null },
                        onVideoClick = playVideoAndExpand,
                        bottomPadding = floatingBottomPadding
                    )
                } else if (showSettings) {
                    SettingsScreen(
                        settings = appSettings,
                        hazeState = activeHazeState,
                        bottomPadding = floatingBottomPadding,
                        onThemeChange = app.settingsManager::setThemeMode,
                        onMobileQualityChange = app.settingsManager::setMobileVideoQuality,
                        onWifiQualityChange = app.settingsManager::setWifiVideoQuality,
                        onAudioQualityChange = app.settingsManager::setAudioQuality,
                        onAutoPipOnLeaveChange = app.settingsManager::setAutoPipOnLeave,
                        onEnableHdrChange = { enabled ->
                            app.settingsManager.setEnableHdr(enabled)
                            app.playerManager.onHdrSettingChanged(enabled)
                        },
                        onAutoSwitchSdrInPipChange = app.settingsManager::setAutoSwitchSdrInPip,
                        onShowDebugStatsOverlayChange = app.settingsManager::setShowDebugStatsOverlay,
                        onBack = { showSettings = false }
                    )
                } else if (showSearch) {
                    SearchScreen(
                        state = searchState,
                        searchHistory = searchHistory,
                        hazeState = activeHazeState,
                        bottomPadding = floatingBottomPadding,
                        onQueryChange = feedViewModel::onSearchQueryChanged,
                        onSubmitSearch = feedViewModel::submitSearch,
                        onRemoveHistoryItem = feedViewModel::removeSearchHistory,
                        onClearHistory = feedViewModel::clearSearchHistory,
                        onVideoClick = playVideoAndExpand,
                        onChannelClick = openChannelFromVideo,
                        onLoadMore = feedViewModel::loadMoreSearch,
                        onBack = closeSearch
                    )
                } else {
                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 1,
                        modifier = Modifier.fillMaxSize()
                    ) { page ->
                        when (MainTab.entries.getOrElse(page) { MainTab.HOME }) {
                        MainTab.HOME -> HomeScreen(
                            state = homeState,
                            topPadding = floatingTopPadding,
                            bottomPadding = floatingBottomPadding,
                            onVideoClick = playVideoAndExpand,
                            onChannelClick = openChannelFromVideo,
                            onRefresh = feedViewModel::refreshHome,
                            onLoadMore = feedViewModel::loadMoreHome
                        )

                        MainTab.SUBSCRIPTIONS -> SubscriptionsScreen(
                            isLoggedIn = isLoggedIn,
                            localChannels = savedChannels,
                            state = subscriptionsState,
                            topPadding = floatingTopPadding,
                            bottomPadding = floatingBottomPadding,
                            onLoginClick = { showLogin = true },
                            onVideoClick = playVideoAndExpand,
                            onVideoChannelClick = openChannelFromVideo,
                            onRefresh = feedViewModel::refreshSubscriptions,
                            onLoadMore = feedViewModel::loadMoreSubscriptions,
                            onChannelClick = { id ->
                                if (id.startsWith("UC")) {
                                    channelBrowseId = id
                                    channelTitle = savedChannels.firstOrNull { it.id == id }?.title ?: id
                                }
                            }
                        )

                        MainTab.LIBRARY -> LibraryHistoryScreen(
                            isLoggedIn = isLoggedIn,
                            profile = profile,
                            onProfileNameChange = app.settingsManager::setProfileName,
                            onProfileAvatarChange = app.settingsManager::setProfileAvatar,
                            state = historyState,
                            topPadding = floatingTopPadding,
                            bottomPadding = floatingBottomPadding,
                            updateStatusMessage = updateStatusMessage,
                            onCheckUpdateClick = {
                                scope.launch {
                                    updateStatusMessage = "Đang kiểm tra..."
                                    when (val res = app.updateManager.checkForUpdate()) {
                                        is UpdateCheckResult.UpdateAvailable -> {
                                            updateStatusMessage = "Có bản mới v${res.info.versionName}"
                                            app.apkInstaller.resetState()
                                            pendingUpdateInfo = res.info
                                        }
                                        UpdateCheckResult.UpToDate -> {
                                            updateStatusMessage = "Bạn đang dùng phiên bản mới nhất"
                                        }
                                        is UpdateCheckResult.Unavailable -> {
                                            updateStatusMessage = res.reason
                                        }
                                    }
                                }
                            },
                            onOpenSettingsClick = { showSettings = true },
                            onLoginClick = { showLogin = true },
                            onLogoutClick = { app.authManager.logout() },
                            onVideoClick = playVideoAndExpand,
                            onChannelClick = openChannelFromVideo,
                            onRefresh = feedViewModel::refreshHistory,
                            onLoadMore = feedViewModel::loadMoreHistory
                        )
                        }
                    }
                }
            }

            // Floating Glass Top Bar
            if (!showSearch && !showSettings && channelBrowseId == null && !isPlayerExpanded && !isInPipMode) {
                CleanTuberTopBar(
                    isLoggedIn = isLoggedIn,
                    profileAvatar = profile.avatar,
                    hazeState = activeHazeState,
                    onSearchClick = {
                        feedViewModel.resetSearchScreen()
                        showSearch = true
                    },
                    onAccountClick = {
                        selectMainTab(MainTab.LIBRARY)
                        scope.launch { pagerState.animateScrollToPage(MainTab.LIBRARY.ordinal) }
                    },
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }

            // Floating Glass Mini-Player + Floating Pill Bottom Bar stacked at bottom
            if (!isPlayerExpanded && !isInPipMode) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (hasActivePlayer) {
                        PlayerOverlayScreen(
                            playerManager = app.playerManager,
                            uiState = playerState,
                            hazeState = hazeState,
                            isExpanded = false,
                            isInPipMode = false,
                            onExpandChange = { isPlayerExpanded = it },
                            onEnterPip = onEnterPip,
                            onRelatedVideoClick = playRelatedAndExpand,
                            onChannelClick = { url, title ->
                                channelBrowseIdFromUrl(url)?.let { id ->
                                    channelBrowseId = id
                                    channelTitle = title.ifBlank { "Kênh YouTube" }
                                    isPlayerExpanded = false
                                }
                            }
                        )
                    }

                    FloatingGlassBottomBar(
                        tabs = navTabs,
                        pagerState = pagerState,
                        selectedTab = if (showSearch || showSettings) null else currentTab,
                        hazeState = activeHazeState,
                        onSelectTab = selectMainTab
                    )
                }
            }
        }

        // Expanded Player or PiP full-screen overlay
        if (hasActivePlayer && (isPlayerExpanded || isInPipMode)) {
            PlayerOverlayScreen(
                playerManager = app.playerManager,
                uiState = playerState,
                hazeState = hazeState,
                isExpanded = true,
                isInPipMode = isInPipMode,
                showDebugStatsOverlay = appSettings.showDebugStatsOverlay,
                onExpandChange = { isPlayerExpanded = it },
                onEnterPip = onEnterPip,
                onRelatedVideoClick = playRelatedAndExpand,
                onChannelClick = { url, title ->
                    channelBrowseIdFromUrl(url)?.let { id ->
                        channelBrowseId = id
                        channelTitle = title.ifBlank { "Kênh YouTube" }
                        isPlayerExpanded = false
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Only show update prompt when browsing (never interrupt splash, PiP, or fullscreen video playback).
        val canShowUpdateDialog = !isSplashVisible && !isInPipMode && !isPlayerExpanded
        if (canShowUpdateDialog) {
            pendingUpdateInfo?.let { info ->
                UpdateGlassDialog(
                    updateInfo = info,
                    downloadState = downloadState,
                    hazeState = hazeState,
                    onUpdateNow = {
                        if (app.apkInstaller.openReleasePage(context, info.releasePageUrl)) {
                            pendingUpdateInfo = null
                        }
                    },
                    onDismiss = {
                        dismissedUpdateVersion = info.versionName
                        pendingUpdateInfo = null
                        app.apkInstaller.resetState()
                    }
                )
            }
        }

        pendingUnsubscribe?.let { pending ->
            UnsubscribeConfirmationDialog(
                channelTitle = pending.title,
                onDismiss = { pendingUnsubscribe = null },
                onConfirm = {
                    app.settingsManager.setChannelSubscribed(
                        pending.channelId,
                        subscribed = false,
                        title = pending.title,
                        thumbnailUrl = pending.avatarUrl
                    )
                    pendingUnsubscribe = null
                }
            )
        }
    }
}
