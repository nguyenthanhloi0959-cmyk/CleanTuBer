package com.cleantuber.app.player

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.cleantuber.app.data.network.YouTubeOkHttpDataSource
import com.cleantuber.app.data.repository.AudioStreamOption
import com.cleantuber.app.data.repository.VideoDetails
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.data.repository.VideoQualityOption
import com.cleantuber.app.data.repository.VideoStreamRepository
import com.cleantuber.app.data.settings.SettingsManager
import com.cleantuber.app.data.settings.VideoQualityPreference
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

data class PlaybackProgress(
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L
)

data class PlayerUiState(
    val lastVideoUrl: String? = null,
    val currentVideo: VideoDetails? = null,
    val selectedQuality: VideoQualityOption? = null,
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val hasPrevious: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Core media player manager backed by Media3 ExoPlayer.
 * Uses HTTP/2 chunked YouTubeOkHttpDataSource, hardware-first decoding,
 * isolated 500ms progress StateFlow (zero full-screen recomposition),
 * MediaSessionService background playback, watchtime sync, and 16:9 PiP.
 */
@OptIn(UnstableApi::class)
class CleanTuberPlayerManager(
    context: Context,
    private val okHttpClient: OkHttpClient,
    private val streamRepository: VideoStreamRepository,
    private val settingsManager: SettingsManager,
    private val onWatchProgress: (FeedVideoItem, Long, Long) -> Unit = { _, _, _ -> }
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var exoPlayer: ExoPlayer? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var loadJob: Job? = null
    private var progressLoopJob: Job? = null

    private val videoHistoryStack = ArrayDeque<String>()
    private val failedQualityIds = mutableSetOf<String>()
    private var audioCandidateIndex = 0
    private var hasRetriedExtraction = false
    private var playbackRequestId = 0L
    private var lastLocalCheckpointAtMs = 0L

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _progressState = MutableStateFlow(PlaybackProgress())
    val progressState: StateFlow<PlaybackProgress> = _progressState.asStateFlow()

    fun getOrCreatePlayer(): ExoPlayer {
        exoPlayer?.let { return it }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val renderersFactory = DefaultRenderersFactory(appContext)
            .setEnableDecoderFallback(true)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                20_000, // minBufferMs
                60_000, // maxBufferMs
                2_500,  // bufferForPlaybackMs (prevents immediate audio underrun/crackling)
                5_000   // bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        return ExoPlayer.Builder(appContext, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .also { player ->
                player.addListener(playerListener)
                exoPlayer = player
                ensureSessionControllerConnected()
                startProgressLoop()
            }
    }

    private fun ensureSessionControllerConnected() {
        val existing = controllerFuture
        if (existing != null) {
            val isDisconnected = existing.isDone && runCatching { !existing.get().isConnected }.getOrDefault(true)
            if (!isDisconnected) return
            MediaController.releaseFuture(existing)
            controllerFuture = null
        }
        runCatching {
            val sessionToken = SessionToken(
                appContext,
                ComponentName(appContext, CleanTuberPlaybackService::class.java)
            )
            val future = MediaController.Builder(appContext, sessionToken).buildAsync()
            controllerFuture = future
            future.addListener({
                runCatching { future.get() }.onFailure { err ->
                    Log.w(TAG, "MediaController connection warning: ${err.message}")
                }
            }, MoreExecutors.directExecutor())
        }.onFailure { err ->
            Log.w(TAG, "Failed to initiate MediaController connection: ${err.message}")
        }
    }

    fun retry() {
        val url = _uiState.value.lastVideoUrl ?: return
        playVideo(url, addToHistory = false)
    }

    fun playPrevious() {
        if (videoHistoryStack.isEmpty()) return
        val prevUrl = videoHistoryStack.removeLast()
        playVideo(prevUrl, addToHistory = false)
    }

    fun playNextRelated() {
        val nextUrl = _uiState.value.currentVideo?.relatedVideos?.firstOrNull()?.url ?: return
        playVideo(nextUrl, addToHistory = true)
    }

    fun playVideo(videoUrl: String, addToHistory: Boolean = true, resumePositionMs: Long = 0L) {
        persistCurrentProgress()
        val requestId = ++playbackRequestId
        val previousUrl = _uiState.value.lastVideoUrl
        if (addToHistory && !previousUrl.isNullOrBlank() && previousUrl != videoUrl) {
            if (videoHistoryStack.size >= 20) videoHistoryStack.removeFirst()
            videoHistoryStack.addLast(previousUrl)
        }

        loadJob?.cancel()
        failedQualityIds.clear()
        audioCandidateIndex = 0
        hasRetriedExtraction = false

        // Immediately release previous video decoders & CDN sockets before loading next video
        exoPlayer?.apply {
            stop()
            clearMediaItems()
        }
        _progressState.value = PlaybackProgress()

        loadJob = scope.launch {
            _uiState.update {
                it.copy(
                    lastVideoUrl = videoUrl,
                    currentVideo = null,
                    selectedQuality = null,
                    isLoading = true,
                    isPlaying = false,
                    hasPrevious = videoHistoryStack.isNotEmpty(),
                    errorMessage = null
                )
            }
            loadAndStartExtraction(videoUrl = videoUrl, resumePositionMs = resumePositionMs.coerceAtLeast(0L), requestId = requestId)
        }
    }

    private suspend fun loadAndStartExtraction(videoUrl: String, resumePositionMs: Long, requestId: Long) {
        val currentSettings = settingsManager.settings.value
        val maxPreferredHeight = resolvePreferredMaxHeight(
            wifiPref = currentSettings.wifiVideoQuality,
            mobilePref = currentSettings.mobileVideoQuality
        )

        runCatching {
            if (requestId != playbackRequestId) throw CancellationException("Superseded video request")
            streamRepository.getVideoDetails(videoUrl, currentSettings.audioQuality)
        }.onSuccess { details ->
            // NewPipe extraction may finish after cancellation; never let an old request
            // replace the stream selected most recently by the user.
            if (requestId != playbackRequestId) return@onSuccess
            val initialQuality = pickInitialQuality(
                options = details.qualityOptions,
                preferredMaxHeight = maxPreferredHeight,
                hasAudioStream = details.bestAudioStream != null
            )
            if (initialQuality == null) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Không tìm thấy luồng video khả dụng."
                    )
                }
                return@onSuccess
            }

            _uiState.update {
                it.copy(
                    lastVideoUrl = videoUrl,
                    currentVideo = details,
                    selectedQuality = initialQuality,
                    isLoading = true,
                    hasPrevious = videoHistoryStack.isNotEmpty(),
                    errorMessage = null
                )
            }

            runCatching {
                applyStreamToPlayer(
                    details = details,
                    quality = initialQuality,
                    audio = details.audioCandidates.getOrNull(audioCandidateIndex),
                    positionMs = resumePositionMs,
                    playWhenReady = true
                )
            }.onFailure { err ->
                Log.e(TAG, "applyStreamToPlayer failed for $videoUrl", err)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Lỗi khởi tạo trình phát: ${err.message ?: err.javaClass.simpleName}"
                    )
                }
            }
        }.onFailure { err ->
            if (requestId != playbackRequestId) return@onFailure
            if (err is CancellationException) throw err
            Log.e(TAG, "playVideo failed for $videoUrl", err)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "${err.javaClass.simpleName}: ${err.message ?: "Không thể tải thông tin video."}"
                )
            }
        }
    }

    /**
     * Switches to a real VideoQualityOption using MergingMediaSource while preserving
     * the exact currentPosition and playWhenReady state.
     */
    fun switchQuality(selectedStream: VideoQualityOption) {
        val details = _uiState.value.currentVideo ?: return
        runCatching {
            val player = getOrCreatePlayer()
            val currentPos = player.currentPosition.coerceAtLeast(0L)
            val wasPlaying = player.playWhenReady || _uiState.value.isPlaying

            _uiState.update {
                it.copy(
                    selectedQuality = selectedStream,
                    isLoading = true,
                    errorMessage = null
                )
            }

            player.stop()
            applyStreamToPlayer(
                details = details,
                quality = selectedStream,
                audio = details.audioCandidates.getOrNull(audioCandidateIndex),
                positionMs = currentPos,
                playWhenReady = wasPlaying
            )
        }.onFailure { err ->
            Log.e(TAG, "switchQuality failed", err)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "Không thể đổi chất lượng: ${err.message ?: err.javaClass.simpleName}"
                )
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 2.5f)
        getOrCreatePlayer().setPlaybackSpeed(clamped)
        _uiState.update { it.copy(playbackSpeed = clamped) }
    }

    fun togglePlayPause() {
        val player = getOrCreatePlayer()
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0L)
            player.play()
        } else if (player.isPlaying) {
            player.pause()
        } else {
            player.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        getOrCreatePlayer().seekTo(target)
        _progressState.update { it.copy(currentPositionMs = target) }
    }

    fun seekBy(deltaMs: Long) {
        val player = getOrCreatePlayer()
        val duration = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = (player.currentPosition + deltaMs).coerceIn(0L, duration)
        player.seekTo(target)
        _progressState.update { it.copy(currentPositionMs = target) }
    }

    fun stopAndClear() {
        persistCurrentProgress()
        playbackRequestId++
        loadJob?.cancel()
        failedQualityIds.clear()
        videoHistoryStack.clear()
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        _progressState.value = PlaybackProgress()
        _uiState.value = PlayerUiState()
    }

    fun buildPipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(_uiState.value.currentVideo != null && _uiState.value.isPlaying)
        }
        return builder.build()
    }

    fun release() {
        persistCurrentProgress()
        playbackRequestId++
        loadJob?.cancel()
        progressLoopJob?.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        exoPlayer?.removeListener(playerListener)
        exoPlayer?.release()
        exoPlayer = null
    }

    private fun applyStreamToPlayer(
        details: VideoDetails,
        quality: VideoQualityOption,
        audio: AudioStreamOption?,
        positionMs: Long,
        playWhenReady: Boolean
    ) {
        val player = getOrCreatePlayer()
        ensureSessionControllerConnected()
        val mediaSource = buildMediaSource(
            details = details,
            quality = quality,
            audio = audio
        )

        player.setMediaSource(mediaSource, positionMs)
        player.setPlaybackSpeed(_uiState.value.playbackSpeed)
        player.prepare()
        player.playWhenReady = playWhenReady
    }

    private fun buildMediaSource(
        details: VideoDetails,
        quality: VideoQualityOption,
        audio: AudioStreamOption?
    ): MediaSource {
        val dataSourceFactory = YouTubeOkHttpDataSource.Factory(okHttpClient)
        val mediaSourceFactory = DefaultMediaSourceFactory(appContext)
            .setDataSourceFactory(dataSourceFactory)

        val metadata = MediaMetadata.Builder()
            .setTitle(details.title)
            .setArtist(details.channelName)
            .setArtworkUri(details.thumbnailUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
            .build()

        val videoItem = MediaItem.Builder()
            .setMediaId(details.videoId)
            .setUri(quality.url)
            .apply {
                if (quality.id == "hls_auto") setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            .setMediaMetadata(metadata)
            .build()

        val videoSource = mediaSourceFactory.createMediaSource(videoItem)

        return if (quality.isVideoOnly && audio != null) {
            val audioItem = MediaItem.Builder()
                .setUri(audio.url)
                .build()
            val audioSource = mediaSourceFactory.createMediaSource(audioItem)
            MergingMediaSource(true, true, videoSource, audioSource)
        } else {
            videoSource
        }
    }

    private fun resolvePreferredMaxHeight(
        wifiPref: VideoQualityPreference,
        mobilePref: VideoQualityPreference
    ): Int {
        val isWifi = isOnWifi()
        val activePref = if (isWifi) wifiPref else mobilePref
        return when (activePref) {
            VideoQualityPreference.HIGHER_PICTURE_QUALITY -> 1080
            VideoQualityPreference.AUTO -> if (isWifi) 1080 else 720
            VideoQualityPreference.DATA_SAVER -> 480
        }
    }

    private fun isOnWifi(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun pickInitialQuality(
        options: List<VideoQualityOption>,
        preferredMaxHeight: Int,
        hasAudioStream: Boolean
    ): VideoQualityOption? {
        if (options.isEmpty()) return null
        val candidates = if (hasAudioStream) {
            options
        } else {
            options.filter { !it.isVideoOnly }.ifEmpty { options }
        }
        return candidates.firstOrNull { it.height <= preferredMaxHeight } ?: candidates.last()
    }

    private fun startProgressLoop() {
        progressLoopJob?.cancel()
        progressLoopJob = scope.launch {
            while (isActive) {
                val player = exoPlayer
                if (player != null && _uiState.value.currentVideo != null) {
                    val progress = PlaybackProgress(
                        currentPositionMs = player.currentPosition.coerceAtLeast(0L),
                        durationMs = player.duration.coerceAtLeast(0L),
                        bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L)
                    )
                    if (progress != _progressState.value) {
                        _progressState.value = progress
                    }
                    if (SystemClock.elapsedRealtime() - lastLocalCheckpointAtMs >= LOCAL_CHECKPOINT_INTERVAL_MS) {
                        persistCurrentProgress(progress.currentPositionMs, progress.durationMs)
                    }
                }
                // Avoid waking the main thread twice per second while paused or in the
                // background. Playing progress remains smooth enough at 1 Hz.
                delay(if (player?.isPlaying == true) 1_000L else 2_500L)
            }
        }
    }

    private fun persistCurrentProgress(
        positionMs: Long? = null,
        durationMs: Long? = null
    ) {
        val details = _uiState.value.currentVideo ?: return
        val player = exoPlayer
        val position = positionMs ?: player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val duration = durationMs ?: player?.duration?.takeIf { it > 0L } ?: details.durationSeconds * 1_000L
        lastLocalCheckpointAtMs = SystemClock.elapsedRealtime()
        onWatchProgress(
            FeedVideoItem(
                id = details.videoId,
                url = details.videoUrl,
                title = details.title,
                channelName = details.channelName,
                channelAvatarUrl = details.channelAvatarUrl,
                thumbnailUrl = details.thumbnailUrl,
                durationText = com.cleantuber.app.data.repository.YouTubeFeedRepository.formatDuration(details.durationSeconds),
                viewCountText = com.cleantuber.app.data.repository.YouTubeFeedRepository.formatViewCount(details.viewCount),
                publishedTimeText = "",
                durationMs = duration
            ),
            position,
            duration
        )
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = exoPlayer ?: return
            val mediaId = player.currentMediaItem?.mediaId
            val stateVideoId = _uiState.value.currentVideo?.videoId
            // stop()/clearMediaItems() during a video switch can emit delayed IDLE
            // callbacks. They belong to the previous item and must not clear the
            // loading state of the newest extraction request.
            if (mediaId.isNullOrBlank() || mediaId != stateVideoId) return

            // Read the player's live state instead of trusting a possibly delayed
            // callback value, especially when the same video is reselected quickly.
            val isLoading = when (player.playbackState) {
                Player.STATE_BUFFERING -> true
                Player.STATE_READY, Player.STATE_ENDED -> false
                else -> return
            }
            _uiState.update {
                it.copy(isLoading = isLoading && it.errorMessage == null)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            persistCurrentProgress()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "ExoPlayer error (${error.errorCodeName})", error)
            val currentPlayerVideoId = exoPlayer?.currentMediaItem?.mediaId
            val stateVideoId = _uiState.value.currentVideo?.videoId
            if (currentPlayerVideoId.isNullOrBlank() || currentPlayerVideoId != stateVideoId) {
                Log.d(TAG, "Ignoring stale player error for mediaId=$currentPlayerVideoId")
                return
            }
            val details = _uiState.value.currentVideo
            val currentQuality = _uiState.value.selectedQuality
            val currentPos = (exoPlayer?.currentPosition ?: 0L).coerceAtLeast(0L)

            if (currentQuality != null) {
                failedQualityIds.add(currentQuality.id)
            }

            // 1. If video-only stream failed and there is another audio candidate, try swapping audio once
            if (currentQuality != null && currentQuality.isVideoOnly &&
                details != null && audioCandidateIndex + 1 < details.audioCandidates.size
            ) {
                audioCandidateIndex += 1
                Log.w(TAG, "Trying alternate audio stream #$audioCandidateIndex for ${currentQuality.label}")
                applyStreamToPlayer(
                    details = details,
                    quality = currentQuality,
                    audio = details.audioCandidates[audioCandidateIndex],
                    positionMs = currentPos,
                    playWhenReady = true
                )
                return
            }

            // 2. Step down to the next unfailed quality (preferring >= 360p muxed/video before low tiers)
            val fallback = details?.qualityOptions
                ?.filterNot { it.id in failedQualityIds }
                ?.sortedWith(
                    compareByDescending<VideoQualityOption> { if (!it.isVideoOnly) 1 else 0 }
                        .thenByDescending { it.height }
                )
                ?.firstOrNull()

            if (fallback != null) {
                Log.w(TAG, "Auto-switching to fallback quality ${fallback.label} (${fallback.codec})")
                audioCandidateIndex = 0
                switchQuality(fallback)
                return
            }

            // 3. Last resort: re-extract fresh StreamInfo URLs once (handles expired/IP-bound 403 URLs)
            val lastUrl = _uiState.value.lastVideoUrl
            if (!hasRetriedExtraction && !lastUrl.isNullOrBlank()) {
                hasRetriedExtraction = true
                failedQualityIds.clear()
                audioCandidateIndex = 0
                Log.w(TAG, "Re-extracting fresh StreamInfo for $lastUrl at ${currentPos}ms")
                loadJob?.cancel()
                exoPlayer?.apply {
                    stop()
                    clearMediaItems()
                }
                val requestId = ++playbackRequestId
                _uiState.update {
                    it.copy(
                        currentVideo = null,
                        selectedQuality = null,
                        isLoading = true,
                        isPlaying = false,
                        errorMessage = null
                    )
                }
                loadJob = scope.launch {
                    loadAndStartExtraction(videoUrl = lastUrl, resumePositionMs = currentPos, requestId = requestId)
                }
                return
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "Lỗi phát video: ${error.errorCodeName}"
                )
            }
        }
    }

    companion object {
        private const val TAG = "CleanTuberPlayer"
        private const val LOCAL_CHECKPOINT_INTERVAL_MS = 5_000L
    }
}
