package com.jhaiian.lucky.data

import android.content.Context
import org.json.JSONObject

object ResumeStore {
    private const val FILE_NAME = "resume_points"
    private const val MAX_ENTRIES = 500

    fun keyFor(name: String?, size: Long?): String? =
        if (name.isNullOrBlank() || size == null || size <= 0L) null else "$size:$name"

    fun keyFor(uri: String): String =
        LibraryStore.videos.firstOrNull { it.uri == uri }?.let { keyFor(it.name, it.size) } ?: uri

    fun position(context: Context, uri: String, key: String = keyFor(uri)): Long? {
        val history = WatchHistory.get(context, uri)
        val point = prefs(context).getString(key, null)?.let(::parse)
        val latest = listOfNotNull(point, history).maxByOrNull { it.updatedAt }
        return latest?.takeIf { it.resumable }?.positionMs
    }

    fun save(context: Context, key: String, uri: String, positionMs: Long, durationMs: Long) {
        val prefs = prefs(context)
        val isNew = !prefs.contains(key)
        val json = JSONObject()
            .put("uri", uri)
            .put("position", positionMs)
            .put("duration", durationMs)
            .put("updated", System.currentTimeMillis())
        prefs.edit().putString(key, json.toString()).apply()
        if (isNew) trim(context)
    }

    fun remove(context: Context, uri: String) {
        val prefs = prefs(context)
        val key = keyFor(uri)
        val editor = prefs.edit()
        prefs.all.forEach { (storedKey, value) ->
            if (storedKey == key || (value as? String)?.let(::parse)?.uri == uri) editor.remove(storedKey)
        }
        editor.apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private fun parse(raw: String): WatchEntry? = runCatching {
        val json = JSONObject(raw)
        WatchEntry(
            uri = json.getString("uri"),
            title = null,
            positionMs = json.getLong("position"),
            durationMs = json.getLong("duration"),
            updatedAt = json.getLong("updated")
        )
    }.getOrNull()

    private fun trim(context: Context) {
        val prefs = prefs(context)
        val entries = prefs.all
        if (entries.size <= MAX_ENTRIES) return
        val editor = prefs.edit()
        entries.keys
            .sortedBy { (entries[it] as? String)?.let(::parse)?.updatedAt ?: 0L }
            .take(entries.size - MAX_ENTRIES)
            .forEach { editor.remove(it) }
        editor.apply()
    }
}
