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
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.DefaultDashChunkSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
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
import com.cleantuber.app.data.repository.LiveDashStreamMeta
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
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

data class PlaybackProgress(
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val isLive: Boolean = false,
    val liveOffsetMs: Long = 0L,
    val isAtLiveEdge: Boolean = true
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
    // Phase 4: Tune AdaptiveTrackSelection so live Auto resists aggressive blur drops on brief network dips.
    // maxDurationForQualityDecreaseMs = 12_000 (lower than default 25_000) keeps live buffers (<25s) from dropping eagerly.
    private val liveAdaptiveTrackSelectionFactory = AdaptiveTrackSelection.Factory(
        /* minDurationForQualityIncreaseMs = */ 6_000,
        /* maxDurationForQualityDecreaseMs = */ 12_000,
        /* minDurationToRetainAfterDiscardMs = */ 25_000,
        /* bandwidthFraction = */ 0.85f
    )
    private val trackSelector = DefaultTrackSelector(appContext, liveAdaptiveTrackSelectionFactory)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var loadJob: Job? = null
    private var bufferingWatchdogJob: Job? = null
    private var liveSpinnerDebounceJob: Job? = null
    private var extractionWatchdogJob: Job? = null
    private var relatedLoadJob: Job? = null
    private var progressLoopJob: Job? = null

    private val videoHistoryStack = ArrayDeque<String>()
    private val failedQualityIds = mutableSetOf<String>()
    private val failedQualityKeys = mutableSetOf<String>()
    private val failedClients = mutableSetOf<String>()
    private val failedLiveDashClients = mutableSetOf<String>()
    private val failedLiveAdaptiveClients = mutableSetOf<String>()
    private val rebufferTimestampsMs = ArrayDeque<Long>()
    private var reextractJob: Job? = null
    private var liveDashRetryJob: Job? = null
    private var fallbackRetryJob: Job? = null
    private var fallbackNoticeJob: Job? = null
    private var lastLoadedVideoId: String? = null
    private var audioCandidateIndex = 0
    private var extractionClientRetryCount = 0
    private var liveDashClientRetryCount = 0
    private var liveAdaptiveFailoverCount = 0
    private var liveBehindWindowRetryCount = 0
    private var sameVideo403ReextractDone = false
    private var sessionExtractionRetryCount = 0
    private var rateLimit429RetryCount = 0
    private var networkTimeoutRetryCount = 0
    private var currentPreferAlternateClient = false
    private var currentPreferCompatibleH264 = false
    private var currentManifestType = "discrete"
    private var currentDecoderName = "unknown"
    private var isAdaptivePlayback = false
    private var liveDashFallbackDone = false
    private var isManualLiveTrackLocked = false
    private var lockedLiveTrackTier = 0
    private var lockedLiveTrackLabel = ""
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
    private var liveBufferingStartedAtMs = 0L
    private var liveLastObservedPosMs = -1L
    private var livePosFrozenSinceMs = 0L
    private var liveSmoothReadySinceMs = 0L
    private val inlineRefreshLock = Any()
    private val freshUrlsByItag = ConcurrentHashMap<Int, String>()
    private val replacedEis = mutableSetOf<String>()
    @Volatile private var inlineRefreshVideoId: String? = null
    @Volatile private var inlineRefreshActiveClient: String? = null
    @Volatile private var inlineRefreshHasReplacements = false
    private var lastInlineRefreshAtMs = 0L
    private var consecutiveInlineRefreshFailures = 0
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
            if (httpError != null) {
                val code = httpError.responseCode
                if (code == 403 || code == 429) {
                    Log.w(
                        TAG,
                        "LoadErrorPolicy fast-fail HTTP $code (no ExoPlayer retry loop)"
                    )
                    if (currentManifestType == "LIVE-DASH") {
                        Log.w(LIVE_RELOAD_TAG, "POLICY_FAST_FAIL http=$code errorCount=${loadErrorInfo.errorCount}")
                    }
                    return C.TIME_UNSET
                }
                // Transient 404/5xx on a live edge segment (`&sq=` slightly ahead or brief CDN blip):
                // retry shortly instead of tearing down and reloading the whole LIVE-DASH player.
                if (currentManifestType == "LIVE-DASH" && (code == 404 || code in 500..599) &&
                    loadErrorInfo.errorCount <= 4
                ) {
                    val delayMs = 600L * loadErrorInfo.errorCount
                    Log.w(LIVE_RELOAD_TAG, "POLICY_RETRY_LIVE http=$code errorCount=${loadErrorInfo.errorCount} delayMs=$delayMs")
                    return delayMs
                }
            }
            if (currentManifestType == "LIVE-DASH") {
                Log.w(
                    LIVE_RELOAD_TAG,
                    "POLICY_DEFAULT_RETRY err=${loadErrorInfo.exception.javaClass.simpleName}:${loadErrorInfo.exception.message} errorCount=${loadErrorInfo.errorCount}"
                )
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
        if ((details.isLive && details.liveDashMeta == null) || details.rawVideoCandidates.isEmpty()) return details.qualityOptions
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
            // Phase 3/4 viewport rule: clear viewport constraints so 1080p FHD+ phones can still
            // select real 1440p60/2160p60 representations (never confuse with clearVideoSizeConstraints).
            .clearViewportSizeConstraints()
            .clearVideoSizeConstraints()
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            .setAllowVideoMixedMimeTypeAdaptiveness(true)
            .setAllowVideoNonSeamlessAdaptiveness(true)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isVideoDisabledForPlayback)
            .build()
        val initParams = trackSelector.parameters
        Log.d(
            QUALITY_TAG,
            "TrackSelector init hwAv1=${VideoCodecSupport.supportsHardwareAv1} hwVp9=${VideoCodecSupport.supportsHardwareVp9} " +
                "viewport=${initParams.viewportWidth}x${initParams.viewportHeight} " +
                "maxVideo=${initParams.maxVideoWidth}x${initParams.maxVideoHeight} " +
                "preferred=${preferredMimeTypes.joinToString()}"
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
            .forceEnableMediaCodecAsynchronousQueueing()
            .setAllowedVideoJoiningTimeMs(5_000L)

        val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_WIFI, 20_000_000L)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_ETHERNET, 24_000_000L)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_5G_NSA, 14_000_000L)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_5G_SA, 14_000_000L)
            .setInitialBitrateEstimate(C.NETWORK_TYPE_4G, 6_000_000L)
            .setResetOnNetworkTypeChange(true)
            .build()

        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val isLowRam = activityManager?.isLowRamDevice == true
        val targetBufferBytes = if (isLowRam) 64 * 1024 * 1024 else 96 * 1024 * 1024
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                20_000, // Keep 20s reserve so 4K/4K60 bitrate spikes never starve video while audio plays ahead.
                60_000, // Cap buffered media time independently of the source duration.
                1_500,  // Start promptly once a playable buffer is ready.
                3_000   // Recover smoothly after a rebuffer without rapid micro-stalls.
            )
            .setTargetBufferBytes(targetBufferBytes)
            // Prioritize buffer duration over byte cap so heavy 4K scenes keep video+audio in sync.
            .setPrioritizeTimeOverSizeThresholds(true)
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
        liveDashRetryJob?.cancel()
        fallbackRetryJob?.cancel()
        bufferingWatchdogJob?.cancel()
        liveSpinnerDebounceJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        debugStatsJob?.cancel()
        stopProgressLoop()
        reextractJob = null
        liveDashRetryJob = null
        fallbackRetryJob = null
        bufferingWatchdogJob = null
        liveSpinnerDebounceJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        debugStatsJob = null
        val nextVideoId = VideoStreamRepository.extractVideoId(videoUrl)
        val isNewVideo = nextVideoId != lastLoadedVideoId
        lastLoadedVideoId = nextVideoId
        failedQualityIds.clear()
        failedQualityKeys.clear()
        failedClients.clear()
        failedLiveDashClients.clear()
        failedLiveAdaptiveClients.clear()
        adaptiveTrackOverrides.clear()
        isAdaptivePlayback = false
        liveDashFallbackDone = false
        liveDashClientRetryCount = 0
        liveAdaptiveFailoverCount = 0
        liveBehindWindowRetryCount = 0
        isManualLiveTrackLocked = false
        lockedLiveTrackTier = 0
        lockedLiveTrackLabel = ""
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
            .clearViewportSizeConstraints()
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
        liveBufferingStartedAtMs = 0L
        liveLastObservedPosMs = -1L
        livePosFrozenSinceMs = 0L
        liveSmoothReadySinceMs = 0L
        resetInlineRefreshState(nextVideoId)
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
            val menuOptions = if ((!details.isLive || details.liveDashMeta != null) && details.rawVideoCandidates.isNotEmpty()) {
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
                    .clearViewportSizeConstraints()
                    .clearVideoSizeConstraints()
                if (selectedStream.id == ADAPTIVE_AUTO_ID) {
                    isManualLiveTrackLocked = false
                    lockedLiveTrackTier = 0
                    lockedLiveTrackLabel = ""
                    parameters
                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                        .setForceHighestSupportedBitrate(false)
                    Log.d(QUALITY_TAG, "LIVE AUTO unlocked (adaptive ABR, manifest=$currentManifestType)")
                } else {
                    val override = adaptiveTrackOverrides[selectedStream.id]
                        ?: error("Track video không còn khả dụng.")
                    // Phase 4: Lock strictly by TrackSelectionOverride (no min/maxVideoSize conflict)
                    // so AdaptiveTrackSelection cannot silently drop from 1440p60 to 1080p/720p.
                    isManualLiveTrackLocked = true
                    lockedLiveTrackTier = selectedStream.resolutionTier
                    lockedLiveTrackLabel = selectedStream.label
                    parameters
                        .setOverrideForType(override)
                        .setForceHighestSupportedBitrate(true)
                    Log.d(
                        QUALITY_TAG,
                        "LIVE MANUAL LOCK label=${selectedStream.label} size=${selectedStream.width}x${selectedStream.height}@${selectedStream.fps} " +
                            "codec=${selectedStream.codec} br=${selectedStream.bitrate / 1000}kbps manifest=$currentManifestType"
                    )
                }
                trackSelector.parameters = parameters.build()
                resetStabilityCountersAndStartCooldown("live_track_switch")
                _uiState.update {
                    it.copy(
                        selectedQuality = selectedStream,
                        errorMessage = null,
                        activeFormatIsHdr = selectedStream.isHdr,
                        activeQualityLabel = if (selectedStream.id == ADAPTIVE_AUTO_ID) it.activeQualityLabel else null
                    )
                }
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
            val currentPos = if (details.isLive) C.TIME_UNSET else player.currentPosition.coerceAtLeast(0L)
            val wasPlaying = player.playWhenReady || _uiState.value.isPlaying

            trackSelector.parameters = trackSelector.parameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .clearViewportSizeConstraints()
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

    fun seekToLiveEdge() {
        val player = getOrCreatePlayer()
        player.seekToDefaultPosition()
        val details = _uiState.value.currentVideo
        val duration = resolveEffectiveDurationMs(player, details)
        val livePos = duration.takeIf { it > 0L } ?: player.currentPosition.coerceAtLeast(0L)
        _progressState.update {
            it.copy(
                currentPositionMs = livePos,
                durationMs = duration,
                liveOffsetMs = 0L,
                isAtLiveEdge = true
            )
        }
        Log.d(QUALITY_TAG, "LIVE seekToDefaultPosition() -> live edge (dvrMs=$duration)")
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
        liveDashRetryJob?.cancel()
        fallbackRetryJob?.cancel()
        fallbackNoticeJob?.cancel()
        bufferingWatchdogJob?.cancel()
        liveSpinnerDebounceJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        debugStatsJob?.cancel()
        stopProgressLoop()
        reextractJob = null
        liveDashRetryJob = null
        fallbackRetryJob = null
        fallbackNoticeJob = null
        bufferingWatchdogJob = null
        liveSpinnerDebounceJob = null
        extractionWatchdogJob = null
        relatedLoadJob = null
        debugStatsJob = null
        failedQualityIds.clear()
        failedQualityKeys.clear()
        failedClients.clear()
        failedLiveDashClients.clear()
        failedLiveAdaptiveClients.clear()
        rebufferTimestampsMs.clear()
        adaptiveTrackOverrides.clear()
        isAdaptivePlayback = false
        liveDashFallbackDone = false
        liveDashClientRetryCount = 0
        liveAdaptiveFailoverCount = 0
        liveBehindWindowRetryCount = 0
        isManualLiveTrackLocked = false
        lockedLiveTrackTier = 0
        lockedLiveTrackLabel = ""
        pendingRestoreHdrTier = null
        lastLoadedVideoId = null
        resetInlineRefreshState(null)
        videoHistoryStack.clear()
        trackSelector.parameters = trackSelector.parameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearViewportSizeConstraints()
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
        liveDashRetryJob?.cancel()
        fallbackRetryJob?.cancel()
        fallbackNoticeJob?.cancel()
        bufferingWatchdogJob?.cancel()
        liveSpinnerDebounceJob?.cancel()
        extractionWatchdogJob?.cancel()
        relatedLoadJob?.cancel()
        debugStatsJob?.cancel()
        stopProgressLoop()
        reextractJob = null
        liveDashRetryJob = null
        fallbackRetryJob = null
        fallbackNoticeJob = null
        bufferingWatchdogJob = null
        liveSpinnerDebounceJob = null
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
        if (positionMs == C.TIME_UNSET) {
            // Stay at live edge on livestreams / DASH->HLS fallback (avoid BehindLiveWindowException or jump to 0).
            player.seekToDefaultPosition()
        } else if (positionMs > 0L) {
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
        val dataSourceClient = quality.sourceTag.ifBlank { details.sourceClient ?: "unknown" }
        val dataSourceFactory = YouTubeOkHttpDataSource.Factory(
            okHttpClient = okHttpClient,
            bytesTransferredCounter = bytesTransferredCounter,
            sourceClient = dataSourceClient,
            streamUrlRefresher = streamUrlRefresher
        )
        val liveMeta = details.liveDashMeta
        val useSyntheticLiveDash = details.isLive &&
            liveMeta != null &&
            quality.isVideoOnly &&
            audio != null &&
            quality.id != "hls_auto" &&
            quality.id != "dash_auto" &&
            !quality.isAdaptiveTrack

        val metadata = MediaMetadata.Builder()
            .setTitle(details.title)
            .setArtist(details.channelName)
            .setArtworkUri(details.thumbnailUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
            .build()

        if (useSyntheticLiveDash && liveMeta != null && audio != null) {
            val liveDelayMs = (liveMeta.targetDurationSec.coerceIn(1, 10) * 6_000L).coerceAtLeast(12_000L)
            isAdaptivePlayback = false
            currentManifestType = "LIVE-DASH"
            val mpdXml = buildSyntheticLiveMpdXml(
                details = details,
                videoOption = quality,
                audioOption = audio,
                meta = liveMeta
            )
            val mpdUri = Uri.parse("cleantuber-live://mpd/${details.videoId}/${quality.itag}.mpd")
            val manifestDataSourceFactory = LiveManifestDataSource.Factory(
                mpdBytes = mpdXml.toByteArray(Charsets.UTF_8)
            )
            val mediaItem = MediaItem.Builder()
                .setMediaId(details.videoId)
                .setUri(mpdUri)
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .setLiveConfiguration(
                    MediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(liveDelayMs)
                        .setMinOffsetMs((liveDelayMs - 4_000L).coerceAtLeast(6_000L))
                        .setMaxOffsetMs(liveDelayMs + 23_000L)
                        .setMinPlaybackSpeed(1.0f)
                        .setMaxPlaybackSpeed(1.0f)
                        .build()
                )
                .setMediaMetadata(metadata)
                .build()
            Log.d(
                QUALITY_TAG,
                "LIVE-DASH applyStream videoId=${details.videoId} client=${liveMeta.sourceClient} " +
                    "quality=${quality.label} itag=${quality.itag} ${quality.width}x${quality.height}@${quality.fps} " +
                    "codec=${quality.codec}(${quality.codecs}) audioItag=${audio.itag} " +
                    "headSeq=${liveMeta.headSeq} targetDur=${liveMeta.targetDurationSec}s delayMs=$liveDelayMs"
            )
            Log.i(
                LIVE_RELOAD_TAG,
                "LIVE_START videoId=${details.videoId} client=${liveMeta.sourceClient} " +
                    "quality=${quality.label} itag=${quality.itag} audioItag=${audio.itag} " +
                    "headSeq=${liveMeta.headSeq} targetDur=${liveMeta.targetDurationSec}s delayMs=$liveDelayMs " +
                    "serverNowMs=${liveMeta.serverNowMs}"
            )
            return DashMediaSource.Factory(
                DefaultDashChunkSource.Factory(dataSourceFactory),
                manifestDataSourceFactory
            )
                .setLoadErrorHandlingPolicy(fastFail403And429Policy)
                .createMediaSource(mediaItem)
        }

        val mediaSourceFactory = DefaultMediaSourceFactory(appContext)
            .setDataSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(fastFail403And429Policy)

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
        val effectiveSourceClient = quality.sourceTag.ifBlank { details.sourceClient ?: "unknown" }
        Log.d(
            TAG,
            "applyStream videoId=${details.videoId} isLive=${details.isLive} sourceClient=$effectiveSourceClient " +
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
        // Prefer 1440p60 as safe Auto/Wi-Fi cap for thermal headroom on mobile SoCs;
        // 2160p (4K/4K60) remains directly selectable in the quality menu.
        return when (activePref) {
            VideoQualityPreference.HIGHER_PICTURE_QUALITY -> 2160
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
            // Phase 4: Prefer DASH (.mpd) first for livestreams to unlock 1440p60 when available;
            // fall back cleanly to HLS (.m3u8) if DASH is missing or already failed.
            val preferDash = !liveDashFallbackDone && candidates.any { it.id == "dash_auto" }
            return if (preferDash) {
                candidates.first { it.id == "dash_auto" }
            } else {
                candidates.firstOrNull { it.id == "hls_auto" } ?: candidates.first()
            }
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

    private fun buildPlaybackProgress(player: ExoPlayer, details: VideoDetails?): PlaybackProgress {
        val isLiveStream = details?.isLive == true || player.isCurrentMediaItemLive
        val duration = if (isLiveStream) {
            player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        } else {
            resolveEffectiveDurationMs(player, details)
        }
        val rawPos = player.currentPosition.coerceAtLeast(0L)
        val rawLiveOffset = if (isLiveStream) {
            val offset = player.currentLiveOffset
            if (offset != C.TIME_UNSET && offset >= 0L) offset
            else if (duration > 0L) (duration - rawPos).coerceAtLeast(0L)
            else 0L
        } else {
            0L
        }
        return PlaybackProgress(
            currentPositionMs = rawPos,
            durationMs = duration,
            bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L),
            isLive = isLiveStream,
            liveOffsetMs = rawLiveOffset,
            isAtLiveEdge = !isLiveStream || rawLiveOffset <= LIVE_EDGE_THRESHOLD_MS
        )
    }

    private fun logLiveDvrInfo(player: ExoPlayer, details: VideoDetails?) {
        val isLiveStream = details?.isLive == true || player.isCurrentMediaItemLive
        if (!isLiveStream) return
        val rawUrl = _uiState.value.selectedQuality?.url.orEmpty()
            .ifBlank { details?.dashManifestUrl.orEmpty() }
            .ifBlank { details?.hlsManifestUrl.orEmpty() }
        val urlHasPlaylistDuration = rawUrl.contains("playlist_duration", ignoreCase = true) ||
            rawUrl.contains("dvr", ignoreCase = true)
        val playlistDurParam = Regex("""playlist_duration[/=](\d+)""", RegexOption.IGNORE_CASE)
            .find(rawUrl)?.groupValues?.get(1) ?: "-"
        val timeline = player.currentTimeline
        val isDynamic = if (!timeline.isEmpty) {
            val win = androidx.media3.common.Timeline.Window()
            timeline.getWindow(player.currentMediaItemIndex, win)
            win.isDynamic
        } else {
            false
        }
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET } ?: -1L
        val liveOffsetMs = player.currentLiveOffset.takeIf { it != C.TIME_UNSET } ?: -1L
        Log.d(
            QUALITY_TAG,
            "LIVE_DVR_INFO videoId=${details?.videoId} manifest=$currentManifestType " +
                "isDynamic=$isDynamic durationMs=$durationMs liveOffsetMs=$liveOffsetMs " +
                "dvrWindowFromManifest=${durationMs.takeIf { it > 0 }?.div(1000) ?: -1}s " +
                "urlHasPlaylistDuration=$urlHasPlaylistDuration playlistDurationParam=$playlistDurParam"
        )
    }

    private fun emitCurrentProgressSnapshot() {
        val player = exoPlayer ?: return
        val details = _uiState.value.currentVideo ?: return
        val progress = buildPlaybackProgress(player, details)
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
                val progress = buildPlaybackProgress(player, details)
                if (progress != _progressState.value) {
                    _progressState.value = progress
                }
                val nowElapsed = SystemClock.elapsedRealtime()
                if (currentManifestType == "LIVE-DASH" && player.playbackState == Player.STATE_READY) {
                    if (liveSmoothReadySinceMs > 0L && nowElapsed - liveSmoothReadySinceMs >= 60_000L) {
                        liveAdaptiveFailoverCount = 0
                        failedLiveAdaptiveClients.clear()
                    }
                    // Detect silent frame freeze while ExoPlayer stays in STATE_READY with playWhenReady=true.
                    if (progress.currentPositionMs != liveLastObservedPosMs) {
                        liveLastObservedPosMs = progress.currentPositionMs
                        livePosFrozenSinceMs = 0L
                    } else if (player.playWhenReady) {
                        if (livePosFrozenSinceMs == 0L) {
                            livePosFrozenSinceMs = nowElapsed
                        } else if (nowElapsed - livePosFrozenSinceMs >= LIVE_FREEZE_TIMEOUT_MS) {
                            val frozenForMs = nowElapsed - livePosFrozenSinceMs
                            livePosFrozenSinceMs = 0L
                            Log.w(
                                LIVE_RELOAD_TAG,
                                "LIVE_FREEZE_DETECTED videoId=${details.videoId} frozenMs=$frozenForMs " +
                                    "posMs=${progress.currentPositionMs} bufMs=${progress.bufferedPositionMs} " +
                                    "liveOffsetMs=${progress.liveOffsetMs} state=${playbackStateLabel(player.playbackState)}"
                            )
                            tryRefreshOrRotateLiveAdaptiveOrFallbackToHls(
                                details = details,
                                failingQuality = _uiState.value.selectedQuality,
                                reason = "ready_freeze_${frozenForMs}ms",
                                isStall = true
                            )
                        }
                    }
                }
                if (nowElapsed - lastLocalCheckpointAtMs >= LOCAL_CHECKPOINT_INTERVAL_MS) {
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
                    if (currentManifestType == "LIVE-DASH" && lastReadyAtMs > 0L) {
                        if (liveBufferingStartedAtMs == 0L) {
                            liveBufferingStartedAtMs = SystemClock.elapsedRealtime()
                        }
                        val posMs = player.currentPosition
                        val bufMs = player.bufferedPosition
                        val bufAhead = (bufMs - posMs).coerceAtLeast(0L)
                        val offset = player.currentLiveOffset.takeIf { it != C.TIME_UNSET } ?: -1L
                        Log.w(
                            LIVE_RELOAD_TAG,
                            "LIVE_BUFFERING videoId=$mediaId posMs=$posMs bufMs=$bufMs bufAheadMs=$bufAhead " +
                                "liveOffsetMs=$offset readyElapsedMs=${SystemClock.elapsedRealtime() - lastReadyAtMs} " +
                                "bytes=${bytesTransferredCounter.get()} seeking=$isUserSeeking " +
                                "client=${_uiState.value.currentVideo?.sourceClient}"
                        )
                    }
                    liveSmoothReadySinceMs = 0L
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
                    liveSpinnerDebounceJob?.cancel()
                    liveSpinnerDebounceJob = null
                    bufferingFallbackAttempts = 0
                    if (player.playbackState == Player.STATE_READY) {
                        val nowReady = SystemClock.elapsedRealtime()
                        if (currentManifestType == "LIVE-DASH") {
                            if (liveBufferingStartedAtMs > 0L) {
                                val bufDur = nowReady - liveBufferingStartedAtMs
                                liveBufferingStartedAtMs = 0L
                                val offset = player.currentLiveOffset.takeIf { it != C.TIME_UNSET } ?: -1L
                                Log.i(
                                    LIVE_RELOAD_TAG,
                                    "LIVE_READY videoId=$mediaId recoveredAfterMs=$bufDur posMs=${player.currentPosition} " +
                                        "bufMs=${player.bufferedPosition} liveOffsetMs=$offset"
                                )
                            }
                            if (liveSmoothReadySinceMs == 0L) liveSmoothReadySinceMs = nowReady
                        }
                        debugSawFirstReady = true
                        isUserSeeking = false
                        ignoreNextBufferingEvent = false
                        if (lastReadyAtMs == 0L) {
                            lastReadyAtMs = nowReady
                        }
                        logLiveDvrInfo(player, _uiState.value.currentVideo)
                    }
                    if (BuildConfig.DEBUG) {
                        _debugStats.update { it.copy(playbackState = playbackStateLabel(player.playbackState)) }
                    }
                    false
                }
                else -> return
            }
            val isBriefLiveRebuffer = isLoading &&
                currentManifestType == "LIVE-DASH" &&
                lastReadyAtMs > 0L &&
                !isUserSeeking
            if (isBriefLiveRebuffer) {
                // Suppress transient sub-700ms spinner flashes during live segment handoffs/drift adjustment.
                if (liveSpinnerDebounceJob?.isActive != true) {
                    liveSpinnerDebounceJob = scope.launch {
                        delay(LIVE_SPINNER_DEBOUNCE_MS)
                        val p = exoPlayer ?: return@launch
                        if (p.playbackState == Player.STATE_BUFFERING &&
                            p.currentMediaItem?.mediaId == stateVideoId
                        ) {
                            _uiState.update { it.copy(isLoading = it.errorMessage == null) }
                        }
                    }
                }
            } else {
                liveSpinnerDebounceJob?.cancel()
                liveSpinnerDebounceJob = null
                _uiState.update {
                    it.copy(isLoading = isLoading && it.errorMessage == null)
                }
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
            // For synthetic live DASH, the full tier menu (1440p60/2160p60 down to 144p)
            // is already built directly from adaptiveFormats on frame 0 — never overwrite it.
            if (currentVideo.liveDashMeta != null && currentManifestType == "LIVE-DASH") return
            if (!currentVideo.isLive && !isAdaptivePlayback) return
            if (isVideoDisabledForPlayback) return

            val manifestCodecLabel = if (currentManifestType == "DASH") "DASH" else "HLS"
            val autoOption = VideoQualityOption(
                id = ADAPTIVE_AUTO_ID,
                label = "Tự động",
                resolution = "Auto",
                height = 0,
                fps = 0,
                codec = manifestCodecLabel,
                url = "",
                isVideoOnly = false,
                bitrate = 0,
                isAdaptiveTrack = true
            )

            data class BestTrackCandidate(
                val option: VideoQualityOption,
                val override: TrackSelectionOverride,
                val isHdr: Boolean,
                val codecRank: Int,
                val bitrate: Int
            )

            val allowHdr = settingsManager.settings.value.enableHdr && !isInPipMode && displaySupportsHdr
            val bestByTierFps = mutableMapOf<Pair<Int, Int>, BestTrackCandidate>()
            tracks.groups.forEach { group ->
                if (group.type != C.TRACK_TYPE_VIDEO) return@forEach
                for (trackIndex in 0 until group.length) {
                    if (!group.isTrackSupported(trackIndex)) continue
                    val format = group.getTrackFormat(trackIndex)
                    if (format.width <= 0 && format.height <= 0) continue
                    val isHdr = isHdrColorInfo(format.colorInfo)
                    // Phase 4: Livestream prioritizes SDR 1440p60 first; only expose HDR when enabled + display supports HDR.
                    if (isHdr && !allowHdr) continue
                    // Strict real-quality gate: verify hardware decoder passes areSizeAndRateSupported(width, height, fps)
                    // (+ 10-bit HDR profile if HDR). Never show 1440p60 if HW decoder cannot decode it.
                    if (!VideoCodecSupport.supportsFormatWithHardwareCheck(format, isHdr)) continue
                    val codecRank = VideoCodecSupport.codecPriority(format.sampleMimeType, format.codecs)
                    if (codecRank < 0) continue
                    val fps = format.frameRate.takeIf { it.isFinite() && it > 0f }?.roundToInt() ?: 0
                    val tier = VideoStreamRepository.inferResolutionTier(
                        format.width.coerceAtLeast(0),
                        format.height.coerceAtLeast(0)
                    )
                    if (tier <= 0) continue
                    val fpsBucket = if (fps >= 50) 60 else 30
                    val key = tier to fpsBucket
                    val bitrate = format.bitrate.coerceAtLeast(0)
                    val existing = bestByTierFps[key]
                    if (existing != null) {
                        val existingBeats = when {
                            existing.isHdr != isHdr -> !existing.isHdr // Prefer SDR when both present for same live tier
                            existing.codecRank != codecRank -> existing.codecRank > codecRank
                            else -> existing.bitrate >= bitrate
                        }
                        if (existingBeats) continue
                    }
                    val displayLabel = VideoStreamRepository.buildNormalizedQualityLabel(
                        width = format.width.coerceAtLeast(0),
                        height = format.height.coerceAtLeast(0),
                        fps = fps,
                        rawQualityLabel = "",
                        isHdr = isHdr
                    )
                    val id = "adaptive_${tier}_${fpsBucket}_${if (isHdr) "hdr" else "sdr"}"
                    bestByTierFps[key] = BestTrackCandidate(
                        option = VideoQualityOption(
                            id = id,
                            label = displayLabel,
                            resolution = "${tier}p",
                            height = format.height.coerceAtLeast(0),
                            width = format.width.coerceAtLeast(0),
                            fps = fps,
                            codec = format.codecs.orEmpty(),
                            mimeType = format.sampleMimeType.orEmpty(),
                            url = "",
                            isVideoOnly = false,
                            bitrate = bitrate,
                            isAdaptiveTrack = true,
                            isHdr = isHdr,
                            qualityLabel = displayLabel
                        ),
                        override = TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex)),
                        isHdr = isHdr,
                        codecRank = codecRank,
                        bitrate = bitrate
                    )
                }
            }

            if (bestByTierFps.isEmpty()) {
                return
            }

            adaptiveTrackOverrides.clear()
            bestByTierFps.values.forEach { candidate ->
                adaptiveTrackOverrides[candidate.option.id] = candidate.override
            }

            val sortedOptions = bestByTierFps.values
                .map { it.option }
                .sortedWith(compareByDescending<VideoQualityOption> { it.resolutionTier }.thenByDescending { it.fps })
            val distinctOptions = listOf(autoOption) + sortedOptions

            val tracksSummary = sortedOptions.joinToString(", ") {
                "${it.label}(${it.width}x${it.height}@${it.fps})[${it.codec},${it.bitrate / 1000}kbps]"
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
                    else -> {
                        isManualLiveTrackLocked = false
                        lockedLiveTrackTier = 0
                        lockedLiveTrackLabel = ""
                        autoOption
                    }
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
            if (currentManifestType == "LIVE-DASH" || currentManifestType == "DASH" || _uiState.value.currentVideo?.isLive == true) {
                val offset = exoPlayer?.currentLiveOffset?.takeIf { it != C.TIME_UNSET } ?: -1L
                Log.e(
                    LIVE_RELOAD_TAG,
                    "LIVE_PLAYER_ERR videoId=${_uiState.value.currentVideo?.videoId} manifest=$currentManifestType " +
                        "err=${error.errorCodeName} http=${httpCode ?: "n/a"} client=${sourceClient ?: "-"} " +
                        "itag=${currentQuality?.itag ?: 0} posMs=${exoPlayer?.currentPosition ?: -1L} " +
                        "liveOffsetMs=$offset msg=${error.message}"
                )
            }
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
                liveAdaptiveFailoverCount = 0
                sameVideo403ReextractDone = false
                rateLimit429RetryCount = 0
                networkTimeoutRetryCount = 0
                failedQualityIds.clear()
                failedQualityKeys.clear()
                failedClients.clear()
                failedLiveAdaptiveClients.clear()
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

            // Phase 4: Recover BehindLiveWindow on live DASH without dropping quality to HLS.
            val isAnyLiveDash = currentManifestType == "DASH" || currentManifestType == "LIVE-DASH"
            if (details != null && details.isLive && isAnyLiveDash &&
                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                liveBehindWindowRetryCount < MAX_LIVE_BEHIND_WINDOW_RETRIES
            ) {
                liveBehindWindowRetryCount++
                val offset = exoPlayer?.currentLiveOffset?.takeIf { it != C.TIME_UNSET } ?: -1L
                Log.w(
                    LIVE_RELOAD_TAG,
                    "LIVE_BEHIND_WINDOW videoId=${details.videoId} attempt=$liveBehindWindowRetryCount/$MAX_LIVE_BEHIND_WINDOW_RETRIES liveOffsetMs=$offset"
                )
                Log.w(
                    QUALITY_TAG,
                    "LIVE DASH BehindLiveWindow recovery ($liveBehindWindowRetryCount/$MAX_LIVE_BEHIND_WINDOW_RETRIES) videoId=${details.videoId}"
                )
                exoPlayer?.apply {
                    seekToDefaultPosition()
                    prepare()
                    playWhenReady = savedPlayWhenReady
                }
                return
            }

            // On synthetic LIVE-DASH error: step down to another codec/tier if decoder error,
            // otherwise try alternate client / HLS cleanly.
            if (details != null && details.isLive && currentManifestType == "LIVE-DASH" && !liveDashFallbackDone) {
                val isDecErr = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                if (isDecErr && currentQuality != null) {
                    failedQualityKeys.add(currentQuality.blacklistKey)
                    val altCodec = VideoStreamRepository.findSameTierAlternateCodec(
                        rawCandidates = details.rawVideoCandidates,
                        current = currentQuality,
                        allowHdr = false,
                        displaySupportsHdr = displaySupportsHdr,
                        blacklistedKeys = failedQualityKeys
                    )
                    if (altCodec != null) {
                        Log.w(QUALITY_TAG, "LIVE-DASH decoder swap ${currentQuality.label}(${currentQuality.codec}) -> ${altCodec.label}(${altCodec.codec})")
                        switchQualityInternal(
                            target = altCodec,
                            updatedMenu = buildCurrentMenuOptions(details, allowHdr = false),
                            reason = "live_dash_codec_swap",
                            notice = null
                        )
                        return
                    }
                    val lower = VideoStreamRepository.findSdrCounterpart(
                        rawCandidates = details.rawVideoCandidates,
                        targetTier = currentQuality.resolutionTier - 1,
                        blacklistedKeys = failedQualityKeys,
                        preferCompatibleH264 = true,
                        allowLower = true
                    )
                    if (lower != null) {
                        Log.w(QUALITY_TAG, "LIVE-DASH decoder step-down ${currentQuality.label} -> ${lower.label}")
                        switchQualityInternal(
                            target = lower,
                            updatedMenu = buildCurrentMenuOptions(details, allowHdr = false),
                            reason = "live_dash_step_down",
                            notice = "Đã hạ xuống ${lower.label}"
                        )
                        return
                    }
                }
                tryRefreshOrRotateLiveAdaptiveOrFallbackToHls(
                    details = details,
                    failingQuality = currentQuality,
                    reason = "${error.errorCodeName} httpCode=${httpCode ?: "n/a"}",
                    isStall = false
                )
                return
            }

            // Phase 4: Try alternate InnerTube DASH client(s) first to preserve 1440p60 before falling back to HLS.
            if (details != null && details.isLive && currentManifestType == "DASH" && !liveDashFallbackDone) {
                tryAlternateLiveDashOrFallbackToHls(
                    details = details,
                    failingQuality = currentQuality,
                    reason = "${error.errorCodeName} httpCode=${httpCode ?: "n/a"}",
                    isStall = false
                )
                return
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

            // On stall while synthetic LIVE-DASH is active: rotate/refresh client before falling back to HLS.
            if (details.isLive && currentManifestType == "LIVE-DASH" && !liveDashFallbackDone) {
                Log.w(
                    LIVE_RELOAD_TAG,
                    "LIVE_STALL_WATCHDOG videoId=$mediaId posMs=$position bufMs=${player.bufferedPosition} " +
                        "liveOffsetMs=${player.currentLiveOffset.takeIf { it != C.TIME_UNSET } ?: -1L} " +
                        "quality=${selected?.label} client=${details.sourceClient}"
                )
                bufferingWatchdogJob = null
                tryRefreshOrRotateLiveAdaptiveOrFallbackToHls(
                    details = details,
                    failingQuality = selected,
                    reason = "buffering_stall",
                    isStall = true
                )
                return@launch
            }

            // Phase 4: On stall while live DASH is active:
            // First try stepping down 1 tier INSIDE DASH if locked to a higher track (e.g. 1440p60 -> 1080p60).
            // Only fall back to HLS (.m3u8) when no lower DASH tier remains.
            if (details.isLive && currentManifestType == "DASH" && !liveDashFallbackDone) {
                if (isManualLiveTrackLocked && lockedLiveTrackTier > 0) {
                    val lowerDashOption = state.availableQualityOptions
                        .filter { it.isAdaptiveTrack && it.id != ADAPTIVE_AUTO_ID && it.resolutionTier < lockedLiveTrackTier }
                        .sortedWith(compareByDescending<VideoQualityOption> { it.resolutionTier }.thenByDescending { it.fps })
                        .firstOrNull { it.id in adaptiveTrackOverrides }
                    if (lowerDashOption != null) {
                        bufferingWatchdogJob = null
                        Log.w(
                            QUALITY_TAG,
                            "LIVE DASH stall step-down: $lockedLiveTrackLabel -> ${lowerDashOption.label} (staying on DASH)"
                        )
                        showFallbackNotice("DASH chậm — đã hạ xuống ${lowerDashOption.label}")
                        switchQuality(lowerDashOption)
                        return@launch
                    }
                }
                bufferingWatchdogJob = null
                tryAlternateLiveDashOrFallbackToHls(
                    details = details,
                    failingQuality = selected,
                    reason = "buffering_stall",
                    isStall = true
                )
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

    private fun tryAlternateLiveDashOrFallbackToHls(
        details: VideoDetails,
        failingQuality: VideoQualityOption?,
        reason: String,
        isStall: Boolean
    ) {
        val urlClient = failingQuality?.url?.takeIf(String::isNotBlank)?.let { raw ->
            runCatching {
                val uri = Uri.parse(raw)
                uri.getQueryParameter("c") ?: uri.pathSegments.let { segs ->
                    val idx = segs.indexOfFirst { it.equals("c", ignoreCase = true) }
                    if (idx >= 0 && idx + 1 < segs.size) segs[idx + 1] else null
                }
            }.getOrNull()
        }
        val failingTag = failingQuality?.sourceTag?.takeIf { it.isNotBlank() }
            ?: details.sourceClient?.takeIf { it.isNotBlank() }
        val namespacedKey = buildNamespacedClientKey(failingTag, urlClient)
        if (namespacedKey != "UNKNOWN") {
            failedLiveDashClients.add(namespacedKey)
        }
        if (failingTag?.equals("NEWPIPE", ignoreCase = true) == true) {
            failedLiveDashClients.add("NEWPIPE")
        }

        if (liveDashClientRetryCount < MAX_LIVE_DASH_CLIENT_RETRIES) {
            val attempt = ++liveDashClientRetryCount
            val videoId = details.videoId
            val excludedSnapshot = failedLiveDashClients.toSet()
            Log.w(
                QUALITY_TAG,
                "LIVE DASH retry alternate client ($attempt/$MAX_LIVE_DASH_CLIENT_RETRIES) " +
                    "videoId=$videoId reason=$reason excluded=$excludedSnapshot"
            )
            liveDashRetryJob?.cancel()
            liveDashRetryJob = scope.launch {
                val altDash = streamRepository.probeAlternateLiveDash(
                    videoId = videoId,
                    excludedClients = excludedSnapshot
                )
                if (_uiState.value.currentVideo?.videoId != videoId) return@launch
                if (altDash != null) {
                    val currentDetails = _uiState.value.currentVideo ?: return@launch
                    val existingHls = currentDetails.qualityOptions.firstOrNull { it.id == "hls_auto" }
                        ?: currentDetails.hlsManifestUrl?.takeIf { it.isNotBlank() }?.let { url ->
                            VideoQualityOption(
                                id = "hls_auto", label = "Tự động", resolution = "Auto", height = 720, fps = 30,
                                codec = "HLS", url = url, isVideoOnly = false, bitrate = 0,
                                sourceTag = currentDetails.sourceClient ?: "unknown"
                            )
                        }
                    val mergedFallbacks = listOfNotNull(altDash, existingHls)
                    val updatedDetails = currentDetails.copy(
                        qualityOptions = mergedFallbacks,
                        dashManifestUrl = altDash.url,
                        sourceClient = altDash.sourceTag.ifBlank { currentDetails.sourceClient }
                    )
                    isManualLiveTrackLocked = false
                    lockedLiveTrackTier = 0
                    lockedLiveTrackLabel = ""
                    adaptiveTrackOverrides.clear()
                    _uiState.update {
                        it.copy(
                            currentVideo = updatedDetails,
                            selectedQuality = altDash,
                            availableQualityOptions = mergedFallbacks,
                            isLoading = true,
                            errorMessage = null
                        )
                    }
                    Log.d(
                        QUALITY_TAG,
                        "LIVE DASH switched to alternate client=${altDash.sourceTag} videoId=$videoId"
                    )
                    resetStabilityCountersAndStartCooldown("live_dash_alt_client")
                    applyStreamToPlayer(
                        details = updatedDetails,
                        quality = altDash,
                        audio = null,
                        positionMs = C.TIME_UNSET,
                        playWhenReady = true
                    )
                } else {
                    fallbackLiveDashToHls(
                        details = _uiState.value.currentVideo ?: details,
                        reason = reason,
                        isStall = isStall
                    )
                }
            }
            return
        }

        fallbackLiveDashToHls(details = details, reason = reason, isStall = isStall)
    }

    private fun buildSyntheticLiveMpdXml(
        details: VideoDetails,
        videoOption: VideoQualityOption,
        audioOption: AudioStreamOption,
        meta: LiveDashStreamMeta
    ): String {
        val segDurSec = meta.targetDurationSec.coerceIn(1, 10)
        val segDurMs = segDurSec * 1_000L
        val availabilityStartMs = meta.serverNowMs - meta.headSeq * segDurMs
        val availabilityStartTime = Instant.ofEpochMilli(availabilityStartMs).toString()
        val serverNowIso = Instant.ofEpochMilli(meta.serverNowMs).toString()
        val liveAvailableSec = (meta.headSeq * segDurSec).coerceAtLeast(30L)
        val dvrSec = if (meta.maxDvrDurationSec > 0L) {
            minOf(meta.maxDvrDurationSec, liveAvailableSec)
        } else {
            minOf(14_400L, liveAvailableSec)
        }
        val delaySec = (segDurSec * 6).coerceAtLeast(12)
        val minBufSec = (segDurSec * 2).coerceAtLeast(4)

        val videoMime = videoOption.mimeType.ifBlank {
            if (videoOption.codec.equals("VP9", ignoreCase = true)) "video/webm" else "video/mp4"
        }
        val videoCodecs = videoOption.codecs.ifBlank {
            when {
                videoOption.codec.equals("VP9", ignoreCase = true) -> "vp9"
                videoOption.codec.equals("AV1", ignoreCase = true) -> "av01.0.12M.08"
                else -> "avc1.4D402A"
            }
        }
        val videoWidth = videoOption.width.takeIf { it > 0 } ?: (videoOption.height * 16 / 9)
        val videoHeight = videoOption.height.coerceAtLeast(144)
        val videoFps = videoOption.fps.coerceAtLeast(30)
        val videoBandwidth = videoOption.bitrate.coerceAtLeast(500_000)
        val cleanVideoUrl = stripSqQueryParam(videoOption.url)
        val videoSep = if (cleanVideoUrl.contains("?")) "&amp;" else "?"
        val videoTemplate = escapeXmlDashTemplate(cleanVideoUrl) + "${videoSep}sq=\$Number\$"

        val audioMime = audioOption.mimeType.ifBlank { "audio/mp4" }
        val audioCodecs = audioOption.codec.ifBlank { "mp4a.40.2" }
        val audioSampleRate = if (audioOption.itag == 139) 22050 else 44100
        val audioBandwidth = audioOption.bitrate.coerceAtLeast(64_000)
        val cleanAudioUrl = stripSqQueryParam(audioOption.url)
        val audioSep = if (cleanAudioUrl.contains("?")) "&amp;" else "?"
        val audioTemplate = escapeXmlDashTemplate(cleanAudioUrl) + "${audioSep}sq=\$Number\$"

        return buildString(1_300) {
            append("""<?xml version="1.0" encoding="UTF-8"?>""")
            append(
                """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" """ +
                    """profiles="urn:mpeg:dash:profile:isoff-live:2011" """ +
                    """type="dynamic" """ +
                    """availabilityStartTime="$availabilityStartTime" """ +
                    """publishTime="$availabilityStartTime" """ +
                    """minimumUpdatePeriod="PT3600S" """ +
                    """timeShiftBufferDepth="PT${dvrSec}S" """ +
                    """suggestedPresentationDelay="PT${delaySec}S" """ +
                    """minBufferTime="PT${minBufSec}S">"""
            )
            append("""<Period id="0" start="PT0S">""")
            append("""<AdaptationSet id="0" contentType="video" mimeType="$videoMime" segmentAlignment="true" startWithSAP="1">""")
            append(
                """<Representation id="${videoOption.itag.takeIf { it > 0 } ?: 1}" """ +
                    """codecs="$videoCodecs" width="$videoWidth" height="$videoHeight" """ +
                    """frameRate="$videoFps" bandwidth="$videoBandwidth">"""
            )
            append("""<SegmentTemplate timescale="1000" duration="$segDurMs" startNumber="0" media="$videoTemplate"/>""")
            append("""</Representation></AdaptationSet>""")
            append("""<AdaptationSet id="1" contentType="audio" mimeType="$audioMime" segmentAlignment="true" startWithSAP="1">""")
            append(
                """<Representation id="${audioOption.itag.takeIf { it > 0 } ?: 140}" """ +
                    """codecs="$audioCodecs" audioSamplingRate="$audioSampleRate" bandwidth="$audioBandwidth">"""
            )
            append("""<SegmentTemplate timescale="1000" duration="$segDurMs" startNumber="0" media="$audioTemplate"/>""")
            append("""</Representation></AdaptationSet>""")
            append("""</Period>""")
            // Lock ExoPlayer's live edge directly to YouTube's server clock (immune to phone clock skew).
            append("""<UTCTiming schemeIdUri="urn:mpeg:dash:utc:direct:2014" value="$serverNowIso"/>""")
            append("""</MPD>""")
        }
    }

    private fun resetInlineRefreshState(videoId: String?) {
        synchronized(inlineRefreshLock) {
            freshUrlsByItag.clear()
            replacedEis.clear()
            inlineRefreshVideoId = videoId
            inlineRefreshActiveClient = null
            inlineRefreshHasReplacements = false
            lastInlineRefreshAtMs = 0L
            consecutiveInlineRefreshFailures = 0
        }
    }

    /**
     * Thread-safe, single-flight HTTP 403 `ei` refresher passed into `YouTubeOkHttpDataSource`.
     * When video + audio tracks both hit HTTP 403 simultaneously on the same expired `ei`,
     * only ONE `/youtubei/v1/player` request runs (~250–400ms); the other track reuses the
     * fresh URL instantly in 0ms. All subsequent chunks/segments rewrite to the fresh `ei`
     * before hitting the network, eliminating both reloads and freezes on LIVE and VOD.
     */
    private val streamUrlRefresher = object : YouTubeOkHttpDataSource.StreamUrlRefresher {
        override fun resolveLatestUri(originalUri: Uri, clientHint: String?): Uri? {
            if (!inlineRefreshHasReplacements) return null
            if (inlineRefreshVideoId != lastLoadedVideoId) return null
            val ei = extractUriParam(originalUri, "ei") ?: return null
            if (ei !in replacedEis) return null
            val itag = extractUriParam(originalUri, "itag")?.toIntOrNull() ?: return null
            val freshBase = freshUrlsByItag[itag] ?: return null
            return attachLiveSqIfPresent(freshBase, originalUri)
        }

        override fun refreshAfterHttp403(failingUri: Uri, clientHint: String?): Uri? {
            if (BuildConfig.DEBUG && _debugStats.value.simulateHttp403) return null
            val path = failingUri.path?.lowercase().orEmpty()
            if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return null
            if (!path.contains("videoplayback")) return null

            val details = _uiState.value.currentVideo ?: return null
            val videoId = details.videoId
            if (videoId.isBlank() || videoId != lastLoadedVideoId) return null
            val itag = extractUriParam(failingUri, "itag")?.toIntOrNull() ?: return null
            val oldEi = extractUriParam(failingUri, "ei")
            val isLive = details.isLive

            synchronized(inlineRefreshLock) {
                if (inlineRefreshVideoId != videoId) {
                    freshUrlsByItag.clear()
                    replacedEis.clear()
                    inlineRefreshVideoId = videoId
                    inlineRefreshActiveClient = null
                    inlineRefreshHasReplacements = false
                }
                // Fast path: the sibling track (audio or video) already refreshed this exact `ei`!
                if (oldEi != null && oldEi in replacedEis) {
                    freshUrlsByItag[itag]?.let { cached ->
                        Log.i(
                            LIVE_RELOAD_TAG,
                            "INLINE_403_CACHE_HIT videoId=$videoId itag=$itag oldEi=${oldEi.take(8)} " +
                                "sq=${extractUriParam(failingUri, "sq") ?: "-"}"
                        )
                        return attachLiveSqIfPresent(cached, failingUri)
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (lastInlineRefreshAtMs > 0L && now - lastInlineRefreshAtMs < MIN_INLINE_REFRESH_INTERVAL_MS) {
                    Log.w(
                        LIVE_RELOAD_TAG,
                        "INLINE_403_COOLDOWN videoId=$videoId itag=$itag elapsedMs=${now - lastInlineRefreshAtMs}"
                    )
                    return null
                }
                if (consecutiveInlineRefreshFailures >= MAX_CONSECUTIVE_INLINE_REFRESH_FAILURES) {
                    Log.w(
                        LIVE_RELOAD_TAG,
                        "INLINE_403_CAP_REACHED videoId=$videoId failures=$consecutiveInlineRefreshFailures"
                    )
                    return null
                }

                val startMs = SystemClock.elapsedRealtime()
                val preferredClient = inlineRefreshActiveClient
                    ?: clientHint
                    ?: details.sourceClient
                lastInlineRefreshAtMs = startMs
                val refreshed = streamRepository.refreshItagUrlsBlocking(
                    videoId = videoId,
                    preferredClient = preferredClient,
                    isLive = isLive
                )
                val tookMs = SystemClock.elapsedRealtime() - startMs
                val newClient = refreshed?.first
                val newUrlMap = refreshed?.second
                val newBaseUrl = newUrlMap?.get(itag)
                if (newClient != null && newUrlMap != null && !newBaseUrl.isNullOrBlank()) {
                    val newEi = runCatching { Uri.parse(newBaseUrl).getQueryParameter("ei") }.getOrNull()
                    if (newEi != null && newEi == oldEi) {
                        consecutiveInlineRefreshFailures++
                        Log.w(
                            LIVE_RELOAD_TAG,
                            "INLINE_403_SAME_EI videoId=$videoId client=$newClient itag=$itag ei=${newEi.take(8)} tookMs=$tookMs"
                        )
                        return null
                    }
                    freshUrlsByItag.putAll(newUrlMap)
                    if (oldEi != null) replacedEis.add(oldEi)
                    inlineRefreshActiveClient = newClient
                    inlineRefreshHasReplacements = true
                    consecutiveInlineRefreshFailures = 0
                    Log.i(
                        LIVE_RELOAD_TAG,
                        "INLINE_403_REFRESH_OK videoId=$videoId isLive=$isLive client=$newClient itag=$itag " +
                            "oldEi=${oldEi?.take(8) ?: "-"} newEi=${newEi?.take(8) ?: "-"} " +
                            "sq=${extractUriParam(failingUri, "sq") ?: "-"} urls=${newUrlMap.size} tookMs=$tookMs"
                    )
                    return attachLiveSqIfPresent(newBaseUrl, failingUri)
                }
                consecutiveInlineRefreshFailures++
                Log.w(
                    LIVE_RELOAD_TAG,
                    "INLINE_403_REFRESH_FAIL videoId=$videoId isLive=$isLive itag=$itag " +
                        "preferred=$preferredClient failures=$consecutiveInlineRefreshFailures tookMs=$tookMs"
                )
                return null
            }
        }
    }

    private fun extractUriParam(uri: Uri, key: String): String? {
        uri.getQueryParameter(key)?.takeIf { it.isNotBlank() }?.let { return it }
        val segments = uri.pathSegments
        for (i in 0 until segments.size - 1) {
            if (segments[i].equals(key, ignoreCase = true)) {
                return segments[i + 1].takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private fun attachLiveSqIfPresent(freshBaseUrl: String, originalUri: Uri): Uri {
        val sq = extractUriParam(originalUri, "sq") ?: return Uri.parse(freshBaseUrl)
        val clean = stripSqQueryParam(freshBaseUrl)
        return Uri.parse(clean).buildUpon().appendQueryParameter("sq", sq).build()
    }

    private fun stripSqQueryParam(url: String): String = runCatching {
        val uri = Uri.parse(url)
        if (uri.getQueryParameter("sq") == null) return@runCatching url
        val builder = uri.buildUpon().clearQuery()
        for (name in uri.queryParameterNames) {
            if (!name.equals("sq", ignoreCase = true)) {
                uri.getQueryParameters(name).forEach { value ->
                    builder.appendQueryParameter(name, value)
                }
            }
        }
        builder.build().toString()
    }.getOrDefault(url)

    private fun tryRefreshOrRotateLiveAdaptiveOrFallbackToHls(
        details: VideoDetails,
        failingQuality: VideoQualityOption?,
        reason: String,
        isStall: Boolean
    ) {
        val failingTag = failingQuality?.sourceTag?.takeIf { it.isNotBlank() }
            ?: details.liveDashMeta?.sourceClient?.takeIf { it.isNotBlank() }
            ?: details.sourceClient?.takeIf { it.isNotBlank() }
        val cleanClient = failingTag.orEmpty()
            .uppercase()
            .removePrefix("INNERTUBE:")
            .removePrefix("IT:")
            .removePrefix("NEWPIPE:")
        if (cleanClient.isNotBlank() && cleanClient != "UNKNOWN") {
            failedLiveAdaptiveClients.add("IT:$cleanClient")
            failedLiveAdaptiveClients.add(cleanClient)
        }

        if (liveAdaptiveFailoverCount < MAX_LIVE_ADAPTIVE_FAILOVERS) {
            val attempt = ++liveAdaptiveFailoverCount
            val videoId = details.videoId
            val desiredTier = failingQuality?.resolutionTier ?: 1440
            // Try remaining clients first; if all 3 already tried once, clear exclusion to allow fresh URL refresh.
            val excludedSnapshot = if (failedLiveAdaptiveClients.count { it.startsWith("IT:") } >= 3) {
                failedLiveAdaptiveClients.clear()
                emptySet()
            } else {
                failedLiveAdaptiveClients.toSet()
            }
            Log.w(
                QUALITY_TAG,
                "LIVE-DASH failover ($attempt/$MAX_LIVE_ADAPTIVE_FAILOVERS) videoId=$videoId " +
                    "from=$cleanClient tier=${desiredTier}p reason=$reason excluded=$excludedSnapshot"
            )
            Log.w(
                LIVE_RELOAD_TAG,
                "LIVE_FAILOVER attempt=$attempt/$MAX_LIVE_ADAPTIVE_FAILOVERS videoId=$videoId " +
                    "from=$cleanClient tier=${desiredTier}p reason=$reason"
            )
            liveDashRetryJob?.cancel()
            liveDashRetryJob = scope.launch {
                val settings = settingsManager.settings.value
                val refreshed = streamRepository.extractVerifiedLiveAdaptive(
                    videoId = videoId,
                    audioPreference = settings.audioQuality,
                    preferCompatibleH264 = currentPreferCompatibleH264,
                    excludedClients = excludedSnapshot,
                    fallbackHlsUrl = details.hlsManifestUrl,
                    fallbackDashUrl = details.dashManifestUrl
                )
                if (_uiState.value.currentVideo?.videoId != videoId) return@launch
                val refreshedAudio = refreshed?.bestAudioStream
                if (refreshed != null && refreshed.liveDashMeta != null && refreshedAudio != null) {
                    val refreshedMenu = buildCurrentMenuOptions(refreshed, allowHdr = false)
                    val target = refreshedMenu.firstOrNull { it.resolutionTier == desiredTier }
                        ?: refreshedMenu.firstOrNull { it.resolutionTier <= desiredTier }
                        ?: refreshedMenu.firstOrNull()
                    if (target != null) {
                        val mergedDetails = refreshed.copy(
                            title = refreshed.title.ifBlank { details.title },
                            channelName = refreshed.channelName.ifBlank { details.channelName },
                            channelUrl = refreshed.channelUrl.ifBlank { details.channelUrl },
                            channelAvatarUrl = refreshed.channelAvatarUrl.ifBlank { details.channelAvatarUrl },
                            thumbnailUrl = refreshed.thumbnailUrl.ifBlank { details.thumbnailUrl },
                            description = refreshed.description.ifBlank { details.description },
                            relatedVideos = refreshed.relatedVideos.ifEmpty { details.relatedVideos },
                            hlsManifestUrl = refreshed.hlsManifestUrl ?: details.hlsManifestUrl,
                            dashManifestUrl = refreshed.dashManifestUrl ?: details.dashManifestUrl
                        )
                        Log.d(
                            QUALITY_TAG,
                            "LIVE-DASH failover SUCCESS videoId=$videoId client=${refreshed.sourceClient} " +
                                "quality=${target.label} itag=${target.itag}"
                        )
                        resetStabilityCountersAndStartCooldown("live_dash_adaptive_failover")
                        _uiState.update {
                            it.copy(
                                currentVideo = mergedDetails,
                                selectedQuality = target,
                                availableQualityOptions = refreshedMenu,
                                isLoading = true,
                                errorMessage = null,
                                activeFormatIsHdr = target.isHdr
                            )
                        }
                        applyStreamToPlayer(
                            details = mergedDetails,
                            quality = target,
                            audio = refreshedAudio,
                            positionMs = C.TIME_UNSET,
                            playWhenReady = true
                        )
                        return@launch
                    }
                }
                fallbackLiveDashToHls(
                    details = _uiState.value.currentVideo ?: details,
                    reason = reason,
                    isStall = isStall
                )
            }
            return
        }

        fallbackLiveDashToHls(details = details, reason = reason, isStall = isStall)
    }

    private fun escapeXmlDashTemplate(url: String): String = url
        .replace("$", "$$")
        .replace("&", "&amp;")
        .replace("\"", "&quot;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun fallbackLiveDashToHls(
        details: VideoDetails,
        reason: String,
        isStall: Boolean
    ) {
        val hlsOption = details.qualityOptions.firstOrNull { it.id == "hls_auto" }
            ?: details.hlsManifestUrl?.takeIf { it.isNotBlank() }?.let { url ->
                VideoQualityOption(
                    id = "hls_auto", label = "Tự động", resolution = "Auto", height = 720, fps = 30,
                    codec = "HLS", url = url, isVideoOnly = false, bitrate = 0,
                    sourceTag = details.sourceClient ?: "unknown"
                )
            }
        if (hlsOption == null) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isPlaying = false,
                    errorMessage = "Không nạp được luồng trực tiếp DASH ($reason)."
                )
            }
            return
        }
        liveDashFallbackDone = true
        isManualLiveTrackLocked = false
        lockedLiveTrackTier = 0
        lockedLiveTrackLabel = ""
        adaptiveTrackOverrides.clear()
        Log.w(
            QUALITY_TAG,
            "LIVE FALLBACK DASH->HLS videoId=${details.videoId} reason=$reason failedClients=$failedLiveDashClients"
        )
        Log.e(
            LIVE_RELOAD_TAG,
            "LIVE_FALLBACK_HLS videoId=${details.videoId} reason=$reason failedClients=$failedLiveDashClients failedAdaptive=$failedLiveAdaptiveClients"
        )
        switchQualityInternal(
            target = hlsOption,
            updatedMenu = listOf(hlsOption),
            reason = if (isStall) "live_dash_stall_to_hls" else "live_dash_to_hls",
            notice = if (isStall) {
                "DASH chậm — đã chuyển sang HLS ổn định"
            } else {
                "Không nạp được DASH — đã chuyển sang HLS ổn định"
            }
        )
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
                val activeTrackFps = if (reportedFps <= 0) {
                    exoPlayer?.currentTracks?.groups
                        ?.asSequence()
                        ?.filter { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                        ?.flatMap { group ->
                            (0 until group.length)
                                .asSequence()
                                .filter { group.isTrackSelected(it) }
                                .map { group.getTrackFormat(it).frameRate }
                        }
                        ?.firstOrNull { it.isFinite() && it > 0f }
                        ?.roundToInt() ?: 0
                } else {
                    0
                }
                // Media3 container Format.frameRate is often UNSET (-1f) on WebM/VP9/AV1 adaptive streams;
                // fall back to active selected track fps, then matching selectedQuality fps.
                val resolvedFps = when {
                    reportedFps > 0 -> reportedFps
                    activeTrackFps > 0 -> activeTrackFps
                    nextSelected != null && nextSelected.resolutionTier == realTier && nextSelected.fps > 0 -> nextSelected.fps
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
            if (isManualLiveTrackLocked && format.width > 0 && format.height > 0) {
                val actualTier = VideoStreamRepository.inferResolutionTier(format.width, format.height)
                if (lockedLiveTrackTier > 0 && actualTier != lockedLiveTrackTier) {
                    Log.w(
                        QUALITY_TAG,
                        "LIVE DRIFT DETECTED locked=$lockedLiveTrackLabel(${lockedLiveTrackTier}p) " +
                            "actual=${format.width}x${format.height}@${format.frameRate} manifest=$currentManifestType"
                    )
                }
            }
            Log.d(
                QUALITY_TAG,
                "videoInput videoId=${video?.videoId} isLive=${video?.isLive} " +
                    "size=${format.width}x${format.height} fps=${format.frameRate} " +
                    "mime=${format.sampleMimeType} codecs=${format.codecs} " +
                    "bitrate=${format.bitrate.coerceAtLeast(0) / 1000}kbps " +
                    "colorInfo=[$colorStr] isHdr=$isHdr locked=$isManualLiveTrackLocked " +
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
                "downstreamVideo videoId=${_uiState.value.currentVideo?.videoId} manifest=$currentManifestType " +
                    "locked=$isManualLiveTrackLocked size=${format.width}x${format.height} fps=${format.frameRate} " +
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
                    Log.w(
                        LIVE_RELOAD_TAG,
                        "FRAME_DROP videoId=${_uiState.value.currentVideo?.videoId} dropped=$droppedFrames/${elapsedMs}ms " +
                            "ratio=${(dropRatio * 100).roundToInt()}% decoder=$currentDecoderName " +
                            "quality=${_uiState.value.selectedQuality?.label} streak=$consecutiveHighDropWindows/$DROPPED_FRAMES_CONSECUTIVE_WINDOWS"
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
            if (currentManifestType == "LIVE-DASH" || currentManifestType == "DASH") {
                val uri = loadEventInfo.uri
                Log.w(
                    LIVE_RELOAD_TAG,
                    "LOAD_ERR videoId=${_uiState.value.currentVideo?.videoId} manifest=$currentManifestType " +
                        "http=${httpCode ?: "n/a"} track=${mediaLoadData.trackType} " +
                        "itag=${uri.getQueryParameter("itag") ?: "-"} sq=${uri.getQueryParameter("sq") ?: "-"} " +
                        "err=${error.javaClass.simpleName}:${error.message}"
                )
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
        private const val LIVE_RELOAD_TAG = "CleanTuberLiveReload"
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
        private const val MAX_LIVE_DASH_CLIENT_RETRIES = 2
        private const val MAX_LIVE_ADAPTIVE_FAILOVERS = 3
        private const val MAX_LIVE_BEHIND_WINDOW_RETRIES = 2
        private const val MAX_SESSION_EXTRACTION_RETRIES = 6
        private const val MAX_429_RETRIES = 2
        private const val MAX_NETWORK_RETRIES = 3
        private const val REBUFFER_WINDOW_MS = 60_000L
        private const val REBUFFER_FALLBACK_THRESHOLD = 3
        private const val FALLBACK_COOLDOWN_MS = 18_000L
        private const val SEEK_DROP_GRACE_MS = 3_500L
        private const val DROPPED_FRAMES_RATIO_THRESHOLD = 0.10f
        private const val DROPPED_FRAMES_CONSECUTIVE_WINDOWS = 2
        private const val LIVE_EDGE_THRESHOLD_MS = 28_000L
        private const val LIVE_SPINNER_DEBOUNCE_MS = 700L
        private const val LIVE_FREEZE_TIMEOUT_MS = 6_000L
        private const val MIN_INLINE_REFRESH_INTERVAL_MS = 3_000L
        private const val MAX_CONSECUTIVE_INLINE_REFRESH_FAILURES = 3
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

    /** Verifies real HW decoder support for a Media3 Format (live DASH/HLS representations). */
    fun supportsFormatWithHardwareCheck(format: Format, isHdr: Boolean): Boolean {
        val mime = format.sampleMimeType?.takeIf { it.isNotBlank() } ?: run {
            val c = format.codecs.orEmpty().lowercase()
            when {
                c.contains("vp9") || c.contains("vp09") -> MimeTypes.VIDEO_VP9
                c.contains("av1") || c.contains("av01") -> MimeTypes.VIDEO_AV1
                c.contains("avc") || c.contains("h264") -> MimeTypes.VIDEO_H264
                else -> return codecPriority(format.sampleMimeType, format.codecs) >= 0
            }
        }
        val w = if (format.width > 0) format.width else (format.height.coerceAtLeast(0) * 16 / 9)
        val h = format.height.coerceAtLeast(0)
        val fps = format.frameRate.takeIf { it.isFinite() && it > 0f }?.toDouble() ?: 30.0
        if (w <= 0 || h <= 0) return false
        return when {
            mime.equals(MimeTypes.VIDEO_VP9, true) ->
                supportsHardwareVp9 && probeHardwareDecoder(mime, w, h, fps, require10BitHdr = isHdr)
            mime.equals(MimeTypes.VIDEO_AV1, true) ->
                supportsHardwareAv1 && probeHardwareDecoder(mime, w, h, fps, require10BitHdr = isHdr)
            isHdr -> false
            else -> true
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
            val normalizedFps = if (fps in 59.5..61.0) 60.0 else fps
            val sizeRateOk = videoCaps.areSizeAndRateSupported(width, height, normalizedFps) ||
                (normalizedFps >= 59.5 && videoCaps.areSizeAndRateSupported(width, height, 59.0))
            if (!sizeRateOk) return@any false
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

/**
 * In-memory DataSource serving a dynamically synthesized MPEG-DASH MPD manifest
 * for live YouTube streams backed by VISIONOS/IOS `adaptiveFormats` (`&sq=$Number$`).
 */
@OptIn(UnstableApi::class)
private class LiveManifestDataSource(
    private val mpdBytes: ByteArray
) : BaseDataSource(/* isNetwork = */ false) {

    class Factory(
        private val mpdBytes: ByteArray
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = LiveManifestDataSource(mpdBytes)
    }

    private var uri: Uri? = null
    private var readPosition = 0
    private var bytesRemaining = 0
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val start = dataSpec.position.coerceAtLeast(0L).toInt().coerceAtMost(mpdBytes.size)
        readPosition = start
        val available = mpdBytes.size - start
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(available.toLong(), dataSpec.length).toInt()
        } else {
            available
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0) return C.RESULT_END_OF_INPUT
        val toRead = minOf(length, bytesRemaining)
        System.arraycopy(mpdBytes, readPosition, buffer, offset, toRead)
        readPosition += toRead
        bytesRemaining -= toRead
        bytesTransferred(toRead)
        return toRead
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
