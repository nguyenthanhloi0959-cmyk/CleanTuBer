package com.cleantuber.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.ui.components.VideoCard
import com.cleantuber.app.ui.theme.liquidGlass
import com.cleantuber.app.ui.theme.liquidGlassCard
import com.cleantuber.app.ui.viewmodel.SearchUiState
import dev.chrisbanes.haze.HazeState

@Composable
fun SearchScreen(
    state: SearchUiState,
    searchHistory: List<String>,
    isYouTubeSignedIn: Boolean,
    hazeState: HazeState?,
    bottomPadding: Dp,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit,
    onRemoveHistoryItem: (String) -> Unit,
    onClearHistory: () -> Unit,
    onSyncSearchHistory: () -> Unit,
    onVideoClick: (FeedVideoItem) -> Unit,
    onLoadMore: () -> Unit,
    onBack: () -> Unit
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    fun submitSearchAndDismissKeyboard() {
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        onSubmitSearch(state.query)
    }

    fun submitQueryAndDismissKeyboard(query: String) {
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        onSubmitSearch(query)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // Pill-shaped Liquid Glass search bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .height(54.dp)
                .liquidGlass(
                    hazeState = null,
                    shape = RoundedCornerShape(28.dp)
                )
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Quay lại",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (state.query.isEmpty()) {
                    Text(
                        text = "Tìm kiếm trên CleanTuBer...",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 15.sp
                    )
                }
                BasicTextField(
                    value = state.query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 15.sp
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.secondary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        submitSearchAndDismissKeyboard()
                    }),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (state.query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Xóa",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            IconButton(onClick = { submitSearchAndDismissKeyboard() }) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Tìm",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        val showHistoryOnly = !state.hasSearched && state.query.isBlank()
        val matchingHistory = if (state.query.isNotBlank()) {
            searchHistory.filter { it.contains(state.query.trim(), ignoreCase = true) }
        } else {
            emptyList()
        }
        val showSuggestionsAndHistory = !state.hasSearched &&
            (state.suggestions.isNotEmpty() || matchingHistory.isNotEmpty())

        when {
            showHistoryOnly -> {
                if (searchHistory.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isYouTubeSignedIn) {
                                "Chưa có tìm kiếm nào từ CleanTuBer. Các tìm kiếm mới sẽ được gửi đến YouTube nếu Lịch sử tìm kiếm đang bật."
                            } else {
                                "Lịch sử tìm kiếm được lưu trên thiết bị. Đăng nhập YouTube để gửi các tìm kiếm mới lên tài khoản."
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                        contentPadding = PaddingValues(bottom = bottomPadding)
                    ) {
                        item(key = "history_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Lịch sử tìm kiếm",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = if (isYouTubeSignedIn) {
                                            "Tìm kiếm mới được gửi đến YouTube khi lịch sử tài khoản đang bật"
                                        } else {
                                            "Đang lưu trên thiết bị này"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                    state.searchHistorySyncMessage?.let { message ->
                                        Text(
                                            text = message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.padding(top = 4.dp)
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (isYouTubeSignedIn) {
                                        TextButton(
                                            onClick = onSyncSearchHistory,
                                            enabled = !state.isSyncingSearchHistory
                                        ) {
                                            if (state.isSyncingSearchHistory) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(16.dp),
                                                    strokeWidth = 2.dp
                                                )
                                            } else {
                                                Text("Đồng bộ", color = MaterialTheme.colorScheme.secondary)
                                            }
                                        }
                                    }
                                    TextButton(
                                        onClick = onClearHistory,
                                        enabled = !state.isSyncingSearchHistory
                                    ) {
                                        Text(
                                            text = "Xóa tất cả",
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                }
                            }
                        }
                        item(key = "history_card") {
                            Column(modifier = Modifier.liquidGlassCard(RoundedCornerShape(20.dp))) {
                                searchHistory.forEachIndexed { idx, query ->
                                    SearchQueryRow(
                                        query = query,
                                        isHistory = true,
                                        onClick = { submitQueryAndDismissKeyboard(query) },
                                        onFillQuery = { onQueryChange(query) },
                                        onRemoveHistory = { onRemoveHistoryItem(query) }
                                    )
                                    if (idx < searchHistory.lastIndex) {
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            showSuggestionsAndHistory -> {
                val combinedSuggestions = state.suggestions.filterNot { sug ->
                    matchingHistory.any { it.equals(sug, ignoreCase = true) }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(bottom = bottomPadding)
                ) {
                    item(key = "suggestions_card") {
                        Column(modifier = Modifier.liquidGlassCard(RoundedCornerShape(20.dp))) {
                            matchingHistory.forEachIndexed { idx, historyQuery ->
                                SearchQueryRow(
                                    query = historyQuery,
                                    isHistory = true,
                                    onClick = { submitQueryAndDismissKeyboard(historyQuery) },
                                    onFillQuery = { onQueryChange(historyQuery) },
                                    onRemoveHistory = { onRemoveHistoryItem(historyQuery) }
                                )
                                if (idx < matchingHistory.lastIndex || combinedSuggestions.isNotEmpty()) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                                    )
                                }
                            }
                            combinedSuggestions.forEachIndexed { idx, suggestion ->
                                SearchQueryRow(
                                    query = suggestion,
                                    isHistory = false,
                                    onClick = { submitQueryAndDismissKeyboard(suggestion) },
                                    onFillQuery = { onQueryChange(suggestion) },
                                    onRemoveHistory = null
                                )
                                if (idx < combinedSuggestions.lastIndex) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            state.isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            state.error != null && state.items.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = state.error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = bottomPadding)
                ) {
                    itemsIndexed(
                        items = state.items,
                        key = { index, item -> "search_${item.id}_$index" }
                    ) { index, item ->
                        if (index >= state.items.size - 3) {
                            LaunchedEffect(state.items.size) {
                                onLoadMore()
                            }
                        }
                        VideoCard(
                            video = item,
                            onClick = { onVideoClick(item) }
                        )
                    }

                    if (state.isLoadingMore) {
                        item(key = "search_loading_more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchQueryRow(
    query: String,
    isHistory: Boolean,
    onClick: () -> Unit,
    onFillQuery: () -> Unit,
    onRemoveHistory: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (isHistory) Icons.Default.History else Icons.Default.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = query,
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (onRemoveHistory != null) {
            IconButton(
                onClick = onRemoveHistory,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Xóa khỏi lịch sử",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        IconButton(
            onClick = onFillQuery,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = Icons.Default.NorthWest,
                contentDescription = "Điền vào ô tìm kiếm",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
