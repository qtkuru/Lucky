package com.jhaiian.lucky.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object ResumeStore {
    private const val FILE_NAME = "resume_points"
    private const val MAX_ENTRIES = 500

    private val externalKeys = ConcurrentHashMap<String, String>()
    private val mountAlias = Regex("^/(mnt/runtime/[^/]+/emulated|data/media)/")

    fun register(context: Context, uri: String) {
        externalKeys[uri] = resolveKey(context, uri)
    }

    fun keyFor(context: Context, uri: String): String = externalKeys[uri] ?: resolveKey(context, uri)

    fun position(context: Context, uri: String, key: String): Long? {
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
        val editor = prefs.edit()
        prefs.all.forEach { (key, value) ->
            if ((value as? String)?.let(::parse)?.uri == uri) editor.remove(key)
        }
        editor.apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun resolveKey(context: Context, uri: String): String {
        val parsed = Uri.parse(uri)
        val path = when (parsed.scheme) {
            ContentResolver.SCHEME_FILE -> parsed.path
            ContentResolver.SCHEME_CONTENT -> contentPath(context.contentResolver, parsed) ?: uri
            else -> uri
        } ?: uri
        return "${File(path).name}_${path.hashCode()}"
    }

    private fun contentPath(resolver: ContentResolver, uri: Uri): String? =
        dataPath(resolver, uri) ?: descriptorPath(resolver, uri) ?: relativePath(resolver, uri)

    @Suppress("DEPRECATION")
    private fun dataPath(resolver: ContentResolver, uri: Uri): String? =
        columns(resolver, uri, MediaStore.MediaColumns.DATA)?.first()

    private fun descriptorPath(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { Os.readlink("/proc/self/fd/${it.fd}") }
            ?.takeIf { it.startsWith("/") && !it.startsWith("/proc/") && !it.startsWith("/dev/") }
            ?.replaceFirst(mountAlias, "/storage/emulated/")
    }.getOrNull()

    @Suppress("DEPRECATION", "InlinedApi")
    private fun relativePath(resolver: ContentResolver, uri: Uri): String? {
        val (folder, name) = columns(resolver, uri, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME)
            ?: return null
        if (folder == null || name == null) return null
        val root = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        return "$root/${"$folder$name".trimStart('/')}"
    }

    private fun columns(resolver: ContentResolver, uri: Uri, vararg names: String): List<String?>? = runCatching {
        resolver.query(uri, arrayOf(*names), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            names.map { name ->
                val index = cursor.getColumnIndex(name)
                if (index < 0) null else cursor.getString(index)?.takeIf { it.isNotBlank() }
            }
        }
    }.getOrNull()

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
