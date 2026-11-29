package dev.videosub.vi.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.videosub.vi.pipeline.SubtitleBand
import kotlinx.coroutines.flow.first
import java.security.MessageDigest

private val Context.bandDataStore by preferencesDataStore(name = "videosub_bands")

/**
 * Remembers the band a person accepted for a video, so re-running the same file skips detection.
 * Keyed by a hash of the content URI rather than by name, because two files can share a name.
 */
class BandStore(private val context: Context) {

    // DataStore can throw on a corrupt or unwritable file. These run inside coroutines that have no
    // exception handler, where a throw is a process crash, so every operation is contained here.

    suspend fun load(uri: String): SubtitleBand? = runCatching {
        val stored = context.bandDataStore.data.first()[keyFor(uri)] ?: return@runCatching null
        decode(stored)
    }.getOrNull()

    suspend fun save(uri: String, band: SubtitleBand) {
        runCatching { context.bandDataStore.edit { it[keyFor(uri)] = encode(band) } }
    }

    suspend fun clear(uri: String) {
        runCatching { context.bandDataStore.edit { it.remove(keyFor(uri)) } }
    }

    private fun keyFor(uri: String): androidx.datastore.preferences.core.Preferences.Key<String> {
        val digest = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
        return stringPreferencesKey("band_" + digest.take(12).joinToString("") { "%02x".format(it) })
    }

    private fun encode(band: SubtitleBand): String = listOf(
        band.left, band.top, band.right, band.bottom, band.confidence,
    ).joinToString(",") + "|" + band.maskColor

    private fun decode(value: String): SubtitleBand? = runCatching {
        val (numbers, color) = value.split('|')
        val parts = numbers.split(',').map { it.toFloat() }
        SubtitleBand(
            left = parts[0],
            top = parts[1],
            right = parts[2],
            bottom = parts[3],
            maskColor = color.toInt(),
            confidence = parts.getOrElse(4) { 0f },
        ).clampToFrame()
    }.getOrNull()
}
