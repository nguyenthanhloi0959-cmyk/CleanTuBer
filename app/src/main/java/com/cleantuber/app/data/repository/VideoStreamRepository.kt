package com.cleantuber.app.data.repository

import com.cleantuber.app.data.settings.AudioQualityPreference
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
    val bitrate: Int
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
    val viewCount: Long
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
class VideoStreamRepository {

    suspend fun getVideoDetails(
        videoUrl: String,
        audioPreference: AudioQualityPreference = AudioQualityPreference.HIGHER
    ): VideoDetails = withContext(Dispatchers.IO) {
        val youtubeService = NewPipe.getService(YOUTUBE_SERVICE_ID)
        // The Shorts URL resolver intermittently returns UNPLAYABLE even when the
        // same video is available through its canonical watch URL. Try both forms.
        val canonicalUrl = extractVideoId(videoUrl)
            .takeIf { videoUrl.contains("/shorts/", ignoreCase = true) }
            ?.let { "https://www.youtube.com/watch?v=$it" }
        val info = runCatching { StreamInfo.getInfo(youtubeService, videoUrl) }
            .recoverCatching { firstError ->
                if (firstError is CancellationException) throw firstError
                if (canonicalUrl == null) throw firstError
                StreamInfo.getInfo(youtubeService, canonicalUrl)
            }
            .getOrThrow()

        val isLive = info.streamType == StreamType.LIVE_STREAM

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
        val singleStandardQualities = if (isLive && hlsFallback != null) {
            // Live adaptive URLs can be short lived and require synchronized audio/video
            // manifests. Prefer YouTube's combined HLS manifest instead of merging separate
            // DASH tracks as we do for VOD.
            listOf(hlsFallback)
        } else {
            android10Optimal
                .sortedWith(
                    compareByDescending<VideoQualityOption> { it.height }
                        .thenByDescending { if (it.height <= 360 && !it.isVideoOnly) 1 else 0 }
                        .thenByDescending { codecPriority(it.codec) }
                        .thenByDescending { if (it.fps <= 30) 1 else 0 }
                        .thenByDescending { it.bitrate }
                )
                .distinctBy { it.height }
                .ifEmpty { listOfNotNull(hlsFallback) }
        }

        val audioCandidates = buildAudioCandidates(info.audioStreams.orEmpty(), audioPreference)

        val related = info.relatedItems.orEmpty()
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
                    viewCount = item.viewCount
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
            qualityOptions = singleStandardQualities,
            audioCandidates = audioCandidates,
            bestAudioStream = audioCandidates.firstOrNull(),
            relatedVideos = related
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
