package com.cleantuber.app

import android.app.Application
import com.cleantuber.app.data.auth.AuthManager
import com.cleantuber.app.data.network.DownloaderImpl
import com.cleantuber.app.data.network.InnerTubeService
import com.cleantuber.app.data.repository.VideoStreamRepository
import com.cleantuber.app.data.repository.YouTubeFeedRepository
import com.cleantuber.app.data.settings.SearchHistoryManager
import com.cleantuber.app.data.settings.WatchHistoryManager
import com.cleantuber.app.data.settings.SettingsManager
import com.cleantuber.app.data.update.ApkInstaller
import com.cleantuber.app.data.update.GitHubUpdateManager
import com.cleantuber.app.player.CleanTuberPlayerManager
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.Localization

class CleanTuberApp : Application() {

    lateinit var authManager: AuthManager
        private set

    lateinit var downloader: DownloaderImpl
        private set

    lateinit var innerTubeService: InnerTubeService
        private set

    lateinit var videoStreamRepository: VideoStreamRepository
        private set

    lateinit var feedRepository: YouTubeFeedRepository
        private set

    lateinit var playerManager: CleanTuberPlayerManager
        private set

    lateinit var updateManager: GitHubUpdateManager
        private set

    lateinit var apkInstaller: ApkInstaller
        private set

    lateinit var settingsManager: SettingsManager
        private set

    lateinit var searchHistoryManager: SearchHistoryManager
        private set

    lateinit var watchHistoryManager: WatchHistoryManager
        private set

    override fun onCreate() {
        super.onCreate()
        authManager = AuthManager(this)
        downloader = DownloaderImpl.init(authManager)
        NewPipe.init(downloader, Localization("vi", "VN"))

        innerTubeService = InnerTubeService(authManager, downloader)
        videoStreamRepository = VideoStreamRepository(innerTubeService)
        feedRepository = YouTubeFeedRepository(authManager, innerTubeService)
        settingsManager = SettingsManager(this)
        searchHistoryManager = SearchHistoryManager(this)
        watchHistoryManager = WatchHistoryManager(this)
        playerManager = CleanTuberPlayerManager(
            context = this,
            okHttpClient = downloader.okHttpClient,
            streamRepository = videoStreamRepository,
            settingsManager = settingsManager,
            onWatchProgress = watchHistoryManager::recordProgress
        )
        updateManager = GitHubUpdateManager(downloader.okHttpClient, this)
        apkInstaller = ApkInstaller(this, downloader.okHttpClient)
    }
}
