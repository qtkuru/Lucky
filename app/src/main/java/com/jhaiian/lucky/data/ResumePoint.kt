package com.jhaiian.lucky.data

import android.content.Context

class ResumePoint(private val context: Context, private val uri: String) {
    private val key = ResumeStore.keyFor(context, uri)

    fun startAt(requestedMs: Long?): Long? =
        requestedMs?.takeIf { it > 0L }
            ?: if (LuckyPrefs.resumePlayback(context)) ResumeStore.position(context, uri, key) else null

    fun save(positionMs: Long, durationMs: Long) {
        if (LuckyPrefs.watchHistoryEnabled(context)) ResumeStore.save(context, key, uri, positionMs, durationMs)
    }
}
