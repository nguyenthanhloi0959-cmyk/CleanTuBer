package com.cleantuber.app.player

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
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
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.cleantuber.app.BuildConfig
import com.cleantuber.app.data.network.InnerTubeService
import com.cleantuber.app.data.network.YouTubeOkHttpDataSource
import com.cleantuber.app.data.repository.AudioStreamOption
import com.cleantuber.app.data.repository.HdrType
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

/**
 * Isolated Phase 1 smoke-test lanes (BuildConfig.DEBUG only).
 * Strict mode: never silently fall back between resolution tiers or HDR/SDR.
 */
enum class Phase1DebugLane(val shortLabel: String) {
    OFF("OFF"),
    SDR_4K60("SDR 4K60"),
    SDR_2K60("SDR 2K60"),
    HDR_4K60("HDR 4K60"),
    HDR_2K60("HDR 2K60")
}

data class PlaybackDebugStats(
    val lane: Phase1DebugLane = Phase1DebugLane.OFF,
    val laneStatus: String = "IDLE",
    val preferDirectInnerTube: Boolean = false,
    val simulateHttp403: Boolean = false,
    val overlayExpanded: Boolean = false,
    // Layer 1: Source
    val sourceTag: String = "-",
    val sourceItag: Int = 0,
    val sourceManifest: String = "-",
    val sourceSize: String = "-",
    val sourceFps: Int = 0,
    val sourceMime: String = "-",
    val sourceCodecs: String = "-",
    val sourceBitrateKbps: Int = 0,
    val sourceHdrSummary: String = "-",
    val sourceAudioSummary: String = "-",
    val rawHighResCount: Int = 0,
    // Layer 2: Decode (videoFormat + downstreamFormat)
    val videoFormatSize: String = "-",
    val videoFormatFps: Float = 0f,
    val videoFormatCodecs: String = "-",
    val videoFormatBitrateKbps: Int = 0,
    val videoFormatColorInfo: String = "-",
    val videoFormatIsHdr: Boolean = false,
    val downstreamSize: String = "-",
    val downstreamFps: Float = 0f,
    val downstreamCodecs: String = "-",
    val downstreamBitrateKbps: Int = 0,
    val downstreamColorInfo: String = "-",
    val decoderName: String = "-",
    val isDecoderHardware: Boolean? = null,
    val bandwidthEstimateKbps: Long = 0L,
    val bytesTransferredBytes: Long = 0L,
    // Layer 3: Render
    val renderedSize: String = "-",
    val pixelRatio: Float = 1f,
    val droppedFramesTotal: Long = 0L,
    val lastDroppedWindow: String = "-",
    val playbackState: String = "IDLE",
    val rebufferCount: Int = 0,
    val seekCount: Int = 0,
    val lastHttpCode: Int? = null,
    val lastError: String = "-",
    // Device Capabilities
    val displayHdrTypes: String = "-",
    val hwProbeSummary: String = "-"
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
    val madeForKidsTitle: String? = null,
    val activeFormatIsHdr: Boolean = false,
    val activeQualityLabel: String? = null,
    val fallbackNotice: String? = null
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
    private val failedQualityKeys = mutableSetOf<String>()
    private val failedClients = mutableSetOf<String>()
    private val rebufferTimestampsMs = ArrayDeque<Long>()
    private var reextractJob: Job? = null
    private var fallbackRetryJob: Job? = null
    private var fallbackNoticeJob: Job? = null
    private var lastLoadedVideoId: String? = null
    private var audioCandidateIndex = 0
    private var extractionClientRetryCount = 0
    private var sameVideo403ReextractDone = false
    private var sessionExtractionRetryCount = 0
    private var rateLimit429RetryCount = 0
    private var networkTimeoutRetryCount = 0
    private var currentPreferAlternateClient = false
    private var currentPreferCompatibleH264 = false
    private var currentManifestType = "discrete"
    private var currentDecoderName = "unknown"
    private var isAdaptivePlayback = false
    private var isAppInForeground = true
    private var isPlayerExpanded = false
    private var isInPipMode = false
    private var isVideoDisabledForPlayback = false
    private var pendingRestoreHdrTier: Int? = null
    private var lastFallbackOrSwitchAtMs = 0L
    private var lastSeekAtMs = 0L
    private var ignoreNextBufferingEvent = true
    private var isUserSeeking = false
    private var consecutiveHighDropWindows = 0
    private var bufferingFallbackAttempts = 0
    private var playbackRequestId = 0L
    private var lastLocalCheckpointAtMs = 0L
    private var lastReadyAtMs = 0L
    private val bytesTransferredCounter = AtomicLong(0L)
    private var debugStatsJob: Job? = null
    private var debugDroppedFramesTotal = 0L
    private var debugRebufferCount = 0
    private var debugSeekCount = 0
    private var debugSawFirstReady = false
    private var debugLastChunkLogBytes = 0L
    private val displaySupportsHdr: Boolean
        get() = VideoCodecSupport.displaySupportedHdrTypes(appContext).isNotEmpty()

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _progressState = MutableStateFlow(PlaybackProgress())
    val progressState: StateFlow<PlaybackProgress> = _progressState.asStateFlow()

    private val _debugStats = MutableStateFlow(
        if (BuildConfig.DEBUG) {
            PlaybackDebugStats(
                displayHdrTypes = VideoCodecSupport.displaySupportedHdrTypes(appContext).joinToString(",").ifBlank { "NONE" },
                hwProbeSummary = VideoCodecSupport.buildPhase1CapabilitySummary()
            )
        } else {
            PlaybackDebugStats()
        }
    )
    val debugStats: StateFlow<PlaybackDebugStats> = _debugStats.asStateFlow()

    fun setPhase1DebugLane(lane: Phase1DebugLane) {
        if (!BuildConfig.DEBUG) return
        _debugStats.update { it.copy(lane = lane, laneStatus = "PENDING") }
        Log.d(PHASE1_TAG, "lane selected=$lane")
        val url = _uiState.value.lastVideoUrl ?: return
        val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        playVideo(
            videoUrl = url,
            addToHistory = false,
            resumePositionMs = pos,
            preferAlternateClient = _debugStats.value.preferDirectInnerTube
        )
    }

    fun setPhase1PreferDirectInnerTube(enabled: Boolean) {
        if (!BuildConfig.DEBUG) return
        _debugStats.update { it.copy(preferDirectInnerTube = enabled) }
        Log.d(PHASE1_TAG, "preferDirectInnerTube=$enabled")
        val url = _uiState.value.lastVideoUrl ?: return
        val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        playVideo(
            videoUrl = url,
            addToHistory = false,
            resumePositionMs = pos,
            preferAlternateClient = enabled
        )
    }

    fun setPhase1SimulateHttp403(enabled: Boolean) {
        if (!BuildConfig.DEBUG) return
        _debugStats.update { it.copy(simulateHttp403 = enabled) }
        Log.d(PHASE1_TAG, "simulateHttp403=$enabled")
        val url = _uiState.value.lastVideoUrl ?: return
        val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        playVideo(
            videoUrl = url,
            addToHistory = false,
            resumePositionMs = pos,
            preferAlternateClient = _debugStats.value.preferDirectInnerTube
        )
    }

    fun setPhase1OverlayExpanded(expanded: Boolean) {
        if (!BuildConfig.DEBUG) return
        _debugStats.update { it.copy(overlayExpanded = expanded) }
        updateDebugStatsJob()
    }

    private fun updateDebugStatsJob() {
        if (!BuildConfig.DEBUG) return
        val shouldRun = _debugStats.value.overlayExpanded || _debugStats.value.lane != Phase1DebugLane.OFF
        if (!shouldRun) {
            debugStatsJob?.cancel()
            debugStatsJob = null
            return
        }
        if (debugStatsJob?.isActive == true) return
        debugStatsJob = scope.launch {
            while (isActive) {
                refreshLiveVideoFormatSnapshot()
                delay(1_000L)
            }
        }
    }

    private fun refreshLiveVideoFormatSnapshot() {
        if (!BuildConfig.DEBUG) return
        val player = exoPlayer ?: return
        val fmt = player.videoFormat
        val bytes = bytesTransferredCounter.get()
        if (bytes - debugLastChunkLogBytes >= 2L * 1024L * 1024L) {
            Log.d(
                PHASE1_TAG,
                "chunkProgress videoId=${_uiState.value.currentVideo?.videoId} " +
                    "totalBytes=${bytes / (1024 * 1024)}MB delta=${(bytes - debugLastChunkLogBytes) / 1024}KB " +
                    "bwKbps=${_debugStats.value.bandwidthEstimateKbps}"
            )
            debugLastChunkLogBytes = bytes
        }
        val stateName = playbackStateLabel(player.playbackState)
        _debugStats.update { cur ->
            val fmtColor = fmt?.colorInfo?.let(::formatColorInfo) ?: cur.videoFormatColorInfo
            val fmtIsHdr = fmt?.colorInfo?.let(::isHdrColorInfo) ?: cur.videoFormatIsHdr
            cur.copy(
                videoFormatSize = if (fmt != null && fmt.width > 0 && fmt.height > 0) "${fmt.width}x${fmt.height}" else cur.videoFormatSize,
                videoFormatFps = fmt?.frameRate?.takeIf { it > 0f } ?: cur.videoFormatFps,
                videoFormatCodecs = fmt?.codecs?.takeIf { it.isNotBlank() } ?: cur.videoFormatCodecs,
                videoFormatBitrateKbps = fmt?.bitrate?.takeIf { it > 0 }?.div(1000) ?: cur.videoFormatBitrateKbps,
                videoFormatColorInfo = fmtColor,
                videoFormatIsHdr = fmtIsHdr,
                bytesTransferredBytes = bytes,
                playbackState = stateName
            )
        }
    }

    /**
     * Phase 2 fast-fail LoadErrorHandlingPolicy:
     * - Returns C.TIME_UNSET for HTTP 403 and 429 so ExoPlayer does NOT retry ~4x (~3.2s)
     *   or spam rate-limited endpoints; app orchestrator handles 403 re-extract and 429 backoff.
     * - Keeps standard backoff retries for timeout / transient network errors.
     */
    private val fastFail403And429Policy: LoadErrorHandlingPolicy = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val httpError = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()
            if (httpError != null && (httpError.responseCode == 403 || httpError.responseCode == 429)) {
                Log.w(
                    TAG,
                    "LoadErrorPolicy fast-fail HTTP ${httpError.responseCode} (no ExoPlayer retry loop)"
                )
                return C.TIME_UNSET
            }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    fun onAppForegroundChanged(inForeground: Boolean) {
        isAppInForeground = inForeground
        updateVideoTrackEnabledState(reason = if (inForeground) "app_foreground" else "app_background")
        updateProgressLoopState()
    }

    /**
     * Updates mini-player / expanded / PiP presentation state.
     * - Disables C.TRACK_TYPE_VIDEO when mini-player is collapsed (not expanded and not PiP) or app in background.
     * - Automatically switches HDR -> SDR in PiP when settings.autoSwitchSdrInPip is enabled (preserving position/playWhenReady).
     * - Restores HDR when returning from PiP to expanded player if HDR setting is still ON and not blacklisted.
     */
    fun onPlayerPresentationChanged(expanded: Boolean, inPip: Boolean) {
        val wasInPip = isInPipMode
        isPlayerExpanded = expanded
        isInPipMode = inPip
        updateVideoTrackEnabledState(
            reason = when {
                inPip -> "enter_pip"
                expanded -> "expand_player"
                else -> "collapse_mini"
            }
        )
        if (inPip && !wasInPip) {
            maybeSwitchHdrToSdrForPip()
        } else if (!inPip && wasInPip && expanded) {
            maybeRestoreHdrAfterPip()
        } else if (!inPip && !expanded) {
            _uiState.update { state ->
                if (!state.activeFormatIsHdr) state else state.copy(activeFormatIsHdr = false)
            }
        }
        updateProgressLoopState()
    }

    /** Called when user toggles HDR setting in SettingsScreen. */
    fun onHdrSettingChanged(enabled: Boolean) {
        val state = _uiState.value
        val details = state.currentVideo ?: return
        if (details.isLive || isAdaptivePlayback || details.rawVideoCandidates.isEmpty()) return
        val allowHdr = enabled && !isInPipMode && displaySupportsHdr
        val refreshedMenu = buildCurrentMenuOptions(details, allowHdr)
        val currentSelected = state.selectedQuality
        if (!enabled && currentSelected?.isHdr == true) {
            val sdr = VideoStreamRepository.findSdrCounterpart(
                rawCandidates = details.rawVideoCandidates,
                targetTier = currentSelected.resolutionTier,
                blacklistedKeys = failedQualityKeys,
                preferCompatibleH264 = currentPreferCompatibleH264
            )
            if (sdr != null) {
                pendingRestoreHdrTier = null
                switchQualityInternal(
                    target = sdr,
                    updatedMenu = refreshedMenu,
                    reason = "hdr_setting_off",
                    notice = "Đã chuyển về ${sdr.label} (HDR đang tắt)"
                )
                return
            }
        }
        _uiState.update { it.copy(availableQualityOptions = refreshedMenu) }
    }

    private fun updateVideoTrackEnabledState(reason: String) {
        val shouldDisableVideo = !isAppInForeground || (!isPlayerExpanded && !isInPipMode)
        if (isVideoDisabledForPlayback != shouldDisableVideo) {
            val reEnabling = isVideoDisabledForPlayback && !shouldDisableVideo
            isVideoDisabledForPlayback = shouldDisableVideo
            trackSelector.parameters = trackSelector.parameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, shouldDisableVideo)
                .build()
            Log.d(TAG, "videoTrack disabled=$shouldDisableVideo reason=$reason")
            if (reEnabling) {
                // Rule 3: re-enabling video track resets counters, skips first buffering, applies cooldown.
                resetStabilityCountersAndStartCooldown("track_reenable:$reason")
            }
        }
    }

    private fun maybeSwitchHdrToSdrForPip() {
        val settings = settingsManager.settings.value
        if (!settings.autoSwitchSdrInPip) return
        val state = _uiState.value
        val details = state.currentVideo ?: return
        val current = state.selectedQuality ?: return
        if (details.isLive || isAdaptivePlayback || !current.isHdr) return

        val sdr = VideoStreamRepository.findSdrCounterpart(
            rawCandidates = details.rawVideoCandidates,
            targetTier = current.resolutionTier,
            blacklistedKeys = failedQualityKeys,
            preferCompatibleH264 = currentPreferCompatibleH264
        ) ?: return

        pendingRestoreHdrTier = current.resolutionTier
        val pipMenu = buildCurrentMenuOptions(details, allowHdr = false)
        Log.d(TAG, "PiP HDR->SDR switch ${current.label}(itag=${current.itag}) -> ${sdr.label}(itag=${sdr.itag})")
        switchQualityInternal(
            target = sdr,
            updatedMenu = pipMenu,
            reason = "pip_hdr_to_sdr",
            notice = "Đã chuyển tạm sang ${sdr.label} cho cửa sổ nổi"
        )
    }

    private fun maybeRestoreHdrAfterPip() {
        val targetTier = pendingRestoreHdrTier ?: return
        pendingRestoreHdrTier = null
        val settings = settingsManager.settings.value
        if (!settings.enableHdr || !displaySupportsHdr) return
        val state = _uiState.value
        val details = state.currentVideo ?: return
        if (details.isLive || isAdaptivePlayback) return

        val hdr = VideoStreamRepository.findHdrCounterpart(
            rawCandidates = details.rawVideoCandidates,
            targetTier = targetTier,
            blacklistedKeys = failedQualityKeys,
            preferCompatibleH264 = currentPreferCompatibleH264
        ) ?: return

        val restoredMenu = buildCurrentMenuOptions(details, allowHdr = true)
        Log.d(TAG, "Exit PiP SDR->HDR restore tier=$targetTier -> ${hdr.label}(itag=${hdr.itag})")
        switchQualityInternal(
            target = hdr,
            updatedMenu = restoredMenu,
            reason = "pip_restore_hdr",
            notice = null
        )
    }

    private fun buildCurrentMenuOptions(
        details: VideoDetails,
        allowHdr: Boolean
    ): List<VideoQualityOption> {
        if (details.isLive || details.rawVideoCandidates.isEmpty()) return details.qualityOptions
        val built = VideoStreamRepository.buildTierMenuOptions(
            rawCandidates = details.rawVideoCandidates,
            allowHdr = allowHdr,
            displaySupportsHdr = displaySupportsHdr,
            preferCompatibleH264 = currentPreferCompatibleH264,
            blacklistedKeys = failedQualityKeys
        )
        return built.ifEmpty { details.qualityOptions }
    }

    private fun resetStabilityCountersAndStartCooldown(reason: String) {
        rebufferTimestampsMs.clear()
        consecutiveHighDropWindows = 0
        ignoreNextBufferingEvent = true
        lastFallbackOrSwitchAtMs = SystemClock.elapsedRealtime()
        Log.d(TAG, "stability reset + cooldown(${FALLBACK_COOLDOWN_MS}ms) reason=$reason")
    }

    private fun isInFallbackCooldown(): Boolean {
        val elapsed = SystemClock.elapsedRealtime() - lastFallbackOrSwitchAtMs
        return lastFallbackOrSwitchAtMs > 0L && elapsed < FALLBACK_COOLDOWN_MS
    }

    private fun showFallbackNotice(message: String?) {
        fallbackNoticeJob?.cancel()
        _uiState.update { it.copy(fallbackNotice = message) }
        if (!message.isNullOrBlank()) {
            fallbackNoticeJob = scope.launch {
                delay(4_500L)
                _uiState.update { state ->
                    if (state.fallbackNotice == message) state.copy(fallbackNotice = null) else state
                }
            }
        }
    }

    private fun buildNamespacedClientKey(sourceClient: String?, urlClientParam: String?): String {
        val srcUpper = sourceClient?.uppercase().orEmpty()
        val cUpper = urlClientParam?.uppercase().orEmpty()
        return when {
            srcUpper == "NEWPIPE" || srcUpper.startsWith("NEWPIPE") ->
                if (cUpper.isNotBlank()) "NEWPIPE:$cUpper" else "NEWPIPE"
            srcUpper.isNotBlank() ->
                if (cUpper.isNotBlank()) "IT:$cUpper" else "IT:$srcUpper"
            cUpper.isNotBlank() -> "IT:$cUpper"
            else -> "UNKNOWN"
        }
    }

    private fun triggerSoftStepDown(reason: String) {
        val state = _uiState.value
        val details = state.currentVideo ?: return
        val current = state.selectedQuality ?: return
        if (details.isLive || isAdaptivePlayback) return

        val allowHdr = settingsManager.settings.value.enableHdr && !isInPipMode && displaySupportsHdr
        val next = VideoStreamRepository.findSdrCounterpart(
            rawCandidates = details.rawVideoCandidates,
            targetTier = if (current.isHdr) current.resolutionTier else current.resolutionTier - 1,
            blacklistedKeys = failedQualityKeys,
            preferCompatibleH264 = currentPreferCompatibleH264,
            allowLower = true
        )?.takeIf { it.blacklistKey != current.blacklistKey }
            ?: pickFallbackQuality(details.qualityOptions, current.height)
            ?: return

        val updatedMenu = buildCurrentMenuOptions(details, allowHdr = allowHdr && !next.isHdr)
        Log.w(TAG, "Soft step-down ($reason): ${current.label}(itag=${current.itag}) -> ${next.label}(itag=${next.itag})")
        switchQualityInternal(
            target = next,
            updatedMenu = updatedMenu,
            reason = reason,
            notice = "$reason ${next.label}"
        )
    }

    private fun triggerDecoderOverloadFallback() {
        val state = _uiState.value
        val details = state.currentVideo ?: return
        val current = state.selectedQuality ?: return
        if (details.isLive || isAdaptivePlayback) return

        val allowHdr = settingsManager.settings.value.enableHdr && !isInPipMode && displaySupportsHdr
        // Try swapping codec at same tier first; otherwise drop HDR->SDR or step down 1 tier.
        val swapCodec = VideoStreamRepository.findSameTierAlternateCodec(
            rawCandidates = details.rawVideoCandidates,
            current = current,
            allowHdr = allowHdr,
            displaySupportsHdr = displaySupportsHdr,
            blacklistedKeys = failedQualityKeys
        )
        if (swapCodec != null) {
            Log.w(TAG, "Decoder overload codec swap: ${current.label}(${current.codec}) -> ${swapCodec.label}(${swapCodec.codec})")
            switchQualityInternal(
                target = swapCodec,
                updatedMenu = buildCurrentMenuOptions(details, allowHdr = allowHdr),
                reason = "decoder_overload_swap",
                notice = "Decoder quá tải — đã chuyển ${swapCodec.label} (${swapCodec.codec})"
            )
            return
        }
        triggerSoftStepDown(reason = "Decoder quá tải — đã hạ xuống")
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
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isVideoDisabledForPlayback)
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
        reextractJob?.cancel()
        fallbackRetryJob?.cancel()
        bufferingWatchdogJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        debugStatsJob?.cancel()
        stopProgressLoop()
        reextractJob = null
        fallbackRetryJob = null
        bufferingWatchdogJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        debugStatsJob = null
        val nextVideoId = VideoStreamRepository.extractVideoId(videoUrl)
        val isNewVideo = nextVideoId != lastLoadedVideoId
        lastLoadedVideoId = nextVideoId
        failedQualityIds.clear()
        failedQualityKeys.clear()
        failedClients.clear()
        adaptiveTrackOverrides.clear()
        isAdaptivePlayback = false
        pendingRestoreHdrTier = null
        sameVideo403ReextractDone = false
        rateLimit429RetryCount = 0
        networkTimeoutRetryCount = 0
        if (isNewVideo) {
            sessionExtractionRetryCount = 0
        }
        resetStabilityCountersAndStartCooldown("playVideo")
        trackSelector.parameters = trackSelector.parameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearVideoSizeConstraints()
            .setForceHighestSupportedBitrate(false)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isVideoDisabledForPlayback)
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
        val effectivePreferAlternate = if (BuildConfig.DEBUG && _debugStats.value.preferDirectInnerTube) {
            true
        } else {
            preferAlternateClient
        }
        currentPreferAlternateClient = effectivePreferAlternate
        if (BuildConfig.DEBUG) {
            debugDroppedFramesTotal = 0L
            debugRebufferCount = 0
            debugSeekCount = 0
            debugSawFirstReady = false
            debugLastChunkLogBytes = 0L
            _debugStats.update {
                it.copy(
                    laneStatus = if (it.lane != Phase1DebugLane.OFF) "EXTRACTING" else "IDLE",
                    sourceTag = "-",
                    sourceItag = 0,
                    sourceManifest = "-",
                    sourceSize = "-",
                    sourceFps = 0,
                    sourceMime = "-",
                    sourceCodecs = "-",
                    sourceBitrateKbps = 0,
                    sourceHdrSummary = "-",
                    sourceAudioSummary = "-",
                    rawHighResCount = 0,
                    videoFormatSize = "-",
                    videoFormatFps = 0f,
                    videoFormatCodecs = "-",
                    videoFormatBitrateKbps = 0,
                    videoFormatColorInfo = "-",
                    videoFormatIsHdr = false,
                    downstreamSize = "-",
                    downstreamFps = 0f,
                    downstreamCodecs = "-",
                    downstreamBitrateKbps = 0,
                    downstreamColorInfo = "-",
                    decoderName = "-",
                    isDecoderHardware = null,
                    bytesTransferredBytes = 0L,
                    renderedSize = "-",
                    droppedFramesTotal = 0L,
                    lastDroppedWindow = "-",
                    rebufferCount = 0,
                    seekCount = 0,
                    lastHttpCode = null,
                    lastError = "-",
                    displayHdrTypes = VideoCodecSupport.displaySupportedHdrTypes(appContext).joinToString(",").ifBlank { "NONE" },
                    hwProbeSummary = VideoCodecSupport.buildPhase1CapabilitySummary()
                )
            }
            updateDebugStatsJob()
        }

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
                madeForKidsTitle = null,
                activeFormatIsHdr = false,
                activeQualityLabel = null,
                fallbackNotice = null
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
                preferAlternateClient = effectivePreferAlternate,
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
            val menuOptions = if (!details.isLive && details.rawVideoCandidates.isNotEmpty()) {
                val allowHdr = currentSettings.enableHdr && !isInPipMode && displaySupportsHdr
                buildCurrentMenuOptions(details, allowHdr = allowHdr)
            } else {
                details.qualityOptions
            }
            val activeDebugLane = if (BuildConfig.DEBUG) _debugStats.value.lane else Phase1DebugLane.OFF
            val initialQuality = if (activeDebugLane != Phase1DebugLane.OFF) {
                val matched = pickDebugLaneCandidate(activeDebugLane, details.rawVideoCandidates)
                val highResCount = details.rawVideoCandidates.count { it.resolutionTier >= 1440 }
                if (matched == null) {
                    val failReason = "NOT FOUND / FAIL: lane=$activeDebugLane src=${details.sourceClient} (highRes=$highResCount, total=${details.rawVideoCandidates.size})"
                    Log.e(PHASE1_TAG, failReason)
                    _debugStats.update {
                        it.copy(
                            laneStatus = "NOT FOUND / FAIL",
                            sourceTag = details.sourceClient ?: "unknown",
                            rawHighResCount = highResCount,
                            lastError = failReason
                        )
                    }
                    _uiState.update {
                        it.copy(
                            lastVideoUrl = videoUrl,
                            currentVideo = details,
                            selectedQuality = null,
                            availableQualityOptions = menuOptions,
                            isLoading = false,
                            isPlaying = false,
                            errorMessage = failReason
                        )
                    }
                    return@onSuccess
                }
                Log.d(
                    PHASE1_TAG,
                    "MATCHED lane=$activeDebugLane itag=${matched.itag} ${matched.width}x${matched.height}@${matched.fps} " +
                        "codec=${matched.codec}(${matched.codecs}) hdr=${matched.isHdr}/${matched.hdrType} " +
                        "cp=${matched.colorPrimaries.ifBlank { "-" }} tc=${matched.colorTransfer.ifBlank { "-" }} " +
                        "cr=${matched.colorRange.ifBlank { "-" }} src=${matched.sourceTag}"
                )
                _debugStats.update {
                    it.copy(
                        laneStatus = "MATCHED",
                        rawHighResCount = highResCount
                    )
                }
                matched
            } else {
                pickInitialQuality(
                    options = menuOptions,
                    preferredMaxHeight = maxPreferredHeight,
                    hasAudioStream = details.bestAudioStream != null
                )
            }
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
                    availableQualityOptions = menuOptions,
                    isLoading = true,
                    isRelatedLoading = true,
                    hasPrevious = videoHistoryStack.isNotEmpty(),
                    errorMessage = null,
                    activeFormatIsHdr = initialQuality.isHdr,
                    activeQualityLabel = null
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
        // Manual selection overrides pending PiP HDR restore.
        pendingRestoreHdrTier = null
        switchQualityInternal(
            target = selectedStream,
            updatedMenu = null,
            reason = "manual_switch",
            notice = null
        )
    }

    private fun switchQualityInternal(
        target: VideoQualityOption,
        updatedMenu: List<VideoQualityOption>?,
        reason: String,
        notice: String?
    ) {
        val details = _uiState.value.currentVideo ?: return
        runCatching {
            val player = getOrCreatePlayer()
            val currentPos = player.currentPosition.coerceAtLeast(0L)
            val wasPlaying = player.playWhenReady || _uiState.value.isPlaying

            trackSelector.parameters = trackSelector.parameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .clearVideoSizeConstraints()
                .setForceHighestSupportedBitrate(false)
                .build()

            resetStabilityCountersAndStartCooldown(reason)
            _uiState.update { state ->
                state.copy(
                    selectedQuality = target,
                    availableQualityOptions = updatedMenu ?: state.availableQualityOptions,
                    isLoading = true,
                    errorMessage = null,
                    activeFormatIsHdr = target.isHdr,
                    activeQualityLabel = null
                )
            }
            if (notice != null) showFallbackNotice(notice)

            applyStreamToPlayer(
                details = details,
                quality = target,
                audio = details.audioCandidates.getOrNull(audioCandidateIndex),
                positionMs = currentPos,
                playWhenReady = wasPlaying
            )
        }.onFailure { err ->
            Log.e(TAG, "switchQuality failed reason=$reason", err)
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
        isUserSeeking = true
        lastSeekAtMs = SystemClock.elapsedRealtime()
        consecutiveHighDropWindows = 0
        if (BuildConfig.DEBUG) {
            debugSeekCount++
            _debugStats.update { it.copy(seekCount = debugSeekCount) }
            Log.d(PHASE1_TAG, "seek #$debugSeekCount -> ${target}ms")
        }
        getOrCreatePlayer().seekTo(target)
        _progressState.update { it.copy(currentPositionMs = target) }
    }

    fun seekBy(deltaMs: Long) {
        val player = getOrCreatePlayer()
        val duration = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = (player.currentPosition + deltaMs).coerceIn(0L, duration)
        isUserSeeking = true
        lastSeekAtMs = SystemClock.elapsedRealtime()
        consecutiveHighDropWindows = 0
        if (BuildConfig.DEBUG) {
            debugSeekCount++
            _debugStats.update { it.copy(seekCount = debugSeekCount) }
            Log.d(PHASE1_TAG, "seek #$debugSeekCount delta=${deltaMs}ms -> ${target}ms")
        }
        player.seekTo(target)
        _progressState.update { it.copy(currentPositionMs = target) }
    }

    fun stopAndClear() {
        persistCurrentProgress()
        playbackRequestId++
        loadJob?.cancel()
        reextractJob?.cancel()
        fallbackRetryJob?.cancel()
        fallbackNoticeJob?.cancel()
        bufferingWatchdogJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        debugStatsJob?.cancel()
        stopProgressLoop()
        reextractJob = null
        fallbackRetryJob = null
        fallbackNoticeJob = null
        bufferingWatchdogJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        debugStatsJob = null
        failedQualityIds.clear()
        failedQualityKeys.clear()
        failedClients.clear()
        rebufferTimestampsMs.clear()
        adaptiveTrackOverrides.clear()
        isAdaptivePlayback = false
        pendingRestoreHdrTier = null
        lastLoadedVideoId = null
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
        reextractJob?.cancel()
        fallbackRetryJob?.cancel()
        fallbackNoticeJob?.cancel()
        bufferingWatchdogJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        debugStatsJob?.cancel()
        stopProgressLoop()
        reextractJob = null
        fallbackRetryJob = null
        fallbackNoticeJob = null
        bufferingWatchdogJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        debugStatsJob = null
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

        player.setMediaSource(mediaSource)
        if (positionMs > 0L) {
            player.seekTo(positionMs)
        }
        player.setPlaybackSpeed(_uiState.value.playbackSpeed)
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    private fun buildMediaSource(
        details: VideoDetails,
        quality: VideoQualityOption,
        audio: AudioStreamOption?
    ): MediaSource {
        val dataSourceFactory = YouTubeOkHttpDataSource.Factory(okHttpClient, bytesTransferredCounter)
        val mediaSourceFactory = DefaultMediaSourceFactory(appContext)
            .setDataSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(fastFail403And429Policy)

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
        val effectiveVideoUrl = if (BuildConfig.DEBUG && _debugStats.value.simulateHttp403) {
            simulateExpiredUrl(quality.url)
        } else {
            quality.url
        }
        if (BuildConfig.DEBUG) {
            val highResCount = details.rawVideoCandidates.count { it.resolutionTier >= 1440 }
            val hdrSummary = if (quality.isHdr) {
                "HDR/${quality.hdrType} cp=${quality.colorPrimaries.ifBlank { "-" }} tc=${quality.colorTransfer.ifBlank { "-" }} cr=${quality.colorRange.ifBlank { "-" }}"
            } else {
                "SDR cp=${quality.colorPrimaries.ifBlank { "-" }} tc=${quality.colorTransfer.ifBlank { "-" }}"
            }
            _debugStats.update {
                it.copy(
                    laneStatus = if (it.simulateHttp403) "SIMULATED_403" else it.laneStatus,
                    sourceTag = quality.sourceTag.ifBlank { details.sourceClient ?: "unknown" },
                    sourceItag = quality.itag,
                    sourceManifest = currentManifestType,
                    sourceSize = if (quality.width > 0) "${quality.width}x${quality.height}" else "?x${quality.height}",
                    sourceFps = quality.fps,
                    sourceMime = quality.mimeType.ifBlank { "-" },
                    sourceCodecs = quality.codecs.ifBlank { quality.codec },
                    sourceBitrateKbps = quality.bitrate / 1000,
                    sourceHdrSummary = hdrSummary,
                    sourceAudioSummary = if (quality.isVideoOnly && audio != null) "${audio.codec}/${audio.bitrate}kbps" else "muxed",
                    rawHighResCount = highResCount
                )
            }
            Log.d(
                PHASE1_TAG,
                "SOURCE layer videoId=${details.videoId} src=${quality.sourceTag.ifBlank { details.sourceClient ?: "unknown" }} " +
                    "itag=${quality.itag} manifest=$currentManifestType size=${quality.width}x${quality.height}@${quality.fps} " +
                    "mime=${quality.mimeType} codecs=${quality.codecs} br=${quality.bitrate / 1000}kbps $hdrSummary " +
                    "sim403=${_debugStats.value.simulateHttp403}"
            )
        }
        val videoClientParam = runCatching { Uri.parse(effectiveVideoUrl).getQueryParameter("c") }.getOrNull() ?: "-"
        Log.d(
            TAG,
            "applyStream videoId=${details.videoId} isLive=${details.isLive} sourceClient=${details.sourceClient ?: "unknown"} " +
                "c=$videoClientParam manifest=$currentManifestType quality=${quality.label} videoItag=${quality.itag} " +
                "hdr=${quality.isHdr}/${quality.hdrType} codec=${quality.codec} bitrate=${quality.bitrate / 1000}kbps " +
                "isVideoOnly=${quality.isVideoOnly} audioItag=${audio?.itag ?: 0} " +
                "audio=${audio?.codec ?: "muxed"}/${(audio?.bitrate ?: 0) / 1000}kbps " +
                "videoUrl=${summarizeStreamUrl(effectiveVideoUrl)} audioUrl=${summarizeStreamUrl(audio?.url)}"
        )
        val videoItem = MediaItem.Builder()
            .setMediaId(details.videoId)
            .setUri(effectiveVideoUrl)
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
            // Phase 2 default Auto cap: up to 1440p60 on Wi-Fi; 2160p60 selectable manually.
            VideoQualityPreference.HIGHER_PICTURE_QUALITY -> 1440
            VideoQualityPreference.AUTO -> if (isWifi) 1440 else 720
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
        val allowHdr = settingsManager.settings.value.enableHdr && !isInPipMode && displaySupportsHdr
        val prefPool = if (!allowHdr) candidates.filter { !it.isHdr }.ifEmpty { candidates } else candidates
        return prefPool.firstOrNull { it.resolutionTier <= preferredMaxHeight } ?: prefPool.last()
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
                    val isInitialBuffering = ignoreNextBufferingEvent
                    if (isInitialBuffering) {
                        ignoreNextBufferingEvent = false
                    }
                    if (!isInitialBuffering && !isUserSeeking && !isInFallbackCooldown() && player.playWhenReady) {
                        val now = SystemClock.elapsedRealtime()
                        rebufferTimestampsMs.addLast(now)
                        while (rebufferTimestampsMs.isNotEmpty() && now - rebufferTimestampsMs.first() > REBUFFER_WINDOW_MS) {
                            rebufferTimestampsMs.removeFirst()
                        }
                        if (BuildConfig.DEBUG) {
                            debugRebufferCount++
                            _debugStats.update { it.copy(rebufferCount = debugRebufferCount, playbackState = "BUFFERING") }
                            Log.d(PHASE1_TAG, "rebuffer #$debugRebufferCount (${rebufferTimestampsMs.size}/$REBUFFER_FALLBACK_THRESHOLD in 60s) videoId=$mediaId pos=${player.currentPosition}ms")
                        }
                        // Rule 1: Rebuffer >= 3 times in 60s (outside seek & cooldown) -> step down 1 tier.
                        if (rebufferTimestampsMs.size >= REBUFFER_FALLBACK_THRESHOLD && !isAdaptivePlayback) {
                            val activeLane = if (BuildConfig.DEBUG) _debugStats.value.lane else Phase1DebugLane.OFF
                            if (activeLane == Phase1DebugLane.OFF) {
                                triggerSoftStepDown(reason = "Mạng yếu — đã hạ xuống")
                            }
                        }
                    } else if (BuildConfig.DEBUG && debugSawFirstReady) {
                        _debugStats.update { it.copy(playbackState = "BUFFERING") }
                    }
                    true
                }
                Player.STATE_READY, Player.STATE_ENDED -> {
                    bufferingWatchdogJob?.cancel()
                    bufferingWatchdogJob = null
                    bufferingFallbackAttempts = 0
                    if (player.playbackState == Player.STATE_READY) {
                        debugSawFirstReady = true
                        isUserSeeking = false
                        ignoreNextBufferingEvent = false
                        if (lastReadyAtMs == 0L) {
                            lastReadyAtMs = SystemClock.elapsedRealtime()
                        }
                    }
                    if (BuildConfig.DEBUG) {
                        _debugStats.update { it.copy(playbackState = playbackStateLabel(player.playbackState)) }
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
            if (isVideoDisabledForPlayback) return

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
            val savedPlayWhenReady = exoPlayer?.playWhenReady ?: true

            if (lastReadyAtMs > 0L && SystemClock.elapsedRealtime() - lastReadyAtMs >= LONG_PLAYBACK_RESET_MS) {
                extractionClientRetryCount = 0
                sameVideo403ReextractDone = false
                rateLimit429RetryCount = 0
                networkTimeoutRetryCount = 0
                failedQualityIds.clear()
                failedQualityKeys.clear()
                failedClients.clear()
            }
            lastReadyAtMs = 0L

            if (BuildConfig.DEBUG) {
                val activeLane = _debugStats.value.lane
                val sim403 = _debugStats.value.simulateHttp403
                val errSummary = "${error.errorCodeName}${httpCode?.let { " HTTP $it" }.orEmpty()}"
                _debugStats.update {
                    it.copy(
                        lastHttpCode = httpCode ?: it.lastHttpCode,
                        lastError = errSummary,
                        laneStatus = if (activeLane != Phase1DebugLane.OFF || sim403) "FAIL ($errSummary)" else it.laneStatus,
                        playbackState = "ERROR"
                    )
                }
                // Phase 1 strict smoke-test rule: do NOT silently fall back when debug lane or 403 sim is active.
                if (activeLane != Phase1DebugLane.OFF || sim403) {
                    Log.e(
                        PHASE1_TAG,
                        "STRICT FAIL lane=$activeLane sim403=$sim403 videoId=${_uiState.value.currentVideo?.videoId} " +
                            "itag=${currentQuality?.itag} err=$errSummary"
                    )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isPlaying = false,
                            errorMessage = "[Debug $activeLane] $errSummary"
                        )
                    }
                    return
                }
            }

            // Rule 5c: Timeout / network failure -> retry same quality with backoff; NEVER blacklist URL or itag!
            val isNetworkFailure = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            if (isNetworkFailure && details != null && currentQuality != null &&
                networkTimeoutRetryCount < MAX_NETWORK_RETRIES
            ) {
                val delayMs = (1_500L * (1L shl networkTimeoutRetryCount)).coerceAtMost(8_000L)
                networkTimeoutRetryCount++
                val retryVideoId = details.videoId
                Log.w(TAG, "Network error ${error.errorCodeName}; retrying same stream (${networkTimeoutRetryCount}/$MAX_NETWORK_RETRIES) in ${delayMs}ms (no blacklist)")
                fallbackRetryJob?.cancel()
                fallbackRetryJob = scope.launch {
                    delay(delayMs)
                    if (_uiState.value.currentVideo?.videoId != retryVideoId) return@launch
                    resetStabilityCountersAndStartCooldown("network_retry")
                    applyStreamToPlayer(
                        details = details,
                        quality = currentQuality,
                        audio = details.audioCandidates.getOrNull(audioCandidateIndex),
                        positionMs = currentPos,
                        playWhenReady = savedPlayWhenReady
                    )
                }
                return
            }

            // Rule 5b: HTTP 429 -> backoff wait; DO NOT rapidly re-extract!
            val isHttp429 = httpCode == 429
            if (isHttp429 && details != null && currentQuality != null &&
                rateLimit429RetryCount < MAX_429_RETRIES
            ) {
                val delayMs = (4_000L * (1L shl rateLimit429RetryCount)).coerceAtMost(20_000L)
                rateLimit429RetryCount++
                val retryVideoId = details.videoId
                showFallbackNotice("Bị giới hạn tốc độ (HTTP 429), thử lại sau ${delayMs / 1000}s")
                Log.w(TAG, "HTTP 429 backoff ${delayMs}ms (attempt $rateLimit429RetryCount/$MAX_429_RETRIES, no re-extract spam)")
                fallbackRetryJob?.cancel()
                fallbackRetryJob = scope.launch {
                    delay(delayMs)
                    if (_uiState.value.currentVideo?.videoId != retryVideoId) return@launch
                    resetStabilityCountersAndStartCooldown("http_429_backoff")
                    applyStreamToPlayer(
                        details = details,
                        quality = currentQuality,
                        audio = details.audioCandidates.getOrNull(audioCandidateIndex),
                        positionMs = currentPos,
                        playWhenReady = savedPlayWhenReady
                    )
                }
                return
            }

            // Rule 4: Hard decoder errors -> blacklist by itag or full codec/profile/colorRange/HDR/size/fps signature.
            val isDecoderError = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES

            val isHttp403 = httpCode == 403
            if (isHttp403) {
                val lastUrl = _uiState.value.lastVideoUrl
                val activeVideoId = details?.videoId
                // Rule 5a: On first 403 for this video, re-extract URL 1 time before blacklisting/switching client.
                if (!sameVideo403ReextractDone && !lastUrl.isNullOrBlank() &&
                    sessionExtractionRetryCount < MAX_SESSION_EXTRACTION_RETRIES
                ) {
                    sameVideo403ReextractDone = true
                    sessionExtractionRetryCount++
                    reextractJob?.cancel()
                    val namespaced = buildNamespacedClientKey(sourceClient, failingClientParam)
                    Log.w(TAG, "HTTP 403 on $namespaced; re-extracting URL once first (sessionRetry=$sessionExtractionRetryCount/$MAX_SESSION_EXTRACTION_RETRIES) videoId=$activeVideoId")
                    reextractJob = scope.launch {
                        val settings = settingsManager.settings.value
                        val result = runCatching {
                            streamRepository.getVideoDetails(
                                videoUrl = lastUrl,
                                audioPreference = settings.audioQuality,
                                preferAlternateClient = currentPreferAlternateClient,
                                excludedClients = failedClients.toSet(),
                                preferCompatibleH264 = currentPreferCompatibleH264
                            )
                        }
                        if (activeVideoId != null && _uiState.value.currentVideo?.videoId != activeVideoId) {
                            Log.d(TAG, "Discarding stale 403 re-extract for $activeVideoId")
                            return@launch
                        }
                        result.onSuccess { refreshed ->
                            val allowHdr = settings.enableHdr && !isInPipMode && displaySupportsHdr
                            val refreshedMenu = buildCurrentMenuOptions(refreshed, allowHdr)
                            val target = refreshedMenu.firstOrNull {
                                currentQuality != null && it.resolutionTier == currentQuality.resolutionTier
                            } ?: pickInitialQuality(
                                refreshedMenu,
                                resolvePreferredMaxHeight(settings.wifiVideoQuality, settings.mobileVideoQuality),
                                refreshed.bestAudioStream != null
                            )
                            if (target != null) {
                                resetStabilityCountersAndStartCooldown("http_403_reextract")
                                _uiState.update {
                                    it.copy(
                                        currentVideo = refreshed,
                                        selectedQuality = target,
                                        availableQualityOptions = refreshedMenu,
                                        isLoading = true,
                                        errorMessage = null,
                                        activeFormatIsHdr = target.isHdr
                                    )
                                }
                                applyStreamToPlayer(
                                    details = refreshed,
                                    quality = target,
                                    audio = refreshed.audioCandidates.getOrNull(0),
                                    positionMs = currentPos,
                                    playWhenReady = savedPlayWhenReady
                                )
                            }
                        }.onFailure { err ->
                            Log.w(TAG, "Single 403 re-extract failed: ${err.message}")
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    errorMessage = "Luồng phát bị từ chối (HTTP 403). Hãy thử tải lại video."
                                )
                            }
                        }
                    }
                    return
                }
                // Still failing 403: record namespaced client key so NEWPIPE:VISIONOS does not block IT:VISIONOS.
                val namespacedKey = buildNamespacedClientKey(sourceClient, failingClientParam)
                if (namespacedKey != "UNKNOWN") {
                    failedClients.add(namespacedKey)
                }
                Log.w(
                    TAG,
                    "HTTP 403 persists on $namespacedKey; trying alternate client (excluded=$failedClients)"
                )
            } else {
                if (currentQuality != null) {
                    failedQualityIds.add(currentQuality.id)
                    failedQualityKeys.add(currentQuality.blacklistKey)
                    Log.w(TAG, "Blacklisted quality key=${currentQuality.blacklistKey} decoderErr=$isDecoderError")
                }

                // 1. If decoder error on HDR, immediately try SDR at the SAME tier (e.g., 337 -> 315) and drop "HDR" label.
                if (isDecoderError && currentQuality?.isHdr == true && details != null) {
                    val sdrSameTier = VideoStreamRepository.findSdrCounterpart(
                        rawCandidates = details.rawVideoCandidates,
                        targetTier = currentQuality.resolutionTier,
                        blacklistedKeys = failedQualityKeys,
                        preferCompatibleH264 = currentPreferCompatibleH264,
                        allowLower = false
                    )
                    if (sdrSameTier != null) {
                        val updatedMenu = buildCurrentMenuOptions(details, allowHdr = false)
                        Log.w(TAG, "Decoder HDR->SDR fallback: ${currentQuality.label} -> ${sdrSameTier.label}")
                        switchQualityInternal(
                            target = sdrSameTier,
                            updatedMenu = updatedMenu,
                            reason = "decoder_hdr_to_sdr",
                            notice = "Lỗi giải mã HDR — đã chuyển sang ${sdrSameTier.label}"
                        )
                        return
                    }
                }

                // 2. If decoder error, try swapping codec at the exact same tier.
                if (isDecoderError && currentQuality != null && details != null) {
                    val allowHdr = settingsManager.settings.value.enableHdr && !isInPipMode && displaySupportsHdr
                    val altCodec = VideoStreamRepository.findSameTierAlternateCodec(
                        rawCandidates = details.rawVideoCandidates,
                        current = currentQuality,
                        allowHdr = allowHdr,
                        displaySupportsHdr = displaySupportsHdr,
                        blacklistedKeys = failedQualityKeys
                    )
                    if (altCodec != null) {
                        Log.w(TAG, "Decoder codec swap: ${currentQuality.label}(${currentQuality.codec}) -> ${altCodec.label}(${altCodec.codec})")
                        switchQualityInternal(
                            target = altCodec,
                            updatedMenu = buildCurrentMenuOptions(details, allowHdr = allowHdr),
                            reason = "decoder_codec_swap",
                            notice = "Đã chuyển codec ${altCodec.label} (${altCodec.codec})"
                        )
                        return
                    }
                }

                // 3. If video-only stream failed and there is another audio candidate, try swapping audio once.
                if (!isDecoderError && currentQuality != null && currentQuality.isVideoOnly &&
                    details != null && audioCandidateIndex + 1 < details.audioCandidates.size
                ) {
                    audioCandidateIndex += 1
                    Log.w(TAG, "Trying alternate audio stream #$audioCandidateIndex for ${currentQuality.label}")
                    resetStabilityCountersAndStartCooldown("audio_candidate_swap")
                    applyStreamToPlayer(
                        details = details,
                        quality = currentQuality,
                        audio = details.audioCandidates[audioCandidateIndex],
                        positionMs = currentPos,
                        playWhenReady = savedPlayWhenReady
                    )
                    return
                }

                // 4. Step down to the next unblacklisted quality smoothly.
                val fallback = if (details != null && currentQuality != null) {
                    VideoStreamRepository.findSdrCounterpart(
                        rawCandidates = details.rawVideoCandidates,
                        targetTier = currentQuality.resolutionTier - 1,
                        blacklistedKeys = failedQualityKeys,
                        preferCompatibleH264 = currentPreferCompatibleH264,
                        allowLower = true
                    ) ?: pickFallbackQuality(details.qualityOptions, currentQuality.height)
                } else {
                    pickFallbackQuality(details?.qualityOptions.orEmpty(), currentQuality?.height)
                }

                if (fallback != null) {
                    Log.w(TAG, "Auto-switching to fallback quality ${fallback.label} (${fallback.codec})")
                    audioCandidateIndex = 0
                    val allowHdr = settingsManager.settings.value.enableHdr && !isInPipMode && displaySupportsHdr && !fallback.isHdr
                    val updatedMenu = details?.let { buildCurrentMenuOptions(it, allowHdr = allowHdr) }
                    switchQualityInternal(
                        target = fallback,
                        updatedMenu = updatedMenu,
                        reason = if (isDecoderError) "decoder_step_down" else "error_step_down",
                        notice = "Đã hạ xuống ${fallback.label}"
                    )
                    return
                }
            }

            // 5. Re-extract using a different InnerTube client (respecting namespaced failedClients & session cap).
            val lastUrl = _uiState.value.lastVideoUrl
            if (extractionClientRetryCount < MAX_EXTRACTION_CLIENT_RETRIES &&
                sessionExtractionRetryCount < MAX_SESSION_EXTRACTION_RETRIES &&
                !lastUrl.isNullOrBlank()
            ) {
                val namespacedSource = buildNamespacedClientKey(sourceClient, failingClientParam)
                if (namespacedSource != "UNKNOWN") {
                    failedClients.add(namespacedSource)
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
                sessionExtractionRetryCount++
                failedQualityIds.clear()
                failedQualityKeys.clear()
                audioCandidateIndex = 0
                Log.w(
                    TAG,
                    "Re-extracting with alternate client (retry $extractionClientRetryCount/$MAX_EXTRACTION_CLIENT_RETRIES, " +
                        "preferH264=$preferH264Next, excluded=$failedClients) for $lastUrl at ${currentPos}ms"
                )
                loadJob?.cancel()
                reextractJob?.cancel()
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

            if (BuildConfig.DEBUG && _debugStats.value.lane != Phase1DebugLane.OFF) {
                val activeLane = _debugStats.value.lane
                Log.e(PHASE1_TAG, "STRICT BUFFERING TIMEOUT lane=$activeLane videoId=$mediaId itag=${selected?.itag} (no fallback in Phase 1)")
                bufferingWatchdogJob = null
                _debugStats.update { it.copy(laneStatus = "STALL / TIMEOUT", lastError = "Buffering stall timeout") }
                return@launch
            }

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
            if (extractionClientRetryCount < MAX_EXTRACTION_CLIENT_RETRIES &&
                sessionExtractionRetryCount < MAX_SESSION_EXTRACTION_RETRIES &&
                !lastUrl.isNullOrBlank()
            ) {
                val urlClient = selected?.url?.takeIf(String::isNotBlank)?.let {
                    runCatching { Uri.parse(it).getQueryParameter("c") }.getOrNull()
                }
                val namespaced = buildNamespacedClientKey(details.sourceClient, urlClient)
                if (namespaced != "UNKNOWN") {
                    failedClients.add(namespaced)
                }
                currentPreferCompatibleH264 = true
                extractionClientRetryCount++
                sessionExtractionRetryCount++
                failedQualityIds.clear()
                failedQualityKeys.clear()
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
            val colorStr = formatColorInfo(format.colorInfo)
            val isHdr = isHdrColorInfo(format.colorInfo)
            val reportedFps = format.frameRate.takeIf { it.isFinite() && it > 0f }?.roundToInt() ?: 0
            // Anti-fake-HDR: update UI immediately when Media3 reports a concrete non-HDR colorInfo.
            _uiState.update { state ->
                val cur = state.selectedQuality
                val nextSelected = if (format.colorInfo != null && cur != null && cur.label.contains("HDR", ignoreCase = true) && !isHdr) {
                    cur.copy(isHdr = false, label = cur.displayLabelWithHdr(false))
                } else {
                    cur
                }
                val realTier = VideoStreamRepository.inferResolutionTier(
                    format.width.coerceAtLeast(0),
                    format.height.coerceAtLeast(0)
                )
                // Media3 container Format.frameRate is often UNSET (-1f) on WebM/VP9/AV1 adaptive streams;
                // fall back to the matched stream's real fps only when the resolution tier matches.
                val resolvedFps = when {
                    reportedFps > 0 -> reportedFps
                    nextSelected != null && !nextSelected.isAdaptiveTrack && nextSelected.resolutionTier == realTier -> nextSelected.fps
                    else -> 0
                }
                val realFormatLabel = if (format.width > 0 || format.height > 0) {
                    VideoStreamRepository.buildNormalizedQualityLabel(
                        width = format.width.coerceAtLeast(0),
                        height = format.height.coerceAtLeast(0),
                        fps = resolvedFps,
                        rawQualityLabel = "",
                        isHdr = isHdr
                    )
                } else {
                    null
                }
                val nextActiveLabel = realFormatLabel ?: state.activeQualityLabel
                if (state.activeFormatIsHdr == isHdr &&
                    state.selectedQuality == nextSelected &&
                    state.activeQualityLabel == nextActiveLabel
                ) {
                    state
                } else {
                    state.copy(
                        activeFormatIsHdr = isHdr,
                        selectedQuality = nextSelected,
                        activeQualityLabel = nextActiveLabel
                    )
                }
            }
            if (BuildConfig.DEBUG) {
                _debugStats.update {
                    it.copy(
                        videoFormatSize = "${format.width}x${format.height}",
                        videoFormatFps = format.frameRate,
                        videoFormatCodecs = format.codecs.orEmpty().ifBlank { format.sampleMimeType.orEmpty() },
                        videoFormatBitrateKbps = format.bitrate.coerceAtLeast(0) / 1000,
                        videoFormatColorInfo = colorStr,
                        videoFormatIsHdr = isHdr
                    )
                }
            }
            Log.d(
                QUALITY_TAG,
                "videoInput videoId=${video?.videoId} isLive=${video?.isLive} " +
                    "size=${format.width}x${format.height} fps=${format.frameRate} " +
                    "mime=${format.sampleMimeType} codecs=${format.codecs} " +
                    "bitrate=${format.bitrate.coerceAtLeast(0) / 1000}kbps " +
                    "colorInfo=[$colorStr] isHdr=$isHdr " +
                    "decoder=$currentDecoderName sourceClient=${video?.sourceClient ?: "unknown"} manifest=$currentManifestType"
            )
        }

        override fun onDownstreamFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            mediaLoadData: MediaLoadData
        ) {
            if (mediaLoadData.trackType != C.TRACK_TYPE_VIDEO) return
            val format = mediaLoadData.trackFormat ?: return
            val colorStr = formatColorInfo(format.colorInfo)
            if (BuildConfig.DEBUG) {
                _debugStats.update {
                    it.copy(
                        downstreamSize = "${format.width}x${format.height}",
                        downstreamFps = format.frameRate,
                        downstreamCodecs = format.codecs.orEmpty().ifBlank { format.sampleMimeType.orEmpty() },
                        downstreamBitrateKbps = format.bitrate.coerceAtLeast(0) / 1000,
                        downstreamColorInfo = colorStr
                    )
                }
            }
            Log.d(
                PHASE1_TAG,
                "downstreamVideo videoId=${_uiState.value.currentVideo?.videoId} " +
                    "size=${format.width}x${format.height} fps=${format.frameRate} " +
                    "codecs=${format.codecs} br=${format.bitrate.coerceAtLeast(0) / 1000}kbps " +
                    "colorInfo=[$colorStr]"
            )
        }

        override fun onBandwidthEstimate(
            eventTime: AnalyticsListener.EventTime,
            totalLoadTimeMs: Int,
            totalBytesLoaded: Long,
            bitrateEstimate: Long
        ) {
            val kbps = bitrateEstimate.coerceAtLeast(0L) / 1000L
            if (BuildConfig.DEBUG) {
                _debugStats.update {
                    it.copy(
                        bandwidthEstimateKbps = kbps,
                        bytesTransferredBytes = bytesTransferredCounter.get()
                    )
                }
            }
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long
        ) {
            if (droppedFrames <= 0) return
            debugDroppedFramesTotal += droppedFrames.toLong()
            val window = "+$droppedFrames/${elapsedMs}ms"
            if (BuildConfig.DEBUG) {
                _debugStats.update {
                    it.copy(
                        droppedFramesTotal = debugDroppedFramesTotal,
                        lastDroppedWindow = window
                    )
                }
            }
            // Rule 2: droppedFrames > 10% for 3 consecutive windows (skip grace window after seek/load/cooldown).
            val now = SystemClock.elapsedRealtime()
            val inSeekGrace = isUserSeeking || (lastSeekAtMs > 0L && now - lastSeekAtMs < SEEK_DROP_GRACE_MS)
            val activeLane = if (BuildConfig.DEBUG) _debugStats.value.lane else Phase1DebugLane.OFF
            if (!inSeekGrace && !isInFallbackCooldown() && !isAdaptivePlayback && activeLane == Phase1DebugLane.OFF && elapsedMs > 0L) {
                val fps = exoPlayer?.videoFormat?.frameRate?.takeIf { it.isFinite() && it > 0f }
                    ?: _uiState.value.selectedQuality?.fps?.takeIf { it > 0 }?.toFloat()
                    ?: 30f
                val expectedFrames = ((elapsedMs / 1000f) * fps).coerceAtLeast(1f)
                val dropRatio = droppedFrames.toFloat() / expectedFrames
                if (dropRatio > DROPPED_FRAMES_RATIO_THRESHOLD) {
                    consecutiveHighDropWindows++
                    Log.w(
                        TAG,
                        "High drop ratio ${(dropRatio * 100).roundToInt()}% ($consecutiveHighDropWindows/$DROPPED_FRAMES_CONSECUTIVE_WINDOWS)"
                    )
                    if (consecutiveHighDropWindows >= DROPPED_FRAMES_CONSECUTIVE_WINDOWS) {
                        consecutiveHighDropWindows = 0
                        triggerDecoderOverloadFallback()
                    }
                } else {
                    consecutiveHighDropWindows = 0
                }
            }
            Log.w(
                PHASE1_TAG,
                "droppedFrames videoId=${_uiState.value.currentVideo?.videoId} " +
                    "window=$window total=$debugDroppedFramesTotal decoder=$currentDecoderName"
            )
        }

        override fun onVideoSizeChanged(
            eventTime: AnalyticsListener.EventTime,
            videoSize: VideoSize
        ) {
            val video = _uiState.value.currentVideo
            if (BuildConfig.DEBUG) {
                _debugStats.update {
                    it.copy(
                        renderedSize = "${videoSize.width}x${videoSize.height}",
                        pixelRatio = videoSize.pixelWidthHeightRatio
                    )
                }
            }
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
            val isHw = VideoCodecSupport.isHardwareAcceleratedDecoder(decoderName)
            if (BuildConfig.DEBUG) {
                _debugStats.update {
                    it.copy(
                        decoderName = decoderName,
                        isDecoderHardware = isHw
                    )
                }
            }
            Log.d(
                QUALITY_TAG,
                "videoDecoder videoId=${_uiState.value.currentVideo?.videoId} decoder=$decoderName hw=$isHw initMs=$initializationDurationMs"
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
            if (BuildConfig.DEBUG && httpCode != null) {
                _debugStats.update { it.copy(lastHttpCode = httpCode) }
            }
            Log.w(
                TAG,
                "loadError videoId=${_uiState.value.currentVideo?.videoId} " +
                    "sourceClient=${_uiState.value.currentVideo?.sourceClient ?: "unknown"} " +
                    "httpCode=${httpCode ?: "n/a"} trackType=${mediaLoadData.trackType} " +
                    "url=${summarizeStreamUrl(loadEventInfo.uri.toString())} err=${error.javaClass.simpleName}: ${error.message}"
            )
        }
    }

    /**
     * Phase 1 strict lane matcher.
     * NEVER falls back across resolution tiers or HDR <-> SDR.
     */
    private fun pickDebugLaneCandidate(
        lane: Phase1DebugLane,
        rawCandidates: List<VideoQualityOption>
    ): VideoQualityOption? {
        if (rawCandidates.isEmpty()) return null
        val prefersAv1 = VideoCodecSupport.supportsHardwareAv1
        return when (lane) {
            Phase1DebugLane.OFF -> null
            Phase1DebugLane.SDR_4K60 -> {
                val matches = rawCandidates.filter { c ->
                    !c.isHdr && c.fps >= 50 && c.resolutionTier == 2160 && (c.itag == 315 || c.itag == 401)
                }
                if (prefersAv1) {
                    matches.firstOrNull { it.itag == 401 } ?: matches.firstOrNull { it.itag == 315 }
                } else {
                    matches.firstOrNull { it.itag == 315 } ?: matches.firstOrNull { it.itag == 401 }
                }
            }
            Phase1DebugLane.SDR_2K60 -> {
                val matches = rawCandidates.filter { c ->
                    !c.isHdr && c.fps >= 50 && c.resolutionTier == 1440 && (c.itag == 308 || c.itag == 400)
                }
                if (prefersAv1) {
                    matches.firstOrNull { it.itag == 400 } ?: matches.firstOrNull { it.itag == 308 }
                } else {
                    matches.firstOrNull { it.itag == 308 } ?: matches.firstOrNull { it.itag == 400 }
                }
            }
            Phase1DebugLane.HDR_4K60 -> {
                // Match strictly by verified HDR metadata (codecs + colorInfo) + 2160p + >=50fps.
                rawCandidates
                    .filter { c -> c.isHdr && c.resolutionTier == 2160 && c.fps >= 50 }
                    .sortedWith(
                        compareByDescending<VideoQualityOption> {
                            when {
                                it.codec.equals("VP9", true) && VideoCodecSupport.supportsHardwareVp9 -> 3
                                it.codec.equals("AV1", true) && VideoCodecSupport.supportsHardwareAv1 -> 2
                                else -> 1
                            }
                        }.thenByDescending { it.hdrType == HdrType.HDR10 || it.hdrType == HdrType.HLG || it.hdrType == HdrType.HDR10_PLUS }
                            .thenByDescending { it.bitrate }
                    )
                    .firstOrNull()
            }
            Phase1DebugLane.HDR_2K60 -> {
                rawCandidates
                    .filter { c -> c.isHdr && c.resolutionTier == 1440 && c.fps >= 50 }
                    .sortedWith(
                        compareByDescending<VideoQualityOption> {
                            when {
                                it.codec.equals("VP9", true) && VideoCodecSupport.supportsHardwareVp9 -> 3
                                it.codec.equals("AV1", true) && VideoCodecSupport.supportsHardwareAv1 -> 2
                                else -> 1
                            }
                        }.thenByDescending { it.hdrType == HdrType.HDR10 || it.hdrType == HdrType.HLG || it.hdrType == HdrType.HDR10_PLUS }
                            .thenByDescending { it.bitrate }
                    )
                    .firstOrNull()
            }
        }
    }

    private fun simulateExpiredUrl(rawUrl: String): String {
        return runCatching {
            val uri = Uri.parse(rawUrl)
            val builder = uri.buildUpon().clearQuery()
            val names = uri.queryParameterNames
            for (name in names) {
                val value = when (name) {
                    "expire" -> "1"
                    "sig", "signature" -> "EXPIRED_DEBUG_403"
                    else -> uri.getQueryParameter(name)
                }
                if (value != null) builder.appendQueryParameter(name, value)
            }
            if ("expire" !in names) builder.appendQueryParameter("expire", "1")
            if ("sig" !in names && "signature" !in names) builder.appendQueryParameter("sig", "EXPIRED_DEBUG_403")
            builder.build().toString()
        }.getOrDefault(rawUrl)
    }

    private fun playbackStateLabel(state: Int): String = when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN($state)"
    }

    private fun isHdrColorInfo(colorInfo: ColorInfo?): Boolean {
        if (colorInfo == null) return false
        return colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084 ||
            colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG
    }

    private fun formatColorInfo(colorInfo: ColorInfo?): String {
        if (colorInfo == null) return "null"
        val space = when (colorInfo.colorSpace) {
            C.COLOR_SPACE_BT2020 -> "BT2020"
            C.COLOR_SPACE_BT709 -> "BT709"
            C.COLOR_SPACE_BT601 -> "BT601"
            Format.NO_VALUE -> "UNSET"
            else -> colorInfo.colorSpace.toString()
        }
        val range = when (colorInfo.colorRange) {
            C.COLOR_RANGE_FULL -> "FULL"
            C.COLOR_RANGE_LIMITED -> "LIMITED"
            Format.NO_VALUE -> "UNSET"
            else -> colorInfo.colorRange.toString()
        }
        val transfer = when (colorInfo.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "ST2084(PQ)"
            C.COLOR_TRANSFER_HLG -> "HLG"
            C.COLOR_TRANSFER_SDR -> "SDR"
            C.COLOR_TRANSFER_SRGB -> "SRGB"
            C.COLOR_TRANSFER_LINEAR -> "LINEAR"
            Format.NO_VALUE -> "UNSET"
            else -> colorInfo.colorTransfer.toString()
        }
        val depth = if (colorInfo.lumaBitdepth != Format.NO_VALUE) "${colorInfo.lumaBitdepth}b" else "?b"
        return "$space/$range/$transfer/$depth"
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
        private const val PHASE1_TAG = "CleanTuberPhase1"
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
        private const val MAX_SESSION_EXTRACTION_RETRIES = 6
        private const val MAX_429_RETRIES = 2
        private const val MAX_NETWORK_RETRIES = 3
        private const val REBUFFER_WINDOW_MS = 60_000L
        private const val REBUFFER_FALLBACK_THRESHOLD = 3
        private const val FALLBACK_COOLDOWN_MS = 18_000L
        private const val SEEK_DROP_GRACE_MS = 3_500L
        private const val DROPPED_FRAMES_RATIO_THRESHOLD = 0.10f
        private const val DROPPED_FRAMES_CONSECUTIVE_WINDOWS = 3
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

    /**
     * VOD codec family ranking: prefer VP9 when HW VP9 is available so resolution switches
     * reuse the same decoder family with fewer black flashes.
     */
    fun vodFamilyPriority(codec: String): Int {
        val lower = codec.lowercase()
        return when {
            (lower.contains("vp9") || lower.contains("vp09")) && supportsHardwareVp9 -> 3
            (lower.contains("av1") || lower.contains("av01")) && supportsHardwareAv1 -> 2
            lower.contains("h264") || lower.contains("avc") -> 1
            else -> 0
        }
    }

    /** Verifies real HW decoder support (size/rate + 10-bit HDR profile when HDR). */
    fun supportsOptionWithHardwareCheck(option: VideoQualityOption): Boolean {
        val mime = when {
            option.mimeType.isNotBlank() -> option.mimeType
            option.codec.equals("VP9", true) -> MimeTypes.VIDEO_VP9
            option.codec.equals("AV1", true) -> MimeTypes.VIDEO_AV1
            option.codec.equals("H.264", true) -> MimeTypes.VIDEO_H264
            else -> return codecPriority(option.mimeType, option.codecs.ifBlank { option.codec }) >= 0
        }
        val w = if (option.width > 0) option.width else (option.height * 16 / 9)
        val h = option.height
        val fps = option.fps.coerceAtLeast(1).toDouble()
        return when {
            mime.equals(MimeTypes.VIDEO_VP9, true) ->
                supportsHardwareVp9 && probeHardwareDecoder(mime, w, h, fps, require10BitHdr = option.isHdr)
            mime.equals(MimeTypes.VIDEO_AV1, true) ->
                supportsHardwareAv1 && probeHardwareDecoder(mime, w, h, fps, require10BitHdr = option.isHdr)
            option.isHdr -> false
            else -> true
        }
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

    /**
     * Reads Display HDR capabilities properly per API level:
     * API 34+: display.mode.supportedHdrTypes
     * API <34: display.hdrCapabilities.supportedHdrTypes
     */
    fun displaySupportedHdrTypes(context: Context): List<String> = runCatching {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return@runCatching emptyList()
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return@runCatching emptyList()
        val rawTypes: IntArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            display.mode.supportedHdrTypes
        } else {
            @Suppress("DEPRECATION")
            display.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
        }
        rawTypes.map { type ->
            when (type) {
                Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "DV"
                Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
                Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
                Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
                else -> "T$type"
            }
        }
    }.getOrDefault(emptyList())

    /** Checks whether a hardware decoder supports [width]x[height]@[fps] (and optionally 10-bit HDR profiles). */
    fun probeHardwareDecoder(
        mimeType: String,
        width: Int,
        height: Int,
        fps: Double,
        require10BitHdr: Boolean
    ): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            if (info.isEncoder || !isHardwareDecoderInfo(info)) return@any false
            val matchingType = info.supportedTypes.firstOrNull { it.equals(mimeType, ignoreCase = true) }
                ?: return@any false
            val caps = info.getCapabilitiesForType(matchingType)
            val videoCaps = caps.videoCapabilities ?: return@any false
            if (!videoCaps.areSizeAndRateSupported(width, height, fps)) return@any false
            if (!require10BitHdr) return@any true
            caps.profileLevels.any { pl ->
                when {
                    mimeType.equals(MimeTypes.VIDEO_VP9, ignoreCase = true) ->
                        pl.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR ||
                            pl.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR10Plus
                    mimeType.equals(MimeTypes.VIDEO_AV1, ignoreCase = true) ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 ||
                                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                                    pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus)
                        } else {
                            false
                        }
                    else -> false
                }
            }
        }
    }.getOrDefault(false)

    fun buildPhase1CapabilitySummary(): String {
        val vp9_2k60 = probeHardwareDecoder(MimeTypes.VIDEO_VP9, 2560, 1440, 60.0, require10BitHdr = false)
        val vp9_4k60 = probeHardwareDecoder(MimeTypes.VIDEO_VP9, 3840, 2160, 60.0, require10BitHdr = false)
        val vp9_4k60_hdr = probeHardwareDecoder(MimeTypes.VIDEO_VP9, 3840, 2160, 60.0, require10BitHdr = true)
        val av1_2k60 = probeHardwareDecoder(MimeTypes.VIDEO_AV1, 2560, 1440, 60.0, require10BitHdr = false)
        val av1_4k60 = probeHardwareDecoder(MimeTypes.VIDEO_AV1, 3840, 2160, 60.0, require10BitHdr = false)
        val av1_4k60_hdr = probeHardwareDecoder(MimeTypes.VIDEO_AV1, 3840, 2160, 60.0, require10BitHdr = true)
        return "VP9[2k=${yn(vp9_2k60)} 4k=${yn(vp9_4k60)} hdr10b=${yn(vp9_4k60_hdr)}] " +
            "AV1[2k=${yn(av1_2k60)} 4k=${yn(av1_4k60)} hdr10b=${yn(av1_4k60_hdr)}]"
    }

    private fun yn(v: Boolean): String = if (v) "Y" else "N"
}
