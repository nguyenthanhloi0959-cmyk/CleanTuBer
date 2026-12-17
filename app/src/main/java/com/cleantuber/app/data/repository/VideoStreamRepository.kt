package com.cleantuber.app.data.repository

import com.cleantuber.app.data.settings.AudioQualityPreference
import com.cleantuber.app.data.network.InnerTubeService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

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
    val isAdaptiveTrack: Boolean = false
)

data class AudioStreamOption(
    val url: String,
    val bitrate: Int,
    val codec: String,
    val mimeType: String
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
    val relatedVideos: List<RelatedVideoItem>
)

/**
 * Extracts real video/audio streams using NewPipeExtractor on Dispatchers.IO.
 * Optimized for Android 10+ smooth hardware decoding:
 * - Single clean standard per resolution (1080p down to 144p).
 * - Prioritizes H.264 (AVC) > VP9 > AV1.
 * - Prioritizes original-track AAC (M4A) audio over Opus for crisp, crackle-free sound.
 */
class VideoStreamRepository(private val innerTubeService: InnerTubeService? = null) {

    suspend fun getVideoDetails(
        videoUrl: String,
        audioPreference: AudioQualityPreference = AudioQualityPreference.HIGHER,
        preferAlternateClient: Boolean = false
    ): VideoDetails = withContext(Dispatchers.IO) {
        val youtubeService = NewPipe.getService(YOUTUBE_SERVICE_ID)
        // Avoid retrying several equivalent YouTube URL forms: they trigger the same extractor
        // request and made a failed recommendation appear to load for a long time.
        val videoId = extractVideoId(videoUrl)
        if (preferAlternateClient && videoId.isNotBlank()) {
            val alternateClientResult = try {
                innerTubeService?.playerJson(videoId)?.let { parseDirectPlayerResponse(it, videoId, audioPreference) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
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
                resolvedInfo = StreamInfo.getInfo(youtubeService, candidate)
                break
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                lastExtractionError = error
                val errorChain = generateSequence(error as Throwable?) { it.cause }
                    .joinToString(" ") { "${it.javaClass.simpleName} ${it.message.orEmpty()}" }
                    .lowercase()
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
                if (videoId.isBlank()) null else innerTubeService?.playerJson(videoId)?.let {
                    parseDirectPlayerResponse(it, videoId, audioPreference)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (fallback != null) return@withContext fallback
            throw (lastExtractionError ?: IllegalStateException("Video không khả dụng."))
        }

        val publishedTime = info.textualUploadDate.orEmpty()
        val isElapsedUpload = publishedTime.contains("trước", ignoreCase = true) ||
            publishedTime.contains("ago", ignoreCase = true) ||
            publishedTime.contains("streamed", ignoreCase = true) ||
            publishedTime.contains("đã phát trực tiếp", ignoreCase = true)
        val isLive = info.streamType == StreamType.LIVE_STREAM && info.duration <= 0L && !isElapsedUpload

        val videoOnlyOptions = info.videoOnlyStreams.orEmpty()
            .mapNotNull { it.toQualityOption(isVideoOnly = true) }

        val muxedFallbackOptions = info.videoStreams.orEmpty()
            .mapNotNull { it.toQualityOption(isVideoOnly = false) }

        val hlsFallback = info.hlsUrl?.takeIf {
            it.isNotBlank() && (it.startsWith("http://", true) || it.startsWith("https://", true))
        }?.let { url ->
            VideoQualityOption(
                id = "hls_auto",
                label = "Auto (HLS)",
                resolution = "Auto",
                height = 720,
                fps = 30,
                codec = "HLS",
                url = url,
                isVideoOnly = false,
                bitrate = 0
            )
        }

        val allCandidates = (videoOnlyOptions + muxedFallbackOptions)
        val android10Optimal = allCandidates
            .filter { it.height in 144..MAX_OPTIMAL_HEIGHT }
            .ifEmpty { allCandidates }

        // Keep ONE best stream per resolution (1080p -> 144p)
        // Prefer H.264 > VP9 > AV1; prefer muxed at <= 360p for instant single-stream playback
        // Keep discrete tracks when the extractor exposes them, including for live streams;
        // fall back to the adaptive HLS manifest only when it has no selectable variants.
        val singleStandardQualities = android10Optimal
            .sortedWith(
                compareByDescending<VideoQualityOption> { it.height }
                    .thenByDescending { if (it.height <= 360 && !it.isVideoOnly) 1 else 0 }
                    .thenByDescending { codecPriority(it.codec) }
                    .thenByDescending { if (it.fps <= 30) 1 else 0 }
                    .thenByDescending { it.bitrate }
            )
            .distinctBy { it.height }
            .ifEmpty { listOfNotNull(hlsFallback) }

        if (singleStandardQualities.isEmpty() && videoId.isNotBlank() && innerTubeService != null) {
            val directFallback = try {
                parseDirectPlayerResponse(innerTubeService.playerJson(videoId), videoId, audioPreference)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (directFallback != null) return@withContext directFallback
        }

        val audioCandidates = buildAudioCandidates(info.audioStreams.orEmpty(), audioPreference)

        val extractedRelated = info.relatedItems.orEmpty()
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
            qualityOptions = if (isLive && hlsFallback != null) listOf(hlsFallback) else singleStandardQualities,
            audioCandidates = audioCandidates,
            bestAudioStream = audioCandidates.firstOrNull(),
            // Keep playback extraction independent from the optional recommendations request.
            // The manager fills/enriches this list asynchronously after prepare() is underway.
            relatedVideos = extractedRelated
        )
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
                        val durationText = jsonText(renderer.opt("lengthText"))
                        val durationSeconds = parseDurationSeconds(durationText)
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
        val parts = text.split(':').mapNotNull(String::toLongOrNull)
        if (parts.isEmpty()) return 0L
        return parts.fold(0L) { total, part -> total * 60L + part }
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
        audioPreference: AudioQualityPreference
    ): VideoDetails? {
        val videoDetails = root.optJSONObject("videoDetails") ?: return null
        val streaming = root.optJSONObject("streamingData") ?: return null
        val qualityOptions = mutableListOf<VideoQualityOption>()
        val formats = streaming.optJSONArray("formats") ?: org.json.JSONArray()
        for (index in 0 until formats.length()) {
            val format = formats.optJSONObject(index) ?: continue
            val url = format.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
            val mime = format.optString("mimeType")
            if (!mime.startsWith("video/")) continue
            val height = format.optInt("height", 0)
            if (height <= 0) continue
            val fps = format.optInt("fps", 30)
            val codec = formatCodec(mime.substringAfter("codecs=", "").trim('"', '\'', ' ', ';').substringBefore(',')).ifBlank { "H.264" }
            val resolution = "${height}p"
            qualityOptions += VideoQualityOption(
                id = "${height}_${fps}_${format.optInt("itag")}",
                label = resolution + if (fps > 30) fps.toString() else "",
                resolution = resolution,
                height = height,
                fps = fps,
                codec = codec,
                url = url,
                isVideoOnly = false,
                bitrate = format.optInt("bitrate")
            )
        }
        val adaptive = streaming.optJSONArray("adaptiveFormats") ?: org.json.JSONArray()
        for (index in 0 until adaptive.length()) {
            val format = adaptive.optJSONObject(index) ?: continue
            if (!format.optString("mimeType").startsWith("video/")) continue
            val url = format.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
            val height = format.optInt("height", 0)
            if (height <= 0) continue
            val fps = format.optInt("fps", 30)
            val codec = formatCodec(format.optString("mimeType").substringAfter("codecs=", "").trim('"', '\'', ' ', ';').substringBefore(','))
            val resolution = "${height}p"
            qualityOptions += VideoQualityOption(
                id = "${height}_${fps}_${format.optInt("itag")}_video_only",
                label = resolution + if (fps > 30) fps.toString() else "",
                resolution = resolution,
                height = height,
                fps = fps,
                codec = codec,
                url = url,
                isVideoOnly = true,
                bitrate = format.optInt("bitrate")
            )
        }
        val audioOptions = mutableListOf<AudioStreamOption>()
        for (index in 0 until adaptive.length()) {
            val format = adaptive.optJSONObject(index) ?: continue
            if (!format.optString("mimeType").startsWith("audio/")) continue
            val url = format.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
            audioOptions += AudioStreamOption(
                url = url,
                bitrate = format.optInt("bitrate"),
                codec = format.optString("mimeType").substringAfter("codecs=", "").trim('"', '\'', ' ', ';'),
                mimeType = format.optString("mimeType").substringBefore(';')
            )
        }
        val hlsUrl = streaming.optString("hlsManifestUrl").takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val dashUrl = streaming.optString("dashManifestUrl").takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val isLive = videoDetails.optBoolean("isLiveContent") || streaming.optLong("expiresInSeconds", 0L) > 0L &&
            videoDetails.optLong("lengthSeconds", 0L) <= 0L
        if (hlsUrl != null && (qualityOptions.isEmpty() || audioOptions.isEmpty() && qualityOptions.all { it.isVideoOnly } || isLive)) {
            qualityOptions.clear()
            qualityOptions += VideoQualityOption(
                id = "hls_auto", label = "Tự động (HLS)", resolution = "Auto", height = 720, fps = 30,
                codec = "HLS", url = hlsUrl, isVideoOnly = false, bitrate = 0
            )
            audioOptions.clear()
        }
        if (dashUrl != null && (
                qualityOptions.isEmpty() || audioOptions.isEmpty() && qualityOptions.all { it.isVideoOnly }
            )
        ) {
            qualityOptions.clear()
            qualityOptions += VideoQualityOption(
                id = "dash_auto", label = "Tự động (DASH)", resolution = "Auto", height = 720, fps = 30,
                codec = "DASH", url = dashUrl, isVideoOnly = false, bitrate = 0
            )
            audioOptions.clear()
        }
        if (qualityOptions.isEmpty()) return null
        val optimalQualities = qualityOptions
            .filter { it.height in 144..MAX_OPTIMAL_HEIGHT }
            .ifEmpty { qualityOptions }
        val sortedQualities = optimalQualities
            .sortedWith(
                compareByDescending<VideoQualityOption> { it.height }
                    .thenByDescending { if (it.height <= 360 && !it.isVideoOnly) 1 else 0 }
                    .thenByDescending { codecPriority(it.codec) }
                    .thenByDescending { if (it.fps <= 30) 1 else 0 }
                    .thenByDescending { it.bitrate }
            )
            .distinctBy { it.height }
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
            durationSeconds = videoDetails.optString("lengthSeconds").toLongOrNull() ?: 0L,
            description = videoDetails.optString("shortDescription"),
            isLive = isLive,
            qualityOptions = sortedQualities,
            audioCandidates = sortedAudio,
            bestAudioStream = sortedAudio.firstOrNull(),
            relatedVideos = emptyList()
        )
    }

    private fun VideoStream.toQualityOption(isVideoOnly: Boolean): VideoQualityOption? {
        if (!isUrl) return null
        val streamUrl = content?.takeIf {
            it.isNotBlank() && (it.startsWith("http://", true) || it.startsWith("https://", true))
        } ?: return null

        val cleanHeight = if (height > 0) height else {
            getResolution()?.filter { it.isDigit() }?.toIntOrNull() ?: 0
        }
        if (cleanHeight <= 0) return null

        val resLabel = "${cleanHeight}p"
        val cleanCodec = formatCodec(codec)
        val displayLabel = buildString {
            append(resLabel)
            if (fps > 30) {
                append(fps)
            }
        }
        return VideoQualityOption(
            id = "${cleanHeight}_${cleanCodec}_${if (isVideoOnly) "vo" else "mx"}",
            label = displayLabel,
            resolution = resLabel,
            height = cleanHeight,
            fps = fps,
            codec = cleanCodec,
            url = streamUrl,
            isVideoOnly = isVideoOnly,
            bitrate = bitrate
        )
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
                AudioStreamOption(
                    url = stream.content,
                    bitrate = stream.averageBitrate,
                    codec = stream.codec.orEmpty(),
                    mimeType = stream.format?.mimeType.orEmpty()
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

    private fun codecPriority(codec: String): Int = when (codec) {
        "H.264" -> 3
        "VP9" -> 2
        "AV1" -> 1
        else -> 0
    }

    private fun isAacAudio(codec: String?, mimeType: String?): Boolean {
        val combined = "${codec.orEmpty()} ${mimeType.orEmpty()}".lowercase()
        return combined.contains("mp4a") || combined.contains("aac") || combined.contains("m4a")
    }

    companion object {
        private const val YOUTUBE_SERVICE_ID = 0
        private const val MAX_OPTIMAL_HEIGHT = 1080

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
