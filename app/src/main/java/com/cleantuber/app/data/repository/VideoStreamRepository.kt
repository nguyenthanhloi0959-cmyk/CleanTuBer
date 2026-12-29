package com.cleantuber.app.data.repository

import android.util.Log
import com.cleantuber.app.data.settings.AudioQualityPreference
import com.cleantuber.app.data.network.InnerTubeService
import com.cleantuber.app.player.VideoCodecSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

enum class HdrType {
    NONE,
    HDR10,
    HLG,
    HDR10_PLUS,
    UNKNOWN
}

data class VideoQualityOption(
    val id: String,
    val label: String,
    val resolution: String,
    val height: Int,
    val fps: Int,
    val codec: String,
    val url: String,
    val isVideoOnly: Boolean,
    val bitrate: Int,
    val isAdaptiveTrack: Boolean = false,
    val itag: Int = 0,
    val width: Int = 0,
    val mimeType: String = "",
    val codecs: String = "",
    val isHdr: Boolean = false,
    val hdrType: HdrType = HdrType.NONE,
    val colorTransfer: String = "",
    val colorPrimaries: String = "",
    val colorRange: String = "",
    val qualityLabel: String = "",
    val sourceTag: String = "",
    val targetDurationSec: Int = 2,
    val maxDvrDurationSec: Long = 0L
) {
    /** Canonical quality tier (handles ultrawide e.g. 3840x1600 -> 2160, 2560x1080 -> 1440). */
    val resolutionTier: Int
        get() = VideoStreamRepository.inferResolutionTier(width, height)

    /** Safe blacklist key: prefer itag, else full codec/profile/colorRange/HDR/size/fps signature. */
    val blacklistKey: String
        get() = if (itag > 0) {
            "itag:$itag"
        } else {
            "${codec.uppercase()}|${codecs.lowercase()}|${colorRange.uppercase()}|$hdrType|${width}x${height}@$fps"
        }

    /** Display label guaranteed to match HDR status and never leak raw keys like hd1440/large/tiny. */
    fun displayLabelWithHdr(effectiveHdr: Boolean = isHdr): String {
        if (id == "hls_auto" || id == "dash_auto" || id == "adaptive_auto") return "Tự động"
        return VideoStreamRepository.buildNormalizedQualityLabel(
            width = width,
            height = height,
            fps = fps,
            rawQualityLabel = qualityLabel.ifBlank { resolution },
            isHdr = effectiveHdr
        )
    }
}

data class AudioStreamOption(
    val url: String,
    val bitrate: Int,
    val codec: String,
    val mimeType: String,
    val itag: Int = 0
)

data class RelatedVideoItem(
    val id: String,
    val url: String,
    val title: String,
    val channelName: String,
    val thumbnailUrl: String,
    val durationSeconds: Long,
    val viewCount: Long,
    val isLive: Boolean = false,
    val isPremiere: Boolean = false,
    val channelAvatarUrl: String = "",
    val publishedTimeText: String = "",
    val publishedAtMillis: Long = 0L
)

data class LiveDashStreamMeta(
    val targetDurationSec: Int,
    val maxDvrDurationSec: Long,
    val headSeq: Long,
    val headTimeMs: Long,
    val serverNowMs: Long,
    val sourceClient: String
)

data class VideoDetails(
    val videoId: String,
    val videoUrl: String,
    val title: String,
    val channelName: String,
    val channelUrl: String,
    val channelAvatarUrl: String,
    val thumbnailUrl: String,
    val viewCount: Long,
    val durationSeconds: Long,
    val description: String,
    val isLive: Boolean,
    val qualityOptions: List<VideoQualityOption>,
    val audioCandidates: List<AudioStreamOption>,
    val bestAudioStream: AudioStreamOption?,
    val relatedVideos: List<RelatedVideoItem>,
    val sourceClient: String? = null,
    val isMadeForKids: Boolean = false,
    val rawVideoCandidates: List<VideoQualityOption> = emptyList(),
    val dashManifestUrl: String? = null,
    val hlsManifestUrl: String? = null,
    val liveDashMeta: LiveDashStreamMeta? = null
)

/**
 * Extracts real video/audio streams using NewPipeExtractor on Dispatchers.IO.
 * Optimized for smooth hardware decoding:
 * - Single clean standard per resolution (1080p down to 144p).
 * - Prioritizes AV1 > VP9 > H.264 only when backed by a hardware decoder.
 * - Prioritizes original-track AAC (M4A) audio over Opus for crisp, crackle-free sound.
 */
class VideoStreamRepository(private val innerTubeService: InnerTubeService? = null) {

    suspend fun getVideoDetails(
        videoUrl: String,
        audioPreference: AudioQualityPreference = AudioQualityPreference.HIGHER,
        preferAlternateClient: Boolean = false,
        excludedClients: Set<String> = emptySet(),
        preferCompatibleH264: Boolean = false
    ): VideoDetails = withContext(Dispatchers.IO) {
        val youtubeService = NewPipe.getService(YOUTUBE_SERVICE_ID)
        // Avoid retrying several equivalent YouTube URL forms: they trigger the same extractor
        // request and made a failed recommendation appear to load for a long time.
        val videoId = extractVideoId(videoUrl)
        if (preferAlternateClient && videoId.isNotBlank()) {
            val alternateClientResult = try {
                innerTubeService?.playerJsonWithClient(videoId, excludedClients)?.let { result ->
                    parseDirectPlayerResponse(result.json, videoId, audioPreference, result.clientName, preferCompatibleH264)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (kids: InnerTubeService.MadeForKidsException) {
                throw kids
            } catch (err: Exception) {
                Log.w(TAG, "Alternate client fallback failed videoId=$videoId excluded=$excludedClients: ${err.message}")
                null
            }
            if (alternateClientResult != null) return@withContext alternateClientResult
        }
        val candidateUrls = linkedSetOf(videoUrl)
        if (videoId.isNotBlank()) {
            candidateUrls += "https://www.youtube.com/watch?v=$videoId"
        }
        var resolvedInfo: StreamInfo? = null
        var lastExtractionError: Exception? = null
        for (candidate in candidateUrls) {
            try {
                resolvedInfo = withTimeout(NEWPIPE_TIMEOUT_MS) {
                    runInterruptible(Dispatchers.IO) {
                        StreamInfo.getInfo(youtubeService, candidate)
                    }
                }
                break
            } catch (timeout: TimeoutCancellationException) {
                Log.w(TAG, "NewPipe extraction timed out after ${NEWPIPE_TIMEOUT_MS}ms for videoId=$videoId")
                lastExtractionError = timeout
                break
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                lastExtractionError = error
                val errorChain = generateSequence(error as Throwable?) { it.cause }
                    .joinToString(" ") { "${it.javaClass.simpleName} ${it.message.orEmpty()}" }
                    .lowercase()
                Log.w(TAG, "NewPipe extraction failed for videoId=$videoId: $errorChain")
                val retryable = "unplayable" in errorChain ||
                    "contentnotavailableexception" in errorChain ||
                    "this video is not available" in errorChain ||
                    "login_required" in errorChain || "login required" in errorChain ||
                    "403" in errorChain || "forbidden" in errorChain ||
                    "timeout" in errorChain || "timed out" in errorChain ||
                    "null stream" in errorChain || "no streams" in errorChain
                if (!retryable) break
            }
        }
        val info = resolvedInfo ?: run {
            val fallback = try {
                if (videoId.isBlank()) null else innerTubeService?.playerJsonWithClient(videoId, excludedClients)?.let { result ->
                    parseDirectPlayerResponse(result.json, videoId, audioPreference, result.clientName, preferCompatibleH264)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (kids: InnerTubeService.MadeForKidsException) {
                throw kids
            } catch (err: Exception) {
                Log.w(TAG, "Direct InnerTube fallback failed for videoId=$videoId: ${err.message}")
                null
            }
            if (fallback != null) return@withContext fallback
            throw (lastExtractionError ?: IllegalStateException("Video không khả dụng."))
        }

        if (isStreamInfoMadeForKids(info)) {
            val resolvedId = info.id.orEmpty().ifBlank { videoId }
            throw InnerTubeService.MadeForKidsException(resolvedId, info.name.orEmpty())
        }

        val publishedTime = info.textualUploadDate.orEmpty()
        val isElapsedUpload = publishedTime.contains("trước", ignoreCase = true) ||
            publishedTime.contains("ago", ignoreCase = true) ||
            publishedTime.contains("streamed", ignoreCase = true) ||
            publishedTime.contains("đã phát trực tiếp", ignoreCase = true)
        val isLive = info.streamType == StreamType.LIVE_STREAM && info.duration <= 0L && !isElapsedUpload

        val videoOnlyOptions = info.videoOnlyStreams.orEmpty()
            .mapNotNull { it.toQualityOption(isVideoOnly = true, sourceTag = "NEWPIPE") }

        val muxedFallbackOptions = info.videoStreams.orEmpty()
            .mapNotNull { it.toQualityOption(isVideoOnly = false, sourceTag = "NEWPIPE") }

        val hlsFallback = info.hlsUrl?.takeIf {
            it.isNotBlank() && (it.startsWith("http://", true) || it.startsWith("https://", true))
        }?.let { url ->
            VideoQualityOption(
                id = "hls_auto",
                label = "Tự động",
                resolution = "Auto",
                height = 720,
                fps = 30,
                codec = "HLS",
                url = url,
                isVideoOnly = false,
                bitrate = 0,
                sourceTag = "NEWPIPE"
            )
        }

        val dashFallback = info.dashMpdUrl?.takeIf {
            it.isNotBlank() && (it.startsWith("http://", true) || it.startsWith("https://", true))
        }?.let { url ->
            VideoQualityOption(
                id = "dash_auto",
                label = "Tự động",
                resolution = "Auto",
                height = 720,
                fps = 30,
                codec = "DASH",
                url = url,
                isVideoOnly = false,
                bitrate = 0,
                sourceTag = "NEWPIPE"
            )
        }

        // Phase 4: Put DASH (.mpd) FIRST for livestreams so 1440p60 representations can be unlocked;
        // keep HLS (.m3u8) right behind as a seamless fallback when DASH is blocked by PO Token/SABR/403.
        val manifestFallbacks = listOfNotNull(dashFallback, hlsFallback)
        val allCandidates = (videoOnlyOptions + muxedFallbackOptions)
        logHighResCandidates(
            videoId = info.id.orEmpty().ifBlank { videoId },
            source = "NEWPIPE",
            candidates = allCandidates
        )
        // Phase 2: unlock up to 2160p60 (no hard 1080p cap); default menu is 1 SDR row per tier.
        // PlayerManager rebuilds menu dynamically with live Display HDR + HW 10-bit + settings + blacklist.
        val singleStandardQualities = buildTierMenuOptions(
            rawCandidates = allCandidates,
            allowHdr = false,
            displaySupportsHdr = false,
            preferCompatibleH264 = preferCompatibleH264,
            blacklistedKeys = emptySet()
        ).ifEmpty { manifestFallbacks }

        // Extract related items before live adaptive return so live streams retain channel avatar & metadata.
        val extractedRelatedFromInfo = info.relatedItems.orEmpty()
            .filterIsInstance<StreamInfoItem>()
            .filter { !it.url.isNullOrBlank() }
            .map { item ->
                val safeUrl = item.url.orEmpty()
                RelatedVideoItem(
                    id = extractVideoId(safeUrl),
                    url = safeUrl,
                    title = item.name.orEmpty(),
                    channelName = item.uploaderName.orEmpty(),
                    thumbnailUrl = item.thumbnails.orEmpty().maxByOrNull { it.width }?.url.orEmpty(),
                    durationSeconds = item.duration,
                    viewCount = item.viewCount,
                    channelAvatarUrl = item.uploaderAvatars.orEmpty().maxByOrNull { it.width }?.url.orEmpty(),
                    publishedTimeText = YouTubeFeedRepository.formatPublishedTime(
                        item.textualUploadDate.orEmpty(),
                        YouTubeFeedRepository.parsePublishedAtMillis(item.textualUploadDate.orEmpty())
                    ),
                    publishedAtMillis = YouTubeFeedRepository.parsePublishedAtMillis(item.textualUploadDate.orEmpty()),
                    isLive = item.streamType == StreamType.LIVE_STREAM && item.duration <= 0L &&
                        !item.textualUploadDate.orEmpty().let { date ->
                            date.contains("trước", ignoreCase = true) || date.contains("ago", ignoreCase = true) ||
                                date.contains("streamed", ignoreCase = true) || date.contains("đã phát trực tiếp", ignoreCase = true)
                        },
                    isPremiere = item.duration <= 0L && item.streamType.name.contains("UPCOMING", ignoreCase = true) &&
                        !item.textualUploadDate.orEmpty().let { date ->
                            date.contains("trước", ignoreCase = true) || date.contains("ago", ignoreCase = true) ||
                                date.contains("streamed", ignoreCase = true) || date.contains("đã phát trực tiếp", ignoreCase = true)
                        }
                )
            }
            .distinctBy { it.id.ifBlank { it.url } }

        // Live streams: prefer IOS/ANDROID direct adaptiveFormats (supports 1440p60/2160p60
        // immediately from frame 0, just like VOD) while preserving NewPipe's channel avatar & metadata.
        if (isLive && videoId.isNotBlank() && innerTubeService != null) {
            val liveAdaptive = extractVerifiedLiveAdaptive(
                videoId = videoId,
                audioPreference = audioPreference,
                preferCompatibleH264 = preferCompatibleH264,
                excludedClients = excludedClients,
                fallbackHlsUrl = hlsFallback?.url,
                fallbackDashUrl = dashFallback?.url
            )
            if (liveAdaptive != null) {
                return@withContext liveAdaptive.copy(
                    title = liveAdaptive.title.ifBlank { info.name.orEmpty() },
                    channelName = liveAdaptive.channelName.ifBlank { info.uploaderName.orEmpty() },
                    channelUrl = liveAdaptive.channelUrl.ifBlank { info.uploaderUrl.orEmpty() },
                    channelAvatarUrl = liveAdaptive.channelAvatarUrl.ifBlank {
                        info.uploaderAvatars.orEmpty().maxByOrNull { it.width }?.url.orEmpty()
                    },
                    thumbnailUrl = liveAdaptive.thumbnailUrl.ifBlank {
                        info.thumbnails.orEmpty().maxByOrNull { it.width }?.url.orEmpty()
                    },
                    viewCount = liveAdaptive.viewCount.takeIf { it > 0L } ?: info.viewCount,
                    description = liveAdaptive.description.ifBlank { info.description?.content.orEmpty() },
                    relatedVideos = liveAdaptive.relatedVideos.ifEmpty { extractedRelatedFromInfo }
                )
            }
        }

        val needsLiveDashProbe = isLive && dashFallback == null
        val needsPostLiveDirectCheck = !isLive &&
            info.duration > 7_200L &&
            singleStandardQualities.isNotEmpty() &&
            singleStandardQualities.all { it.id == "hls_auto" || it.id == "dash_auto" }

        if ((singleStandardQualities.isEmpty() || needsPostLiveDirectCheck || needsLiveDashProbe) &&
            videoId.isNotBlank() && innerTubeService != null
        ) {
            val directFallback = try {
                val result = if (needsLiveDashProbe) {
                    innerTubeService.probeLiveDashManifest(videoId, excludedClients)
                } else {
                    innerTubeService.playerJsonWithClient(videoId, excludedClients)
                }
                parseDirectPlayerResponse(result.json, videoId, audioPreference, result.clientName, preferCompatibleH264)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (kids: InnerTubeService.MadeForKidsException) {
                throw kids
            } catch (err: Exception) {
                Log.w(TAG, "Direct fallback for empty/post-live/live-dash stream videoId=$videoId: ${err.message}")
                null
            }
            if (directFallback != null) {
                val directHasDash = !directFallback.dashManifestUrl.isNullOrBlank()
                if (needsLiveDashProbe && directHasDash) {
                    val mergedHls = directFallback.hlsManifestUrl ?: hlsFallback?.url
                    val rawSrc = directFallback.sourceClient?.trim().orEmpty().ifBlank { "UNKNOWN" }
                    val dashClientTag = if (rawSrc.startsWith("IT:") || rawSrc == "NEWPIPE") rawSrc else "IT:$rawSrc"
                    val mergedFallbacks = buildList {
                        add(
                            VideoQualityOption(
                                id = "dash_auto", label = "Tự động", resolution = "Auto", height = 720, fps = 30,
                                codec = "DASH", url = directFallback.dashManifestUrl!!, isVideoOnly = false, bitrate = 0,
                                sourceTag = dashClientTag
                            )
                        )
                        if (!mergedHls.isNullOrBlank()) {
                            add(
                                VideoQualityOption(
                                    id = "hls_auto", label = "Tự động", resolution = "Auto", height = 720, fps = 30,
                                    codec = "HLS", url = mergedHls, isVideoOnly = false, bitrate = 0,
                                    sourceTag = dashClientTag
                                )
                            )
                        }
                    }
                    Log.d(TAG, "Phase4 live DASH probe SUCCESS videoId=$videoId sourceClient=$dashClientTag hls=${!mergedHls.isNullOrBlank()}")
                    return@withContext directFallback.copy(
                        qualityOptions = mergedFallbacks,
                        hlsManifestUrl = mergedHls,
                        sourceClient = dashClientTag
                    )
                }
                if (singleStandardQualities.isEmpty() ||
                    directFallback.qualityOptions.any { it.id != "hls_auto" && it.id != "dash_auto" }
                ) {
                    return@withContext directFallback
                }
            }
        }

        val audioCandidates = buildAudioCandidates(info.audioStreams.orEmpty(), audioPreference)
        val extractedRelated = extractedRelatedFromInfo
        VideoDetails(
            videoId = info.id.orEmpty().ifBlank { extractVideoId(videoUrl) },
            videoUrl = info.url.orEmpty().ifBlank { videoUrl },
            title = info.name.orEmpty(),
            channelName = info.uploaderName.orEmpty(),
            channelUrl = info.uploaderUrl.orEmpty(),
            channelAvatarUrl = info.uploaderAvatars.orEmpty().maxByOrNull { it.width }?.url.orEmpty(),
            thumbnailUrl = info.thumbnails.orEmpty().maxByOrNull { it.width }?.url.orEmpty(),
            viewCount = info.viewCount,
            durationSeconds = info.duration,
            description = info.description?.content.orEmpty(),
            isLive = isLive,
            qualityOptions = if (isLive && manifestFallbacks.isNotEmpty()) manifestFallbacks else singleStandardQualities,
            audioCandidates = audioCandidates,
            bestAudioStream = audioCandidates.firstOrNull(),
            // Keep playback extraction independent from the optional recommendations request.
            // The manager fills/enriches this list asynchronously after prepare() is underway.
            relatedVideos = extractedRelated,
            sourceClient = "NEWPIPE",
            rawVideoCandidates = allCandidates,
            dashManifestUrl = dashFallback?.url,
            hlsManifestUrl = hlsFallback?.url
        )
    }

    /**
     * Extracts live `adaptiveFormats` (IOS -> ANDROID -> VISIONOS), verifies `&sq=<head-2>`
     * on BOTH audio and top video (so 403 clients are skipped immediately before playback!),
     * and returns full tier options (up to 1440p60 / 2160p60) ready from frame 0.
     */
    suspend fun extractVerifiedLiveAdaptive(
        videoId: String,
        audioPreference: AudioQualityPreference,
        preferCompatibleH264: Boolean = false,
        excludedClients: Set<String> = emptySet(),
        fallbackHlsUrl: String? = null,
        fallbackDashUrl: String? = null
    ): VideoDetails? = withContext(Dispatchers.IO) {
        if (videoId.isBlank() || innerTubeService == null) return@withContext null
        val localExcluded = excludedClients.map { it.uppercase() }.toMutableSet()
        for (attempt in 0 until 3) {
            val apiResult = try {
                innerTubeService.probeLiveAdaptiveFormats(videoId, localExcluded)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (kids: InnerTubeService.MadeForKidsException) {
                throw kids
            } catch (err: Exception) {
                Log.w(TAG, "Live adaptive extraction stopped videoId=$videoId attempt=$attempt: ${err.message}")
                return@withContext null
            }
            val clientTag = "IT:${apiResult.clientName}"
            val parsed = parseDirectPlayerResponse(
                root = apiResult.json,
                videoId = videoId,
                audioPreference = audioPreference,
                sourceClient = apiResult.clientName,
                preferCompatibleH264 = preferCompatibleH264,
                keepLiveAdaptiveDiscrete = true
            )
            val bestAudio = parsed?.bestAudioStream
            val topVideo = parsed?.qualityOptions?.firstOrNull { it.isVideoOnly }
                ?: parsed?.rawVideoCandidates?.firstOrNull()
            val hasVideo = parsed?.rawVideoCandidates?.isNotEmpty() == true
            if (parsed != null && bestAudio != null && hasVideo) {
                val headInfo = innerTubeService.probeLiveHeadInfo(
                    url = bestAudio.url,
                    clientName = apiResult.clientName,
                    videoUrlToVerify = topVideo?.url
                )
                if (headInfo != null && headInfo.headSeq > 0L) {
                    val sampleVideo = parsed.rawVideoCandidates.firstOrNull()
                    val targetDur = (sampleVideo?.targetDurationSec ?: 2).coerceIn(1, 10)
                    val maxDvr = sampleVideo?.maxDvrDurationSec ?: 0L
                    val meta = LiveDashStreamMeta(
                        targetDurationSec = targetDur,
                        maxDvrDurationSec = maxDvr,
                        headSeq = headInfo.headSeq,
                        headTimeMs = headInfo.headTimeMs,
                        serverNowMs = headInfo.serverNowMs,
                        sourceClient = clientTag
                    )
                    val mergedHls = parsed.hlsManifestUrl ?: fallbackHlsUrl
                    val mergedDash = parsed.dashManifestUrl ?: fallbackDashUrl
                    Log.d(
                        TAG,
                        "LIVE_ADAPTIVE SUCCESS videoId=$videoId client=$clientTag " +
                            "tiers=${parsed.qualityOptions.joinToString(",") { it.label }} " +
                            "headSeq=${headInfo.headSeq} targetDur=${targetDur}s maxDvr=${maxDvr}s"
                    )
                    return@withContext parsed.copy(
                        hlsManifestUrl = mergedHls,
                        dashManifestUrl = mergedDash,
                        sourceClient = clientTag,
                        liveDashMeta = meta
                    )
                }
            }
            Log.w(TAG, "LIVE_ADAPTIVE client=$clientTag failed head probe (likely 403); trying next client")
            localExcluded.add(clientTag.uppercase())
            localExcluded.add(apiResult.clientName.uppercase())
        }
        null
    }

    /**
     * Synchronous single-flight helper for `YouTubeOkHttpDataSource` inline HTTP 403 `ei` refresh.
     * Returns `(clientName, itag -> freshUrl)` or null if unavailable.
     */
    fun refreshItagUrlsBlocking(
        videoId: String,
        preferredClient: String?,
        isLive: Boolean
    ): Pair<String, Map<Int, String>>? =
        innerTubeService?.refreshItagUrlsBlocking(videoId, preferredClient, isLive)

    /**
     * Probes alternate InnerTube clients strictly for a live DASH (.mpd) manifest
     * when the current DASH client failed (403/PO Token/parse error/stall).
     */
    suspend fun probeAlternateLiveDash(
        videoId: String,
        excludedClients: Set<String>
    ): VideoQualityOption? = withContext(Dispatchers.IO) {
        if (videoId.isBlank() || innerTubeService == null) return@withContext null
        try {
            val result = innerTubeService.probeLiveDashManifest(videoId, excludedClients)
            val streaming = result.json.optJSONObject("streamingData") ?: return@withContext null
            val dashUrl = streaming.optString("dashManifestUrl")
                .takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?: return@withContext null
            val clientTag = "IT:${result.clientName}"
            if (clientTag.uppercase() in excludedClients.map { it.uppercase() }) {
                return@withContext null
            }
            Log.d(TAG, "Alternate live DASH probe SUCCESS videoId=$videoId sourceClient=$clientTag")
            VideoQualityOption(
                id = "dash_auto",
                label = "Tự động",
                resolution = "Auto",
                height = 720,
                fps = 30,
                codec = "DASH",
                url = dashUrl,
                isVideoOnly = false,
                bitrate = 0,
                sourceTag = clientTag
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            Log.w(TAG, "Alternate live DASH probe failed videoId=$videoId excluded=$excludedClients: ${err.message}")
            null
        }
    }

    suspend fun loadRelatedVideos(
        videoId: String,
        fallback: List<RelatedVideoItem> = emptyList()
    ): List<RelatedVideoItem> = withContext(Dispatchers.IO) {
        if (videoId.isBlank() || innerTubeService == null) return@withContext fallback
        try {
            val extractedById = fallback.associateBy { it.id }
            val parsed = parseNextRelatedVideos(innerTubeService.nextJson(videoId)).map { next ->
                val extracted = extractedById[next.id]
                next.copy(
                    channelName = next.channelName.ifBlank { extracted?.channelName.orEmpty() },
                    channelAvatarUrl = next.channelAvatarUrl.ifBlank { extracted?.channelAvatarUrl.orEmpty() },
                    viewCount = next.viewCount.takeIf { it > 0L } ?: extracted?.viewCount ?: 0L,
                    durationSeconds = next.durationSeconds.takeIf { it > 0L } ?: extracted?.durationSeconds ?: 0L,
                    publishedTimeText = next.publishedTimeText.ifBlank { extracted?.publishedTimeText.orEmpty() },
                    publishedAtMillis = next.publishedAtMillis.takeIf { it > 0L } ?: extracted?.publishedAtMillis ?: 0L
                )
            }
            (parsed + fallback).asSequence()
                .filter { it.id.isNotBlank() && it.title.isNotBlank() && !it.url.contains("/shorts/", ignoreCase = true) }
                .distinctBy { it.id }
                .toList()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            fallback
        }
    }

    private fun parseNextRelatedVideos(root: org.json.JSONObject): List<RelatedVideoItem> {
        val result = mutableListOf<RelatedVideoItem>()
        fun visit(node: Any?) {
            when (node) {
                is org.json.JSONObject -> {
                    for (key in listOf("videoRenderer", "compactVideoRenderer", "gridVideoRenderer", "lockupViewModel")) {
                        val renderer = node.optJSONObject(key) ?: continue
                        val type = renderer.optString("contentType")
                        if (key == "lockupViewModel" && type.isNotBlank() && type != "LOCKUP_CONTENT_TYPE_VIDEO") continue
                        val id = renderer.optString("videoId").ifBlank { renderer.optString("contentId") }
                        if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) continue
                        if (findJsonObject(renderer, "reelWatchEndpoint") != null ||
                            jsonText(renderer.opt("url")).contains("/shorts/", ignoreCase = true) ||
                            renderer.optJSONObject("navigationEndpoint")?.has("reelWatchEndpoint") == true
                        ) continue
                        val title = jsonText(renderer.opt("title"))
                            .ifBlank { jsonText(renderer.opt("headline")) }
                            .ifBlank { findJsonObject(renderer, "lockupMetadataViewModel")?.let { jsonText(findJsonObject(it, "title")) }.orEmpty() }
                        if (title.isBlank()) continue
                        val lockupMetadata = findJsonObject(renderer, "lockupMetadataViewModel")
                        val metadataParts = jsonText(lockupMetadata?.opt("metadata")).split(" • ").map(String::trim)
                            .filter(String::isNotBlank)
                        val owner = jsonText(renderer.opt("ownerText"))
                            .ifBlank { jsonText(renderer.opt("shortBylineText")) }
                            .ifBlank { jsonText(renderer.opt("longBylineText")) }
                            .ifBlank {
                                metadataParts.firstOrNull { part ->
                                    !part.contains(Regex("view|lượt xem|đang xem|watching", RegexOption.IGNORE_CASE)) &&
                                        !part.contains(Regex("ago|trước|streamed|phát trực tiếp", RegexOption.IGNORE_CASE))
                                }.orEmpty()
                            }
                        val thumb = findJsonObject(renderer, "thumbnail")?.let(::jsonThumbnail).orEmpty()
                            .ifBlank { "https://i.ytimg.com/vi/$id/hqdefault.jpg" }
                        val avatar = relatedAvatar(renderer)
                        val views = jsonText(renderer.opt("shortViewCountText"))
                            .ifBlank { jsonText(renderer.opt("viewCountText")) }
                            .ifBlank { jsonText(findJsonObject(renderer, "videoInfo")) }
                            .ifBlank { metadataParts.firstOrNull { it.contains(Regex("[0-9]")) && it.contains(Regex("view|lượt xem|đang xem|watching", RegexOption.IGNORE_CASE)) }.orEmpty() }
                        val publishedRaw = jsonText(renderer.opt("publishedTimeText"))
                            .ifBlank { metadataParts.firstOrNull { it.contains(Regex("\\d+\\s*(giây|phút|giờ|ngày|tuần|tháng|năm|seconds?|minutes?|hours?|days?|weeks?|months?|years?)", RegexOption.IGNORE_CASE)) }.orEmpty() }
                        val publishedAt = YouTubeFeedRepository.parsePublishedAtMillis(publishedRaw)
                        val published = YouTubeFeedRepository.formatPublishedTime(publishedRaw, publishedAt)
                        val durationText = extractRelatedDurationText(renderer)
                        val durationSeconds = parseDurationSeconds(durationText)
                            .takeIf { it > 0L }
                            ?: renderer.optString("lengthSeconds").toLongOrNull()
                            ?: 0L
                        val status = findJsonObject(renderer, "thumbnailOverlayTimeStatusRenderer")
                        val statusText = jsonText(status?.opt("text"))
                        val elapsed = publishedRaw.contains("ago", true) || publishedRaw.contains("trước", true) ||
                            publishedRaw.contains("streamed", true) || publishedRaw.contains("đã phát trực tiếp", true)
                        val activeLive = !elapsed && !durationText.matches(Regex("\\d{1,3}:\\d{2}(?::\\d{2})?")) &&
                            (status?.optString("style") == "LIVE" || statusText.contains("LIVE", true) ||
                                views.contains("đang xem", true) || views.contains("watching", true))
                        result += RelatedVideoItem(
                            id = id,
                            url = "https://www.youtube.com/watch?v=$id",
                            title = title,
                            channelName = owner,
                            thumbnailUrl = thumb,
                            durationSeconds = durationSeconds,
                            viewCount = parseHumanViewCount(views),
                            isLive = activeLive,
                            channelAvatarUrl = avatar,
                            publishedTimeText = published,
                            publishedAtMillis = publishedAt
                        )
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) visit(node.opt(keys.next()))
                }
                is org.json.JSONArray -> for (index in 0 until node.length()) visit(node.opt(index))
            }
        }
        visit(root)
        return result.distinctBy { it.id }
    }

    private fun relatedAvatar(renderer: org.json.JSONObject): String {
        val channelThumb = sequenceOf(
            "channelThumbnailWithLinkRenderer",
            "channelThumbnailRenderer",
            "channelThumbnail",
            "channelThumbnailSupportedRenderers"
        ).mapNotNull { findJsonObject(renderer, it) }.firstOrNull()
        return channelThumb?.let {
            findJsonObject(it, "thumbnail")?.let(::jsonThumbnail)
                ?: findJsonObject(it, "image")?.let(::jsonThumbnail)
        }
            .orEmpty()
            .ifBlank {
                findJsonObject(renderer, "decoratedAvatarViewModel")
                    ?.let { findJsonObject(it, "avatarViewModel") ?: findJsonObject(it, "avatar") }
                    ?.let { findJsonObject(it, "image")?.let(::jsonThumbnail).orEmpty() }.orEmpty()
            }
            .ifBlank {
                findJsonObject(renderer, "avatarViewModel")
                    ?.let { findJsonObject(it, "image")?.let(::jsonThumbnail).orEmpty() }.orEmpty()
            }
    }

    private fun findJsonObject(root: Any?, key: String): org.json.JSONObject? = when (root) {
        is org.json.JSONObject -> root.optJSONObject(key)
            ?: root.keys().asSequence().mapNotNull { findJsonObject(root.opt(it), key) }.firstOrNull()
        is org.json.JSONArray -> (0 until root.length()).asSequence().mapNotNull { findJsonObject(root.opt(it), key) }.firstOrNull()
        else -> null
    }

    private fun jsonText(value: Any?): String = when (value) {
        is String -> value
        is org.json.JSONObject -> value.optString("simpleText").takeIf(String::isNotBlank)
            ?: value.optJSONArray("runs")?.let { runs ->
                (0 until runs.length()).joinToString("") { index -> jsonText(runs.optJSONObject(index)?.opt("text")) }
            }?.takeIf(String::isNotBlank)
            ?: listOf(
                "content", "text", "metadataParts", "metadataRows", "metadata",
                "contentMetadataViewModel", "metadataPart", "metadataRow", "accessibilityData",
                "label", "title"
            ).asSequence()
                .mapNotNull { key -> value.opt(key)?.let(::jsonText)?.takeIf(String::isNotBlank) }
                .distinct()
                .joinToString(" • ")
        is org.json.JSONArray -> (0 until value.length()).map { jsonText(value.opt(it)) }
            .filter(String::isNotBlank).joinToString(" • ")
        else -> ""
    }

    private fun jsonThumbnail(image: org.json.JSONObject): String {
        val candidates = image.optJSONArray("thumbnails") ?: image.optJSONArray("sources")
        val url = candidates?.let { array ->
            (array.length() - 1 downTo 0).firstNotNullOfOrNull { array.optJSONObject(it)?.optString("url")?.takeIf(String::isNotBlank) }
        }.orEmpty()
        return if (url.startsWith("//")) "https:$url" else url
    }

    private fun parseDurationSeconds(text: String): Long {
        val trimmed = text.trim()
        if (!trimmed.matches(Regex("\\d+:\\d{2}(?::\\d{2})?"))) return 0L
        val parts = trimmed.split(':').mapNotNull(String::toLongOrNull)
        if (parts.isEmpty()) return 0L
        return parts.fold(0L) { total, part -> total * 60L + part }
    }

    private fun extractRelatedDurationText(renderer: org.json.JSONObject): String {
        val timestampRe = Regex("\\d+:\\d{2}(?::\\d{2})?")
        jsonText(renderer.opt("lengthText")).trim().takeIf { timestampRe.matches(it) }?.let { return it }
        renderer.optString("lengthSeconds").toLongOrNull()?.takeIf { it > 0L }?.let {
            return YouTubeFeedRepository.formatDuration(it)
        }
        fun findBadgeDuration(node: Any?): String? = when (node) {
            is org.json.JSONObject -> {
                node.optJSONObject("thumbnailOverlayTimeStatusRenderer")?.let { status ->
                    val text = jsonText(status.opt("text")).trim()
                    if (timestampRe.matches(text)) return text
                }
                node.optJSONObject("thumbnailBadgeViewModel")?.let { badge ->
                    val text = jsonText(badge.opt("text")).trim()
                    if (timestampRe.matches(text)) return text
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    findBadgeDuration(node.opt(keys.next()))?.let { return it }
                }
                null
            }
            is org.json.JSONArray -> {
                for (index in 0 until node.length()) {
                    findBadgeDuration(node.opt(index))?.let { return it }
                }
                null
            }
            else -> null
        }
        findBadgeDuration(renderer.opt("contentImage"))?.let { return it }
        findBadgeDuration(renderer.opt("thumbnailOverlays"))?.let { return it }
        findBadgeDuration(renderer)?.let { return it }

        val labels = mutableListOf<String>()
        fun collectLabels(node: Any?) {
            when (node) {
                is org.json.JSONObject -> {
                    node.optJSONObject("accessibilityData")?.optString("label")
                        ?.takeIf(String::isNotBlank)?.let(labels::add)
                    node.optJSONObject("accessibilityContext")?.optString("label")
                        ?.takeIf(String::isNotBlank)?.let(labels::add)
                    val keys = node.keys()
                    while (keys.hasNext()) collectLabels(node.opt(keys.next()))
                }
                is org.json.JSONArray -> for (index in 0 until node.length()) collectLabels(node.opt(index))
            }
        }
        collectLabels(renderer)
        val hoursRe = Regex("(\\d+)\\s*(?:giờ|hours?|hrs?)", RegexOption.IGNORE_CASE)
        val minsRe = Regex("(\\d+)\\s*(?:phút|minutes?|mins?)", RegexOption.IGNORE_CASE)
        val secsRe = Regex("(\\d+)\\s*(?:giây|seconds?|secs?)", RegexOption.IGNORE_CASE)
        for (label in labels) {
            val h = hoursRe.find(label)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val m = minsRe.find(label)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val s = secsRe.find(label)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val total = h * 3_600L + m * 60L + s
            if (total > 0L) return YouTubeFeedRepository.formatDuration(total)
        }
        return ""
    }

    private fun parseHumanViewCount(text: String): Long {
        val match = Regex(
            "([0-9]+(?:[.,][0-9]+)*)\\s*(N|Tr|T|K|M|B|nghìn|ngàn|triệu|tỷ|thousand|million|billion)?",
            RegexOption.IGNORE_CASE
        ).find(text) ?: return 0L
        val rawAmount = match.groupValues[1]
        val suffix = match.groupValues[2].lowercase()
        val normalizedAmount = when {
            suffix.isBlank() -> rawAmount.filter { it.isDigit() }
            rawAmount.contains(',') && rawAmount.contains('.') -> {
                if (rawAmount.lastIndexOf(',') > rawAmount.lastIndexOf('.')) {
                    rawAmount.replace(".", "").replace(',', '.')
                } else {
                    rawAmount.replace(",", "")
                }
            }
            rawAmount.contains(',') -> rawAmount.replace(',', '.')
            else -> rawAmount
        }
        val amount = normalizedAmount.toDoubleOrNull() ?: return 0L
        val multiplier = when (suffix) {
            "n", "k", "nghìn", "ngàn", "thousand" -> 1_000.0
            "tr", "m", "triệu", "million" -> 1_000_000.0
            "t", "b", "tỷ", "billion" -> 1_000_000_000.0
            else -> 1.0
        }
        return (amount * multiplier).toLong().coerceAtLeast(0L)
    }

    private fun parseDirectPlayerResponse(
        root: org.json.JSONObject,
        videoId: String,
        audioPreference: AudioQualityPreference,
        sourceClient: String? = null,
        preferCompatibleH264: Boolean = false,
        keepLiveAdaptiveDiscrete: Boolean = false
    ): VideoDetails? {
        val videoDetails = root.optJSONObject("videoDetails") ?: return null
        if (InnerTubeService.isMadeForKidsResponse(root)) {
            val resolvedId = videoDetails.optString("videoId").takeIf(String::isNotBlank) ?: videoId
            throw InnerTubeService.MadeForKidsException(resolvedId, videoDetails.optString("title"))
        }
        val streaming = root.optJSONObject("streamingData") ?: return null
        val playability = root.optJSONObject("playabilityStatus")
        val qualityOptions = mutableListOf<VideoQualityOption>()
        val formats = streaming.optJSONArray("formats") ?: org.json.JSONArray()
        for (index in 0 until formats.length()) {
            val format = formats.optJSONObject(index) ?: continue
            val url = format.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
            val mimeRaw = format.optString("mimeType")
            if (!mimeRaw.startsWith("video/")) continue
            val height = format.optInt("height", 0)
            if (height <= 0) continue
            val width = format.optInt("width", 0).coerceAtLeast(0)
            val fps = format.optInt("fps", 30).coerceAtLeast(0)
            val itag = format.optInt("itag", 0)
            val baseMime = mimeRaw.substringBefore(';').trim()
            val rawCodecs = mimeRaw.substringAfter("codecs=", "").trim('"', '\'', ' ', ';').substringBefore(',')
            val codec = formatCodec(rawCodecs).ifBlank { "H.264" }
            val colorInfoObj = format.optJSONObject("colorInfo")
            val rawQualityLabel = format.optString("qualityLabel")
            val hdr = detectHdrInfo(
                rawCodecs = rawCodecs,
                colorPrimaries = colorInfoObj?.optString("primaries").orEmpty(),
                colorTransfer = colorInfoObj?.optString("transferCharacteristics").orEmpty(),
                colorRange = colorInfoObj?.optString("colorRange").orEmpty()
                    .ifBlank { format.optString("colorRange") },
                rawQualityLabel = rawQualityLabel
            )
            val resolution = "${inferResolutionTier(width, height).takeIf { it > 0 } ?: height}p"
            val normLabel = buildNormalizedQualityLabel(width, height, fps, rawQualityLabel, hdr.isHdr)
            qualityOptions += VideoQualityOption(
                id = "${height}_${fps}_$itag",
                label = normLabel,
                resolution = resolution,
                height = height,
                fps = fps,
                codec = codec,
                url = url,
                isVideoOnly = false,
                bitrate = format.optInt("bitrate"),
                itag = itag,
                width = width,
                mimeType = baseMime,
                codecs = rawCodecs,
                isHdr = hdr.isHdr,
                hdrType = hdr.hdrType,
                colorTransfer = hdr.colorTransfer,
                colorPrimaries = hdr.colorPrimaries,
                colorRange = hdr.colorRange,
                qualityLabel = normLabel,
                sourceTag = "INNERTUBE:${sourceClient ?: "unknown"}"
            )
        }
        val adaptive = streaming.optJSONArray("adaptiveFormats") ?: org.json.JSONArray()
        for (index in 0 until adaptive.length()) {
            val format = adaptive.optJSONObject(index) ?: continue
            val mimeRaw = format.optString("mimeType")
            if (!mimeRaw.startsWith("video/")) continue
            val url = format.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
            val height = format.optInt("height", 0)
            if (height <= 0) continue
            val width = format.optInt("width", 0).coerceAtLeast(0)
            val fps = format.optInt("fps", 30).coerceAtLeast(0)
            val itag = format.optInt("itag", 0)
            val baseMime = mimeRaw.substringBefore(';').trim()
            val rawCodecs = mimeRaw.substringAfter("codecs=", "").trim('"', '\'', ' ', ';').substringBefore(',')
            val codec = formatCodec(rawCodecs)
            val colorInfoObj = format.optJSONObject("colorInfo")
            val rawQualityLabel = format.optString("qualityLabel")
            val hdr = detectHdrInfo(
                rawCodecs = rawCodecs,
                colorPrimaries = colorInfoObj?.optString("primaries").orEmpty(),
                colorTransfer = colorInfoObj?.optString("transferCharacteristics").orEmpty(),
                colorRange = colorInfoObj?.optString("colorRange").orEmpty()
                    .ifBlank { format.optString("colorRange") },
                rawQualityLabel = rawQualityLabel
            )
            val resolution = "${inferResolutionTier(width, height).takeIf { it > 0 } ?: height}p"
            val normLabel = buildNormalizedQualityLabel(width, height, fps, rawQualityLabel, hdr.isHdr)
            val targetDurSec = format.optInt("targetDurationSec", 2).coerceIn(1, 10)
            val maxDvrSec = format.optLong("maxDvrDurationSec", 0L).coerceAtLeast(0L)
            qualityOptions += VideoQualityOption(
                id = "${height}_${fps}_${itag}_video_only",
                label = normLabel,
                resolution = resolution,
                height = height,
                fps = fps,
                codec = codec,
                url = url,
                isVideoOnly = true,
                bitrate = format.optInt("bitrate"),
                itag = itag,
                width = width,
                mimeType = baseMime,
                codecs = rawCodecs,
                isHdr = hdr.isHdr,
                hdrType = hdr.hdrType,
                colorTransfer = hdr.colorTransfer,
                colorPrimaries = hdr.colorPrimaries,
                colorRange = hdr.colorRange,
                qualityLabel = normLabel,
                sourceTag = "INNERTUBE:${sourceClient ?: "unknown"}",
                targetDurationSec = targetDurSec,
                maxDvrDurationSec = maxDvrSec
            )
        }
        logHighResCandidates(
            videoId = videoId,
            source = "INNERTUBE:${sourceClient ?: "unknown"}",
            candidates = qualityOptions
        )
        val audioOptions = mutableListOf<AudioStreamOption>()
        for (index in 0 until adaptive.length()) {
            val format = adaptive.optJSONObject(index) ?: continue
            if (!format.optString("mimeType").startsWith("audio/")) continue
            val url = format.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
            val audioItag = format.optInt("itag", 0).takeIf { it > 0 }
                ?: runCatching { android.net.Uri.parse(url).getQueryParameter("itag")?.toIntOrNull() ?: 0 }.getOrDefault(0)
            audioOptions += AudioStreamOption(
                url = url,
                bitrate = format.optInt("bitrate"),
                codec = format.optString("mimeType").substringAfter("codecs=", "").trim('"', '\'', ' ', ';'),
                mimeType = format.optString("mimeType").substringBefore(';'),
                itag = audioItag
            )
        }
        val hlsUrl = streaming.optString("hlsManifestUrl").takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val dashUrl = streaming.optString("dashManifestUrl").takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val lengthSeconds = videoDetails.optLong("lengthSeconds", 0L)
        // YouTube keeps isLiveContent=true on post-live VODs even after the stream ends;
        // only treat it as actively live when isLive=true or lengthSeconds <= 0.
        val isLive = videoDetails.optBoolean("isLive") ||
            (videoDetails.optBoolean("isLiveContent") && lengthSeconds <= 0L)
        val missingPlayableAudio = audioOptions.isEmpty() && qualityOptions.all { it.isVideoOnly }
        val useManifestFallback = qualityOptions.isEmpty() || missingPlayableAudio || (isLive && !keepLiveAdaptiveDiscrete)
        Log.d(
            TAG,
            "parseDirectPlayer videoId=$videoId client=${sourceClient ?: "unknown"} status=${playability?.optString("status")} " +
                "isLive=$isLive length=$lengthSeconds discrete=${qualityOptions.size} audio=${audioOptions.size} " +
                "hls=${hlsUrl != null} dash=${dashUrl != null}"
        )
        // Phase 4: Put DASH (.mpd) FIRST for livestreams to unlock 1440p60; keep HLS (.m3u8) as fallback.
        val manifestSourceTag = sourceClient?.takeIf { it.isNotBlank() }?.let {
            if (it.startsWith("IT:") || it == "NEWPIPE") it else "IT:$it"
        } ?: "IT:UNKNOWN"
        val manifestFallbacks = buildList {
            if (dashUrl != null) {
                add(
                    VideoQualityOption(
                        id = "dash_auto", label = "Tự động", resolution = "Auto", height = 720, fps = 30,
                        codec = "DASH", url = dashUrl, isVideoOnly = false, bitrate = 0,
                        sourceTag = manifestSourceTag
                    )
                )
            }
            if (hlsUrl != null) {
                add(
                    VideoQualityOption(
                        id = "hls_auto", label = "Tự động", resolution = "Auto", height = 720, fps = 30,
                        codec = "HLS", url = hlsUrl, isVideoOnly = false, bitrate = 0,
                        sourceTag = manifestSourceTag
                    )
                )
            }
        }
        val sortedQualities: List<VideoQualityOption>
        if (useManifestFallback && manifestFallbacks.isNotEmpty()) {
            sortedQualities = manifestFallbacks
            audioOptions.clear()
        } else {
            if (qualityOptions.isEmpty()) return null
            // Phase 2: unlock up to 2160p60; preserve all SDR+HDR candidates in rawVideoCandidates.
            sortedQualities = buildTierMenuOptions(
                rawCandidates = qualityOptions,
                allowHdr = false,
                displaySupportsHdr = false,
                preferCompatibleH264 = preferCompatibleH264,
                blacklistedKeys = emptySet()
            ).ifEmpty { manifestFallbacks }
        }
        val sortedAudio = audioOptions.sortedWith(
            compareByDescending<AudioStreamOption> { if (isAacAudio(it.codec, it.mimeType)) 1 else 0 }
                .thenByDescending { option ->
                    when (audioPreference) {
                        AudioQualityPreference.HIGHER -> option.bitrate
                        AudioQualityPreference.NORMAL -> {
                            if (option.bitrate in 96_000..160_000) 10_000_000 + option.bitrate
                            else option.bitrate
                        }
                    }
                }
        )
        val thumbnails = videoDetails.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumbnail = thumbnails?.optJSONObject((thumbnails.length() - 1).coerceAtLeast(0))?.optString("url").orEmpty()
        val resolvedVideoId = videoDetails.optString("videoId").takeIf(String::isNotBlank) ?: videoId
        return VideoDetails(
            videoId = resolvedVideoId,
            videoUrl = "https://www.youtube.com/watch?v=$resolvedVideoId",
            title = videoDetails.optString("title"),
            channelName = videoDetails.optString("author"),
            channelUrl = "https://www.youtube.com/channel/${videoDetails.optString("channelId")}",
            channelAvatarUrl = "",
            thumbnailUrl = thumbnail.ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" },
            viewCount = videoDetails.optString("viewCount").toLongOrNull() ?: 0L,
            durationSeconds = lengthSeconds,
            description = videoDetails.optString("shortDescription"),
            isLive = isLive,
            qualityOptions = sortedQualities,
            audioCandidates = sortedAudio,
            bestAudioStream = sortedAudio.firstOrNull(),
            relatedVideos = emptyList(),
            sourceClient = manifestSourceTag,
            rawVideoCandidates = qualityOptions.toList(),
            dashManifestUrl = dashUrl,
            hlsManifestUrl = hlsUrl
        )
    }

    private fun VideoStream.toQualityOption(
        isVideoOnly: Boolean,
        sourceTag: String = "NEWPIPE"
    ): VideoQualityOption? {
        if (!isUrl) return null
        val streamUrl = content?.takeIf {
            it.isNotBlank() && (it.startsWith("http://", true) || it.startsWith("https://", true))
        } ?: return null

        val cleanHeight = if (height > 0) height else {
            getResolution()?.filter { it.isDigit() }?.toIntOrNull() ?: 0
        }
        if (cleanHeight <= 0) return null
        val cleanWidth = width.coerceAtLeast(0).let { w ->
            if (w > 0) w else itagItem?.width?.coerceAtLeast(0) ?: 0
        }
        val cleanItag = itag.takeIf { it > 0 }
            ?: itagItem?.id?.takeIf { it > 0 }
            ?: runCatching {
                android.net.Uri.parse(streamUrl).getQueryParameter("itag")?.toIntOrNull() ?: 0
            }.getOrDefault(0)
        val rawCodecs = codec.orEmpty().ifBlank { itagItem?.codec.orEmpty() }
        val baseMime = format?.mimeType.orEmpty()
        val rawQualityHint = quality.orEmpty()
        val rawResolution = getResolution().orEmpty()
        val cleanFps = fps.takeIf { it > 0 } ?: itagItem?.fps?.takeIf { it > 0 } ?: 30
        val hdr = detectHdrInfo(
            rawCodecs = rawCodecs,
            colorPrimaries = "",
            colorTransfer = "",
            colorRange = "",
            rawQualityLabel = "$rawQualityHint $rawResolution".trim()
        )

        val cleanCodec = formatCodec(rawCodecs)
        // Prefer resolution string / dimensions; NEVER leak NewPipe raw enum keys (hd1440, large, medium, ...).
        val normLabel = buildNormalizedQualityLabel(
            width = cleanWidth,
            height = cleanHeight,
            fps = cleanFps,
            rawQualityLabel = rawResolution.ifBlank { rawQualityHint },
            isHdr = hdr.isHdr
        )
        val tier = inferResolutionTier(cleanWidth, cleanHeight).takeIf { it > 0 } ?: cleanHeight
        val resLabel = "${tier}p"
        return VideoQualityOption(
            id = "${cleanHeight}_${cleanCodec}_${if (isVideoOnly) "vo" else "mx"}${if (cleanItag > 0) "_$cleanItag" else ""}",
            label = normLabel,
            resolution = resLabel,
            height = cleanHeight,
            fps = cleanFps,
            codec = cleanCodec,
            url = streamUrl,
            isVideoOnly = isVideoOnly,
            bitrate = bitrate,
            itag = cleanItag,
            width = cleanWidth,
            mimeType = baseMime,
            codecs = rawCodecs,
            isHdr = hdr.isHdr,
            hdrType = hdr.hdrType,
            colorTransfer = hdr.colorTransfer,
            colorPrimaries = hdr.colorPrimaries,
            colorRange = hdr.colorRange,
            qualityLabel = normLabel,
            sourceTag = sourceTag
        )
    }

    private data class HdrDetection(
        val isHdr: Boolean,
        val hdrType: HdrType,
        val colorTransfer: String,
        val colorPrimaries: String,
        val colorRange: String
    )

    /**
     * Detects HDR from combination of RFC 6381 codecs string + colorInfo metadata + quality label.
     * Never relies solely on hardcoded itag numbers.
     */
    private fun detectHdrInfo(
        rawCodecs: String,
        colorPrimaries: String,
        colorTransfer: String,
        colorRange: String,
        rawQualityLabel: String
    ): HdrDetection {
        val lowerCodec = rawCodecs.trim().lowercase()
        val upperPrimaries = colorPrimaries.trim().uppercase()
        val upperTransfer = colorTransfer.trim().uppercase()
        val upperRange = colorRange.trim().uppercase()
        val upperLabel = rawQualityLabel.trim().uppercase()

        var inferredPrimaries = upperPrimaries
        var inferredTransfer = upperTransfer
        var inferredRange = upperRange
        var codecIndicatesHdrProfile = false

        val parts = lowerCodec.split('.')
        when {
            lowerCodec.startsWith("vp09.") || lowerCodec.startsWith("vp9.") -> {
                val profile = parts.getOrNull(1)
                val bitDepth = parts.getOrNull(3)
                val cp = parts.getOrNull(5)
                val tc = parts.getOrNull(6)
                val fr = parts.getOrNull(8)
                if (profile == "02" || profile == "2" || profile == "03" || profile == "3" ||
                    bitDepth == "10" || bitDepth == "12"
                ) {
                    codecIndicatesHdrProfile = true
                }
                if (inferredPrimaries.isBlank() && cp == "09") inferredPrimaries = "COLOR_PRIMARIES_BT2020"
                if (inferredTransfer.isBlank()) {
                    inferredTransfer = when (tc) {
                        "16" -> "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084"
                        "18" -> "COLOR_TRANSFER_CHARACTERISTICS_ARIB_STD_B67"
                        "01" -> "COLOR_TRANSFER_CHARACTERISTICS_BT709"
                        else -> ""
                    }
                }
                if (inferredRange.isBlank()) {
                    inferredRange = when (fr) {
                        "01" -> "COLOR_VALUE_RANGE_FULL"
                        "00" -> "COLOR_VALUE_RANGE_LIMITED"
                        else -> ""
                    }
                }
            }
            lowerCodec.startsWith("av01.") -> {
                val bitDepth = parts.getOrNull(3)
                val cp = parts.getOrNull(6)
                val tc = parts.getOrNull(7)
                val fr = parts.getOrNull(9)
                if (bitDepth == "10" || bitDepth == "12" ||
                    Regex("""av01\.\d+\.\d+[mh]\.(?:10|12)""").containsMatchIn(lowerCodec)
                ) {
                    codecIndicatesHdrProfile = true
                }
                if (inferredPrimaries.isBlank() && cp == "09") inferredPrimaries = "COLOR_PRIMARIES_BT2020"
                if (inferredTransfer.isBlank()) {
                    inferredTransfer = when (tc) {
                        "16" -> "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084"
                        "18" -> "COLOR_TRANSFER_CHARACTERISTICS_ARIB_STD_B67"
                        "01" -> "COLOR_TRANSFER_CHARACTERISTICS_BT709"
                        else -> ""
                    }
                }
                if (inferredRange.isBlank()) {
                    inferredRange = when (fr) {
                        "1", "01" -> "COLOR_VALUE_RANGE_FULL"
                        "0", "00" -> "COLOR_VALUE_RANGE_LIMITED"
                        else -> ""
                    }
                }
            }
            lowerCodec.startsWith("hev1.2") || lowerCodec.startsWith("hvc1.2") -> {
                codecIndicatesHdrProfile = true
            }
        }

        val labelHasHdrPlus = upperLabel.contains("HDR10+") || upperLabel.contains("HDR10_PLUS")
        val labelHasHdr = upperLabel.contains("HDR")
        val labelHasHlg = upperLabel.contains("HLG")
        val transferIsPq = inferredTransfer.contains("SMPTEST2084") ||
            inferredTransfer.contains("ST2084") ||
            inferredTransfer == "PQ"
        val transferIsHlg = inferredTransfer.contains("ARIB_STD_B67") || inferredTransfer.contains("HLG")
        val transferIsSdr = inferredTransfer.contains("BT709") || inferredTransfer.contains("SRGB")
        val primariesIsBt2020 = inferredPrimaries.contains("BT2020")

        val hdrType = when {
            labelHasHdrPlus && (transferIsPq || codecIndicatesHdrProfile || primariesIsBt2020) -> HdrType.HDR10_PLUS
            transferIsHlg || (labelHasHlg && (codecIndicatesHdrProfile || primariesIsBt2020)) -> HdrType.HLG
            transferIsPq -> HdrType.HDR10
            transferIsSdr && !labelHasHdr -> HdrType.NONE
            codecIndicatesHdrProfile && (primariesIsBt2020 || labelHasHdr) -> HdrType.UNKNOWN
            codecIndicatesHdrProfile && inferredTransfer.isBlank() && lowerCodec.startsWith("vp09.02") -> HdrType.UNKNOWN
            labelHasHdr -> HdrType.UNKNOWN
            else -> HdrType.NONE
        }
        return HdrDetection(
            isHdr = hdrType != HdrType.NONE,
            hdrType = hdrType,
            colorTransfer = inferredTransfer,
            colorPrimaries = inferredPrimaries,
            colorRange = inferredRange
        )
    }

    private fun logHighResCandidates(
        videoId: String,
        source: String,
        candidates: List<VideoQualityOption>
    ) {
        val highRes = candidates.filter { it.resolutionTier >= 1440 }
        if (highRes.isEmpty()) {
            Log.d(PHASE1_TAG, "extract videoId=$videoId source=$source total=${candidates.size} highRes(>=1440p)=NONE")
            return
        }
        val summary = highRes
            .sortedWith(compareByDescending<VideoQualityOption> { it.resolutionTier }.thenByDescending { it.isHdr }.thenByDescending { it.fps })
            .joinToString(" | ") { c ->
                "itag=${c.itag} ${c.width}x${c.height}@${c.fps} ${c.codec}(${c.codecs}) hdr=${c.isHdr}/${c.hdrType} " +
                    "cp=${c.colorPrimaries.ifBlank { "-" }} tc=${c.colorTransfer.ifBlank { "-" }} " +
                    "cr=${c.colorRange.ifBlank { "-" }} br=${c.bitrate / 1000}kbps vo=${c.isVideoOnly}"
            }
        Log.d(PHASE1_TAG, "extract videoId=$videoId source=$source total=${candidates.size} highRes=${highRes.size}: $summary")
    }

    private fun buildAudioCandidates(
        audioStreams: List<AudioStream>,
        audioPreference: AudioQualityPreference
    ): List<AudioStreamOption> {
        val valid = audioStreams.filter {
            it.isUrl && !it.content.isNullOrBlank() &&
                (it.content.startsWith("http://", true) || it.content.startsWith("https://", true))
        }
        if (valid.isEmpty()) return emptyList()

        // Prefer original audio track (avoid descriptive/dubbed tracks when original exists)
        val originalPool = valid.filter {
            it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL
        }.ifEmpty { valid }

        val sorted = originalPool.sortedWith(
            compareByDescending<AudioStream> { if (isAacAudio(it.codec, it.format?.mimeType)) 1 else 0 }
                .thenByDescending { stream ->
                    when (audioPreference) {
                        AudioQualityPreference.HIGHER -> stream.averageBitrate
                        AudioQualityPreference.NORMAL -> {
                            if (stream.averageBitrate in 96..160) 10_000 + stream.averageBitrate
                            else stream.averageBitrate
                        }
                    }
                }
        )

        return sorted
            .map { stream ->
                val audioItag = stream.itag.takeIf { it > 0 }
                    ?: stream.itagItem?.id?.takeIf { it > 0 }
                    ?: runCatching {
                        android.net.Uri.parse(stream.content).getQueryParameter("itag")?.toIntOrNull() ?: 0
                    }.getOrDefault(0)
                AudioStreamOption(
                    url = stream.content,
                    bitrate = stream.averageBitrate,
                    codec = stream.codec.orEmpty(),
                    mimeType = stream.format?.mimeType.orEmpty(),
                    itag = audioItag
                )
            }
            .distinctBy { it.url }
    }

    private fun formatCodec(rawCodec: String?): String {
        val lower = rawCodec?.lowercase().orEmpty()
        return when {
            lower.contains("avc") || lower.contains("h264") -> "H.264"
            lower.contains("vp9") || lower.contains("vp09") -> "VP9"
            lower.contains("av01") || lower.contains("av1") -> "AV1"
            else -> rawCodec?.substringBefore('.')?.uppercase().orEmpty()
        }
    }

    private fun codecPriority(codec: String): Int =
        VideoCodecSupport.codecPriority(null, codec)

    private fun isStreamInfoMadeForKids(info: StreamInfo): Boolean {
        return runCatching {
            val method = info.javaClass.methods.firstOrNull {
                it.parameterCount == 0 &&
                    (it.name.equals("isMadeForKids", ignoreCase = true) ||
                        it.name.equals("getMadeForKids", ignoreCase = true))
            }
            method?.invoke(info) == true
        }.getOrDefault(false)
    }

    private fun isAacAudio(codec: String?, mimeType: String?): Boolean {
        val combined = "${codec.orEmpty()} ${mimeType.orEmpty()}".lowercase()
        return combined.contains("mp4a") || combined.contains("aac") || combined.contains("m4a")
    }

    companion object {
        private const val TAG = "CleanTuberPlayer"
        private const val PHASE1_TAG = "CleanTuberPhase1"
        private const val YOUTUBE_SERVICE_ID = 0
        private const val NEWPIPE_TIMEOUT_MS = 5_500L

        /**
         * Groups discrete VOD candidates into ONE clean row per resolution tier (YouTube style).
         * - Uses ultrawide-safe `resolutionTier` (never hardcodes short-edge 2160).
         * - Verifies real hardware decoder size/rate support before exposing high-res/HDR options.
         * - Prefers VP9 family when HW VP9 is available to minimize decoder reinit flashes.
         * - Only represents a tier with HDR when allowHdr + displaySupportsHdr + HW 10-bit pass.
         */
        fun buildTierMenuOptions(
            rawCandidates: List<VideoQualityOption>,
            allowHdr: Boolean,
            displaySupportsHdr: Boolean,
            preferCompatibleH264: Boolean = false,
            blacklistedKeys: Set<String> = emptySet(),
            maxTierCap: Int = Int.MAX_VALUE
        ): List<VideoQualityOption> {
            val usable = rawCandidates.filter { candidate ->
                candidate.height > 0 &&
                    candidate.resolutionTier in 144..maxTierCap &&
                    candidate.blacklistKey !in blacklistedKeys &&
                    VideoCodecSupport.supportsOptionWithHardwareCheck(candidate)
            }
            val pool = usable.ifEmpty {
                rawCandidates.filter { candidate ->
                    candidate.height > 0 &&
                        candidate.resolutionTier in 144..maxTierCap &&
                        candidate.blacklistKey !in blacklistedKeys &&
                        !candidate.isHdr &&
                        VideoCodecSupport.codecPriority(candidate.mimeType, candidate.codecs.ifBlank { candidate.codec }) >= 0
                }
            }
            if (pool.isEmpty()) return emptyList()

            val byTier = pool.groupBy { it.resolutionTier }
            val result = mutableListOf<VideoQualityOption>()
            for ((tier, group) in byTier.entries.sortedByDescending { it.key }) {
                val sdrCandidates = group.filter { !it.isHdr }
                val hdrCandidates = if (allowHdr && displaySupportsHdr) {
                    group.filter { it.isHdr && VideoCodecSupport.supportsOptionWithHardwareCheck(it) }
                } else {
                    emptyList()
                }
                val bestHdr = hdrCandidates.sortedWith(candidateRankComparator(preferCompatibleH264)).firstOrNull()
                val bestSdr = sdrCandidates.sortedWith(candidateRankComparator(preferCompatibleH264)).firstOrNull()
                val chosen = bestHdr ?: bestSdr ?: continue
                result += chosen.copy(
                    label = chosen.displayLabelWithHdr(effectiveHdr = chosen.isHdr),
                    resolution = "${tier}p"
                )
            }
            return result
        }

        fun candidateRankComparator(preferCompatibleH264: Boolean): Comparator<VideoQualityOption> =
            compareByDescending<VideoQualityOption> {
                if (preferCompatibleH264 && !it.isVideoOnly) 2
                else if (it.resolutionTier <= 360 && !it.isVideoOnly) 1 else 0
            }.thenByDescending { it.fps }
                .thenByDescending {
                    if (preferCompatibleH264) {
                        if (it.codec.equals("H.264", ignoreCase = true)) 10
                        else VideoCodecSupport.vodFamilyPriority(it.codec)
                    } else {
                        VideoCodecSupport.vodFamilyPriority(it.codec)
                    }
                }.thenByDescending { it.bitrate }

        /** Finds best SDR candidate at [targetTier] (or nearest lower tier if [allowLower] is true). */
        fun findSdrCounterpart(
            rawCandidates: List<VideoQualityOption>,
            targetTier: Int,
            blacklistedKeys: Set<String>,
            preferCompatibleH264: Boolean = false,
            allowLower: Boolean = true
        ): VideoQualityOption? {
            val sdrPool = rawCandidates.filter { c ->
                !c.isHdr &&
                    c.blacklistKey !in blacklistedKeys &&
                    VideoCodecSupport.supportsOptionWithHardwareCheck(c)
            }
            val exact = sdrPool.filter { it.resolutionTier == targetTier }
                .sortedWith(candidateRankComparator(preferCompatibleH264))
                .firstOrNull()
            if (exact != null) return exact.copy(label = exact.displayLabelWithHdr(false), resolution = "${exact.resolutionTier}p")
            if (!allowLower) return null
            val lower = sdrPool.filter { it.resolutionTier < targetTier }
                .sortedWith(compareByDescending<VideoQualityOption> { it.resolutionTier }.then(candidateRankComparator(preferCompatibleH264)))
                .firstOrNull()
            return lower?.copy(label = lower.displayLabelWithHdr(false), resolution = "${lower.resolutionTier}p")
        }

        /** Finds best HDR candidate at [targetTier] if device/settings allow HDR. */
        fun findHdrCounterpart(
            rawCandidates: List<VideoQualityOption>,
            targetTier: Int,
            blacklistedKeys: Set<String>,
            preferCompatibleH264: Boolean = false
        ): VideoQualityOption? {
            val hdr = rawCandidates
                .filter { c ->
                    c.isHdr &&
                        c.resolutionTier == targetTier &&
                        c.blacklistKey !in blacklistedKeys &&
                        VideoCodecSupport.supportsOptionWithHardwareCheck(c)
                }
                .sortedWith(candidateRankComparator(preferCompatibleH264))
                .firstOrNull()
            return hdr?.copy(label = hdr.displayLabelWithHdr(true), resolution = "${hdr.resolutionTier}p")
        }

        /** Finds an unblacklisted alternate codec candidate at the exact same resolution tier. */
        fun findSameTierAlternateCodec(
            rawCandidates: List<VideoQualityOption>,
            current: VideoQualityOption,
            allowHdr: Boolean,
            displaySupportsHdr: Boolean,
            blacklistedKeys: Set<String>
        ): VideoQualityOption? {
            val pool = rawCandidates.filter { c ->
                c.resolutionTier == current.resolutionTier &&
                    c.blacklistKey != current.blacklistKey &&
                    c.blacklistKey !in blacklistedKeys &&
                    !c.codec.equals(current.codec, ignoreCase = true) &&
                    (!c.isHdr || (allowHdr && displaySupportsHdr)) &&
                    VideoCodecSupport.supportsOptionWithHardwareCheck(c)
            }
            val chosen = pool
                .sortedWith(
                    compareBy<VideoQualityOption> { if (it.isHdr) 1 else 0 } // Prefer SDR when swapping on error
                        .then(candidateRankComparator(preferCompatibleH264 = false))
                )
                .firstOrNull() ?: return null
            return chosen.copy(label = chosen.displayLabelWithHdr(chosen.isHdr), resolution = "${chosen.resolutionTier}p")
        }

        /** Infers standard quality tier without hardcoding exact short-edge height (supports ultrawide). */
        fun inferResolutionTier(width: Int, height: Int): Int = when {
            width >= 3600 || height >= 2000 -> 2160
            width >= 2400 || height >= 1400 -> 1440
            width >= 1800 || height >= 1000 -> 1080
            width >= 1200 || height >= 700 -> 720
            width >= 800 || height >= 460 -> 480
            width >= 600 || height >= 340 -> 360
            width >= 400 || height >= 220 -> 240
            height > 0 -> height
            else -> 0
        }

        /** Strips trailing "HDR" suffix from a raw quality label for tier grouping. */
        fun stripHdrSuffix(rawLabel: String): String =
            rawLabel.trim()
                .replace(Regex("""\s*HDR10\+?\s*$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*HDR\s*$""", RegexOption.IGNORE_CASE), "")
                .trim()

        private val CLEAN_QUALITY_LABEL_REGEX = Regex("""^\d{3,4}p(\d{2,3})?$""", RegexOption.IGNORE_CASE)

        /** Maps YouTube/NewPipe legacy raw keys (hd2160, large, medium, small, tiny) to numeric tiers. */
        private fun legacyRawKeyToBaseLabel(rawKey: String): String? = when (rawKey.trim().lowercase()) {
            "highres", "hd2160" -> "2160p"
            "hd1440" -> "1440p"
            "hd1080" -> "1080p"
            "hd720" -> "720p"
            "large" -> "480p"
            "medium" -> "360p"
            "small" -> "240p"
            "tiny" -> "144p"
            else -> null
        }

        /** Normalized UI label e.g. `2160p60`, `1440p`, `720p60 HDR` (never leaks raw enum keys). */
        fun buildNormalizedQualityLabel(
            width: Int,
            height: Int,
            fps: Int,
            rawQualityLabel: String,
            isHdr: Boolean
        ): String {
            val stripped = stripHdrSuffix(rawQualityLabel)
            val baseHeightLabel = when {
                CLEAN_QUALITY_LABEL_REGEX.matches(stripped) -> {
                    // Always extract just the numeric resolution part so we control the fps suffix strictly.
                    stripped.substringBefore('p').substringBefore('P') + "p"
                }
                width > 0 || height > 0 -> {
                    val tier = inferResolutionTier(width, height).takeIf { it > 0 } ?: height
                    "${tier}p"
                }
                else -> legacyRawKeyToBaseLabel(stripped) ?: "Auto"
            }
            if (baseHeightLabel == "Auto") return baseHeightLabel
            // Append fps suffix ONLY when fps >= 50 (e.g. 50, 60; never for 24/25/30).
            val withFps = if (fps >= 50) "${baseHeightLabel}$fps" else baseHeightLabel
            return if (isHdr) "$withFps HDR" else withFps
        }

        fun extractVideoId(url: String): String {
            if (url.isBlank()) return ""
            val vParam = url.substringAfter("v=", "")
                .substringBefore("&")
                .takeIf { it.isNotBlank() && it != url }
            if (vParam != null) return vParam

            val shortsId = url.substringAfter("/shorts/", "")
                .substringBefore("?")
                .substringBefore("/")
                .takeIf { it.isNotBlank() && it != url }
            if (shortsId != null) return shortsId

            return url.substringAfterLast("/")
                .substringBefore("?")
                .trim()
        }
    }
}
