package com.cleantuber.app

import android.app.Application
import com.cleantuber.app.data.auth.AuthManager
import com.cleantuber.app.data.network.DownloaderImpl
import com.cleantuber.app.data.network.InnerTubeService
import com.cleantuber.app.data.network.PlaybackTracker
import com.cleantuber.app.data.repository.VideoStreamRepository
import com.cleantuber.app.data.repository.YouTubeFeedRepository
import com.cleantuber.app.data.settings.SearchHistoryManager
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

    lateinit var playbackTracker: PlaybackTracker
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

    override fun onCreate() {
        super.onCreate()
        authManager = AuthManager(this)
        downloader = DownloaderImpl.init(authManager)
        NewPipe.init(downloader, Localization("vi", "VN"))

        innerTubeService = InnerTubeService(authManager, downloader)
        playbackTracker = PlaybackTracker(authManager, downloader)
        videoStreamRepository = VideoStreamRepository()
        feedRepository = YouTubeFeedRepository(authManager, innerTubeService)
        settingsManager = SettingsManager(this)
        searchHistoryManager = SearchHistoryManager(this)
        playerManager = CleanTuberPlayerManager(
            context = this,
            okHttpClient = downloader.okHttpClient,
            authManager = authManager,
            streamRepository = videoStreamRepository,
            playbackTracker = playbackTracker,
            settingsManager = settingsManager
        )
        updateManager = GitHubUpdateManager(downloader.okHttpClient)
        apkInstaller = ApkInstaller(this, downloader.okHttpClient)
    }
}
