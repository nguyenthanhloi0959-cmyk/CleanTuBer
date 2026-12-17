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
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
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
import java.util.concurrent.atomic.AtomicLong

data class PlaybackProgress(
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L
)

data class PlayerUiState(
    val lastVideoUrl: String? = null,
    val currentVideo: VideoDetails? = null,
    val selectedQuality: VideoQualityOption? = null,
    val availableQualityOptions: List<VideoQualityOption> = emptyList(),
    val isLoading: Boolean = false,
    val isRelatedLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val hasPrevious: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Core media player manager backed by Media3 ExoPlayer.
 * Uses HTTP/2 YouTubeOkHttpDataSource, hardware-first decoding,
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
    private val trackSelector = DefaultTrackSelector(appContext)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var loadJob: Job? = null
    private var bufferingWatchdogJob: Job? = null
    private var extractionWatchdogJob: Job? = null
    private var relatedLoadJob: Job? = null
    private var progressLoopJob: Job? = null

    private val videoHistoryStack = ArrayDeque<String>()
    private val failedQualityIds = mutableSetOf<String>()
    private var audioCandidateIndex = 0
    private var hasRetriedExtraction = false
    private var currentPreferAlternateClient = false
    private var bufferingFallbackAttempts = 0
    private var playbackRequestId = 0L
    private var lastLocalCheckpointAtMs = 0L
    private var lastReadyAtMs = 0L
    private val bytesTransferredCounter = AtomicLong(0L)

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
                12_000, // Keep enough reserve for network variation without hoarding long-video data.
                45_000, // Cap buffered media time independently of the source duration.
                1_200,  // Start promptly once a playable buffer is ready.
                2_500   // Recover quickly after a rebuffer.
            )
            .setTargetBufferBytes(40 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        return ExoPlayer.Builder(appContext, renderersFactory)
            .setTrackSelector(trackSelector)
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

    fun playVideo(
        videoUrl: String,
        addToHistory: Boolean = true,
        resumePositionMs: Long = 0L,
        preferAlternateClient: Boolean = false
    ) {
        persistCurrentProgress()
        val requestId = ++playbackRequestId
        val previousUrl = _uiState.value.lastVideoUrl
        if (addToHistory && !previousUrl.isNullOrBlank() && previousUrl != videoUrl) {
            if (videoHistoryStack.size >= 20) videoHistoryStack.removeFirst()
            videoHistoryStack.addLast(previousUrl)
        }

        loadJob?.cancel()
        bufferingWatchdogJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        bufferingWatchdogJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        failedQualityIds.clear()
        adaptiveTrackOverrides.clear()
        trackSelector.parameters = trackSelector.parameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .build()
        audioCandidateIndex = 0
        hasRetriedExtraction = false
        currentPreferAlternateClient = preferAlternateClient
        bufferingFallbackAttempts = 0
        lastReadyAtMs = 0L
        bytesTransferredCounter.set(0L)

        // Mark the new request first so callbacks from the old item cannot change its UI state.
        _uiState.update {
            it.copy(
                lastVideoUrl = videoUrl,
                currentVideo = null,
                selectedQuality = null,
                availableQualityOptions = emptyList(),
                isLoading = true,
                isRelatedLoading = false,
                isPlaying = false,
                hasPrevious = videoHistoryStack.isNotEmpty(),
                errorMessage = null
            )
        }

        // Immediately release previous video decoders & CDN sockets before loading next video.
        exoPlayer?.apply {
            stop()
            clearMediaItems()
        }
        _progressState.value = PlaybackProgress()

        loadJob = scope.launch {
            loadAndStartExtraction(
                videoUrl = videoUrl,
                resumePositionMs = resumePositionMs.coerceAtLeast(0L),
                requestId = requestId,
                preferAlternateClient = preferAlternateClient
            )
        }
        startExtractionWatchdog(requestId)
    }

    private suspend fun loadAndStartExtraction(
        videoUrl: String,
        resumePositionMs: Long,
        requestId: Long,
        preferAlternateClient: Boolean = false
    ) {
        val currentSettings = settingsManager.settings.value
        val maxPreferredHeight = resolvePreferredMaxHeight(
            wifiPref = currentSettings.wifiVideoQuality,
            mobilePref = currentSettings.mobileVideoQuality
        )

        runCatching {
            if (requestId != playbackRequestId) throw CancellationException("Superseded video request")
            streamRepository.getVideoDetails(videoUrl, currentSettings.audioQuality, preferAlternateClient)
        }.onSuccess { details ->
            // NewPipe extraction may finish after cancellation; never let an old request
            // replace the stream selected most recently by the user.
            if (requestId != playbackRequestId) return@onSuccess
            extractionWatchdogJob?.cancel()
            extractionWatchdogJob = null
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
                    availableQualityOptions = details.qualityOptions,
                    isLoading = true,
                    isRelatedLoading = true,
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
            if (requestId == playbackRequestId) {
                relatedLoadJob?.cancel()
                relatedLoadJob = scope.launch {
                    val related = streamRepository.loadRelatedVideos(details.videoId, details.relatedVideos)
                    if (requestId != playbackRequestId) return@launch
                    _uiState.update { state ->
                        val current = state.currentVideo
                        if (current?.videoId != details.videoId) state
                        else state.copy(
                            currentVideo = current.copy(relatedVideos = related),
                            isRelatedLoading = false
                        )
                    }
                }
            }
        }.onFailure { err ->
            if (requestId != playbackRequestId) return@onFailure
            extractionWatchdogJob?.cancel()
            extractionWatchdogJob = null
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
        if (details.isLive && selectedStream.isAdaptiveTrack) {
            runCatching {
                val parameters = trackSelector.parameters.buildUpon()
                if (selectedStream.id == ADAPTIVE_AUTO_ID) {
                    parameters.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                } else {
                    val override = adaptiveTrackOverrides[selectedStream.id]
                        ?: error("Track livestream không còn khả dụng.")
                    parameters.setOverrideForType(override)
                }
                trackSelector.parameters = parameters.build()
                _uiState.update { it.copy(selectedQuality = selectedStream, errorMessage = null) }
            }.onFailure { error ->
                _uiState.update { it.copy(errorMessage = "Không thể đổi chất lượng: ${error.message}") }
            }
            return
        }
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
        bufferingWatchdogJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        bufferingWatchdogJob = null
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
        bufferingWatchdogJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        bufferingWatchdogJob = null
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
        bufferingWatchdogJob?.cancel()
        bufferingWatchdogJob = null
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
        val dataSourceFactory = YouTubeOkHttpDataSource.Factory(okHttpClient, bytesTransferredCounter)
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
                when (quality.id) {
                    "hls_auto" -> setMimeType(MimeTypes.APPLICATION_M3U8)
                    "dash_auto" -> setMimeType(MimeTypes.APPLICATION_MPD)
                }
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
        // Keep the user's selected resolution as the first choice. Buffer recovery below
        // moves to a muxed stream if a high quality adaptive pair cannot start.
        val candidates = if (hasAudioStream) options else options.filter { !it.isVideoOnly }.ifEmpty { options }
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
                durationMs = duration,
                channelBrowseId = details.channelUrl.substringAfter("/channel/", "").substringBefore('/').takeIf { it.startsWith("UC") }.orEmpty(),
                isLive = details.isLive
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
                Player.STATE_BUFFERING -> {
                    startBufferingWatchdog(mediaId)
                    true
                }
                Player.STATE_READY, Player.STATE_ENDED -> {
                    bufferingWatchdogJob?.cancel()
                    bufferingWatchdogJob = null
                    bufferingFallbackAttempts = 0
                    if (player.playbackState == Player.STATE_READY && lastReadyAtMs == 0L) {
                        lastReadyAtMs = SystemClock.elapsedRealtime()
                    }
                    false
                }
                else -> return
            }
            _uiState.update {
                it.copy(isLoading = isLoading && it.errorMessage == null)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = exoPlayer ?: return
            val mediaId = player.currentMediaItem?.mediaId
            if (mediaId.isNullOrBlank() || mediaId != _uiState.value.currentVideo?.videoId) return
            _uiState.update { it.copy(isPlaying = isPlaying) }
            persistCurrentProgress()
        }

        override fun onTracksChanged(tracks: Tracks) {
            val currentVideo = _uiState.value.currentVideo ?: return
            if (!currentVideo.isLive) return
            val options = mutableListOf(
                VideoQualityOption(
                    id = ADAPTIVE_AUTO_ID,
                    label = "Tự động",
                    resolution = "Auto",
                    height = 0,
                    fps = 0,
                    codec = "HLS",
                    url = "",
                    isVideoOnly = false,
                    bitrate = 0,
                    isAdaptiveTrack = true
                )
            )
            val overrides = mutableMapOf<String, TrackSelectionOverride>()
            tracks.groups.forEachIndexed { groupIndex, group ->
                if (group.type != C.TRACK_TYPE_VIDEO) return@forEachIndexed
                for (trackIndex in 0 until group.length) {
                    if (!group.isTrackSupported(trackIndex)) continue
                    val format = group.getTrackFormat(trackIndex)
                    if (format.height <= 0) continue
                    val fps = format.frameRate.takeIf { it.isFinite() && it > 0 }?.toInt() ?: 0
                    val id = "hls_${groupIndex}_${trackIndex}_${format.height}_$fps"
                    val label = "${format.height}p" + if (fps > 30) "($fps)" else ""
                    options += VideoQualityOption(
                        id = id,
                        label = label,
                        resolution = "${format.height}p",
                        height = format.height,
                        fps = fps,
                        codec = format.codecs.orEmpty(),
                        url = "",
                        isVideoOnly = false,
                        bitrate = format.bitrate.coerceAtLeast(0),
                        isAdaptiveTrack = true
                    )
                    overrides[id] = TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex))
                }
            }
            adaptiveTrackOverrides.clear()
            adaptiveTrackOverrides.putAll(overrides)
            val distinctOptions = listOf(options.first()) + options.drop(1)
                .sortedWith(compareByDescending<VideoQualityOption> { it.height }.thenByDescending { it.fps })
                .distinctBy { it.height to it.fps }
            _uiState.update { state ->
                if (state.availableQualityOptions == distinctOptions) state
                else state.copy(
                    availableQualityOptions = distinctOptions,
                    selectedQuality = if (state.selectedQuality?.id == "hls_auto") options.first() else state.selectedQuality
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "ExoPlayer error (${error.errorCodeName})", error)
            val currentPlayerVideoId = exoPlayer?.currentMediaItem?.mediaId
            val stateVideoId = _uiState.value.currentVideo?.videoId
            if (currentPlayerVideoId.isNullOrBlank() || currentPlayerVideoId != stateVideoId) {
                Log.d(TAG, "Ignoring stale player error for mediaId=$currentPlayerVideoId")
                return
            }
            bufferingWatchdogJob?.cancel()
            bufferingWatchdogJob = null
            val details = _uiState.value.currentVideo
            val currentQuality = _uiState.value.selectedQuality
            val currentPos = (exoPlayer?.currentPosition ?: 0L).coerceAtLeast(0L)

            if (lastReadyAtMs > 0L && SystemClock.elapsedRealtime() - lastReadyAtMs >= LONG_PLAYBACK_RESET_MS) {
                hasRetriedExtraction = false
                failedQualityIds.clear()
            }
            lastReadyAtMs = 0L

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

            // 2. Step down to the next unfailed quality smoothly (preferring <=720p before jumping to 360p)
            val fallback = pickFallbackQuality(details?.qualityOptions.orEmpty(), currentQuality?.height)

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
                relatedLoadJob?.cancel()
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
                val retryAlternateClient = !currentPreferAlternateClient
                currentPreferAlternateClient = retryAlternateClient
                loadJob = scope.launch {
                    loadAndStartExtraction(
                        videoUrl = lastUrl,
                        resumePositionMs = currentPos,
                        requestId = requestId,
                        preferAlternateClient = retryAlternateClient
                    )
                }
                startExtractionWatchdog(requestId)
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

    private fun startBufferingWatchdog(mediaId: String) {
        if (bufferingWatchdogJob?.isActive == true) return
        bufferingWatchdogJob = scope.launch {
            var lastBytes = bytesTransferredCounter.get()
            var lastBufferedPos = exoPlayer?.bufferedPosition ?: 0L
            var stalledMs = 0L
            var totalBufferingMs = 0L

            while (isActive) {
                delay(BUFFERING_POLL_INTERVAL_MS)
                val player = exoPlayer ?: return@launch
                if (player.currentMediaItem?.mediaId != mediaId || player.playbackState != Player.STATE_BUFFERING) {
                    return@launch
                }
                if (!player.playWhenReady) {
                    stalledMs = 0L
                    continue
                }

                val currentBytes = bytesTransferredCounter.get()
                val currentBufferedPos = player.bufferedPosition
                val hasBufferAdvance = currentBufferedPos > lastBufferedPos + MIN_BUFFERED_ADVANCE_MS
                val hasByteAdvance = currentBytes - lastBytes >= MIN_BYTE_PROGRESS_PER_POLL
                if (hasBufferAdvance || hasByteAdvance) {
                    lastBytes = currentBytes
                    lastBufferedPos = currentBufferedPos
                    stalledMs = 0L
                } else {
                    stalledMs += BUFFERING_POLL_INTERVAL_MS
                }
                totalBufferingMs += BUFFERING_POLL_INTERVAL_MS

                val isStalled = stalledMs >= BUFFERING_STALL_TIMEOUT_MS
                val isInitialPrepareTooSlow = player.currentPosition == 0L && totalBufferingMs >= INITIAL_PREPARE_TIMEOUT_MS
                if (!isStalled && !isInitialPrepareTooSlow) continue
                break
            }

            val player = exoPlayer ?: return@launch
            if (player.currentMediaItem?.mediaId != mediaId || player.playbackState != Player.STATE_BUFFERING) return@launch
            val state = _uiState.value
            val details = state.currentVideo?.takeIf { it.videoId == mediaId } ?: return@launch
            val position = player.currentPosition.coerceAtLeast(0L)
            val selected = state.selectedQuality
            Log.w(TAG, "Buffering timeout for videoId=$mediaId at ${selected?.label}; trying recovery")

            if (selected != null) failedQualityIds += selected.id

            if (selected?.isVideoOnly == true && audioCandidateIndex < 1 &&
                audioCandidateIndex + 1 < details.audioCandidates.size
            ) {
                audioCandidateIndex++
                bufferingWatchdogJob = null
                _uiState.update { it.copy(isLoading = true, isPlaying = false, errorMessage = null) }
                val alternateAudioApplied = runCatching {
                    player.stop()
                    applyStreamToPlayer(
                        details = details,
                        quality = selected,
                        audio = details.audioCandidates[audioCandidateIndex],
                        positionMs = position,
                        playWhenReady = true
                    )
                }.fold(
                    onSuccess = { true },
                    onFailure = { error ->
                        Log.w(TAG, "Retrying with alternate audio failed for $mediaId", error)
                        false
                    }
                )
                if (alternateAudioApplied) return@launch
            }

            val fallbackQuality = pickFallbackQuality(details.qualityOptions, selected?.height)
            if (fallbackQuality != null && bufferingFallbackAttempts < MAX_BUFFERING_FALLBACKS) {
                bufferingFallbackAttempts++
                bufferingWatchdogJob = null
                audioCandidateIndex = 0
                Log.w(TAG, "Buffering recovery ${bufferingFallbackAttempts}/$MAX_BUFFERING_FALLBACKS: switching to ${fallbackQuality.label} for $mediaId")
                switchQuality(fallbackQuality)
                return@launch
            }

            val lastUrl = state.lastVideoUrl
            if (!hasRetriedExtraction && !lastUrl.isNullOrBlank()) {
                hasRetriedExtraction = true
                failedQualityIds.clear()
                audioCandidateIndex = 0
                bufferingWatchdogJob = null
                relatedLoadJob?.cancel()
                player.stop()
                player.clearMediaItems()
                val requestId = ++playbackRequestId
                _uiState.update {
                    it.copy(
                        currentVideo = null,
                        selectedQuality = null,
                        availableQualityOptions = emptyList(),
                        isLoading = true,
                        isPlaying = false,
                        errorMessage = null
                    )
                }
                loadJob?.cancel()
                val retryAlternateClient = !currentPreferAlternateClient
                currentPreferAlternateClient = retryAlternateClient
                loadJob = scope.launch {
                    loadAndStartExtraction(lastUrl, position, requestId, preferAlternateClient = retryAlternateClient)
                }
                startExtractionWatchdog(requestId)
                return@launch
            }

            bufferingWatchdogJob = null
            player.stop()
            _uiState.update {
                if (it.currentVideo?.videoId != mediaId) it
                else it.copy(isLoading = false, isPlaying = false, errorMessage = "Video không tải được. Đã thử chất lượng và luồng dự phòng; hãy kiểm tra kết nối hoặc thử lại.")
            }
        }
    }

    private fun pickFallbackQuality(
        options: List<VideoQualityOption>,
        failedHeight: Int?
    ): VideoQualityOption? {
        val candidates = options.filterNot { it.id in failedQualityIds }
        if (candidates.isEmpty()) return null
        val lowerCandidates = if (failedHeight != null) {
            candidates.filter { it.height < failedHeight }
        } else {
            emptyList()
        }
        val pool = lowerCandidates.ifEmpty { candidates }
        return pool.sortedWith(
            compareByDescending<VideoQualityOption> { it.height }
                .thenByDescending { if (!it.isVideoOnly) 1 else 0 }
                .thenByDescending { if (it.fps <= 30) 1 else 0 }
        ).firstOrNull()
    }

    private fun startExtractionWatchdog(requestId: Long) {
        extractionWatchdogJob?.cancel()
        extractionWatchdogJob = scope.launch {
            delay(EXTRACTION_TIMEOUT_MS)
            val state = _uiState.value
            if (requestId != playbackRequestId || !state.isLoading || state.currentVideo != null) return@launch
            playbackRequestId++
            loadJob?.cancel()
            Log.w(TAG, "Stream extraction timed out for request=$requestId")
            _uiState.update {
                it.copy(isLoading = false, isPlaying = false, errorMessage = "Không lấy được luồng phát sau nhiều lần thử. Hãy kiểm tra kết nối rồi thử lại.")
            }
        }
    }

    companion object {
        private const val TAG = "CleanTuberPlayer"
        private const val LOCAL_CHECKPOINT_INTERVAL_MS = 5_000L
        private const val EXTRACTION_TIMEOUT_MS = 45_000L
        private const val BUFFERING_POLL_INTERVAL_MS = 2_000L
        // Require real throughput (>= 32 KB per 2s poll or >= 250 ms buffer growth) so throttled trickles recover quickly.
        private const val MIN_BYTE_PROGRESS_PER_POLL = 32L * 1024L
        private const val MIN_BUFFERED_ADVANCE_MS = 250L
        private const val BUFFERING_STALL_TIMEOUT_MS = 12_000L
        private const val INITIAL_PREPARE_TIMEOUT_MS = 22_000L
        private const val LONG_PLAYBACK_RESET_MS = 15_000L
        private const val MAX_BUFFERING_FALLBACKS = 2
        private const val ADAPTIVE_AUTO_ID = "adaptive_auto"
    }

    private val adaptiveTrackOverrides = mutableMapOf<String, TrackSelectionOverride>()
}
