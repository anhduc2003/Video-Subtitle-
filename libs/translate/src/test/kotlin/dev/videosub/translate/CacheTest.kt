package dev.videosub.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CacheTest {

    private val glossary = mapOf("师父" to "sư phụ")

    private fun key(
        provider: String = "openai-compatible",
        model: String = "deepseek-chat",
        text: String = "你好",
        target: String = "vi",
        glossary: Map<String, String> = emptyMap(),
    ) = CacheKey(provider, model, text, target, glossary)

    @Test
    fun `hits come back and misses are null`() {
        val cache = LruTranslationCache(10)
        cache.put(key(), "Xin chào")

        assertEquals("Xin chào", cache.get(key()))
        assertNull(cache.get(key(text = "再见")))
        assertEquals(1, cache.size)
    }

    @Test
    fun `changing any part of the key changes the entry`() {
        val base = key(glossary = glossary)

        assertNotEquals(base.id, key(provider = "other", glossary = glossary).id)
        assertNotEquals(base.id, key(model = "deepseek-reasoner", glossary = glossary).id)
        assertNotEquals(base.id, key(text = "再见", glossary = glossary).id)
        assertNotEquals(base.id, key(target = "en", glossary = glossary).id)
        assertNotEquals(base.id, key(glossary = emptyMap()).id)
        assertEquals(base.id, key(glossary = mapOf("师父" to "sư phụ")).id)
    }

    @Test
    fun `glossary order does not change the key`() {
        val one = key(glossary = linkedMapOf("师父" to "sư phụ", "弟子" to "đệ tử"))
        val two = key(glossary = linkedMapOf("弟子" to "đệ tử", "师父" to "sư phụ"))

        assertEquals(one.id, two.id)
    }

    @Test
    fun `least recently used entries are evicted first`() {
        val cache = LruTranslationCache(2)
        cache.put(key(text = "一"), "một")
        cache.put(key(text = "二"), "hai")
        assertEquals("một", cache.get(key(text = "一")))
        cache.put(key(text = "三"), "ba")

        assertNull(cache.get(key(text = "二")))
        assertEquals("một", cache.get(key(text = "一")))
        assertEquals("ba", cache.get(key(text = "三")))
        assertEquals(2, cache.size)
    }

    @Test
    fun `snapshot and restore move the whole cache across a process`() {
        val cache = LruTranslationCache(10)
        cache.put(key(text = "一"), "một")
        cache.put(key(text = "二"), "hai")

        val rows = cache.snapshot()
        val restored = LruTranslationCache(10)
        restored.restore(rows)

        assertEquals(2, rows.size)
        assertEquals("một", restored.get(key(text = "一")))
        assertEquals("hai", restored.get(key(text = "二")))
    }

    @Test
    fun `restoring more rows than the limit keeps the newest`() {
        val cache = LruTranslationCache(2)
        cache.restore(
            (1..5).map { CachedTranslation(key(text = "x$it").id, "bản dịch $it") },
        )

        assertEquals(2, cache.size)
        assertNull(cache.get(key(text = "x1")))
        assertEquals("bản dịch 5", cache.get(key(text = "x5")))
    }

    @Test
    fun `clear empties the cache`() {
        val cache = LruTranslationCache(10)
        cache.put(key(), "Xin chào")
        cache.clear()

        assertEquals(0, cache.size)
        assertNull(cache.get(key()))
    }

    @Test
    fun `a nonsense limit is refused`() {
        assertThrows<IllegalArgumentException> { LruTranslationCache(0) }
    }

    @Test
    fun `cache keys are stable across instances`() {
        assertEquals(key().id, key().id)
        assertEquals(64, key().id.length)
    }
}
