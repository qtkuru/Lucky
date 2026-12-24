package com.jhaiian.lucky.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object ResumeStore {
    private const val FILE_NAME = "resume_positions"
    private const val MAX_ENTRIES = 500

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val keys = ConcurrentHashMap<String, String>()
    private val mountAlias = Regex("^/(mnt/runtime/[^/]+/emulated|data/media)/")

    fun register(context: Context, uri: String) {
        keyFor(context, uri)
    }

    fun position(context: Context, uri: String): Long? =
        keys[uri]?.let { prefs(context).getString(it, null) }?.split('\n', limit = 3)?.getOrNull(1)?.toLongOrNull()
            ?: WatchHistory.get(context, uri)?.takeIf { it.resumable }?.positionMs

    fun save(context: Context, uri: String, positionMs: Long, durationMs: Long) {
        if (!LuckyPrefs.watchHistoryEnabled(context)) return
        val app = context.applicationContext
        scope.launch {
            val key = keyFor(app, uri)
            val prefs = prefs(app)
            val editor = prefs.edit()
            if (WatchEntry(uri, null, positionMs, durationMs, 0L).resumable) {
                if (!prefs.contains(key) && prefs.all.size >= MAX_ENTRIES) {
                    prefs.all.minByOrNull { (it.value as String).substringBefore('\n').toLong() }?.let { editor.remove(it.key) }
                }
                editor.putString(key, "${System.currentTimeMillis()}\n$positionMs\n$uri")
            } else {
                editor.remove(key)
            }
            editor.apply()
        }
    }

    fun remove(context: Context, uri: String) {
        val app = context.applicationContext
        scope.launch {
            val prefs = prefs(app)
            val editor = prefs.edit()
            prefs.all.forEach { (key, value) -> if ((value as String).endsWith("\n$uri")) editor.remove(key) }
            editor.apply()
        }
    }

    fun clear(context: Context) {
        val app = context.applicationContext
        scope.launch { prefs(app).edit().clear().apply() }
    }

    private fun keyFor(context: Context, uri: String): String = keys.getOrPut(uri) { identify(context.contentResolver, uri) }

    private fun identify(resolver: ContentResolver, uri: String): String {
        val parsed = Uri.parse(uri)
        val path = when (parsed.scheme) {
            ContentResolver.SCHEME_FILE -> parsed.path
            ContentResolver.SCHEME_CONTENT ->
                dataPath(resolver, parsed) ?: descriptorPath(resolver, parsed) ?: relativePath(resolver, parsed)
            else -> null
        }
        if (path != null) return "${File(path).name}_${path.hashCode()}"
        val columns = columns(resolver, parsed, OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val name = columns?.get(0)
        val size = columns?.get(1)?.toLongOrNull() ?: 0L
        return if (name != null && size > 0L) "${name}_$size" else "uri_${uri.hashCode()}"
    }

    @Suppress("DEPRECATION")
    private fun dataPath(resolver: ContentResolver, uri: Uri): String? =
        columns(resolver, uri, MediaStore.MediaColumns.DATA)?.get(0)

    private fun descriptorPath(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { Os.readlink("/proc/self/fd/${it.fd}") }
            ?.takeIf { it.startsWith("/") && !it.startsWith("/proc/") && !it.startsWith("/dev/") }
            ?.replaceFirst(mountAlias, "/storage/emulated/")
            ?.replaceFirst("/mnt/media_rw/", "/storage/")
    }.getOrNull()

    @Suppress("DEPRECATION", "InlinedApi")
    private fun relativePath(resolver: ContentResolver, uri: Uri): String? {
        val columns = columns(resolver, uri, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME)
        val folder = columns?.get(0) ?: return null
        val name = columns[1] ?: return null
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
}
