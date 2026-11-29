package dev.videosub.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test


class AddressLedgerTest {

    private val brief = ContextBrief("### Nhân vật\nCố tổng - sếp của Lâm Thiển")

    @Test
    fun `an empty ledger renders nothing`() {
        val ledger = AddressLedger()
        assertTrue(ledger.isEmpty)
        assertEquals("", ledger.continuityBlock())
        assertEquals("", ledger.guidanceBlock())
    }

    @Test
    fun `the last pairs of a batch become the boundary`() {
        val ledger = AddressLedger()
        ledger.record(
            listOf("一", "二", "三", "四", "五", "六"),
            listOf("một", "hai", "ba", "bốn", "năm", "sáu"),
        )
        assertEquals(listOf("三" to "ba", "四" to "bốn", "五" to "năm", "六" to "sáu"), ledger.boundary)
    }

    @Test
    fun `the boundary is the last lines of the run, not of the batch`() {
        // Two lines per batch and a window of four: the next batch must see both batches, otherwise a
        // short batch hands on less context than a long one for no reason.
        val ledger = AddressLedger(boundaryPairs = 4)
        ledger.record(listOf("甲", "乙"), listOf("giáp", "ất"))
        ledger.record(listOf("丙", "丁"), listOf("bính", "đinh"))
        assertEquals(listOf("甲" to "giáp", "乙" to "ất", "丙" to "bính", "丁" to "đinh"), ledger.boundary)
        ledger.record(listOf("戊"), listOf("mậu"))
        assertEquals(listOf("乙" to "ất", "丙" to "bính", "丁" to "đinh", "戊" to "mậu"), ledger.boundary)
    }

    @Test
    fun `lines that fell back to the source are not recorded`() {
        val ledger = AddressLedger()
        ledger.record(listOf("别走", "听我说完"), listOf("别走", "Nghe em nói hết"))
        assertEquals(listOf("听我说完" to "Nghe em nói hết"), ledger.boundary)
    }

    @Test
    fun `a hostile exchange is recorded as hostile`() {
        val ledger = AddressLedger()
        ledger.record(
            listOf("你等着", "找死吗"),
            listOf("Mày cứ đợi đấy", "Mày muốn chết à"),
        )
        val rules = ledger.confirmedRules
        assertEquals(1, rules.size, rules.toString())
        assertTrue(rules.single().contains("đối kháng"))
    }

    @Test
    fun `friendly address is recorded as familiar`() {
        val ledger = AddressLedger()
        ledger.record(
            listOf("别走", "听我说完", "我错了"),
            listOf("Đừng đi anh, nghe em nói hết", "Em biết lỗi rồi", "Anh tha cho em nhé"),
        )
        assertTrue(ledger.confirmedRules.any { it.contains("thân mật") }, ledger.confirmedRules.toString())
    }

    @Test
    fun `a neutral speaker is recorded as formal`() {
        val ledger = AddressLedger()
        ledger.record(
            listOf("我不同意", "这是规定", "请你签字", "我会报上去", "我不需要知道"),
            listOf(
                "Tôi không đồng ý",
                "Đây là quy định của công ty",
                "Mời cô ký vào đây",
                "Tôi sẽ báo lên trên",
                "Tôi không cần biết",
            ),
        )
        assertTrue(ledger.confirmedRules.any { it.contains("trang trọng") }, ledger.confirmedRules.toString())
    }

    @Test
    fun `pronouns are counted as whole words only`() {
        // "mãi mãi" and "niềm tin" contain the letters of mày and em without being pronouns; a substring
        // count would call this a hostile scene and lock the next batch into the wrong register.
        val ledger = AddressLedger()
        ledger.record(
            listOf("永远", "我相信", "等着"),
            listOf("Mãi mãi", "Niềm tin của tôi", "Chờ mãi"),
        )
        assertTrue(ledger.confirmedRules.none { it.contains("đối kháng") }, ledger.confirmedRules.toString())
    }

    @Test
    fun `a senior relationship is confirmed when the translation honoured it`() {
        val ledger = AddressLedger()
        ledger.record(listOf("学长，等等我"), listOf("Anh khóa trên, đợi em với"))
        assertTrue(ledger.confirmedRules.any { it.contains("học trưởng") }, ledger.confirmedRules.toString())
    }

    @Test
    fun `a senior relationship the translation ignored records nothing`() {
        // The ledger confirms what the translator chose; it does not impose a term the translator would
        // not use, because a wrong rule is worse than no rule.
        val ledger = AddressLedger()
        ledger.record(listOf("学长，等等我"), listOf("Này ông kia, đợi tôi với"))
        assertTrue(ledger.confirmedRules.isEmpty(), ledger.confirmedRules.toString())
    }

    @Test
    fun `the same relationship twice costs one rule`() {
        val ledger = AddressLedger()
        ledger.record(listOf("师父"), listOf("Sư phụ"))
        ledger.record(listOf("师父"), listOf("Sư phụ"))
        assertEquals(1, ledger.confirmedRules.size, ledger.confirmedRules.toString())
    }

    @Test
    fun `a boss and a master are both recorded`() {
        val ledger = AddressLedger()
        ledger.record(listOf("老板", "师父"), listOf("Sếp ơi", "Sư phụ gọi con"))
        assertEquals(2, ledger.confirmedRules.size, ledger.confirmedRules.toString())
    }

    @Test
    fun `a relationship outside Vietnamese records no Vietnamese rule`() {
        val ledger = AddressLedger(targetLanguage = "en")
        ledger.record(listOf("师父"), listOf("Master"))
        assertTrue(ledger.confirmedRules.isEmpty())
        assertEquals(1, ledger.boundary.size, "the boundary pairs are language-independent")
    }

    @Test
    fun `the continuity block carries rules first and pairs second`() {
        val ledger = AddressLedger()
        ledger.record(listOf("师父", "别走"), listOf("Sư phụ", "Đừng đi em"))
        val block = ledger.continuityBlock()
        val rulesAt = block.indexOf("Already settled")
        val pairsAt = block.indexOf("just before this batch")
        assertTrue(rulesAt >= 0 && pairsAt > rulesAt, block)
        assertTrue(block.contains("\"师父\" -> \"Sư phụ\""), block)
        assertTrue(block.contains("Do not translate them again"), block)
    }

    @Test
    fun `the guidance block puts the brief before the running memory`() {
        val ledger = AddressLedger(brief)
        ledger.record(listOf("师父"), listOf("Sư phụ"))
        val guidance = ledger.guidanceBlock()
        val briefAt = guidance.indexOf("Who is speaking to whom")
        val memoryAt = guidance.indexOf("Already settled")
        assertTrue(briefAt >= 0, guidance)
        assertTrue(memoryAt > briefAt, guidance)
    }

    @Test
    fun `a brief alone still renders`() {
        val ledger = AddressLedger(brief)
        assertEquals("### Who is speaking to whom in this video\n### Nhân vật\nCố tổng - sếp của Lâm Thiển", ledger.guidanceBlock())
        assertEquals("", ledger.continuityBlock())
    }

    @Test
    fun `boundary pairs can be switched off`() {
        val ledger = AddressLedger(boundaryPairs = 0)
        ledger.record(listOf("师父"), listOf("Sư phụ"))
        assertTrue(ledger.boundary.isEmpty())
        assertFalse(ledger.continuityBlock().contains("just before this batch"))
    }

    @Test
    fun `blank lines never reach the prompt`() {
        val ledger = AddressLedger()
        ledger.record(listOf("", "  ", "好"), listOf("x", "y", "Tốt"))
        assertEquals(listOf("好" to "Tốt"), ledger.boundary)
    }
}
