package dev.videosub.translate

/**
 * A single translated line, in the shape a persistent store wants to keep: an opaque key and its text.
 *
 * The key is a digest of provider, model, target language, glossary and source text, so it stays stable
 * across processes and app versions. Nothing here is a secret.
 */
data class CachedTranslation(val key: String, val translation: String)

/**
 * Everything that makes a translation unique. Two lines share a cache entry only when all of this matches,
 * so editing the glossary or switching model re-translates instead of serving a stale line.
 */
data class CacheKey(
    val provider: String,
    val model: String,
    val sourceText: String,
    val targetLanguage: String,
    val glossary: Map<String, String>,
) {
    /** Stable digest, safe to persist as a primary key. */
    val id: String by lazy { digest() }

    private fun digest(): String {
        val canonical = StringBuilder()
            .append(provider).append('\u0000')
            .append(model).append('\u0000')
            .append(targetLanguage).append('\u0000')
            .append(glossary.entries.sortedBy { it.key }.joinToString("\u0001") { "${it.key}\u0002${it.value}" })
            .append('\u0000')
            .append(sourceText)
        return sha256Hex(canonical.toString())
    }
}

/**
 * Where translated lines are kept. [BatchingTranslator] reads it before translating and writes after, so a
 * re-run of the same video costs nothing.
 *
 * The app can implement this over its own storage (Room, a JSON file, DataStore) and keep
 * [LruTranslationCache] in front of it; [LruTranslationCache.snapshot] and [LruTranslationCache.restore]
 * move the whole in-memory set in and out.
 */
interface TranslationCache {
    fun get(key: CacheKey): String?

    fun put(key: CacheKey, translation: String)
}

/** A least-recently-used in-memory cache. Safe to share between coroutines. */
class LruTranslationCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) : TranslationCache {

    init {
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
    }

    private val lock = Any()

    private val entries = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > maxEntries
    }

    override fun get(key: CacheKey): String? = synchronized(lock) { entries[key.id] }

    override fun put(key: CacheKey, translation: String) {
        synchronized(lock) { entries[key.id] = translation }
    }

    /** Entries in least-recently-used order, oldest first, ready to be written to disk. */
    fun snapshot(): List<CachedTranslation> = synchronized(lock) {
        entries.map { CachedTranslation(it.key, it.value) }
    }

    /** Loads persisted rows, dropping the oldest once the cache is over its limit. */
    fun restore(rows: Iterable<CachedTranslation>) {
        synchronized(lock) { rows.forEach { entries[it.key] = it.translation } }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    val size: Int get() = synchronized(lock) { entries.size }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 4096

        /**
         * One cache for the process, so a second run over the same video is free without the caller wiring
         * anything up. Tests and long-lived apps should pass their own instance instead.
         */
        val shared: LruTranslationCache by lazy { LruTranslationCache() }
    }
}

private fun sha256Hex(text: String): String {
    val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    val hex = StringBuilder(bytes.size * 2)
    for (byte in bytes) {
        val value = byte.toInt() and 0xff
        hex.append(HEX[value ushr 4]).append(HEX[value and 0x0f])
    }
    return hex.toString()
}

private const val HEX = "0123456789abcdef"
