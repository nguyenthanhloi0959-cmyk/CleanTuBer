package com.cleantuber.app.data.repository

import android.util.Log
import android.util.Xml
import com.cleantuber.app.data.auth.AuthManager
import com.cleantuber.app.data.network.InnerTubeService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.ConcurrentHashMap
import java.io.StringReader
import java.time.Instant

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
    val publishedAtMillis: Long = 0L,
    val resumePositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val lastWatchedAtMs: Long = 0L,
    val isLive: Boolean = false,
    val channelBrowseId: String = "",
    val isCompleted: Boolean = false,
    val isShort: Boolean = false,
    val isPremiere: Boolean = false
)

data class FeedPage(
    val items: List<FeedVideoItem>,
    val continuationToken: String? = null,
    val nextPage: Page? = null,
    val channelHeader: ChannelHeaderData? = null
)

data class ChannelHeaderData(
    val avatarUrl: String = "",
    val bannerUrl: String = "",
    val description: String = ""
)

data class ChannelPlaylistItem(
    val id: String,
    val title: String,
    val thumbnailUrl: String,
    val videoCountText: String
)

data class ChannelPlaylistPage(val items: List<ChannelPlaylistItem>, val continuationToken: String? = null)

data class SubscribedChannel(val id: String, val title: String, val thumbnailUrl: String = "")

/**
 * Provides real YouTube feeds via InnerTube API (authenticated Home, Subscriptions, History)
 * and NewPipeExtractor (Trending fallback, Search, Suggestions).
 */
class YouTubeFeedRepository(
    private val authManager: AuthManager,
    private val innerTubeService: InnerTubeService
) {
    private data class ChannelBrowseEndpoint(val browseId: String, val params: String?)
    private val channelTabEndpoints = ConcurrentHashMap<String, Map<String, ChannelBrowseEndpoint>>()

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
                    ?.let { page -> page.copy(items = mixVideosAcrossChannels(page.items)) }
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
                    items = mixVideosAcrossChannels(subscribed + recommendations.items)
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
                items = mixVideosAcrossChannels(subscribed + fallback.items)
            )
        }
        getTrendingFallback(fallbackNextPage).let { page ->
            page.copy(items = mixVideosAcrossChannels(page.items))
        }
    }

    suspend fun getSubscriptionsFeed(
        continuationToken: String? = null,
        localChannels: List<SubscribedChannel> = emptyList()
    ): FeedPage =
        withContext(Dispatchers.IO) {
            val remote = try {
                if (!authManager.hasValidSession()) FeedPage(emptyList())
                else
                innerTubeService.browseJson("FEsubscriptions", continuationToken)
                    .let(::parseInnerTubeBrowseResponse)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.d(TAG, "FEsubscriptions request failed (${error.javaClass.simpleName}); using channel feeds")
                FeedPage(emptyList())
            }

            val channels = localChannels.distinctBy { it.id }.filter { it.id.startsWith("UC") }
            val remoteHasEnoughDatedItems = remote.items.size >= maxOf(6, channels.size * 2) &&
                remote.items.all { it.publishedAtMillis > 0L }
            if (continuationToken != null || channels.isEmpty() || remoteHasEnoughDatedItems
            ) {
                Log.d(DIAGNOSTIC_TAG, "channelId=FEsubscriptions tabTitle=subscriptions innerTubeVideoCount=${remote.items.size} localChannelCount=${channels.size}")
                val cleanRemote = remote.items.filterNot { it.isShort || it.url.contains("/shorts/", ignoreCase = true) }
                    .distinctBy { it.id }
                return@withContext remote.copy(items = sortSubscriptionVideos(cleanRemote))
            }

            val semaphore = Semaphore(4)
            val channelVideos = coroutineScope {
                channels.map { channel ->
                    async {
                        semaphore.withPermit {
                            suspend fun fetchTab(tabKey: String): List<FeedVideoItem> = try {
                                getChannelFeedForTab(channel.id, tabKey, fallbackChannelName = channel.title).items
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Log.d(TAG, "Subscription channel tab unavailable: ${channel.id}")
                                emptyList()
                            }
                            val latestItems = fetchTab("videos") + fetchTab("streams")
                            latestItems.map { video ->
                                    video.copy(
                                        channelName = video.channelName.ifBlank { channel.title },
                                        channelAvatarUrl = video.channelAvatarUrl.ifBlank { channel.thumbnailUrl },
                                        channelBrowseId = video.channelBrowseId.ifBlank { channel.id }
                                    )
                            }
                        }
                    }
                }.awaitAll().flatten()
            }
            val channelById = channels.associateBy { it.id }
            val combined = (remote.items + channelVideos)
                .filterNot { it.isShort || it.url.contains("/shorts/", ignoreCase = true) }
                .groupBy { it.id }
                .map { (_, duplicates) ->
                    val preferred = duplicates.maxByOrNull { it.publishedAtMillis } ?: duplicates.first()
                    val supplemental = duplicates.firstOrNull { it !== preferred } ?: preferred
                    preferred.copy(
                        channelName = preferred.channelName.ifBlank { supplemental.channelName },
                        channelAvatarUrl = preferred.channelAvatarUrl.ifBlank { supplemental.channelAvatarUrl },
                        thumbnailUrl = preferred.thumbnailUrl.ifBlank { supplemental.thumbnailUrl },
                        viewCountText = preferred.viewCountText.ifBlank { supplemental.viewCountText },
                        publishedTimeText = preferred.publishedTimeText.ifBlank { supplemental.publishedTimeText },
                        publishedAtMillis = preferred.publishedAtMillis.takeIf { it > 0L } ?: supplemental.publishedAtMillis,
                        channelBrowseId = preferred.channelBrowseId.ifBlank { supplemental.channelBrowseId }
                    )
                }
                .map { video ->
                    val channel = channelById[video.channelBrowseId]
                        ?: channels.firstOrNull { it.title.equals(video.channelName, ignoreCase = true) }
                    video.copy(
                        channelName = video.channelName.ifBlank { channel?.title.orEmpty() },
                        channelAvatarUrl = video.channelAvatarUrl.ifBlank { channel?.thumbnailUrl.orEmpty() },
                        channelBrowseId = video.channelBrowseId.ifBlank { channel?.id.orEmpty() }
                    )
                }
                .let(::sortSubscriptionVideos)
            Log.d(DIAGNOSTIC_TAG, "channelId=FEsubscriptions tabTitle=subscriptions localChannelCount=${channels.size} innerTubeVideoCount=${remote.items.size} rssFallbackVideoCount=${channelVideos.size} mergedVideoCount=${combined.size}")
            remote.copy(items = combined)
        }

    suspend fun getHistoryFeed(continuationToken: String? = null): FeedPage =
        withContext(Dispatchers.IO) {
            if (!authManager.hasValidSession()) {
                return@withContext FeedPage(emptyList())
            }
            val json = innerTubeService.browseJson("FEhistory", continuationToken)
            parseInnerTubeBrowseResponse(json)
        }

    suspend fun getChannelFeed(
        channelId: String,
        continuationToken: String? = null,
        params: String? = null
    ): FeedPage =
        withContext(Dispatchers.IO) {
            require(channelId.isNotBlank()) { "Thiếu mã kênh YouTube." }
            innerTubeService.browseJson(channelId, continuationToken, params).let(::parseInnerTubeBrowseResponse)
        }

    /** Loads channel tabs using the browse endpoints and params supplied by YouTube itself. */
    suspend fun getChannelFeedForTab(
        channelId: String,
        tabKey: String,
        continuationToken: String? = null,
        fallbackChannelName: String = ""
    ): FeedPage = withContext(Dispatchers.IO) {
        require(channelId.isNotBlank()) { "Thiếu mã kênh YouTube." }
        if (!continuationToken.isNullOrBlank()) {
            val endpoint = channelTabEndpoints[channelId]?.get(tabKey)
            val response = innerTubeService.browseJson(endpoint?.browseId ?: channelId, continuationToken)
            return@withContext enrichAndSortChannelPage(parseInnerTubeBrowseResponse(response), channelId, fallbackChannelName)
        }

        val rootResponse = try {
            innerTubeService.browseJson(channelId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(DIAGNOSTIC_TAG, "channelId=$channelId tabTitle=$tabKey source=InnerTube-root error=${error.message}")
            null
        }
        val rootPage = rootResponse?.let(::parseInnerTubeBrowseResponse) ?: FeedPage(emptyList())
        val endpoints = rootResponse?.let { parseChannelTabEndpoints(it, channelId) }.orEmpty()
        if (endpoints.isNotEmpty()) channelTabEndpoints[channelId] = endpoints
        if (tabKey == "home" && rootPage.items.isNotEmpty()) {
            Log.d(DIAGNOSTIC_TAG, "channelId=$channelId tabTitle=$tabKey rawResponseLength=${rootResponse?.toString()?.length ?: 0} innerTubeVideoCount=${rootPage.items.size} rssFallbackVideoCount=0")
            return@withContext enrichAndSortChannelPage(rootPage, channelId, fallbackChannelName)
        }

        val endpoint = endpoints[tabKey]
        val tabResponse = if (endpoint == null) null else try {
            innerTubeService.browseJson(endpoint.browseId, params = endpoint.params)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(DIAGNOSTIC_TAG, "channelId=$channelId tabTitle=$tabKey source=InnerTube-tab error=${error.message}")
            null
        }
        val tabPage = tabResponse?.let(::parseInnerTubeBrowseResponse)
        // The Live tab includes completed stream recordings. Do not choose its response
        // based on the active-live badge, which is only a presentation state.
        val hasUsableTabContent = tabPage != null &&
            (tabPage.items.isNotEmpty() || (tabPage.continuationToken != null && rootPage.items.isEmpty()))
        var selectedPage = if (hasUsableTabContent && tabPage != null) {
            tabPage.copy(channelHeader = tabPage.channelHeader ?: rootPage.channelHeader)
        } else rootPage

        val innerTubeVideoCount = selectedPage.items.size
        var rssFallbackVideoCount = 0
        if (selectedPage.items.isEmpty() && (tabKey == "home" || tabKey == "videos")) {
            val rssItems = try {
                parseChannelRss(innerTubeService.fetchChannelRss(channelId), channelId, fallbackChannelName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(DIAGNOSTIC_TAG, "channelId=$channelId tabTitle=$tabKey source=RSS error=${error.message}")
                emptyList()
            }
            rssFallbackVideoCount = rssItems.size
            if (rssItems.isNotEmpty()) selectedPage = selectedPage.copy(items = rssItems)
        }
        Log.d(
            DIAGNOSTIC_TAG,
            "channelId=$channelId tabTitle=$tabKey tabParams=${endpoint?.params.orEmpty()} rawResponseLength=${tabResponse?.toString()?.length ?: rootResponse?.toString()?.length ?: 0} " +
                "innerTubeVideoCount=$innerTubeVideoCount liveCount=${selectedPage.items.count { it.isLive }} rssFallbackVideoCount=$rssFallbackVideoCount"
        )
        enrichAndSortChannelPage(selectedPage, channelId, fallbackChannelName)
    }

    suspend fun getChannelPlaylists(channelId: String, continuationToken: String? = null): ChannelPlaylistPage =
        withContext(Dispatchers.IO) {
            require(channelId.isNotBlank()) { "Thiếu mã kênh YouTube." }
            val alternateClients = listOf("ANDROID", "WEB")
            if (!continuationToken.isNullOrBlank()) {
                val endpoint = channelTabEndpoints[channelId]?.get("playlists")
                return@withContext parsePlaylistBrowseResponse(
                    innerTubeService.browseJson(endpoint?.browseId ?: channelId, continuationToken, clientOrder = alternateClients)
                )
            }
            val root = innerTubeService.browseJson(channelId)
            val endpoints = parseChannelTabEndpoints(root, channelId)
            if (endpoints.isNotEmpty()) channelTabEndpoints[channelId] = endpoints
            var endpoint = endpoints["playlists"]
            if (endpoint == null) {
                val alternateRoot = try {
                    innerTubeService.browseJson(channelId, clientOrder = listOf("ANDROID", "WEB"))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (alternateRoot != null) {
                    val alternateEndpoints = parseChannelTabEndpoints(alternateRoot, channelId)
                    if (alternateEndpoints.isNotEmpty()) channelTabEndpoints[channelId] = alternateEndpoints
                    endpoint = alternateEndpoints["playlists"]
                }
            }
            val tabResponse = if (endpoint == null) null else try {
                innerTubeService.browseJson(endpoint.browseId, params = endpoint.params)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.d(TAG, "Channel playlist tab request failed for $channelId; using root browse", error)
                null
            }
            var page = tabResponse?.let(::parsePlaylistBrowseResponse) ?: parsePlaylistBrowseResponse(root)
            Log.d(DIAGNOSTIC_TAG, "channelId=$channelId tabTitle=playlists clientOrder=WEB,ANDROID playlistCount=${page.items.size} hasContinuation=${page.continuationToken != null}")

            val activeEndpoint = endpoint
            if (page.items.isEmpty() && activeEndpoint != null) {
                val alternate = try {
                    innerTubeService.browseJson(activeEndpoint.browseId, params = activeEndpoint.params, clientOrder = alternateClients)
                        .let(::parsePlaylistBrowseResponse)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (alternate != null) page = alternate
                Log.d(DIAGNOSTIC_TAG, "channelId=$channelId tabTitle=playlists clientOrder=ANDROID,WEB playlistCount=${page.items.size} hasContinuation=${page.continuationToken != null}")
            }

            var attempts = 0
            while (page.items.isEmpty() && !page.continuationToken.isNullOrBlank() && attempts < 2) {
                val token = page.continuationToken ?: break
                val next = try {
                    innerTubeService.browseJson(endpoint?.browseId ?: channelId, token, clientOrder = alternateClients)
                        .let(::parsePlaylistBrowseResponse)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: break
                page = ChannelPlaylistPage(
                    items = (page.items + next.items).distinctBy { it.id },
                    continuationToken = next.continuationToken
                )
                attempts++
                Log.d(DIAGNOSTIC_TAG, "channelId=$channelId tabTitle=playlists continuationAttempt=$attempts clientOrder=ANDROID,WEB playlistCount=${page.items.size} hasContinuation=${page.continuationToken != null}")
            }
            page
        }

    suspend fun getPlaylistVideos(playlistId: String, continuationToken: String? = null): FeedPage =
        withContext(Dispatchers.IO) {
            require(playlistId.isNotBlank()) { "Thiếu mã danh sách phát." }
            innerTubeService.browseJson("VL$playlistId", continuationToken)
                .let(::parseInnerTubeBrowseResponse)
        }

    suspend fun getSubscribedChannels(continuationToken: String? = null): Pair<List<SubscribedChannel>, String?> =
        withContext(Dispatchers.IO) {
            require(authManager.hasValidSession()) { "Cần đăng nhập CleanTuber để tải kênh đã đăng ký." }
            val response = innerTubeService.browseJson("FEchannels", continuationToken)
            parseSubscribedChannels(response)
        }

    suspend fun syncChannelSubscription(channelId: String, subscribed: Boolean) =
        innerTubeService.setChannelSubscription(channelId, subscribed)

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

    private fun parseChannelTabEndpoints(root: JSONObject, channelId: String): Map<String, ChannelBrowseEndpoint> {
        val container = findObject(root, "twoColumnBrowseResultsRenderer")
            ?: findObject(root, "singleColumnBrowseResultsRenderer")
        val tabs = container?.optJSONArray("tabs") ?: return emptyMap()
        val endpoints = linkedMapOf<String, ChannelBrowseEndpoint>()
        for (index in 0 until tabs.length()) {
            val tabWrapper = tabs.optJSONObject(index) ?: continue
            val tab = tabWrapper.optJSONObject("tabRenderer")
                ?: tabWrapper.optJSONObject("expandableTabRenderer")
                ?: continue
            val title = extractText(tab.optJSONObject("title")).trim().lowercase()
            val targetId = tab.optString("tabIdentifier").ifBlank { tab.optString("targetId") }.lowercase()
            val key = when {
                title.contains("trang chủ") || title == "home" || targetId.contains("home") -> "home"
                title == "video" || title.contains("videos") || targetId.contains("videos") -> "videos"
                title.contains("trực tiếp") || title.contains("live") || title.contains("streams") ||
                    targetId.contains("streams") || targetId.contains("live") -> "streams"
                title.contains("danh sách phát") || title.contains("playlist") || targetId.contains("playlists") -> "playlists"
                else -> null
            } ?: continue
            val navigation = tab.opt("endpoint") ?: tab.opt("navigationEndpoint")
            val browseEndpoint = findObject(navigation, "browseEndpoint")
            val browseId = browseEndpoint?.optString("browseId")
                ?.takeIf { it.isNotBlank() && it != "null" }
                ?: channelId
            val params = browseEndpoint?.optString("params")
                ?.takeIf { it.isNotBlank() && it != "null" }
            endpoints[key] = ChannelBrowseEndpoint(browseId, params)
        }
        return endpoints
    }

    private fun parseInnerTubeBrowseResponse(root: JSONObject): FeedPage {
        val items = extractVideosRecursively(root)
        var continuation: String? = null

        fun traverse(node: Any?) {
            when (node) {
                is JSONObject -> {
                    if (node.has("continuationItemRenderer") && continuation == null) {
                        val contObj = node.optJSONObject("continuationItemRenderer")
                        continuation = contObj?.optJSONObject("continuationEndpoint")
                            ?.optJSONObject("continuationCommand")?.optString("token")
                            ?.takeIf(String::isNotBlank)
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        traverse(node.opt(key))
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) traverse(node.opt(i))
                }
            }
        }

        traverse(root)
        return FeedPage(
            items = items.distinctBy { it.id },
            continuationToken = continuation,
            channelHeader = parseChannelHeader(root)
        )
    }

    /** Walks every object and array so renderer nesting changes do not hide channel uploads. */
    private fun extractVideosRecursively(root: Any?): List<FeedVideoItem> {
        val extracted = mutableListOf<FeedVideoItem>()
        val rendererKeys = setOf("videoRenderer", "gridVideoRenderer", "compactVideoRenderer", "playlistVideoRenderer", "lockupViewModel")

        fun visit(node: Any?) {
            when (node) {
                is JSONObject -> {
                    if (node.has("reelItemRenderer") || node.has("shortsLockupViewModel")) return
                    rendererKeys.forEach { key ->
                        node.optJSONObject(key)?.let { renderer ->
                            val parsed = if (key == "lockupViewModel") parseLockupVideo(renderer) else parseVideoRenderer(renderer)
                            parsed?.let(extracted::add)
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if (key !in rendererKeys) visit(node.opt(key))
                    }
                }
                is JSONArray -> for (index in 0 until node.length()) visit(node.opt(index))
            }
        }

        visit(root)
        return extracted.asSequence()
            .filterNot { it.isShort || it.url.contains("/shorts/", ignoreCase = true) }
            .distinctBy { it.id }
            .toList()
    }

    private fun parseLockupVideo(lockup: JSONObject): FeedVideoItem? {
        val videoId = lockup.optString("contentId").takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return null
        val metadata = lockup.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
        val title = extractNestedText(metadata?.opt("title")).ifBlank { return null }
        val contentImage = lockup.opt("contentImage")
        val thumbModel = findObject(contentImage, "thumbnailViewModel")
            ?: findObject(contentImage, "collectionThumbnailViewModel")
        val thumbnail = thumbModel?.let { findObject(it, "image")?.let(::thumbnailUrl) }.orEmpty()
            .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
        val metadataText = extractNestedText(metadata?.opt("metadata"))
        val metadataParts = metadataText.split(" • ").map(String::trim).filter(String::isNotBlank)
        val viewCountText = metadataParts.firstOrNull { part ->
            part.contains(Regex("[0-9]")) && part.contains(Regex("view|lượt xem|đang xem|watching", RegexOption.IGNORE_CASE))
        }.orEmpty()
        val publishedText = metadataParts.firstOrNull { part ->
            part.contains(Regex("\\d+\\s*(giây|phút|giờ|ngày|tuần|tháng|năm|seconds?|minutes?|hours?|days?|weeks?|months?|years?)", RegexOption.IGNORE_CASE))
        }.orEmpty()
        val channelName = metadataParts.firstOrNull { part -> part != viewCountText && part != publishedText }
            ?.takeUnless { it.contains(Regex("[0-9]")) && it.contains(Regex("view|lượt xem|đang xem|watching", RegexOption.IGNORE_CASE)) }
            .orEmpty()
        val ownerEndpoint = findObject(metadata, "browseEndpoint")
            ?.takeIf { it.optString("browseId").startsWith("UC") }
            ?: findObject(lockup, "browseEndpoint")
                ?.takeIf { it.optString("browseId").startsWith("UC") }
        val channelBrowseId = ownerEndpoint?.optString("browseId")?.takeIf { it.startsWith("UC") }.orEmpty()
        val avatar = sequenceOf(metadata, lockup)
            .filterNotNull()
            .flatMap { avatarRoot -> sequenceOf("avatarViewModel", "channelThumbnailSupportedRenderers", "channelThumbnailRenderer")
                .mapNotNull { key -> findObject(avatarRoot, key)?.let { candidate ->
                findObject(candidate, "image")?.let(::thumbnailUrl)
                    ?: findObject(candidate, "thumbnail")?.let(::thumbnailUrl)
                } }
            }
            .firstOrNull(String::isNotBlank).orEmpty()
            .ifBlank {
                findObject(lockup, "decoratedAvatarViewModel")
                    ?.let { findObject(it, "avatarViewModel") ?: findObject(it, "avatar") }
                    ?.let { findObject(it, "image")?.let(::thumbnailUrl).orEmpty() }
                    .orEmpty()
            }
        val publishedAt = parsePublishedAtMillis(metadataText)
        val published = formatPublishedTime(publishedText, parsePublishedAtMillis(publishedText).takeIf { it > 0L } ?: publishedAt)
        val durationText = extractDurationText(lockup, contentImage)
        val durationSeconds = parseDurationSeconds(durationText)
        val hasFixedDuration = hasFixedDuration(durationText)
        val hasLiveBadge = hasLiveOverlayBadge(contentImage) || hasLiveOverlayBadge(lockup)
        val elapsedUpload = isElapsedUploadText(publishedText)
        val liveMarker = !hasFixedDuration && !elapsedUpload && (
            viewCountText.contains("đang xem", ignoreCase = true) ||
                viewCountText.contains("watching", ignoreCase = true) ||
                hasLiveBadge
            )
        val contentType = lockup.optString("contentType")
        if (contentType.isNotBlank() && contentType != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        return FeedVideoItem(
            id = videoId,
            url = "https://www.youtube.com/watch?v=$videoId",
            title = title,
            channelName = channelName,
            channelAvatarUrl = avatar,
            thumbnailUrl = thumbnail,
            durationText = durationText,
            viewCountText = viewCountText,
            publishedTimeText = published,
            publishedAtMillis = publishedAt,
            durationMs = durationSeconds * 1_000L,
            isLive = liveMarker,
            channelBrowseId = channelBrowseId
        )
    }

    private fun parseVideoRenderer(obj: JSONObject): FeedVideoItem? {
        val videoId = obj.optString("videoId").takeIf { it.isNotBlank() && it != "null" }
            ?: obj.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("videoId")
                ?.takeIf { it.isNotBlank() && it != "null" }
            ?: findObject(obj, "watchEndpoint")?.optString("videoId")
                ?.takeIf { it.isNotBlank() && it != "null" }
            ?: return null
        val title = extractPreferredText(obj.opt("title"))
            .ifBlank { extractPreferredText(obj.opt("headline")) }
            .ifBlank { extractTextValue(obj.optJSONObject("accessibility")?.opt("accessibilityData")) }
            .ifBlank { return null }
        val channelName = extractNestedText(obj.opt("ownerText"))
            .ifBlank { extractNestedText(obj.opt("shortBylineText")) }
            .ifBlank { extractNestedText(obj.opt("longBylineText")) }
        val channelBrowseId = sequenceOf("ownerText", "shortBylineText", "longBylineText")
            .mapNotNull { key ->
                findObject(obj.opt(key), "browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("UC") }
            }.firstOrNull().orEmpty()

        val thumbnailUrl = obj.optJSONObject("thumbnail")?.let(::thumbnailUrl).orEmpty()
            .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }

        val avatarUrl = findObject(obj, "channelThumbnailSupportedRenderers")
            ?.let { findObject(it, "channelThumbnailWithLinkRenderer") ?: it }
            ?.let { findObject(it, "thumbnail")?.let(::thumbnailUrl).orEmpty() }
            .orEmpty()
            .ifBlank {
                findObject(obj, "ownerText")?.let { findObject(it, "avatar")?.let(::thumbnailUrl).orEmpty() }.orEmpty()
            }
            .ifBlank {
                findObject(obj, "avatarViewModel")?.let { findObject(it, "image")?.let(::thumbnailUrl).orEmpty() }.orEmpty()
            }
            .ifBlank {
                findObject(obj, "decoratedAvatarViewModel")
                    ?.let { findObject(it, "avatarViewModel") ?: findObject(it, "avatar") }
                    ?.let { findObject(it, "image")?.let(::thumbnailUrl).orEmpty() }.orEmpty()
            }
            .ifBlank {
                sequenceOf("channelThumbnail", "channelThumbnailRenderer", "avatar")
                    .mapNotNull { key -> findObject(obj, key)?.let(::thumbnailUrl) }
                    .firstOrNull(String::isNotBlank).orEmpty()
            }

        val rawDurationSeconds = obj.optString("lengthSeconds").toLongOrNull() ?: 0L
        val durationText = extractDurationText(obj, obj.opt("thumbnailOverlays"))
            .ifBlank { formatDuration(rawDurationSeconds) }
        val durationSeconds = rawDurationSeconds.takeIf { it > 0L } ?: parseDurationSeconds(durationText)
        val viewCountText = extractNestedText(obj.opt("shortViewCountText"))
            .ifBlank { extractNestedText(obj.opt("viewCountText")) }
            .ifBlank { extractNestedText(obj.opt("videoInfo")) }
        val publishedText = extractNestedText(obj.opt("publishedTimeText"))
        val publishedAtMillis = parsePublishedAtMillis(publishedText)
        val watchedPercent = findWatchedPercent(obj.optJSONArray("thumbnailOverlays"))
        val liveStatus = findObject(obj, "thumbnailOverlayTimeStatusRenderer")
        val liveStatusStyle = liveStatus?.optString("style").orEmpty()
        val liveStatusText = extractPreferredText(liveStatus?.opt("text"))
        val activeLiveBadge = hasBadgeStyle(obj.optJSONArray("badges"), "BADGE_STYLE_TYPE_LIVE_NOW") ||
            hasLiveOverlayBadge(obj)
        val liveViewerCount = viewCountText.contains("đang xem", ignoreCase = true) ||
            viewCountText.contains("watching", ignoreCase = true)
        val liveOverlay = liveStatusStyle.equals("LIVE", ignoreCase = true) ||
            liveStatusText.contains("LIVE", ignoreCase = true) ||
            liveStatusText.contains("trực tiếp", ignoreCase = true)
        val elapsedUpload = isElapsedUploadText(publishedText)
        val hasFixedDuration = hasFixedDuration(durationText)
        val isLive = !hasFixedDuration && !elapsedUpload &&
            (liveOverlay || liveViewerCount || activeLiveBadge)
        val isPremiere = !isLive && !hasFixedDuration && !elapsedUpload &&
            (hasPremiereMarker(obj.optJSONArray("badges")) || hasPremiereMarker(obj.optJSONArray("thumbnailOverlays")))

        return FeedVideoItem(
            id = videoId,
            url = "https://www.youtube.com/watch?v=$videoId",
            title = title,
            channelName = channelName,
            channelAvatarUrl = avatarUrl,
            thumbnailUrl = thumbnailUrl,
            durationText = durationText,
            viewCountText = viewCountText,
            publishedTimeText = formatPublishedTime(publishedText, publishedAtMillis),
            publishedAtMillis = publishedAtMillis,
            durationMs = durationSeconds * 1_000L,
            resumePositionMs = durationSeconds * 10L * watchedPercent,
            isLive = isLive,
            channelBrowseId = channelBrowseId,
            isShort = findObject(obj, "reelWatchEndpoint") != null ||
                obj.optJSONObject("navigationEndpoint")?.has("reelWatchEndpoint") == true,
            isPremiere = isPremiere
        )
    }

    private fun hasFixedDuration(durationText: String): Boolean =
        durationText.trim().matches(Regex("\\d{1,3}:\\d{2}(?::\\d{2})?"))

    private fun isElapsedUploadText(text: String): Boolean {
        val normalized = text.trim().lowercase()
        return normalized.contains("trước") || normalized.contains("ago") ||
            normalized.contains("đã phát trực tiếp") || normalized.contains("streamed")
    }

    private fun hasBadgeStyle(badges: JSONArray?, expectedStyle: String): Boolean {
        if (badges == null) return false
        for (index in 0 until badges.length()) {
            val renderer = findObject(badges.opt(index), "metadataBadgeRenderer") ?: continue
            if (renderer.optString("style") == expectedStyle) return true
        }
        return false
    }

    private fun hasPremiereMarker(root: Any?): Boolean {
        fun visit(node: Any?): Boolean = when (node) {
            is JSONObject -> {
                val rendererStyle = node.optString("style").uppercase()
                val text = (extractPreferredText(node.opt("text")) + " " + node.optString("label")).uppercase()
                rendererStyle.contains("PREMIERE") || rendererStyle.contains("UPCOMING") ||
                    text.contains("PREMIERE") || text.contains("UPCOMING") || text.contains("CÔNG CHIẾU") || text.contains("SẮP DIỄN RA") ||
                    node.keys().asSequence().any { visit(node.opt(it)) }
            }
            is JSONArray -> (0 until node.length()).any { visit(node.opt(it)) }
            else -> false
        }
        return visit(root)
    }

    private fun isActiveLiveStream(streamType: org.schabi.newpipe.extractor.stream.StreamType, durationSeconds: Long, publishedText: String): Boolean {
        val durationText = formatDuration(durationSeconds)
        return streamType == org.schabi.newpipe.extractor.stream.StreamType.LIVE_STREAM &&
            !hasFixedDuration(durationText) && !isElapsedUploadText(publishedText)
    }

    private fun parseChannelRss(xml: String, channelId: String, channelName: String): List<FeedVideoItem> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(StringReader(xml))
        }
        val videos = mutableListOf<FeedVideoItem>()
        var event = parser.eventType
        var inEntry = false
        var videoId = ""
        var title = ""
        var published = ""
        var thumbnail = ""
        var views = ""
        var rssChannelName = ""

        fun resetEntry() {
            videoId = ""
            title = ""
            published = ""
            thumbnail = ""
            views = ""
            rssChannelName = ""
        }

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when {
                        parser.name == "entry" -> {
                            inEntry = true
                            resetEntry()
                        }
                        inEntry && parser.name == "videoId" -> videoId = parser.nextText().trim()
                        inEntry && parser.name == "title" -> title = parser.nextText().trim()
                        inEntry && parser.name == "published" -> published = parser.nextText().trim()
                        inEntry && parser.name == "name" -> rssChannelName = parser.nextText().trim()
                        inEntry && parser.name == "thumbnail" -> {
                            val candidate = parser.getAttributeValue(null, "url").orEmpty()
                            if (candidate.isNotBlank()) thumbnail = normalizeImageUrl(candidate)
                        }
                        inEntry && parser.name == "statistics" -> {
                            views = parser.getAttributeValue(null, "views").orEmpty()
                        }
                    }
                }
                XmlPullParser.END_TAG -> if (parser.name == "entry" && inEntry) {
                    if (videoId.isNotBlank()) {
                        val itemUrl = "https://www.youtube.com/watch?v=$videoId"
                        val normalizedThumb = thumbnail.ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
                        videos += FeedVideoItem(
                            id = videoId,
                            url = itemUrl,
                            title = title.ifBlank { "Video $videoId" },
                            channelName = rssChannelName.ifBlank { channelName },
                            channelAvatarUrl = "",
                            thumbnailUrl = normalizedThumb,
                            durationText = "",
                            viewCountText = views,
                            publishedTimeText = formatPublishedAge(published),
                            publishedAtMillis = parsePublishedAtMillis(published),
                            channelBrowseId = channelId,
                            isShort = itemUrl.contains("/shorts/", ignoreCase = true)
                        )
                    }
                    inEntry = false
                }
            }
            event = parser.next()
        }
        return videos.distinctBy { it.id }
    }

    private fun extractPreferredText(value: Any?): String = when (value) {
        is String -> value
        is JSONObject -> {
            value.optJSONArray("runs")?.let { runs ->
                buildString {
                    for (index in 0 until runs.length()) append(extractPreferredText(runs.opt(index)))
                }
            }.orEmpty().ifBlank { value.optString("simpleText") }
                .ifBlank { value.optString("text") }
        }
        is JSONArray -> (0 until value.length()).joinToString("") { extractPreferredText(value.opt(it)) }
        else -> ""
    }

    private fun extractDurationFromOverlays(overlays: JSONArray?): String {
        if (overlays == null) return ""
        for (index in 0 until overlays.length()) {
            val status = findObject(overlays.opt(index), "thumbnailOverlayTimeStatusRenderer") ?: continue
            extractPreferredText(status.opt("text")).takeIf { hasFixedDuration(it) }?.let { return it.trim() }
        }
        return ""
    }

    private fun extractDurationText(container: JSONObject?, extraNode: Any? = null): String {
        if (container != null) {
            extractPreferredText(container.opt("lengthText")).trim()
                .takeIf(::hasFixedDuration)
                ?.let { return it }
            extractDurationFromOverlays(container.optJSONArray("thumbnailOverlays"))
                .takeIf { it.isNotBlank() }
                ?.let { return it }
            container.optString("lengthSeconds").toLongOrNull()?.takeIf { it > 0L }?.let {
                return formatDuration(it)
            }
        }
        extractDurationFromBadgeViewModels(extraNode)?.let { return it }
        extractDurationFromBadgeViewModels(container)?.let { return it }
        extractDurationFromAccessibility(container)?.let { return it }
        return ""
    }

    private fun extractDurationFromBadgeViewModels(root: Any?): String? {
        fun visit(node: Any?): String? = when (node) {
            is JSONObject -> {
                node.optJSONObject("thumbnailBadgeViewModel")?.let { badge ->
                    val text = extractPreferredText(badge.opt("text")).trim()
                    if (hasFixedDuration(text)) return text
                }
                node.optJSONObject("thumbnailOverlayTimeStatusRenderer")?.let { status ->
                    val text = extractPreferredText(status.opt("text")).trim()
                    if (hasFixedDuration(text)) return text
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    visit(node.opt(keys.next()))?.let { return it }
                }
                null
            }
            is JSONArray -> {
                for (index in 0 until node.length()) {
                    visit(node.opt(index))?.let { return it }
                }
                null
            }
            else -> null
        }
        return visit(root)
    }

    private fun extractDurationFromAccessibility(container: JSONObject?): String? {
        if (container == null) return null
        val labels = mutableListOf<String>()
        fun collect(node: Any?) {
            when (node) {
                is JSONObject -> {
                    node.optJSONObject("accessibilityData")?.optString("label")
                        ?.takeIf(String::isNotBlank)?.let(labels::add)
                    node.optJSONObject("accessibilityContext")?.optString("label")
                        ?.takeIf(String::isNotBlank)?.let(labels::add)
                    val keys = node.keys()
                    while (keys.hasNext()) collect(node.opt(keys.next()))
                }
                is JSONArray -> for (index in 0 until node.length()) collect(node.opt(index))
            }
        }
        collect(container)
        val hoursRe = Regex("(\\d+)\\s*(?:giờ|hours?|hrs?)", RegexOption.IGNORE_CASE)
        val minsRe = Regex("(\\d+)\\s*(?:phút|minutes?|mins?)", RegexOption.IGNORE_CASE)
        val secsRe = Regex("(\\d+)\\s*(?:giây|seconds?|secs?)", RegexOption.IGNORE_CASE)
        for (label in labels) {
            val h = hoursRe.find(label)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val m = minsRe.find(label)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val s = secsRe.find(label)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val total = h * 3_600L + m * 60L + s
            if (total > 0L) return formatDuration(total)
        }
        return null
    }

    private fun hasLiveOverlayBadge(root: Any?): Boolean {
        val liveWordRegex = Regex("""\bLIVE\b""", RegexOption.IGNORE_CASE)
        fun isLiveText(raw: String): Boolean {
            val upper = raw.trim().uppercase()
            if (upper.isBlank()) return false
            if (upper.contains("ĐÃ PHÁT TRỰC TIẾP") || upper.contains("STREAMED")) return false
            return upper == "LIVE" ||
                liveWordRegex.containsMatchIn(upper) ||
                upper.contains("TRỰC TIẾP")
        }
        fun visit(node: Any?): Boolean = when (node) {
            is JSONObject -> {
                node.optJSONObject("thumbnailBadgeViewModel")?.let { badge ->
                    val style = badge.optString("badgeStyle").uppercase()
                    val text = extractPreferredText(badge.opt("text"))
                    if (style.contains("LIVE") || isLiveText(text)) return true
                }
                node.optJSONObject("thumbnailOverlayTimeStatusRenderer")?.let { status ->
                    val style = status.optString("style").uppercase()
                    val text = extractPreferredText(status.opt("text"))
                    if (style == "LIVE" || isLiveText(text)) return true
                }
                node.optJSONObject("metadataBadgeRenderer")?.let { badge ->
                    val style = badge.optString("style").uppercase()
                    val label = badge.optString("label")
                    if (style == "BADGE_STYLE_TYPE_LIVE_NOW" || isLiveText(label)) return true
                }
                node.keys().asSequence().any { visit(node.opt(it)) }
            }
            is JSONArray -> (0 until node.length()).any { visit(node.opt(it)) }
            else -> false
        }
        return visit(root)
    }

    private fun parseDurationSeconds(text: String): Long {
        val trimmed = text.trim()
        if (!hasFixedDuration(trimmed)) return 0L
        val parts = trimmed.split(':').mapNotNull(String::toLongOrNull)
        if (parts.isEmpty()) return 0L
        return parts.fold(0L) { total, part -> total * 60L + part }
    }

    private fun formatPublishedAge(published: String): String {
        val epoch = runCatching { Instant.parse(published).toEpochMilli() }.getOrNull() ?: return published
        val ageSeconds = ((System.currentTimeMillis() - epoch) / 1_000L).coerceAtLeast(0L)
        return when {
            ageSeconds < 60L -> "${ageSeconds} giây trước"
            ageSeconds < 3_600L -> "${ageSeconds / 60L} phút trước"
            ageSeconds < 86_400L -> "${ageSeconds / 3_600L} giờ trước"
            ageSeconds < 604_800L -> "${ageSeconds / 86_400L} ngày trước"
            ageSeconds < 2_592_000L -> "${ageSeconds / 604_800L} tuần trước"
            ageSeconds < 31_536_000L -> "${ageSeconds / 2_592_000L} tháng trước"
            else -> "${ageSeconds / 31_536_000L} năm trước"
        }
    }

    private fun sortSubscriptionVideos(videos: List<FeedVideoItem>): List<FeedVideoItem> {
        val live = videos.filter { it.isLive }
        val nonLive = videos.filterNot { it.isLive }
        val dated = nonLive.filter { it.publishedAtMillis > 0L }.sortedByDescending { it.publishedAtMillis }
        val queues = nonLive.filter { it.publishedAtMillis <= 0L }
            .groupBy { it.channelBrowseId.ifBlank { it.channelName.ifBlank { it.id } } }
            .mapValues { it.value.toMutableList() }
            .toMutableMap()
        val interleaved = mutableListOf<FeedVideoItem>()
        while (queues.isNotEmpty()) {
            val iterator = queues.entries.iterator()
            while (iterator.hasNext()) {
                val (_, queue) = iterator.next()
                if (queue.isNotEmpty()) interleaved += queue.removeAt(0)
                if (queue.isEmpty()) iterator.remove()
            }
        }
        return live + dated + interleaved
    }

    /** Keep each channel's own order while preventing one large source from dominating Home. */
    private fun mixVideosAcrossChannels(videos: List<FeedVideoItem>): List<FeedVideoItem> {
        val queues = linkedMapOf<String, ArrayDeque<FeedVideoItem>>()
        videos.distinctBy { it.id }.forEach { video ->
            val channelKey = video.channelBrowseId.ifBlank {
                video.channelName.trim().ifBlank { "unknown:${video.id}" }
            }
            queues.getOrPut(channelKey) { ArrayDeque() }.addLast(video)
        }
        val mixed = ArrayList<FeedVideoItem>(videos.size)
        while (queues.isNotEmpty()) {
            val iterator = queues.entries.iterator()
            while (iterator.hasNext()) {
                val queue = iterator.next().value
                mixed += queue.removeFirst()
                if (queue.isEmpty()) iterator.remove()
            }
        }
        return mixed
    }

    private fun enrichChannelPage(page: FeedPage, channelId: String, fallbackChannelName: String): FeedPage =
        page.copy(items = page.items.map { video ->
            video.copy(
                channelName = video.channelName.ifBlank { fallbackChannelName },
                channelBrowseId = video.channelBrowseId.ifBlank { channelId },
                thumbnailUrl = video.thumbnailUrl.ifBlank { "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg" }
            )
        })

    private fun enrichAndSortChannelPage(page: FeedPage, channelId: String, fallbackChannelName: String): FeedPage {
        val enriched = enrichChannelPage(page, channelId, fallbackChannelName)
        val now = System.currentTimeMillis()
        return enriched.copy(items = enriched.items.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<FeedVideoItem>> { it.value.isLive }
                    .thenBy { video ->
                        val item = video.value
                        if (item.publishedAtMillis > 0L) {
                            ((now - item.publishedAtMillis) / 1_000L).coerceAtLeast(0L)
                        } else {
                            recencyAgeSeconds(item.publishedTimeText, item.isLive)
                        }
                    }
                    .thenBy { it.index }
            )
            .map { it.value })
    }

    private fun parsePlaylistBrowseResponse(root: JSONObject): ChannelPlaylistPage {
        val playlists = linkedMapOf<String, ChannelPlaylistItem>()
        var continuation: String? = null

        fun add(id: String, title: String, thumbnail: String, count: String) {
            val normalizedId = id.removePrefix("VL")
            if (normalizedId.isNotBlank() && title.isNotBlank()) {
                playlists.putIfAbsent(normalizedId, ChannelPlaylistItem(normalizedId, title, normalizeImageUrl(thumbnail), count))
            }
        }

        fun visit(node: Any?) {
            when (node) {
                is JSONObject -> {
                    node.optJSONObject("gridPlaylistRenderer")?.let { renderer ->
                        val id = renderer.optString("playlistId")
                        val thumbs = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                        val thumbnail = thumbs?.optJSONObject((thumbs.length() - 1).coerceAtLeast(0))?.optString("url").orEmpty()
                        add(id, extractText(renderer.optJSONObject("title")), thumbnail, extractText(renderer.optJSONObject("videoCountText")))
                    }
                    node.optJSONObject("playlistRenderer")?.let { renderer ->
                        val id = renderer.optString("playlistId")
                        val thumbnail = renderer.optJSONObject("thumbnail")?.let(::thumbnailUrl).orEmpty()
                            .ifBlank { renderer.optJSONObject("thumbnails")?.let(::thumbnailUrl).orEmpty() }
                        add(id, extractText(renderer.optJSONObject("title")), thumbnail, extractText(renderer.optJSONObject("videoCountText")))
                    }
                    node.optJSONObject("compactPlaylistRenderer")?.let { renderer ->
                        val id = renderer.optString("playlistId")
                        val thumbnail = renderer.optJSONObject("thumbnail")?.let(::thumbnailUrl).orEmpty()
                        add(id, extractText(renderer.optJSONObject("title")), thumbnail, extractText(renderer.optJSONObject("videoCountText")))
                    }
                    node.optJSONObject("lockupViewModel")?.let { lockup ->
                        val contentId = lockup.optString("contentId")
                        val contentType = lockup.optString("contentType")
                        val id = contentId.takeIf {
                            contentType == "LOCKUP_CONTENT_TYPE_PLAYLIST" ||
                                it.startsWith("PL") || it.startsWith("OL") || it.startsWith("UU")
                        }.orEmpty()
                        val metadata = lockup.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                        val titleNode = metadata?.opt("title")
                        val title = extractNestedText(titleNode)
                        val contentImage = lockup.opt("contentImage")
                        val imageViewModel = findObject(contentImage, "collectionThumbnailViewModel")
                            ?: findObject(contentImage, "thumbnailViewModel")
                        val thumbnail = imageViewModel?.let { findObject(it, "image")?.let(::thumbnailUrl) }.orEmpty()
                            .ifBlank { findObject(contentImage, "image")?.let(::thumbnailUrl).orEmpty() }
                        val metadataNode = metadata?.opt("metadata")
                        val metadataParts = extractNestedText(metadataNode).split(" • ")
                        val count = metadataParts.firstOrNull {
                            it.contains(Regex("\\d")) && it.contains(Regex("video|videos|clip|danh sách", RegexOption.IGNORE_CASE))
                        }.orEmpty().ifBlank {
                            metadataParts.firstOrNull { it.matches(Regex("[\\d., ]+")) }.orEmpty()
                        }.ifBlank {
                            findObject(lockup, "videoCountText")?.let(::extractText).orEmpty()
                        }
                        add(id, title, thumbnail, count)
                    }
                    if (continuation == null && node.has("continuationItemRenderer")) {
                        continuation = node.optJSONObject("continuationItemRenderer")
                            ?.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand")
                            ?.optString("token")?.takeIf(String::isNotBlank)
                    }
                    node.keys().forEachRemaining { key ->
                        if (key !in setOf("gridPlaylistRenderer", "playlistRenderer", "compactPlaylistRenderer", "lockupViewModel", "continuationItemRenderer")) visit(node.opt(key))
                    }
                }
                is JSONArray -> for (index in 0 until node.length()) visit(node.opt(index))
            }
        }
        visit(root)
        return ChannelPlaylistPage(playlists.values.toList(), continuation)
    }

    private fun parseSubscribedChannels(root: JSONObject): Pair<List<SubscribedChannel>, String?> {
        val channels = linkedMapOf<String, SubscribedChannel>()
        var continuation: String? = null

        fun visit(node: Any?) {
            when (node) {
                is JSONObject -> {
                    listOf("channelRenderer", "gridChannelRenderer", "subscriptionChannelRenderer").forEach { key ->
                        node.optJSONObject(key)?.let { renderer ->
                            val id = renderer.optString("channelId")
                                .ifBlank { renderer.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty() }
                            val title = extractText(renderer.optJSONObject("title")).ifBlank { renderer.optString("title") }
                            val avatar = sequenceOf("thumbnail", "avatar", "channelThumbnail")
                                .mapNotNull { key -> renderer.optJSONObject(key)?.let(::thumbnailUrl) }
                                .firstOrNull { it.isNotBlank() }
                                .orEmpty()
                                .ifBlank {
                                    findObject(renderer, "avatarViewModel")
                                        ?.optJSONObject("image")?.let(::thumbnailUrl).orEmpty()
                                }
                                .ifBlank {
                                    findObject(renderer, "channelThumbnailRenderer")
                                        ?.optJSONObject("thumbnail")?.let(::thumbnailUrl).orEmpty()
                                }
                            if (id.startsWith("UC") && title.isNotBlank()) channels[id] = SubscribedChannel(id, title, avatar)
                        }
                    }
                    if (continuation == null && node.has("continuationItemRenderer")) {
                        continuation = node.optJSONObject("continuationItemRenderer")
                            ?.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand")
                            ?.optString("token")?.takeIf(String::isNotBlank)
                    }
                    node.keys().forEachRemaining { visit(node.opt(it)) }
                }
                is JSONArray -> for (index in 0 until node.length()) visit(node.opt(index))
            }
        }
        visit(root)
        Log.d(TAG, "FEchannels parsed channels=${channels.size}, continuation=${continuation != null}")
        return channels.values.toList() to continuation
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

    private fun thumbnailUrl(image: JSONObject): String {
        val thumbnails = image.optJSONArray("thumbnails")
        val sources = image.optJSONArray("sources")
        val candidates = thumbnails?.takeIf { it.length() > 0 } ?: sources
        val rawUrl = candidates?.let { array ->
            (array.length() - 1 downTo 0).firstNotNullOfOrNull { index ->
                array.optJSONObject(index)?.optString("url")?.takeIf(String::isNotBlank)
            }
        }.orEmpty()
        return normalizeImageUrl(rawUrl)
    }

    private fun normalizeImageUrl(url: String): String = when {
        url.startsWith("//") -> "https:$url"
        else -> url
    }

    private fun parseChannelHeader(root: JSONObject): ChannelHeaderData? {
        val c4Header = findObject(root, "c4TabbedHeaderRenderer")
        val pageHeader = findObject(root, "pageHeaderRenderer")
        val pageViewModel = pageHeader?.optJSONObject("content")?.optJSONObject("pageHeaderViewModel")
            ?: findObject(root, "pageHeaderViewModel")
        val pageImage = pageViewModel?.optJSONObject("image")
        val decoratedAvatar = pageImage?.optJSONObject("decoratedAvatarViewModel")
            ?.optJSONObject("avatar")?.optJSONObject("avatarViewModel")?.optJSONObject("image")
        val avatar = c4Header?.optJSONObject("avatar")?.let(::thumbnailUrl).orEmpty()
            .ifBlank { decoratedAvatar?.let(::thumbnailUrl).orEmpty() }
        val banner = c4Header?.optJSONObject("banner")?.let(::thumbnailUrl).orEmpty()
            .ifBlank { c4Header?.optJSONObject("mobileBanner")?.let(::thumbnailUrl).orEmpty() }
            .ifBlank { pageViewModel?.optJSONObject("banner")?.optJSONObject("image")?.let(::thumbnailUrl).orEmpty() }
            .ifBlank { pageHeader?.optJSONObject("banner")?.let(::thumbnailUrl).orEmpty() }
        val description = extractTextValue(c4Header?.opt("description"))
            .ifBlank { extractTextValue(pageViewModel?.opt("description")) }
        return if (c4Header == null && pageHeader == null && avatar.isBlank() && banner.isBlank() && description.isBlank()) {
            null
        } else ChannelHeaderData(avatar, banner, description)
    }

    private fun findObject(root: Any?, field: String): JSONObject? = when (root) {
        is JSONObject -> root.optJSONObject(field)
            ?: root.keys().asSequence().mapNotNull { findObject(root.opt(it), field) }.firstOrNull()
        is JSONArray -> (0 until root.length()).asSequence().mapNotNull { findObject(root.opt(it), field) }.firstOrNull()
        else -> null
    }

    private fun extractTextValue(value: Any?): String = when (value) {
        is String -> value
        is JSONObject -> extractText(value)
        is JSONArray -> (0 until value.length()).joinToString("") { extractTextValue(value.opt(it)) }
        else -> ""
    }

    private fun extractNestedText(value: Any?): String = when (value) {
        is String -> value
        is JSONArray -> (0 until value.length()).mapNotNull { index ->
            extractNestedText(value.opt(index)).takeIf(String::isNotBlank)
        }.joinToString(" • ")
        is JSONObject -> extractText(value).ifBlank {
            listOf(
                "content", "metadata", "contentMetadataViewModel", "metadataRows", "metadataParts",
                "metadataPart", "text", "runs", "title", "subtitle"
            ).asSequence().mapNotNull { key -> value.opt(key)?.let(::extractNestedText) }
                .firstOrNull(String::isNotBlank).orEmpty()
        }
        else -> ""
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
            channelAvatarUrl = normalizeImageUrl(uploaderAvatars.orEmpty().maxByOrNull { it.width }?.url.orEmpty()),
            thumbnailUrl = normalizeImageUrl(thumbnails.orEmpty().maxByOrNull { it.width }?.url.orEmpty()),
            durationText = formatDuration(duration),
            viewCountText = formatViewCount(viewCount),
            publishedTimeText = formatPublishedTime(textualUploadDate.orEmpty(), parsePublishedAtMillis(textualUploadDate.orEmpty())),
            publishedAtMillis = parsePublishedAtMillis(textualUploadDate.orEmpty()),
            durationMs = duration.coerceAtLeast(0L) * 1_000L,
            isLive = isActiveLiveStream(streamType, duration, textualUploadDate.orEmpty()),
            isPremiere = duration <= 0L && streamType.name.contains("UPCOMING", ignoreCase = true) &&
                !isElapsedUploadText(textualUploadDate.orEmpty()),
            channelBrowseId = uploaderUrl.orEmpty().substringAfter("/channel/", "").substringBefore('/').takeIf { it.startsWith("UC") }.orEmpty()
        )
    }

    companion object {
        private const val TAG = "YouTubeFeedRepository"
        private const val DIAGNOSTIC_TAG = "CleanTuberChannel"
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
            if (views <= 0L) return ""
            return when {
                views >= 1_000_000_000L -> String.format("%.1f T lượt xem", views / 1_000_000_000.0)
                views >= 1_000_000L -> String.format("%.1f Tr lượt xem", views / 1_000_000.0)
                views >= 1_000L -> "${views / 1_000L} N lượt xem"
                else -> "$views lượt xem"
            }
        }

        fun formatViewCountText(value: String): String {
            val trimmed = value.trim()
            if (trimmed.matches(Regex("0+(?:[.,]0+)?\\s*(?:lượt xem|views?)?", RegexOption.IGNORE_CASE))) return ""
            if (Regex("\\b(N|Tr|T|K|M|B)\\b", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) return trimmed
            val numeric = trimmed.replace(Regex("[^0-9]"), "").toLongOrNull()
            return if (numeric != null) formatViewCount(numeric) else trimmed
        }

        fun parsePublishedAtMillis(value: String): Long {
            if (value.isBlank()) return 0L
            runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()?.let { return it }
            val match = Regex("(\\d+)\\s*(giây|phút|giờ|ngày|tuần|tháng|năm|seconds?|minutes?|hours?|days?|weeks?|months?|years?)", RegexOption.IGNORE_CASE)
                .find(value) ?: return 0L
            val amount = match.groupValues[1].toLongOrNull() ?: return 0L
            val unit = match.groupValues[2].lowercase()
            val multiplier = when {
                unit.startsWith("giây") || unit.startsWith("second") -> 1_000L
                unit.startsWith("phút") || unit.startsWith("minute") -> 60_000L
                unit.startsWith("giờ") || unit.startsWith("hour") -> 3_600_000L
                unit.startsWith("ngày") || unit.startsWith("day") -> 86_400_000L
                unit.startsWith("tuần") || unit.startsWith("week") -> 604_800_000L
                unit.startsWith("tháng") || unit.startsWith("month") -> 2_592_000_000L
                else -> 31_536_000_000L
            }
            return (System.currentTimeMillis() - amount * multiplier).coerceAtLeast(0L)
        }

        fun recencyAgeSeconds(publishedText: String, isLive: Boolean): Long {
            if (isLive) return 0L
            val match = Regex("(\\d+)\\s*(giây|phút|giờ|ngày|tuần|tháng|năm|seconds?|minutes?|hours?|days?|weeks?|months?|years?)", RegexOption.IGNORE_CASE)
                .find(publishedText) ?: return Long.MAX_VALUE
            val amount = match.groupValues[1].toLongOrNull() ?: return Long.MAX_VALUE
            val unit = match.groupValues[2].lowercase()
            val multiplier = when {
                unit.startsWith("giây") || unit.startsWith("second") -> 1L
                unit.startsWith("phút") || unit.startsWith("minute") -> 60L
                unit.startsWith("giờ") || unit.startsWith("hour") -> 3_600L
                unit.startsWith("ngày") || unit.startsWith("day") -> 86_400L
                unit.startsWith("tuần") || unit.startsWith("week") -> 604_800L
                unit.startsWith("tháng") || unit.startsWith("month") -> 2_592_000L
                else -> 31_536_000L
            }
            return amount * multiplier
        }

        fun formatPublishedTime(value: String, publishedAtMillis: Long = 0L): String {
            val timestamp = publishedAtMillis.takeIf { it > 0L }
                ?: runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
                ?: return value
            val ageSeconds = ((System.currentTimeMillis() - timestamp) / 1_000L).coerceAtLeast(0L)
            return when {
                ageSeconds < 60L -> "vừa xong"
                ageSeconds < 3_600L -> "${ageSeconds / 60L} phút trước"
                ageSeconds < 86_400L -> "${ageSeconds / 3_600L} giờ trước"
                ageSeconds < 604_800L -> "${ageSeconds / 86_400L} ngày trước"
                ageSeconds < 2_592_000L -> "${ageSeconds / 604_800L} tuần trước"
                ageSeconds < 31_536_000L -> "${ageSeconds / 2_592_000L} tháng trước"
                else -> "${ageSeconds / 31_536_000L} năm trước"
            }
        }
    }
}
