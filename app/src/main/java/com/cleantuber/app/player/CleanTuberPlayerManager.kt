package com.cleantuber.app.player

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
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
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.cleantuber.app.data.network.InnerTubeService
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
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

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
    val errorMessage: String? = null,
    val isMadeForKids: Boolean = false,
    val madeForKidsTitle: String? = null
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
    private val failedClients = mutableSetOf<String>()
    private var audioCandidateIndex = 0
    private var extractionClientRetryCount = 0
    private var currentPreferAlternateClient = false
    private var currentPreferCompatibleH264 = false
    private var currentManifestType = "discrete"
    private var currentDecoderName = "unknown"
    private var isAdaptivePlayback = false
    private var isAppInForeground = true
    private var isVideoDisabledForBackground = false
    private var bufferingFallbackAttempts = 0
    private var playbackRequestId = 0L
    private var lastLocalCheckpointAtMs = 0L
    private var lastReadyAtMs = 0L
    private val bytesTransferredCounter = AtomicLong(0L)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _progressState = MutableStateFlow(PlaybackProgress())
    val progressState: StateFlow<PlaybackProgress> = _progressState.asStateFlow()

    fun onAppForegroundChanged(inForeground: Boolean) {
        isAppInForeground = inForeground
        val disableVideo = !inForeground
        if (isVideoDisabledForBackground != disableVideo) {
            isVideoDisabledForBackground = disableVideo
            trackSelector.parameters = trackSelector.parameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disableVideo)
                .build()
        }
        updateProgressLoopState()
    }

    fun getOrCreatePlayer(): ExoPlayer {
        exoPlayer?.let { return it }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val preferredMimeTypes = VideoCodecSupport.preferredVideoMimeTypes().toTypedArray()
        trackSelector.parameters = trackSelector.parameters.buildUpon()
            .setPreferredVideoMimeTypes(*preferredMimeTypes)
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            .setAllowVideoMixedMimeTypeAdaptiveness(true)
            .setAllowVideoNonSeamlessAdaptiveness(true)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isVideoDisabledForBackground)
            .build()
        Log.d(
            QUALITY_TAG,
            "TrackSelector init hwAv1=${VideoCodecSupport.supportsHardwareAv1} hwVp9=${VideoCodecSupport.supportsHardwareVp9} preferred=${preferredMimeTypes.joinToString()}"
        )

        val hardwareOnlyAv1Vp9Selector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
            if (mimeType.equals(MimeTypes.VIDEO_AV1, ignoreCase = true) ||
                mimeType.equals(MimeTypes.VIDEO_VP9, ignoreCase = true)
            ) {
                decoders.filter { VideoCodecSupport.isHardwareAcceleratedDecoder(it.name) }
            } else {
                decoders
            }
        }

        val renderersFactory = DefaultRenderersFactory(appContext)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(hardwareOnlyAv1Vp9Selector)

        val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_WIFI, 12_000_000L)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_ETHERNET, 15_000_000L)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_5G_NSA, 8_000_000L)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_5G_SA, 8_000_000L)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_4G, 5_000_000L)
            .setResetOnNetworkTypeChange(true)
            .build()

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
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .also { player ->
                player.addListener(playerListener)
                player.addAnalyticsListener(qualityAnalyticsListener)
                exoPlayer = player
                ensureSessionControllerConnected()
                updateProgressLoopState()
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
        stopProgressLoop()
        bufferingWatchdogJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        failedQualityIds.clear()
        failedClients.clear()
        adaptiveTrackOverrides.clear()
        isAdaptivePlayback = false
        trackSelector.parameters = trackSelector.parameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearVideoSizeConstraints()
            .setForceHighestSupportedBitrate(false)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isVideoDisabledForBackground)
            .build()
        audioCandidateIndex = 0
        extractionClientRetryCount = 0
        currentPreferAlternateClient = preferAlternateClient
        currentPreferCompatibleH264 = false
        currentManifestType = "discrete"
        currentDecoderName = "unknown"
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
                errorMessage = null,
                isMadeForKids = false,
                madeForKidsTitle = null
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
                preferAlternateClient = preferAlternateClient,
                preferCompatibleH264 = false
            )
        }
        startExtractionWatchdog(requestId)
    }

    private suspend fun loadAndStartExtraction(
        videoUrl: String,
        resumePositionMs: Long,
        requestId: Long,
        preferAlternateClient: Boolean = false,
        preferCompatibleH264: Boolean = false
    ) {
        val currentSettings = settingsManager.settings.value
        val maxPreferredHeight = resolvePreferredMaxHeight(
            wifiPref = currentSettings.wifiVideoQuality,
            mobilePref = currentSettings.mobileVideoQuality
        )

        runCatching {
            if (requestId != playbackRequestId) throw CancellationException("Superseded video request")
            streamRepository.getVideoDetails(
                videoUrl = videoUrl,
                audioPreference = currentSettings.audioQuality,
                preferAlternateClient = preferAlternateClient,
                excludedClients = failedClients.toSet(),
                preferCompatibleH264 = preferCompatibleH264
            )
        }.onSuccess { details ->
            // NewPipe extraction may finish after cancellation; never let an old request
            // replace the stream selected most recently by the user.
            if (requestId != playbackRequestId) return@onSuccess
            extractionWatchdogJob?.cancel()
            extractionWatchdogJob = null
            if (details.isMadeForKids) {
                exoPlayer?.apply {
                    playWhenReady = false
                    stop()
                    clearMediaItems()
                }
                _uiState.update {
                    it.copy(
                        lastVideoUrl = videoUrl,
                        currentVideo = null,
                        selectedQuality = null,
                        availableQualityOptions = emptyList(),
                        isLoading = false,
                        isPlaying = false,
                        errorMessage = null,
                        isMadeForKids = true,
                        madeForKidsTitle = details.title.takeIf(String::isNotBlank)
                    )
                }
                return@onSuccess
            }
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

            if (!details.isLive && details.durationSeconds > 0L) {
                _progressState.value = PlaybackProgress(
                    currentPositionMs = resumePositionMs,
                    durationMs = details.durationSeconds * 1_000L,
                    bufferedPositionMs = 0L
                )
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
            if (err is InnerTubeService.MadeForKidsException) {
                Log.w(TAG, "Stopping playback for Made for Kids videoId=${err.videoId}")
                exoPlayer?.apply {
                    playWhenReady = false
                    stop()
                    clearMediaItems()
                }
                _uiState.update {
                    it.copy(
                        lastVideoUrl = videoUrl,
                        currentVideo = null,
                        selectedQuality = null,
                        availableQualityOptions = emptyList(),
                        isLoading = false,
                        isPlaying = false,
                        errorMessage = null,
                        isMadeForKids = true,
                        madeForKidsTitle = err.title.takeIf(String::isNotBlank)
                    )
                }
                return@onFailure
            }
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
        if (selectedStream.isAdaptiveTrack || (isAdaptivePlayback && selectedStream.id == ADAPTIVE_AUTO_ID)) {
            runCatching {
                val parameters = trackSelector.parameters.buildUpon()
                if (selectedStream.id == ADAPTIVE_AUTO_ID) {
                    parameters
                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                        .clearVideoSizeConstraints()
                        .setForceHighestSupportedBitrate(false)
                } else {
                    val override = adaptiveTrackOverrides[selectedStream.id]
                        ?: error("Track video không còn khả dụng.")
                    parameters
                        .setOverrideForType(override)
                        .setMinVideoSize(0, selectedStream.height.coerceAtLeast(1))
                        .setMaxVideoSize(Int.MAX_VALUE, selectedStream.height.coerceAtLeast(1))
                        .setForceHighestSupportedBitrate(true)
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

            trackSelector.parameters = trackSelector.parameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .clearVideoSizeConstraints()
                .setForceHighestSupportedBitrate(false)
                .build()

            _uiState.update {
                it.copy(
                    selectedQuality = selectedStream,
                    isLoading = true,
                    errorMessage = null
                )
            }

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
        stopProgressLoop()
        bufferingWatchdogJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        failedQualityIds.clear()
        failedClients.clear()
        adaptiveTrackOverrides.clear()
        isAdaptivePlayback = false
        videoHistoryStack.clear()
        trackSelector.parameters = trackSelector.parameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearVideoSizeConstraints()
            .setForceHighestSupportedBitrate(false)
            .build()
        exoPlayer?.apply {
            playWhenReady = false
            stop()
            clearMediaItems()
        }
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
        stopProgressLoop()
        bufferingWatchdogJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        adaptiveTrackOverrides.clear()
        scope.coroutineContext.cancelChildren()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        exoPlayer?.removeListener(playerListener)
        exoPlayer?.removeAnalyticsListener(qualityAnalyticsListener)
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

        isAdaptivePlayback = quality.id == "hls_auto" || quality.id == "dash_auto" || quality.isAdaptiveTrack
        currentManifestType = when (quality.id) {
            "hls_auto" -> "HLS"
            "dash_auto" -> "DASH"
            else -> if (quality.isAdaptiveTrack) "adaptive" else if (quality.isVideoOnly) "adaptive-merged" else "discrete-muxed"
        }
        Log.d(
            TAG,
            "applyStream videoId=${details.videoId} isLive=${details.isLive} sourceClient=${details.sourceClient ?: "unknown"} " +
                "manifest=$currentManifestType quality=${quality.label} codec=${quality.codec} bitrate=${quality.bitrate / 1000}kbps " +
                "isVideoOnly=${quality.isVideoOnly} audio=${audio?.codec ?: "muxed"}/${(audio?.bitrate ?: 0) / 1000}kbps " +
                "videoUrl=${summarizeStreamUrl(quality.url)} audioUrl=${summarizeStreamUrl(audio?.url)}"
        )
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
        val allAdaptive = candidates.all { it.isAdaptiveTrack || it.id == "hls_auto" || it.id == "dash_auto" }
        if (allAdaptive) {
            return candidates.firstOrNull { it.id == "hls_auto" } ?: candidates.first()
        }
        return candidates.firstOrNull { it.height <= preferredMaxHeight } ?: candidates.last()
    }

    private fun resolveEffectiveDurationMs(player: ExoPlayer, details: VideoDetails?): Long {
        val rawPlayerDuration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        val metadataDuration = details
            ?.takeIf { !it.isLive && it.durationSeconds > 0L }
            ?.let { it.durationSeconds * 1_000L }
            ?: 0L
        return maxOf(rawPlayerDuration, metadataDuration)
    }

    private fun updateProgressLoopState() {
        val shouldPoll = isAppInForeground &&
            exoPlayer?.isPlaying == true &&
            _uiState.value.currentVideo != null
        if (shouldPoll) {
            startProgressLoop()
        } else {
            stopProgressLoop()
        }
    }

    private fun emitCurrentProgressSnapshot() {
        val player = exoPlayer ?: return
        val details = _uiState.value.currentVideo ?: return
        val progress = PlaybackProgress(
            currentPositionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = resolveEffectiveDurationMs(player, details),
            bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L)
        )
        if (progress != _progressState.value) {
            _progressState.value = progress
        }
    }

    private fun stopProgressLoop() {
        progressLoopJob?.cancel()
        progressLoopJob = null
    }

    private fun startProgressLoop() {
        if (progressLoopJob?.isActive == true) return
        progressLoopJob = scope.launch {
            while (isActive) {
                val player = exoPlayer
                val details = _uiState.value.currentVideo
                if (!isAppInForeground || player == null || details == null || !player.isPlaying) {
                    break
                }
                val progress = PlaybackProgress(
                    currentPositionMs = player.currentPosition.coerceAtLeast(0L),
                    durationMs = resolveEffectiveDurationMs(player, details),
                    bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L)
                )
                if (progress != _progressState.value) {
                    _progressState.value = progress
                }
                if (SystemClock.elapsedRealtime() - lastLocalCheckpointAtMs >= LOCAL_CHECKPOINT_INTERVAL_MS) {
                    persistCurrentProgress(progress.currentPositionMs, progress.durationMs)
                }
                delay(PROGRESS_POLL_INTERVAL_MS)
            }
            progressLoopJob = null
        }
    }

    private fun persistCurrentProgress(
        positionMs: Long? = null,
        durationMs: Long? = null
    ) {
        val details = _uiState.value.currentVideo ?: return
        val player = exoPlayer
        val position = positionMs ?: player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val duration = durationMs ?: if (player != null) {
            resolveEffectiveDurationMs(player, details)
        } else {
            details.durationSeconds * 1_000L
        }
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
            if (!isLoading) {
                emitCurrentProgressSnapshot()
            }
            updateProgressLoopState()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = exoPlayer ?: return
            val mediaId = player.currentMediaItem?.mediaId
            if (mediaId.isNullOrBlank() || mediaId != _uiState.value.currentVideo?.videoId) return
            _uiState.update { it.copy(isPlaying = isPlaying) }
            emitCurrentProgressSnapshot()
            updateProgressLoopState()
            persistCurrentProgress()
        }

        override fun onTracksChanged(tracks: Tracks) {
            val currentVideo = _uiState.value.currentVideo ?: return
            if (!currentVideo.isLive && !isAdaptivePlayback) return
            if (isVideoDisabledForBackground) return

            val autoOption = VideoQualityOption(
                id = ADAPTIVE_AUTO_ID,
                label = "Tự động",
                resolution = "Auto",
                height = 0,
                fps = 0,
                codec = if (isAdaptivePlayback && _uiState.value.selectedQuality?.id == "dash_auto") "DASH" else "HLS",
                url = "",
                isVideoOnly = false,
                bitrate = 0,
                isAdaptiveTrack = true
            )

            data class BestTrackCandidate(
                val option: VideoQualityOption,
                val override: TrackSelectionOverride,
                val codecRank: Int,
                val bitrate: Int
            )

            val bestByResFps = mutableMapOf<Pair<Int, Int>, BestTrackCandidate>()
            tracks.groups.forEach { group ->
                if (group.type != C.TRACK_TYPE_VIDEO) return@forEach
                for (trackIndex in 0 until group.length) {
                    if (!group.isTrackSupported(trackIndex)) continue
                    val format = group.getTrackFormat(trackIndex)
                    if (format.height <= 0) continue
                    val codecRank = VideoCodecSupport.codecPriority(format.sampleMimeType, format.codecs)
                    if (codecRank < 0) continue
                    val fps = format.frameRate.takeIf { it.isFinite() && it > 0f }?.roundToInt() ?: 0
                    val key = format.height to fps
                    val bitrate = format.bitrate.coerceAtLeast(0)
                    val existing = bestByResFps[key]
                    if (existing != null &&
                        (existing.codecRank > codecRank ||
                            (existing.codecRank == codecRank && existing.bitrate >= bitrate))
                    ) {
                        continue
                    }
                    val id = "adaptive_${format.height}_$fps"
                    val label = "${format.height}p" + if (fps > 30) "$fps" else ""
                    bestByResFps[key] = BestTrackCandidate(
                        option = VideoQualityOption(
                            id = id,
                            label = label,
                            resolution = "${format.height}p",
                            height = format.height,
                            fps = fps,
                            codec = format.codecs.orEmpty(),
                            url = "",
                            isVideoOnly = false,
                            bitrate = bitrate,
                            isAdaptiveTrack = true
                        ),
                        override = TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex)),
                        codecRank = codecRank,
                        bitrate = bitrate
                    )
                }
            }

            if (bestByResFps.isEmpty()) {
                return
            }

            adaptiveTrackOverrides.clear()
            bestByResFps.values.forEach { candidate ->
                adaptiveTrackOverrides[candidate.option.id] = candidate.override
            }

            val sortedOptions = bestByResFps.values
                .map { it.option }
                .sortedWith(compareByDescending<VideoQualityOption> { it.height }.thenByDescending { it.fps })
            val distinctOptions = listOf(autoOption) + sortedOptions

            val tracksSummary = sortedOptions.joinToString(", ") {
                "${it.label}[${it.codec},${it.bitrate / 1000}kbps]"
            }
            Log.d(
                QUALITY_TAG,
                "onTracksChanged videoId=${currentVideo.videoId} isLive=${currentVideo.isLive} " +
                    "sourceClient=${currentVideo.sourceClient ?: "unknown"} manifest=$currentManifestType options=$tracksSummary"
            )

            _uiState.update { state ->
                val currentSelected = state.selectedQuality
                val nextSelected = when {
                    currentSelected == null ||
                        currentSelected.id == "hls_auto" ||
                        currentSelected.id == "dash_auto" ||
                        currentSelected.id == ADAPTIVE_AUTO_ID -> autoOption
                    distinctOptions.any { it.id == currentSelected.id } ->
                        distinctOptions.first { it.id == currentSelected.id }
                    else -> autoOption
                }
                if (state.availableQualityOptions == distinctOptions && state.selectedQuality == nextSelected) {
                    state
                } else {
                    state.copy(
                        availableQualityOptions = distinctOptions,
                        selectedQuality = nextSelected
                    )
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val httpError = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()
            val httpCode = httpError?.responseCode
            val sourceClient = _uiState.value.currentVideo?.sourceClient
            val currentQuality = _uiState.value.selectedQuality
            val failingClientParam = httpError?.dataSpec?.uri?.getQueryParameter("c")?.uppercase()
                ?.takeIf(String::isNotBlank)
                ?: currentQuality?.url?.takeIf(String::isNotBlank)?.let {
                    runCatching { Uri.parse(it).getQueryParameter("c")?.uppercase() }.getOrNull()
                }
            Log.e(
                TAG,
                "ExoPlayer error (${error.errorCodeName}) videoId=${_uiState.value.currentVideo?.videoId} " +
                    "client=${sourceClient ?: "newpipe"} c=${failingClientParam ?: "-"} httpCode=${httpCode ?: "n/a"}",
                error
            )
            val currentPlayerVideoId = exoPlayer?.currentMediaItem?.mediaId
            val stateVideoId = _uiState.value.currentVideo?.videoId
            if (currentPlayerVideoId.isNullOrBlank() || currentPlayerVideoId != stateVideoId) {
                Log.d(TAG, "Ignoring stale player error for mediaId=$currentPlayerVideoId")
                return
            }
            bufferingWatchdogJob?.cancel()
            bufferingWatchdogJob = null
            stopProgressLoop()
            val details = _uiState.value.currentVideo
            val currentPos = (exoPlayer?.currentPosition ?: 0L).coerceAtLeast(0L)

            if (lastReadyAtMs > 0L && SystemClock.elapsedRealtime() - lastReadyAtMs >= LONG_PLAYBACK_RESET_MS) {
                extractionClientRetryCount = 0
                failedQualityIds.clear()
                failedClients.clear()
            }
            lastReadyAtMs = 0L

            if (currentQuality != null) {
                failedQualityIds.add(currentQuality.id)
            }

            val isHttp403 = httpCode == 403
            if (isHttp403) {
                if (!sourceClient.isNullOrBlank()) {
                    failedClients.add(sourceClient)
                }
                if (!failingClientParam.isNullOrBlank()) {
                    failedClients.add(failingClientParam)
                }
                Log.w(
                    TAG,
                    "HTTP 403 detected on client=${sourceClient ?: "newpipe"} c=${failingClientParam ?: "-"}; " +
                        "skipping audio/quality fallbacks on same client (excluded=$failedClients)"
                )
            } else {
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
            }

            // 3. Re-extract immediately using a different InnerTube client (handles 403/Kids blocks)
            val lastUrl = _uiState.value.lastVideoUrl
            if (extractionClientRetryCount < MAX_EXTRACTION_CLIENT_RETRIES && !lastUrl.isNullOrBlank()) {
                if (!sourceClient.isNullOrBlank()) {
                    failedClients.add(sourceClient)
                }
                val preferH264Next = if (isHttp403) {
                    currentPreferCompatibleH264
                } else {
                    currentPreferCompatibleH264 ||
                        (currentQuality != null && (currentQuality.codec.contains("AV1", true) ||
                            currentQuality.codec.contains("VP9", true) || currentQuality.isVideoOnly))
                }
                currentPreferCompatibleH264 = preferH264Next
                extractionClientRetryCount++
                failedQualityIds.clear()
                audioCandidateIndex = 0
                Log.w(
                    TAG,
                    "Re-extracting with alternate client (retry $extractionClientRetryCount/$MAX_EXTRACTION_CLIENT_RETRIES, " +
                        "preferH264=$preferH264Next, excluded=$failedClients) for $lastUrl at ${currentPos}ms"
                )
                loadJob?.cancel()
                relatedLoadJob?.cancel()
                exoPlayer?.apply {
                    playWhenReady = false
                    stop()
                    clearMediaItems()
                }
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
                currentPreferAlternateClient = true
                loadJob = scope.launch {
                    loadAndStartExtraction(
                        videoUrl = lastUrl,
                        resumePositionMs = currentPos,
                        requestId = requestId,
                        preferAlternateClient = true,
                        preferCompatibleH264 = preferH264Next
                    )
                }
                startExtractionWatchdog(requestId)
                return
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = if (isHttp403) {
                        "Luồng phát bị từ chối (HTTP 403). Hãy thử tải lại video."
                    } else {
                        "Lỗi phát video: ${error.errorCodeName}"
                    }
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
            val isLongVideo = (_uiState.value.currentVideo?.durationSeconds ?: 0L) >= LONG_VIDEO_DURATION_SECONDS
            val stallTimeoutMs = if (isLongVideo) LONG_VIDEO_BUFFERING_TIMEOUT_MS else BUFFERING_STALL_TIMEOUT_MS
            val initialPrepareTimeoutMs = if (isLongVideo) LONG_VIDEO_BUFFERING_TIMEOUT_MS else INITIAL_PREPARE_TIMEOUT_MS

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
                val hasByteAdvance = currentBytes > lastBytes
                val isReceivingData = hasBufferAdvance || hasByteAdvance
                if (isReceivingData) {
                    lastBytes = currentBytes
                    lastBufferedPos = currentBufferedPos
                    stalledMs = 0L
                } else {
                    stalledMs += BUFFERING_POLL_INTERVAL_MS
                }
                totalBufferingMs += BUFFERING_POLL_INTERVAL_MS

                val isStalled = !isReceivingData && stalledMs >= stallTimeoutMs
                val isInitialPrepareTooSlow = !isReceivingData &&
                    player.currentPosition == 0L &&
                    totalBufferingMs >= initialPrepareTimeoutMs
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

            val fallbackQuality = pickFallbackQuality(
                options = details.qualityOptions,
                failedHeight = selected?.height,
                preferH264OrMuxed = position == 0L || selected?.isVideoOnly == true
            )
            if (fallbackQuality != null && bufferingFallbackAttempts < MAX_BUFFERING_FALLBACKS) {
                bufferingFallbackAttempts++
                bufferingWatchdogJob = null
                audioCandidateIndex = 0
                Log.w(TAG, "Buffering recovery ${bufferingFallbackAttempts}/$MAX_BUFFERING_FALLBACKS: switching to ${fallbackQuality.label} (${fallbackQuality.codec}, videoOnly=${fallbackQuality.isVideoOnly}) for $mediaId")
                switchQuality(fallbackQuality)
                return@launch
            }

            val lastUrl = state.lastVideoUrl
            if (extractionClientRetryCount < MAX_EXTRACTION_CLIENT_RETRIES && !lastUrl.isNullOrBlank()) {
                if (!details.sourceClient.isNullOrBlank()) {
                    failedClients.add(details.sourceClient)
                }
                currentPreferCompatibleH264 = true
                extractionClientRetryCount++
                failedQualityIds.clear()
                audioCandidateIndex = 0
                bufferingWatchdogJob = null
                relatedLoadJob?.cancel()
                stopProgressLoop()
                player.playWhenReady = false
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
                currentPreferAlternateClient = true
                loadJob = scope.launch {
                    loadAndStartExtraction(
                        videoUrl = lastUrl,
                        resumePositionMs = position,
                        requestId = requestId,
                        preferAlternateClient = true,
                        preferCompatibleH264 = true
                    )
                }
                startExtractionWatchdog(requestId)
                return@launch
            }

            bufferingWatchdogJob = null
            player.playWhenReady = false
            player.stop()
            _uiState.update {
                if (it.currentVideo?.videoId != mediaId) it
                else it.copy(isLoading = false, isPlaying = false, errorMessage = "Video không tải được. Đã thử chất lượng và luồng dự phòng; hãy kiểm tra kết nối hoặc thử lại.")
            }
        }
    }

    private fun pickFallbackQuality(
        options: List<VideoQualityOption>,
        failedHeight: Int?,
        preferH264OrMuxed: Boolean = false
    ): VideoQualityOption? {
        val candidates = options.filterNot { it.id in failedQualityIds || it.isAdaptiveTrack || it.url.isBlank() }
        if (candidates.isEmpty()) return null
        val lowerCandidates = if (failedHeight != null) {
            candidates.filter { it.height < failedHeight }
        } else {
            emptyList()
        }
        val pool = lowerCandidates.ifEmpty { candidates }
        return pool.sortedWith(
            if (preferH264OrMuxed) {
                compareByDescending<VideoQualityOption> { if (!it.isVideoOnly) 1 else 0 }
                    .thenByDescending { if (it.codec.equals("H.264", ignoreCase = true)) 1 else 0 }
                    .thenByDescending { it.height }
                    .thenByDescending { if (it.fps <= 30) 1 else 0 }
            } else {
                compareByDescending<VideoQualityOption> { it.height }
                    .thenByDescending { if (!it.isVideoOnly) 1 else 0 }
                    .thenByDescending { if (it.fps <= 30) 1 else 0 }
            }
        ).firstOrNull()
    }

    private fun summarizeStreamUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return "none"
        return runCatching {
            val uri = Uri.parse(rawUrl)
            "host=${uri.host} c=${uri.getQueryParameter("c") ?: "-"} itag=${uri.getQueryParameter("itag") ?: "-"} mime=${uri.getQueryParameter("mime") ?: "-"}"
        }.getOrDefault("invalid")
    }

    private val qualityAnalyticsListener = object : AnalyticsListener {
        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?
        ) {
            val video = _uiState.value.currentVideo
            Log.d(
                QUALITY_TAG,
                "videoInput videoId=${video?.videoId} isLive=${video?.isLive} " +
                    "size=${format.width}x${format.height} fps=${format.frameRate} " +
                    "mime=${format.sampleMimeType} codecs=${format.codecs} " +
                    "bitrate=${format.bitrate.coerceAtLeast(0) / 1000}kbps " +
                    "decoder=$currentDecoderName sourceClient=${video?.sourceClient ?: "unknown"} manifest=$currentManifestType"
            )
        }

        override fun onVideoSizeChanged(
            eventTime: AnalyticsListener.EventTime,
            videoSize: VideoSize
        ) {
            val video = _uiState.value.currentVideo
            Log.d(
                QUALITY_TAG,
                "videoSize videoId=${video?.videoId} isLive=${video?.isLive} " +
                    "rendered=${videoSize.width}x${videoSize.height} ratio=${videoSize.pixelWidthHeightRatio} " +
                    "decoder=$currentDecoderName sourceClient=${video?.sourceClient ?: "unknown"} manifest=$currentManifestType"
            )
        }

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            currentDecoderName = decoderName
            Log.d(
                QUALITY_TAG,
                "videoDecoder videoId=${_uiState.value.currentVideo?.videoId} decoder=$decoderName initMs=$initializationDurationMs"
            )
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            Log.d(
                TAG,
                "audioDecoder videoId=${_uiState.value.currentVideo?.videoId} decoder=$decoderName initMs=$initializationDurationMs"
            )
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean
        ) {
            if (wasCanceled) return
            val httpCode = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            Log.w(
                TAG,
                "loadError videoId=${_uiState.value.currentVideo?.videoId} " +
                    "sourceClient=${_uiState.value.currentVideo?.sourceClient ?: "unknown"} " +
                    "httpCode=${httpCode ?: "n/a"} trackType=${mediaLoadData.trackType} " +
                    "url=${summarizeStreamUrl(loadEventInfo.uri.toString())} err=${error.javaClass.simpleName}: ${error.message}"
            )
        }
    }

    private fun startExtractionWatchdog(requestId: Long) {
        extractionWatchdogJob?.cancel()
        extractionWatchdogJob = scope.launch {
            delay(EXTRACTION_TIMEOUT_MS)
            val state = _uiState.value
            if (requestId != playbackRequestId || !state.isLoading || state.currentVideo != null) return@launch
            playbackRequestId++
            loadJob?.cancel()
            Log.w(TAG, "Stream extraction timed out after ${EXTRACTION_TIMEOUT_MS}ms for request=$requestId")
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isPlaying = false,
                    errorMessage = "Kết nối tải video quá lâu. Vui lòng kiểm tra mạng hoặc thử lại."
                )
            }
        }
    }

    companion object {
        private const val TAG = "CleanTuberPlayer"
        private const val QUALITY_TAG = "CleanTuberQuality"
        private const val LOCAL_CHECKPOINT_INTERVAL_MS = 5_000L
        private const val PROGRESS_POLL_INTERVAL_MS = 1_000L
        private const val EXTRACTION_TIMEOUT_MS = 12_000L
        private const val BUFFERING_POLL_INTERVAL_MS = 1_500L
        // Require real throughput (>= 32 KB per poll or >= 250 ms buffer growth) so throttled trickles recover quickly.
        private const val MIN_BYTE_PROGRESS_PER_POLL = 32L * 1024L
        private const val MIN_BUFFERED_ADVANCE_MS = 250L
        private const val BUFFERING_STALL_TIMEOUT_MS = 9_000L
        private const val INITIAL_PREPARE_TIMEOUT_MS = 9_000L
        private const val LONG_VIDEO_DURATION_SECONDS = 3_600L
        private const val LONG_VIDEO_BUFFERING_TIMEOUT_MS = 20_000L
        private const val LONG_PLAYBACK_RESET_MS = 15_000L
        private const val MAX_BUFFERING_FALLBACKS = 2
        private const val MAX_EXTRACTION_CLIENT_RETRIES = 3
        private const val ADAPTIVE_AUTO_ID = "adaptive_auto"
    }

    private val adaptiveTrackOverrides = mutableMapOf<String, TrackSelectionOverride>()
}

/**
 * Checks device hardware video decoder availability via MediaCodecList.
 * AV1 and VP9 are only preferred/allowed when backed by a hardware-accelerated decoder.
 */
@OptIn(UnstableApi::class)
internal object VideoCodecSupport {
    val supportsHardwareAv1: Boolean by lazy { hasHardwareDecoder(MimeTypes.VIDEO_AV1) }
    val supportsHardwareVp9: Boolean by lazy { hasHardwareDecoder(MimeTypes.VIDEO_VP9) }

    fun preferredVideoMimeTypes(): List<String> = buildList {
        if (supportsHardwareAv1) add(MimeTypes.VIDEO_AV1)
        if (supportsHardwareVp9) add(MimeTypes.VIDEO_VP9)
        add(MimeTypes.VIDEO_H264)
    }

    /** Returns priority score (higher is better), or -1 if software-only AV1/VP9 must be blocked. */
    fun codecPriority(sampleMimeType: String?, codecs: String?): Int {
        val combined = "${sampleMimeType.orEmpty()} ${codecs.orEmpty()}".lowercase()
        return when {
            combined.contains("av01") || combined.contains("av1") ->
                if (supportsHardwareAv1) 3 else -1
            combined.contains("vp09") || combined.contains("vp9") ->
                if (supportsHardwareVp9) 2 else -1
            combined.contains("avc") || combined.contains("h264") -> 1
            else -> 0
        }
    }

    private val hardwareDecoderCache: Map<String, Boolean> by lazy {
        runCatching {
            buildMap {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.forEach { info ->
                    if (!info.isEncoder) {
                        put(info.name.lowercase(), isHardwareDecoderInfo(info))
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun isHardwareAcceleratedDecoder(codecName: String): Boolean {
        hardwareDecoderCache[codecName.lowercase()]?.let { return it }
        val lower = codecName.lowercase()
        return !lower.startsWith("omx.google.") &&
            !lower.startsWith("c2.android.") &&
            !lower.startsWith("omx.ffmpeg.") &&
            !lower.contains(".sw.") &&
            !lower.contains(".software") &&
            !lower.endsWith(".sw")
    }

    private fun hasHardwareDecoder(mimeType: String): Boolean {
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                !info.isEncoder &&
                    info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) } &&
                    isHardwareDecoderInfo(info)
            }
        }.getOrDefault(false)
    }

    private fun isHardwareDecoderInfo(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            isHardwareAcceleratedDecoder(info.name)
        }
    }
}
