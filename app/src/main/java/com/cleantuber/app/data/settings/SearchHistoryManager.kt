package com.cleantuber.app.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * Persists local search history on-device regardless of whether the user is signed in.
 */
class SearchHistoryManager(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _history = MutableStateFlow(loadHistory())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    fun addQuery(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return

        val updated = buildList {
            add(query)
            _history.value
                .filterNot { it.equals(query, ignoreCase = true) }
                .take(MAX_HISTORY_ITEMS - 1)
                .forEach(::add)
        }
        saveHistory(updated)
        _history.value = updated
    }

    fun removeQuery(query: String) {
        val updated = _history.value.filterNot { it == query }
        saveHistory(updated)
        _history.value = updated
    }

    fun clearAll() {
        prefs.edit().remove(KEY_SEARCH_HISTORY).apply()
        _history.value = emptyList()
    }

    private fun loadHistory(): List<String> {
        val raw = prefs.getString(KEY_SEARCH_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHistory(items: List<String>) {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        prefs.edit().putString(KEY_SEARCH_HISTORY, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "cleantuber_search_history"
        private const val KEY_SEARCH_HISTORY = "queries"
        private const val MAX_HISTORY_ITEMS = 30
    }
}
