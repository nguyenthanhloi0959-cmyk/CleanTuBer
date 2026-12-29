package com.cleantuber.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cleantuber.app.data.auth.AuthManager
import com.cleantuber.app.data.repository.FeedPage
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.data.repository.SubscribedChannel
import com.cleantuber.app.data.repository.YouTubeFeedRepository
import com.cleantuber.app.data.settings.SearchHistoryManager
import com.cleantuber.app.data.settings.WatchHistoryManager
import com.cleantuber.app.data.settings.SettingsManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page

data class TabFeedState(
    val items: List<FeedVideoItem> = emptyList(),
    val continuationToken: String? = null,
    val nextPage: Page? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: String? = null,
    val hasLoadedOnce: Boolean = false
)

data class SearchUiState(
    val query: String = "",
    val suggestions: List<String> = emptyList(),
    val items: List<FeedVideoItem> = emptyList(),
    val nextPage: Page? = null,
    val continuationToken: String? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasSearched: Boolean = false,
    val error: String? = null
)

class FeedViewModel(
    private val authManager: AuthManager,
    private val feedRepository: YouTubeFeedRepository,
    private val searchHistoryManager: SearchHistoryManager,
    private val watchHistoryManager: WatchHistoryManager,
    private val settingsManager: SettingsManager
) : ViewModel() {

    val searchHistory: StateFlow<List<String>> = searchHistoryManager.history

    private val _homeState = MutableStateFlow(TabFeedState())
    val homeState: StateFlow<TabFeedState> = _homeState.asStateFlow()

    private val _subscriptionsState = MutableStateFlow(TabFeedState())
    val subscriptionsState: StateFlow<TabFeedState> = _subscriptionsState.asStateFlow()

    private val _historyState = MutableStateFlow(TabFeedState())
    val historyState: StateFlow<TabFeedState> = _historyState.asStateFlow()

    private val _searchState = MutableStateFlow(SearchUiState())
    val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

    private var suggestionJob: Job? = null
    private var searchJob: Job? = null
    private var searchLoadMoreJob: Job? = null
    private var searchRequestId = 0L
    private var suggestionRequestId = 0L
    private val tabJobs = mutableMapOf<MutableStateFlow<TabFeedState>, Job>()
    private val tabRequestIds = mutableMapOf<MutableStateFlow<TabFeedState>, Long>()

    init {
        viewModelScope.launch {
            watchHistoryManager.history.collectLatest { localHistory ->
                _historyState.update { state ->
                    state.copy(items = mergeHistory(state.items, localHistory))
                }
            }
        }
        viewModelScope.launch {
            settingsManager.subscribedChannelIds.collectLatest {
                _homeState.update { state ->
                    if (state.items.isEmpty()) state
                    else state.copy(items = rankRecommendations(state.items))
                }
            }
        }
        viewModelScope.launch {
            authManager.isLoggedIn.collectLatest { loggedIn ->
                refreshHome()
                if (loggedIn) {
                    refreshSubscriptions()
                    refreshHistory()
                } else {
                    _subscriptionsState.value = TabFeedState(hasLoadedOnce = true)
                    _historyState.value = TabFeedState(
                        items = watchHistoryManager.history.value,
                        hasLoadedOnce = true
                    )
                }
            }
        }
    }

    fun refreshHome() = loadTabFeed(
        stateFlow = _homeState,
        isRefresh = true,
        fetcher = { _, _ -> feedRepository.getHomeFeed() }
    )

    fun loadMoreHome() {
        val current = _homeState.value
        if (current.isLoading || current.isLoadingMore) return
        if (current.continuationToken == null && current.nextPage == null) return
        loadTabFeed(
            stateFlow = _homeState,
            isRefresh = false,
            fetcher = { cont, page -> feedRepository.getHomeFeed(cont, page) }
        )
    }

    fun refreshSubscriptions() = loadTabFeed(
        stateFlow = _subscriptionsState,
        isRefresh = true,
        fetcher = { _, _ ->
            feedRepository.getSubscriptionsFeed(localChannels = localSubscribedChannels())
        }
    )

    fun loadMoreSubscriptions() {
        val current = _subscriptionsState.value
        if (current.isLoading || current.isLoadingMore || current.continuationToken == null) return
        loadTabFeed(
            stateFlow = _subscriptionsState,
            isRefresh = false,
            fetcher = { cont, _ -> feedRepository.getSubscriptionsFeed(cont, localSubscribedChannels()) }
        )
    }

    private fun localSubscribedChannels() = settingsManager.subscribedChannels.value.map {
        SubscribedChannel(it.id, it.title, it.thumbnailUrl)
    }

    fun refreshHistory() = loadTabFeed(
        stateFlow = _historyState,
        isRefresh = true,
        fetcher = { continuation, _ ->
            val remote = feedRepository.getHistoryFeed(continuation)
            if (continuation == null) {
                remote.copy(items = mergeHistory(remote.items, watchHistoryManager.history.value))
            } else remote
        }
    )

    fun loadMoreHistory() {
        val current = _historyState.value
        if (current.isLoading || current.isLoadingMore || current.continuationToken == null) return
        loadTabFeed(
            stateFlow = _historyState,
            isRefresh = false,
            fetcher = { cont, _ -> feedRepository.getHistoryFeed(cont) }
        )
    }

    fun onSearchQueryChanged(newQuery: String) {
        searchRequestId++
        suggestionRequestId++
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        _searchState.update {
            if (newQuery.isBlank()) {
                it.copy(query = newQuery, suggestions = emptyList(), hasSearched = false, isLoading = false, isLoadingMore = false)
            } else {
                it.copy(query = newQuery, hasSearched = false, isLoading = false, isLoadingMore = false)
            }
        }
        suggestionJob?.cancel()
        if (newQuery.isBlank()) {
            return
        }
        val requestId = suggestionRequestId
        suggestionJob = viewModelScope.launch {
            delay(250L)
            runCatching { feedRepository.getSearchSuggestions(newQuery) }
                .onSuccess { suggestions ->
                    if (requestId == suggestionRequestId && _searchState.value.query == newQuery) {
                        _searchState.update { it.copy(suggestions = suggestions) }
                    }
                }
        }
    }

    fun removeSearchHistory(query: String) {
        searchHistoryManager.removeQuery(query)
    }

    fun clearSearchHistory() {
        searchHistoryManager.clearAll()
    }

    fun resetSearchScreen() {
        suggestionJob?.cancel()
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        searchRequestId++
        suggestionRequestId++
        _searchState.value = SearchUiState()
    }

    fun submitSearch(query: String = _searchState.value.query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        suggestionJob?.cancel()
        suggestionRequestId++
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        val requestId = ++searchRequestId
        searchHistoryManager.addQuery(trimmed)
        _searchState.update {
            it.copy(
                query = trimmed,
                suggestions = emptyList(),
                isLoading = true,
                isLoadingMore = false,
                error = null,
                hasSearched = true
            )
        }
        searchJob = viewModelScope.launch {
            try {
                val page = feedRepository.searchVideos(trimmed)
                if (requestId != searchRequestId) return@launch
                _searchState.update {
                    it.copy(
                        items = page.items,
                        nextPage = page.nextPage,
                        continuationToken = page.continuationToken,
                        isLoading = false,
                        error = null
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                if (requestId != searchRequestId) return@launch
                _searchState.update {
                    it.copy(
                        isLoading = false,
                        error = err.message ?: "Không thể tìm kiếm."
                    )
                }
            }
        }
    }

    fun loadMoreSearch() {
        val current = _searchState.value
        if (current.isLoading || current.isLoadingMore ||
            (current.nextPage == null && current.continuationToken == null)
        ) return
        val requestId = searchRequestId
        _searchState.update { it.copy(isLoadingMore = true) }
        searchLoadMoreJob = viewModelScope.launch {
            try {
                val page = feedRepository.searchVideos(
                    current.query,
                    current.nextPage,
                    current.continuationToken
                )
                if (requestId != searchRequestId || _searchState.value.query != current.query) return@launch
                _searchState.update {
                    it.copy(
                        items = (it.items + page.items).distinctBy { item -> item.id },
                        nextPage = page.nextPage,
                        continuationToken = page.continuationToken,
                        isLoadingMore = false
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (requestId == searchRequestId) {
                    _searchState.update { it.copy(isLoadingMore = false) }
                }
            }
        }
    }

    private fun loadTabFeed(
        stateFlow: MutableStateFlow<TabFeedState>,
        isRefresh: Boolean,
        fetcher: suspend (continuationToken: String?, nextPage: Page?) -> FeedPage
    ) {
        val current = stateFlow.value
        if (!isRefresh && (current.isLoading || current.isLoadingMore)) return
        val requestId = (tabRequestIds[stateFlow] ?: 0L) + 1L
        tabRequestIds[stateFlow] = requestId
        tabJobs[stateFlow]?.cancel()
        stateFlow.update {
            if (isRefresh) {
                it.copy(isLoading = true, isLoadingMore = false, error = null)
            } else {
                it.copy(isLoadingMore = true, error = null)
            }
        }
        tabJobs[stateFlow] = viewModelScope.launch {
            try {
                val page = if (isRefresh) {
                    fetcher(null, null)
                } else {
                    fetcher(current.continuationToken, current.nextPage)
                }
                if (tabRequestIds[stateFlow] != requestId) return@launch
                stateFlow.update { prev ->
                    val merged = if (isRefresh) {
                        page.items.distinctBy { it.id }
                    } else {
                        (prev.items + page.items).distinctBy { it.id }
                    }
                    // Re-rank the complete loaded list. Ranking only the newly fetched page and
                    // appending it left old channel clusters intact and let every page restart
                    // with the same channel.
                    val ordered = if (stateFlow === _homeState) rankRecommendations(merged) else merged
                    prev.copy(
                        items = ordered,
                        continuationToken = page.continuationToken,
                        nextPage = page.nextPage,
                        isLoading = false,
                        isLoadingMore = false,
                        error = null,
                        hasLoadedOnce = true
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                if (tabRequestIds[stateFlow] != requestId) return@launch
                stateFlow.update { prev ->
                    prev.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        error = err.message ?: "Không thể tải dữ liệu.",
                        hasLoadedOnce = true
                    )
                }
            }
        }
    }

    class Factory(
        private val authManager: AuthManager,
        private val feedRepository: YouTubeFeedRepository,
        private val searchHistoryManager: SearchHistoryManager,
        private val watchHistoryManager: WatchHistoryManager,
        private val settingsManager: SettingsManager
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return FeedViewModel(authManager, feedRepository, searchHistoryManager, watchHistoryManager, settingsManager) as T
        }
    }

    private fun mergeHistory(
        accountItems: List<FeedVideoItem>,
        localItems: List<FeedVideoItem>
    ): List<FeedVideoItem> {
        val localById = localItems.associateBy { it.id }
        val accountById = accountItems.associateBy { it.id }
        val mergedLocal = localItems.map { local ->
            accountById[local.id]?.copy(
                resumePositionMs = local.resumePositionMs,
                durationMs = local.durationMs.takeIf { it > 0L } ?: accountById[local.id]?.durationMs ?: 0L,
                lastWatchedAtMs = local.lastWatchedAtMs
            ) ?: local
        }
        val remainingAccount = accountItems.filterNot { it.id in localById }
        return (mergedLocal + remainingAccount).distinctBy { it.id }
    }

    private fun rankRecommendations(items: List<FeedVideoItem>): List<FeedVideoItem> {
        if (items.isEmpty()) return items
        val now = System.currentTimeMillis()
        val history = watchHistoryManager.history.value
        val completedIds = history.filter { it.isCompleted }.mapTo(hashSetOf()) { it.id }
        val watchCounts = history.asSequence()
            .map { it.channelBrowseId }
            .filter(String::isNotBlank)
            .groupingBy { it }
            .eachCount()
        val watchCountsByName = history.asSequence()
            .map { it.channelName.trim().lowercase() }
            .filter(String::isNotBlank)
            .groupingBy { it }
            .eachCount()
        val subscribedIds = settingsManager.subscribedChannelIds.value
        val subscribedNamesLower = settingsManager.subscribedChannels.value
            .mapNotNull { it.title.trim().lowercase().takeIf(String::isNotBlank) }
            .toSet()

        val filtered = items.asSequence()
            .filterNot { it.isShort || it.url.contains("/shorts/", ignoreCase = true) }
            .filterNot { it.isCompleted || it.id in completedIds }
            .distinctBy { it.id }
            .toList()
        if (filtered.isEmpty()) return emptyList()

        val originalIndexById = filtered.withIndex().associate { (index, item) -> item.id to index }

        fun isSubscribed(video: FeedVideoItem): Boolean {
            if (video.channelBrowseId.isNotBlank() && video.channelBrowseId in subscribedIds) return true
            val normalizedName = video.channelName.trim().lowercase()
            return normalizedName.isNotBlank() && normalizedName in subscribedNamesLower
        }

        fun channelKey(video: FeedVideoItem): String = video.channelBrowseId.trim()
            .takeIf(String::isNotBlank)
            ?: video.channelName.trim().lowercase().takeIf(String::isNotBlank)
            ?: "video:${video.id}"

        fun ageSeconds(video: FeedVideoItem): Long {
            if (video.isLive) return 0L
            if (video.publishedAtMillis > 0L) {
                return ((now - video.publishedAtMillis) / 1_000L).coerceAtLeast(0L)
            }
            return YouTubeFeedRepository.recencyAgeSeconds(video.publishedTimeText, isLive = false)
        }

        fun recencyScore(video: FeedVideoItem): Int {
            if (video.isLive) return 0
            val age = ageSeconds(video)
            if (age == Long.MAX_VALUE) return 0
            val hours = age / 3_600L
            return when {
                hours < 3L -> 90
                hours < 12L -> 75
                hours < 24L -> 60
                hours < 48L -> 42   // ~1 ngày trước
                hours < 72L -> 24   // ~2 ngày trước
                hours < 96L -> 8    // ~3 ngày trước
                hours < 168L -> -18 // 4–7 ngày trước
                hours < 720L -> -40 // 7–30 ngày trước
                else -> -65         // > 30 ngày trước
            }
        }

        fun channelWatchAffinity(video: FeedVideoItem): Int {
            val byId = watchCounts[video.channelBrowseId] ?: 0
            val byName = if (byId == 0) watchCountsByName[video.channelName.trim().lowercase()] ?: 0 else 0
            return minOf((byId + byName) * 8, 40)
        }

        fun videoScore(video: FeedVideoItem): Int =
            (if (isSubscribed(video)) 70 else 0) +
                channelWatchAffinity(video) +
                recencyScore(video) +
                (if (video.isLive) 30 else 0) +
                (if (video.isPremiere) 5 else 0)

        fun diversifyByScore(pool: List<FeedVideoItem>): List<FeedVideoItem> {
            if (pool.size <= 1) return pool
            val queues = linkedMapOf<String, ArrayDeque<FeedVideoItem>>()
            pool.groupBy(::channelKey).forEach { (key, list) ->
                val sortedList = list.sortedWith(
                    compareByDescending<FeedVideoItem> { it.isLive }
                        .thenByDescending(::videoScore)
                        .thenBy { ageSeconds(it) }
                        .thenBy { originalIndexById[it.id] ?: Int.MAX_VALUE }
                )
                queues[key] = ArrayDeque(sortedList)
            }
            val result = ArrayList<FeedVideoItem>(pool.size)
            var lastChannelKey: String? = null
            while (queues.isNotEmpty()) {
                val eligibleEntries = queues.entries.filter { it.key != lastChannelKey }
                    .ifEmpty { queues.entries.toList() }
                val bestEntry = eligibleEntries.maxWith(
                    compareBy<Map.Entry<String, ArrayDeque<FeedVideoItem>>> { videoScore(it.value.first()) }
                        .thenByDescending { ageSeconds(it.value.first()) }
                        .thenByDescending { originalIndexById[it.value.first().id] ?: Int.MAX_VALUE }
                )
                val chosenKey = bestEntry.key
                val queue = bestEntry.value
                result += queue.removeFirst()
                lastChannelKey = chosenKey
                if (queue.isEmpty()) queues.remove(chosenKey)
            }
            return result
        }

        // Tier 0: Active live streams from subscribed channels always appear at the very top.
        val subscribedLive = filtered.filter { it.isLive && isSubscribed(it) }
        val remaining = filtered.filterNot { it.isLive && isSubscribed(it) }

        return diversifyByScore(subscribedLive) + diversifyByScore(remaining)
    }
}
