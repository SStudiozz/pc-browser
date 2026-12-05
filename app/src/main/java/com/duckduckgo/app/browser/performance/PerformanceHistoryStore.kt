package com.duckduckgo.app.browser.performance

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small local history store for completed inspector summaries. No browsing content is uploaded. */
class PerformanceHistoryStore(context: Context) {
    data class Entry(
        val recordingId: String,
        val createdAtEpochMs: Long,
        val json: String,
    )

    private val preferences = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun entries(): List<Entry> = runCatching {
        val array = JSONArray(preferences.getString(KEY_ENTRIES, "[]"))
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("recordingId").takeIf { it.isNotBlank() } ?: continue
                add(Entry(id, item.optLong("createdAtEpochMs"), item.optString("json")))
            }
        }
    }.getOrDefault(emptyList())

    fun save(result: OverallPerformanceResult) {
        val retained = entries().filterNot { it.recordingId == result.recordingId }.toMutableList()
        retained.add(0, Entry(result.recordingId, System.currentTimeMillis(), result.toJson()))
        val array = JSONArray()
        retained.take(MAX_ENTRIES).forEach { entry ->
            array.put(JSONObject().apply {
                put("recordingId", entry.recordingId)
                put("createdAtEpochMs", entry.createdAtEpochMs)
                put("json", entry.json)
            })
        }
        preferences.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    fun delete(recordingId: String) {
        val array = JSONArray()
        entries().filterNot { it.recordingId == recordingId }.forEach { entry ->
            array.put(JSONObject().apply {
                put("recordingId", entry.recordingId)
                put("createdAtEpochMs", entry.createdAtEpochMs)
                put("json", entry.json)
            })
        }
        preferences.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    companion object {
        private const val FILE_NAME = "pc_browser_performance_history"
        private const val KEY_ENTRIES = "entries"
        private const val MAX_ENTRIES = 50
    }
}
