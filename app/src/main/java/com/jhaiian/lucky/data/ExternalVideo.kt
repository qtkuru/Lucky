package com.jhaiian.lucky.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Collator

data class ExternalExtras(
    val title: String? = null,
    val userAgent: String? = null,
    val referer: String? = null,
    val headers: String? = null,
    val positionMs: Long? = null
) {
    val hasRequestOptions: Boolean
        get() = userAgent != null || referer != null || headers != null
}

data class ExternalRequest(val id: Long, val uri: Uri, val extras: ExternalExtras = ExternalExtras())

data class ExternalPlayback(
    val uri: String,
    val title: String?,
    val queue: List<QueueItem>,
    val transient: Boolean,
    val startPositionMs: Long? = null,
    val resumeKey: String? = null
)

object ExternalVideo {
    private const val MEDIA_DOCUMENTS = "com.android.providers.media.documents"
    private const val LIBRARY_POLLS = 12
    private const val LIBRARY_POLL_MS = 50L
    private const val EXTRA_TITLE = "com.jhaiian.lucky.extra.TITLE"
    private const val EXTRA_USER_AGENT = "com.jhaiian.lucky.extra.USER_AGENT"
    private const val EXTRA_REFERER = "com.jhaiian.lucky.extra.REFERER"
    private const val EXTRA_HEADERS = "com.jhaiian.lucky.extra.HEADERS"
    private const val EXTRA_POSITION = "com.jhaiian.lucky.extra.POSITION"
    private const val EXTRA_LEGACY_HEADERS = "headers"
    private const val EXTRA_LEGACY_TITLE = "title"

    private val collator: Collator = Collator.getInstance().apply { strength = Collator.SECONDARY }

    fun uriFrom(intent: Intent?): Uri? {
        if (intent == null) return null
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> null
        } ?: return null
        if (NetworkStreams.isNetwork(uri)) return NetworkStreams.normalize(uri.toString())?.let(Uri::parse)
        return uri.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT || it.scheme == ContentResolver.SCHEME_FILE }
    }

    fun extrasFrom(intent: Intent?): ExternalExtras {
        if (intent == null) return ExternalExtras()
        val title = intent.text(EXTRA_TITLE) ?: intent.text(Intent.EXTRA_TITLE) ?: intent.text(EXTRA_LEGACY_TITLE)
        var userAgent = intent.text(EXTRA_USER_AGENT)
        var referer = intent.text(EXTRA_REFERER)
        val lines = mutableListOf<String>()
        intent.text(EXTRA_HEADERS)?.lines()?.forEach { line -> line.trim().takeIf { it.contains(':') }?.let(lines::add) }
        val legacy = runCatching { intent.getStringArrayExtra(EXTRA_LEGACY_HEADERS) }.getOrNull()
        if (legacy != null) {
            for (index in 0 until legacy.size - 1 step 2) {
                val name = legacy[index]?.trim().orEmpty()
                val value = legacy[index + 1]?.trim().orEmpty()
                if (name.isEmpty() || value.isEmpty() || name.contains(':')) continue
                when {
                    name.equals("User-Agent", ignoreCase = true) -> if (userAgent == null) userAgent = value
                    name.equals("Referer", ignoreCase = true) -> if (referer == null) referer = value
                    else -> lines += "$name: $value"
                }
            }
        }
        val headers = lines.distinct().joinToString("\n").ifBlank { null }
        val position = runCatching { intent.getLongExtra(EXTRA_POSITION, 0L) }.getOrDefault(0L)
            .takeIf { it > 0L }
            ?: runCatching { intent.getIntExtra("position", 0).toLong() }.getOrDefault(0L).takeIf { it > 0L }
        return ExternalExtras(title, userAgent, referer, headers, position)
    }

    private fun Intent.text(key: String): String? =
        runCatching { getStringExtra(key) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    suspend fun resolve(context: Context, uri: Uri, extras: ExternalExtras = ExternalExtras()): ExternalPlayback = withContext(Dispatchers.IO) {
        if (NetworkStreams.isNetwork(uri)) {
            val url = uri.toString()
            val saved = NetworkStreams.find(context, url)
            val title = extras.title ?: saved?.title ?: NetworkStreams.titleFor(url)
            if (extras.hasRequestOptions) {
                NetworkStreams.remember(context, NetworkStream(url, title, extras.userAgent, extras.referer, extras.headers))
            } else {
                NetworkStreams.touch(context, url, title)
            }
            return@withContext ExternalPlayback(url, title, listOf(QueueItem(url, title)), false, extras.positionMs)
        }
        val persisted = uri.scheme == ContentResolver.SCHEME_CONTENT && runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
        val (name, size) = describe(context, uri)
        val library = awaitLibrary()
        val match = mediaStoreMatch(uri, library) ?: nameMatch(library, name, size)
        if (match != null) {
            val siblings = library
                .filter { it.folderId == match.folderId }
                .sortedWith { a, b -> collator.compare(a.name, b.name) }
            ExternalPlayback(
                match.uri,
                match.title,
                siblings.map { QueueItem(it.uri, it.title) },
                false,
                extras.positionMs,
                ResumeStore.keyFor(match.name, match.size)
            )
        } else {
            val title = extras.title ?: name?.substringBeforeLast('.', name)?.ifBlank { null }
            ExternalPlayback(
                uri.toString(),
                title,
                listOf(QueueItem(uri.toString(), title)),
                !persisted && uri.scheme == ContentResolver.SCHEME_CONTENT,
                extras.positionMs,
                ResumeStore.keyFor(name, size)
            )
        }
    }

    private suspend fun awaitLibrary(): List<VideoItem> {
        repeat(LIBRARY_POLLS) {
            val current = LibraryStore.videos
            if (current.isNotEmpty()) return current
            delay(LIBRARY_POLL_MS)
        }
        return LibraryStore.videos
    }

    private fun describe(context: Context, uri: Uri): Pair<String?, Long?> {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            val file = uri.path?.let(::File)
            return file?.name to file?.takeIf { it.exists() }?.length()
        }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIndex >= 0 && !cursor.isNull(nameIndex)) cursor.getString(nameIndex) else null
                val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null
                name to size
            }
        }.getOrNull() ?: (uri.lastPathSegment?.substringAfterLast('/') to null)
    }

    private fun mediaId(uri: Uri): Long? = when (uri.authority) {
        MediaStore.AUTHORITY -> {
            val segments = uri.pathSegments
            when {
                segments.size == 4 && segments[1] == "video" && segments[2] == "media" -> segments[3].toLongOrNull()
                segments.size == 3 && segments[1] == "file" -> segments[2].toLongOrNull()
                else -> null
            }
        }
        MEDIA_DOCUMENTS -> runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            ?.takeIf { it.startsWith("video:") }
            ?.substringAfter(':')
            ?.toLongOrNull()
        else -> null
    }

    private fun mediaStoreMatch(uri: Uri, library: List<VideoItem>): VideoItem? {
        val id = mediaId(uri) ?: return null
        val canonical = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id).toString()
        return library.firstOrNull { it.uri == canonical }
    }

    private fun nameMatch(library: List<VideoItem>, name: String?, size: Long?): VideoItem? {
        if (name.isNullOrBlank()) return null
        val named = library.filter { it.name == name }
        return if (size != null && size > 0L) {
            named.firstOrNull { it.size == size }
        } else {
            named.singleOrNull()
        }
    }
}
