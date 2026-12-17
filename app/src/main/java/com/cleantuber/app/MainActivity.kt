package com.cleantuber.app

import android.content.res.Configuration
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cleantuber.app.data.auth.YouTubeLoginScreen
import com.cleantuber.app.data.update.AppUpdateInfo
import com.cleantuber.app.data.update.DownloadState
import com.cleantuber.app.data.update.UpdateCheckResult
import com.cleantuber.app.ui.components.CleanTuberTopBar
import com.cleantuber.app.ui.components.FloatingGlassBottomBar
import com.cleantuber.app.ui.components.GlassNavTabItem
import com.cleantuber.app.ui.components.UpdateGlassDialog
import com.cleantuber.app.ui.player.PlayerOverlayScreen
import com.cleantuber.app.ui.screens.HomeScreen
import com.cleantuber.app.ui.screens.LibraryHistoryScreen
import com.cleantuber.app.ui.screens.SearchScreen
import com.cleantuber.app.ui.screens.SettingsScreen
import com.cleantuber.app.ui.screens.ShortsScreen
import com.cleantuber.app.ui.screens.ShortsViewerScreen
import com.cleantuber.app.ui.screens.SubscriptionsScreen
import com.cleantuber.app.ui.theme.CleanTuberTheme
import com.cleantuber.app.ui.theme.LiquidGlassBackground
import com.cleantuber.app.ui.viewmodel.FeedViewModel
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

private enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("Trang chủ", Icons.Default.Home),
    SHORTS("Shorts", Icons.Default.PlayCircle),
    SUBSCRIPTIONS("Kênh đăng ký", Icons.Default.Subscriptions),
    LIBRARY("Bạn", Icons.Default.Person)
}

class MainActivity : ComponentActivity() {

    private var isInPipModeState by mutableStateOf(false)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPipIfPlaying()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeState = isInPictureInPictureMode
    }

    private fun enterPipIfPlaying() {
        val playerManager = (application as CleanTuberApp).playerManager
        val state = playerManager.uiState.value
        if (state.currentVideo != null && state.isPlaying && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            playerManager.buildPipParams()?.let { params ->
                enterPictureInPictureMode(params)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as CleanTuberApp

        setContent {
            val appSettings by app.settingsManager.settings.collectAsState()
            CleanTuberTheme(themeMode = appSettings.themeMode) {
                CleanTuberRoot(
                    app = app,
                    isInPipMode = isInPipModeState,
                    onEnterPip = { enterPipIfPlaying() }
                )
            }
        }
    }
}

@Composable
private fun CleanTuberRoot(
    app: CleanTuberApp,
    isInPipMode: Boolean,
    onEnterPip: () -> Unit
) {
    val feedViewModel: FeedViewModel = viewModel(
        factory = FeedViewModel.Factory(
            app.authManager,
            app.feedRepository,
            app.searchHistoryManager,
            app.watchHistoryManager
        )
    )

    val isLoggedIn by app.authManager.isLoggedIn.collectAsState()
    val playerState by app.playerManager.uiState.collectAsState()
    val homeState by feedViewModel.homeState.collectAsState()
    val shortsState by feedViewModel.shortsState.collectAsState()
    val subscriptionsState by feedViewModel.subscriptionsState.collectAsState()
    val historyState by feedViewModel.historyState.collectAsState()
    val searchState by feedViewModel.searchState.collectAsState()
    val searchHistory by feedViewModel.searchHistory.collectAsState()

    var currentTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showLogin by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var isPlayerExpanded by rememberSaveable { mutableStateOf(false) }
    var shortsViewerIndex by rememberSaveable { mutableStateOf<Int?>(null) }

    val closeSearch = {
        showSearch = false
        feedViewModel.resetSearchScreen()
    }

    val appSettings by app.settingsManager.settings.collectAsState()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloadState by app.apkInstaller.downloadState.collectAsState()
    var pendingUpdateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var updateStatusMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        app.updateManager.checkForUpdateSilently()?.let { info ->
            pendingUpdateInfo = info
        }
    }

    LaunchedEffect(downloadState) {
        val completed = downloadState as? DownloadState.Completed
        if (completed != null) {
            app.apkInstaller.installApk(context, completed.apkFile)
        }
    }

    val hazeState = remember { HazeState() }
    val hasActivePlayer = playerState.currentVideo != null ||
        playerState.isLoading ||
        playerState.errorMessage != null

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

    BackHandler(enabled = showLogin && !isPlayerExpanded) {
        showLogin = false
    }

    BackHandler(enabled = showSettings && !showLogin && !isPlayerExpanded) {
        showSettings = false
    }

    BackHandler(enabled = showSearch && !showLogin && !showSettings && !isPlayerExpanded) {
        closeSearch()
    }

    BackHandler(enabled = shortsViewerIndex != null && !showLogin) {
        shortsViewerIndex = null
        app.playerManager.stopAndClear()
    }

    LiquidGlassBackground {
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
                if (shortsViewerIndex != null) {
                    ShortsViewerScreen(
                        items = shortsState.items,
                        initialIndex = shortsViewerIndex ?: 0,
                        hasMore = shortsState.nextPage != null,
                        isLoadingMore = shortsState.isLoadingMore,
                        feedError = shortsState.error,
                        playerManager = app.playerManager,
                        playerState = playerState,
                        isLoggedIn = isLoggedIn,
                        onRequireLogin = { showLogin = true },
                        onClose = {
                            shortsViewerIndex = null
                            app.playerManager.stopAndClear()
                        },
                        onShare = { short ->
                            runCatching {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, "${short.title}\n${short.url}")
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Chia sẻ Short"))
                            }
                        },
                        onLoadMore = feedViewModel::loadMoreShorts,
                        onVideoSelected = { short -> app.playerManager.playVideo(short.url) }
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
                        onLoadMore = feedViewModel::loadMoreSearch,
                        onBack = closeSearch
                    )
                } else {
                    when (currentTab) {
                        MainTab.HOME -> HomeScreen(
                            state = homeState,
                            topPadding = floatingTopPadding,
                            bottomPadding = floatingBottomPadding,
                            onVideoClick = playVideoAndExpand,
                            onRefresh = feedViewModel::refreshHome,
                            onLoadMore = feedViewModel::loadMoreHome
                        )

                        MainTab.SHORTS -> ShortsScreen(
                            state = shortsState,
                            topPadding = floatingTopPadding,
                            bottomPadding = floatingBottomPadding,
                            onEnsureLoaded = feedViewModel::ensureShortsLoaded,
                            onVideoClick = { item ->
                                shortsViewerIndex = shortsState.items.indexOf(item).coerceAtLeast(0)
                            },
                            onLoadMore = feedViewModel::loadMoreShorts,
                            onRetry = feedViewModel::refreshShorts
                        )

                        MainTab.SUBSCRIPTIONS -> SubscriptionsScreen(
                            isLoggedIn = isLoggedIn,
                            state = subscriptionsState,
                            topPadding = floatingTopPadding,
                            bottomPadding = floatingBottomPadding,
                            onLoginClick = { showLogin = true },
                            onVideoClick = playVideoAndExpand,
                            onRefresh = feedViewModel::refreshSubscriptions,
                            onLoadMore = feedViewModel::loadMoreSubscriptions
                        )

                        MainTab.LIBRARY -> LibraryHistoryScreen(
                            isLoggedIn = isLoggedIn,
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
                            onRefresh = feedViewModel::refreshHistory,
                            onLoadMore = feedViewModel::loadMoreHistory
                        )
                    }
                }
            }

            // Floating Glass Top Bar
            if (shortsViewerIndex == null && !showSearch && !showSettings && !isPlayerExpanded && !isInPipMode) {
                CleanTuberTopBar(
                    isLoggedIn = isLoggedIn,
                    hazeState = activeHazeState,
                    onSearchClick = {
                        feedViewModel.resetSearchScreen()
                        showSearch = true
                    },
                    onAccountClick = {
                        if (isLoggedIn) {
                            currentTab = MainTab.LIBRARY
                        } else {
                            showLogin = true
                        }
                    },
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }

            // Floating Glass Mini-Player + Floating Pill Bottom Bar stacked at bottom
            if (shortsViewerIndex == null && !isPlayerExpanded && !isInPipMode) {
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
                            onChannelClick = { url ->
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            }
                        )
                    }

                    FloatingGlassBottomBar(
                        tabs = navTabs,
                        selectedTab = if (showSearch || showSettings) null else currentTab,
                        hazeState = activeHazeState,
                        onSelectTab = { tab ->
                            if (showSearch) feedViewModel.resetSearchScreen()
                            showSearch = false
                            showSettings = false
                            currentTab = tab
                        }
                    )
                }
            }
        }

        // Expanded Player or PiP full-screen overlay
        if (shortsViewerIndex == null && hasActivePlayer && (isPlayerExpanded || isInPipMode)) {
            PlayerOverlayScreen(
                playerManager = app.playerManager,
                uiState = playerState,
                hazeState = hazeState,
                isExpanded = true,
                isInPipMode = isInPipMode,
                onExpandChange = { isPlayerExpanded = it },
                onEnterPip = onEnterPip,
                onRelatedVideoClick = playRelatedAndExpand,
                onChannelClick = { url ->
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        pendingUpdateInfo?.let { info ->
            UpdateGlassDialog(
                updateInfo = info,
                downloadState = downloadState,
                hazeState = hazeState,
                onUpdateNow = {
                    scope.launch {
                        app.apkInstaller.downloadApk(info.apkDownloadUrl, info.apkName)
                    }
                },
                onInstallDownloaded = { apkFile ->
                    app.apkInstaller.installApk(context, apkFile)
                },
                onDismiss = {
                    pendingUpdateInfo = null
                    app.apkInstaller.resetState()
                }
            )
        }
    }
}
