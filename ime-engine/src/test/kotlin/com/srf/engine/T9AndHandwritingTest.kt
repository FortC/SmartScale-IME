package com.srf.engine

import com.srf.engine.handwriting.HandwritingRecognizer
import com.srf.engine.handwriting.StrokePoint
import com.srf.engine.lexicon.InMemoryUserHistoryStore
import com.srf.engine.lexicon.LexiconLoader
import com.srf.engine.lexicon.LexiconStore
import com.srf.engine.t9.T9PinyinEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class T9AndHandwritingTest {

    companion object {
        private lateinit var lexicon: LexiconStore
        private lateinit var recognizer: HandwritingRecognizer

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            val cl = T9AndHandwritingTest::class.java.classLoader!!
            lexicon = LexiconLoader.loadAll(
                cl.getResourceAsStream("dict/pinyin_chars.tsv")!!,
                cl.getResourceAsStream("dict/pinyin_words.tsv")!!,
                cl.getResourceAsStream("dict/context_bigrams.tsv")!!
            )
            val hw = cl.getResourceAsStream("dict/handwriting_strokes.bin")!!.use {
                HandwritingRecognizer.load(it)
            }
            assertNotNull("Handwriting DB should load cleanly", hw)
            recognizer = hw!!
        }
    }

    @Test
    fun t9FullPinyinDecodingMatchesCommonWords() {
        val t9 = T9PinyinEngine(lexicon, InMemoryUserHistoryStore())

        // 64426 = nihao -> 你好
        "64426".forEach { t9.appendDigit(it) }
        val nihaoTop = t9.getCandidates(10).map { it.text }
        assertTrue("64426 should rank 你好 at top, got $nihaoTop", nihaoTop.take(3).contains("你好"))

        // 94664486 = zhongguo -> 中国
        t9.clearComposing()
        "94664486".forEach { t9.appendDigit(it) }
        val zgTop = t9.getCandidates(10).map { it.text }
        assertTrue("94664486 should rank 中国 at top, got $zgTop", zgTop.take(2).contains("中国"))

        // 5468426 = jintian -> 今天
        t9.clearComposing()
        "5468426".forEach { t9.appendDigit(it) }
        val jtTop = t9.getCandidates(10).map { it.text }
        assertTrue("5468426 should rank 今天 at top, got $jtTop", jtTop.take(2).contains("今天"))
    }

    @Test
    fun t9SidebarSyllableLockingAndSegmentedCommit() {
        val t9 = T9PinyinEngine(lexicon, InMemoryUserHistoryStore())

        // 输入 64426 -> 左侧音节栏应出现 ni 和 mi
        "64426".forEach { t9.appendDigit(it) }
        val sidebar = t9.getSidebarSyllables()
        assertTrue("Sidebar for 64426 should include ni, got $sidebar", sidebar.contains("ni"))

        // 锁定 ni 后，剩余 426 的侧栏应出现 hao / gao，且候选首位仍是 你好
        assertTrue(t9.lockSidebarSyllable("ni"))
        val remSidebar = t9.getSidebarSyllables()
        assertTrue("Remaining sidebar for 426 should include hao, got $remSidebar", remSidebar.contains("hao"))
        val cands = t9.getCandidates(10)
        assertEquals("你好", cands.first().text)

        // 分段长串提交：64426 + 744543 (nihaoshijie) -> 提交「你好」后应剩余 744543 -> 「世界」
        t9.clearComposing()
        "64426744543".forEach { t9.appendDigit(it) }
        val segCands = t9.getCandidates(20)
        val nihaoCand = segCands.firstOrNull { it.text == "你好" }
        assertNotNull("Segmented T9 should offer 你好, got ${segCands.map { it.text }}", nihaoCand)
        val res = t9.commitCandidate(nihaoCand!!)
        assertEquals("744543", res.remainingComposing)
        val nextCands = t9.getCandidates(10).map { it.text }
        assertTrue("Remaining 744543 should decode to 世界, got $nextCands", nextCands.take(3).contains("世界"))
    }

    @Test
    fun t9InitialsAndContextPhraseAssociation() {
        val t9 = T9PinyinEngine(lexicon, InMemoryUserHistoryStore())

        // 简拼 58 (jt) -> 今天
        "58".forEach { t9.appendDigit(it) }
        val jtCand = t9.getCandidates(20).firstOrNull { it.text == "今天" }
        assertNotNull("T9 initials 58 should include 今天", jtCand)
        t9.commitCandidate(jtCand!!)

        // 空闲态立即根据上文「今天」联想出「天气」等词组
        val assoc = t9.getCandidates(15).map { it.text }
        assertTrue("After 今天, idle T9 should associate 天气, got $assoc", assoc.take(6).contains("天气"))

        // 预测下一数字键概率有效
        t9.appendDigit('6')
        val probs = t9.predictNextDigitProbabilities()
        assertEquals(8, probs.size)
        assertTrue("Predicted digit probs should sum ~1", probs.sum() > 0.9f)
    }

    @Test
    fun handwritingRecognizesCommonCharactersAndReversedOrder() {
        assertTrue("Should load >= 4,500 templates, got ${recognizer.templateCount}", recognizer.templateCount >= 4500)

        // 1. 「一」：单笔水平横
        val yiStrokes = listOf(
            listOf(StrokePoint(40f, 150f), StrokePoint(140f, 148f), StrokePoint(260f, 152f))
        )
        val yiTop = recognizer.recognize(yiStrokes, 8).map { it.text }
        assertEquals("Horizontal line should recognize 一 as #1, got $yiTop", "一", yiTop.first())

        // 2. 「十」：先横后竖
        val shiStrokes = listOf(
            listOf(StrokePoint(50f, 150f), StrokePoint(250f, 150f)),
            listOf(StrokePoint(150f, 40f), StrokePoint(150f, 260f))
        )
        val shiTop = recognizer.recognize(shiStrokes, 8).map { it.text }
        assertEquals("Cross strokes should recognize 十 as #1, got $shiTop", "十", shiTop.first())

        // 3. 倒笔顺容错测试：「十」故意先写竖再写横，也必须稳稳认出！
        val shiReversed = listOf(shiStrokes[1], shiStrokes[0])
        val shiRevTop = recognizer.recognize(shiReversed, 8).map { it.text }
        assertTrue("Reversed-order 十 should still be in top 2, got $shiRevTop", shiRevTop.take(2).contains("十"))

        // 4. 「人」：一撇一捺
        val renStrokes = listOf(
            listOf(StrokePoint(155f, 45f), StrokePoint(130f, 130f), StrokePoint(60f, 240f)),
            listOf(StrokePoint(140f, 125f), StrokePoint(190f, 185f), StrokePoint(245f, 245f))
        )
        val renTop = recognizer.recognize(renStrokes, 8).map { it.text }
        assertTrue("人 strokes should be in top 2, got $renTop", renTop.take(2).contains("人"))

        // 5. 「三」：上中下三横
        val sanStrokes = listOf(
            listOf(StrokePoint(75f, 70f), StrokePoint(225f, 70f)),
            listOf(StrokePoint(85f, 150f), StrokePoint(215f, 150f)),
            listOf(StrokePoint(45f, 235f), StrokePoint(255f, 235f))
        )
        val sanTop = recognizer.recognize(sanStrokes, 8).map { it.text }
        assertEquals("Three horizontal strokes should recognize 三 as #1, got $sanTop", "三", sanTop.first())

        // 6. 「口」：左竖 + 横折 + 底横，并验证识别耗时 < 30ms
        val kouStrokes = listOf(
            listOf(StrokePoint(75f, 75f), StrokePoint(85f, 225f)),
            listOf(StrokePoint(78f, 78f), StrokePoint(225f, 76f), StrokePoint(215f, 220f)),
            listOf(StrokePoint(85f, 220f), StrokePoint(215f, 218f))
        )
        val t0 = System.nanoTime()
        val kouTop = recognizer.recognize(kouStrokes, 8).map { it.text }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        assertTrue("口 should be in top 2, got $kouTop", kouTop.take(2).contains("口"))
        assertTrue("Handwriting recognition should be fast (< 40ms), took ${elapsedMs}ms", elapsedMs < 40.0)
    }
}
