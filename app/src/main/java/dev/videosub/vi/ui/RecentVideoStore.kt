package dev.videosub.vi.ui

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The last few videos the app finished, so the home screen can offer them back.
 *
 * This lives in the UI package on purpose: it is presentation state (which file, what to call it,
 * how long it was), not pipeline state, and it lets the flow remember a result without the pipeline
 * knowing a home screen exists. A list, newest first, capped so the pref cannot grow without bound.
 */
@Serializable
data class RecentVideo(
    val publishedUri: String,
    val sourceUri: String,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val cueCount: Int,
    val finishedAtMs: Long,
    val thumbnailPath: String? = null,
)

class RecentVideoStore(context: Context) {

    private val prefs = context.getSharedPreferences("videosub_recents", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<RecentVideo> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<RecentVideo>>(raw) }.getOrDefault(emptyList())
    }

    fun record(video: RecentVideo): List<RecentVideo> {
        val next = (listOf(video) + load().filterNot { it.publishedUri == video.publishedUri })
            .take(MAX_ENTRIES)
        prefs.edit().putString(KEY, json.encodeToString(next)).apply()
        return next
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private companion object {
        const val KEY = "recent"
        const val MAX_ENTRIES = 8
    }
}
