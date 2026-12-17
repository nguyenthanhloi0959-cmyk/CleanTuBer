package com.cleantuber.app.data.repository

import com.cleantuber.app.data.auth.AuthManager
import com.cleantuber.app.data.network.InnerTubeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.stream.StreamInfoItem

data class FeedVideoItem(
    val id: String,
    val url: String,
    val title: String,
    val channelName: String,
    val channelAvatarUrl: String,
    val thumbnailUrl: String,
    val durationText: String,
    val viewCountText: String,
    val publishedTimeText: String,
    val isShort: Boolean = false,
    val resumePositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val lastWatchedAtMs: Long = 0L
)

data class FeedPage(
    val items: List<FeedVideoItem>,
    val continuationToken: String? = null,
    val nextPage: Page? = null
)

/**
 * Provides real YouTube feeds via InnerTube API (authenticated Home, Subscriptions, History)
 * and NewPipeExtractor (Trending fallback, Search, Suggestions, Shorts).
 */
class YouTubeFeedRepository(
    private val authManager: AuthManager,
    private val innerTubeService: InnerTubeService
) {

    suspend fun getHomeFeed(
        continuationToken: String? = null,
        fallbackNextPage: Page? = null
    ): FeedPage = withContext(Dispatchers.IO) {
        if (authManager.hasValidSession()) {
            val personalized = runCatching {
                val json = innerTubeService.browseJson("FEwhat_to_watch", continuationToken)
                parseInnerTubeBrowseResponse(json)
            }.getOrNull()

            if (continuationToken != null) {
                return@withContext personalized
                    ?: throw IllegalStateException("Không thể tải thêm đề xuất YouTube.")
            }

            // Put recent uploads from the signed-in user's subscriptions first,
            // while keeping personalized recommendations in the same feed.
            val subscribed = runCatching {
                innerTubeService.browseJson("FEsubscriptions")
                    .let(::parseInnerTubeBrowseResponse).items
            }.getOrDefault(emptyList())

            val recommendations = personalized
            if (recommendations != null && recommendations.items.isNotEmpty()) {
                return@withContext recommendations.copy(
                    items = (subscribed + recommendations.items).distinctBy { it.id }
                )
            }

            // Authenticated home responses can be empty for some account/client combinations.
            // Keep subscription uploads first, then fill the feed with public videos so Home
            // remains useful and paginates instead of showing an empty state.
            val fallback = runCatching { getTrendingFallback(fallbackNextPage) }
                .getOrElse { error ->
                    if (subscribed.isNotEmpty()) return@withContext FeedPage(subscribed)
                    throw IllegalStateException("Không thể tải video đề xuất: ${error.message}", error)
                }
            return@withContext fallback.copy(
                items = (subscribed + fallback.items).distinctBy { it.id }
            )
        }
        getTrendingFallback(fallbackNextPage)
    }

    suspend fun getSubscriptionsFeed(continuationToken: String? = null): FeedPage =
        withContext(Dispatchers.IO) {
            if (!authManager.hasValidSession()) {
                return@withContext FeedPage(emptyList())
            }
            val json = innerTubeService.browseJson("FEsubscriptions", continuationToken)
            parseInnerTubeBrowseResponse(json)
        }

    suspend fun getHistoryFeed(continuationToken: String? = null): FeedPage =
        withContext(Dispatchers.IO) {
            if (!authManager.hasValidSession()) {
                return@withContext FeedPage(emptyList())
            }
            val json = innerTubeService.browseJson("FEhistory", continuationToken)
            parseInnerTubeBrowseResponse(json)
        }

    suspend fun getShortsFeed(nextPage: Page? = null): FeedPage = withContext(Dispatchers.IO) {
        searchVideos("#shorts", nextPage).let { page ->
            page.copy(items = page.items.map { item ->
                val shortsUrl = item.id.takeIf { it.isNotBlank() }
                    ?.let { "https://www.youtube.com/shorts/$it" }
                    ?: item.url
                item.copy(url = shortsUrl, isShort = true)
            })
        }
    }

    suspend fun searchVideos(
        query: String,
        nextPage: Page? = null,
        continuationToken: String? = null
    ): FeedPage = withContext(Dispatchers.IO) {
            if (authManager.hasValidSession() && nextPage == null) {
                val accountSearch = runCatching {
                    innerTubeService.searchJson(query, continuationToken)
                        .let(::parseInnerTubeBrowseResponse)
                }.getOrNull()

                if (accountSearch != null &&
                    (accountSearch.items.isNotEmpty() || accountSearch.continuationToken != null)
                ) {
                    return@withContext accountSearch
                }

                // A continuation belongs to the authenticated result set. Do not restart
                // the search from page one if that continuation request fails.
                if (!continuationToken.isNullOrBlank()) {
                    throw IllegalStateException("Không thể tải thêm kết quả tìm kiếm từ YouTube.")
                }
            }

            val service = NewPipe.getService(YOUTUBE_SERVICE_ID)
            val extractor = service.getSearchExtractor(query)
            val infoPage = if (nextPage == null) {
                extractor.fetchPage()
                extractor.initialPage
            } else {
                extractor.getPage(nextPage)
            }

            val videos = infoPage.items.orEmpty()
                .filterIsInstance<StreamInfoItem>()
                .filter { !it.url.isNullOrBlank() }
                .map { it.toFeedVideoItem() }

            FeedPage(
                items = videos,
                nextPage = infoPage.nextPage
            )
        }

    suspend fun getSearchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        runCatching {
            val service = NewPipe.getService(YOUTUBE_SERVICE_ID)
            service.suggestionExtractor.suggestionList(query)
        }.getOrDefault(emptyList())
    }

    private fun getTrendingFallback(nextPage: Page?): FeedPage {
        val service = NewPipe.getService(YOUTUBE_SERVICE_ID)
        val kioskExtractor = service.kioskList.defaultKioskExtractor
        val infoPage = if (nextPage == null) {
            kioskExtractor.fetchPage()
            kioskExtractor.initialPage
        } else {
            kioskExtractor.getPage(nextPage)
        }

        val videos = infoPage.items.orEmpty()
            .filterIsInstance<StreamInfoItem>()
            .filter { !it.url.isNullOrBlank() }
            .map { it.toFeedVideoItem() }

        return FeedPage(
            items = videos,
            nextPage = infoPage.nextPage
        )
    }

    private fun parseInnerTubeBrowseResponse(root: JSONObject): FeedPage {
        val items = mutableListOf<FeedVideoItem>()
        var continuation: String? = null

        fun traverse(node: Any?) {
            when (node) {
                is JSONObject -> {
                    when {
                        node.has("videoRenderer") -> {
                            parseVideoRenderer(node.getJSONObject("videoRenderer"))?.let(items::add)
                        }
                        node.has("gridVideoRenderer") -> {
                            parseVideoRenderer(node.getJSONObject("gridVideoRenderer"))?.let(items::add)
                        }
                        node.has("compactVideoRenderer") -> {
                            parseVideoRenderer(node.getJSONObject("compactVideoRenderer"))?.let(items::add)
                        }
                        node.has("continuationItemRenderer") && continuation == null -> {
                            val contObj = node.getJSONObject("continuationItemRenderer")
                            continuation = contObj
                                .optJSONObject("continuationEndpoint")
                                ?.optJSONObject("continuationCommand")
                                ?.optString("token")
                                ?.takeIf { it.isNotBlank() }
                        }
                        else -> {
                            val keys = node.keys()
                            while (keys.hasNext()) {
                                val key = keys.next()
                                traverse(node.opt(key))
                            }
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        traverse(node.opt(i))
                    }
                }
            }
        }

        traverse(root)
        return FeedPage(
            items = items.distinctBy { it.id },
            continuationToken = continuation
        )
    }

    private fun parseVideoRenderer(obj: JSONObject): FeedVideoItem? {
        val videoId = obj.optString("videoId").takeIf { it.isNotBlank() } ?: return null
        val title = extractText(obj.optJSONObject("title")).ifBlank { return null }
        val channelName = extractText(obj.optJSONObject("ownerText"))
            .ifBlank { extractText(obj.optJSONObject("shortBylineText")) }
            .ifBlank { extractText(obj.optJSONObject("longBylineText")) }

        val thumbnailUrl = obj.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?.let { arr ->
                if (arr.length() > 0) arr.getJSONObject(arr.length() - 1).optString("url") else ""
            }.orEmpty()

        val avatarUrl = obj.optJSONObject("channelThumbnailSupportedRenderers")
            ?.optJSONObject("channelThumbnailWithLinkRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?.let { arr ->
                if (arr.length() > 0) arr.getJSONObject(arr.length() - 1).optString("url") else ""
            }.orEmpty()

        val durationSeconds = obj.optString("lengthSeconds").toLongOrNull() ?: 0L
        val durationText = extractText(obj.optJSONObject("lengthText"))
            .ifBlank { formatDuration(durationSeconds) }
        val viewCountText = extractText(obj.optJSONObject("shortViewCountText"))
            .ifBlank { extractText(obj.optJSONObject("viewCountText")) }
        val publishedText = extractText(obj.optJSONObject("publishedTimeText"))
        val watchedPercent = findWatchedPercent(obj.optJSONArray("thumbnailOverlays"))

        return FeedVideoItem(
            id = videoId,
            url = "https://www.youtube.com/watch?v=$videoId",
            title = title,
            channelName = channelName,
            channelAvatarUrl = avatarUrl,
            thumbnailUrl = thumbnailUrl,
            durationText = durationText,
            viewCountText = viewCountText,
            publishedTimeText = publishedText,
            durationMs = durationSeconds * 1_000L,
            resumePositionMs = durationSeconds * 10L * watchedPercent
        )
    }

    private fun extractText(textObj: JSONObject?): String {
        if (textObj == null) return ""
        val simple = textObj.optString("simpleText")
        if (simple.isNotBlank()) return simple

        val runs = textObj.optJSONArray("runs") ?: return ""
        return buildString {
            for (i in 0 until runs.length()) {
                append(runs.optJSONObject(i)?.optString("text").orEmpty())
            }
        }
    }

    private fun findWatchedPercent(overlays: JSONArray?): Long {
        if (overlays == null) return 0L
        for (index in 0 until overlays.length()) {
            val renderer = overlays.optJSONObject(index)
                ?.optJSONObject("thumbnailOverlayResumePlaybackRenderer") ?: continue
            return renderer.optString("percentDurationWatched")
                .toLongOrNull()?.coerceIn(0L, 100L) ?: 0L
        }
        return 0L
    }

    private fun StreamInfoItem.toFeedVideoItem(): FeedVideoItem {
        val safeUrl = url.orEmpty()
        val videoId = VideoStreamRepository.extractVideoId(safeUrl)
        return FeedVideoItem(
            id = videoId,
            url = safeUrl,
            title = name.orEmpty(),
            channelName = uploaderName.orEmpty(),
            channelAvatarUrl = uploaderAvatars.orEmpty().maxByOrNull { it.width }?.url.orEmpty(),
            thumbnailUrl = thumbnails.orEmpty().maxByOrNull { it.width }?.url.orEmpty(),
            durationText = formatDuration(duration),
            viewCountText = formatViewCount(viewCount),
            publishedTimeText = textualUploadDate.orEmpty(),
            durationMs = duration.coerceAtLeast(0L) * 1_000L
        )
    }

    companion object {
        private const val YOUTUBE_SERVICE_ID = 0

        fun formatDuration(seconds: Long): String {
            if (seconds <= 0L) return ""
            val h = seconds / 3600
            val m = (seconds % 3600) / 60
            val s = seconds % 60
            return if (h > 0) {
                "%d:%02d:%02d".format(h, m, s)
            } else {
                "%d:%02d".format(m, s)
            }
        }

        fun formatViewCount(views: Long): String {
            if (views < 0L) return ""
            return when {
                views >= 1_000_000_000L -> String.format("%.1f T lượt xem", views / 1_000_000_000.0)
                views >= 1_000_000L -> String.format("%.1f Tr lượt xem", views / 1_000_000.0)
                views >= 1_000L -> String.format("%.1f N lượt xem", views / 1_000.0)
                else -> "$views lượt xem"
            }
        }
    }
}
