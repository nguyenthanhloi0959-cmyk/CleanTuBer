package com.cleantuber.app.data.settings

import android.content.Context
import com.cleantuber.app.data.repository.FeedVideoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Stores local playback checkpoints so history and resume still work when YouTube
 * does not expose account history (or the account's watch history is paused).
 */
class WatchHistoryManager(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val _history = MutableStateFlow(readHistory())
    val history: StateFlow<List<FeedVideoItem>> = _history.asStateFlow()

    fun recordProgress(video: FeedVideoItem, positionMs: Long, durationMs: Long) {
        if (video.id.isBlank()) return
        val now = System.currentTimeMillis()
        val safeDuration = durationMs.coerceAtLeast(video.durationMs)
        val item = video.copy(
            durationMs = safeDuration,
            durationText = video.durationText.ifBlank { formatDuration(safeDuration) },
            resumePositionMs = positionMs.coerceAtLeast(0L).let { pos ->
                if (!video.isLive && safeDuration > COMPLETION_THRESHOLD_MS && pos >= safeDuration - COMPLETION_THRESHOLD_MS) 0L else pos
            },
            lastWatchedAtMs = now,
            isCompleted = !video.isLive && safeDuration > COMPLETION_THRESHOLD_MS && positionMs >= safeDuration - COMPLETION_THRESHOLD_MS
        )
        synchronized(lock) {
            val updated = (listOf(item) + _history.value.filterNot { it.id == item.id })
                .take(MAX_ITEMS)
            prefs.edit().putString(KEY_HISTORY, encode(updated)).apply()
            _history.value = updated
        }
    }

    private fun readHistory(): List<FeedVideoItem> = runCatching {
        val array = JSONArray(prefs.getString(KEY_HISTORY, "[]"))
        buildList {
            for (i in 0 until array.length()) {
                val json = array.optJSONObject(i) ?: continue
                val id = json.optString("id")
                if (id.isBlank()) continue
                val durationText = json.optString("durationText")
                val publishedText = json.optString("publishedTimeText")
                val hasFixedDuration = durationText.trim().matches(Regex("\\d{1,3}:\\d{2}(?::\\d{2})?"))
                val elapsedUpload = listOf("trước", "ago", "đã phát trực tiếp", "streamed")
                    .any { publishedText.contains(it, ignoreCase = true) }
                add(
                    FeedVideoItem(
                        id = id,
                        url = json.optString("url").ifBlank { "https://www.youtube.com/watch?v=$id" },
                        title = json.optString("title"),
                        channelName = json.optString("channelName"),
                        channelAvatarUrl = json.optString("channelAvatarUrl"),
                        thumbnailUrl = json.optString("thumbnailUrl"),
                        durationText = durationText,
                        viewCountText = json.optString("viewCountText"),
                        publishedTimeText = publishedText,
                        publishedAtMillis = json.optLong("publishedAtMillis").coerceAtLeast(0L),
                        resumePositionMs = json.optLong("resumePositionMs").coerceAtLeast(0L),
                        durationMs = json.optLong("durationMs").coerceAtLeast(0L),
                        lastWatchedAtMs = json.optLong("lastWatchedAtMs").coerceAtLeast(0L),
                        isCompleted = json.optBoolean("isCompleted"),
                        isLive = json.optBoolean("isLive") && !hasFixedDuration && !elapsedUpload,
                        channelBrowseId = json.optString("channelBrowseId"),
                        isPremiere = json.optBoolean("isPremiere") && !hasFixedDuration && !elapsedUpload
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun encode(items: List<FeedVideoItem>): String = JSONArray().apply {
        items.forEach { item ->
            put(
                JSONObject().apply {
                    put("id", item.id)
                    put("url", item.url)
                    put("title", item.title)
                    put("channelName", item.channelName)
                    put("channelAvatarUrl", item.channelAvatarUrl)
                    put("thumbnailUrl", item.thumbnailUrl)
                    put("durationText", item.durationText)
                    put("viewCountText", item.viewCountText)
                    put("publishedTimeText", item.publishedTimeText)
                    put("publishedAtMillis", item.publishedAtMillis)
                    put("resumePositionMs", item.resumePositionMs)
                    put("durationMs", item.durationMs)
                    put("lastWatchedAtMs", item.lastWatchedAtMs)
                    put("isCompleted", item.isCompleted)
                    put("isLive", item.isLive)
                    put("isPremiere", item.isPremiere)
                    put("channelBrowseId", item.channelBrowseId)
                }
            )
        }
    }.toString()

    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = durationMs / 1_000L
        if (totalSeconds <= 0L) return ""
        val hours = totalSeconds / 3600L
        val minutes = totalSeconds % 3600L / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) "%d:%02d:%02d".format(hours, minutes, seconds)
        else "%d:%02d".format(minutes, seconds)
    }

    companion object {
        private const val PREFS_NAME = "cleantuber_watch_history"
        private const val KEY_HISTORY = "items_json"
        private const val MAX_ITEMS = 100
        private const val COMPLETION_THRESHOLD_MS = 10_000L
    }
}
