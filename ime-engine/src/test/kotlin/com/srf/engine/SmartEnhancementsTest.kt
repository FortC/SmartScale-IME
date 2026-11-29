package com.srf.engine

import com.srf.engine.ai.OnDeviceTinyLM
import com.srf.engine.lexicon.InMemoryUserHistoryStore
import com.srf.engine.lexicon.LexiconLoader
import com.srf.engine.pinyin.FuzzyAndTypoCorrector
import com.srf.engine.pinyin.PinyinEngine
import com.srf.engine.util.SmartUtilityEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.Locale

class SmartEnhancementsTest {

    private lateinit var engine: PinyinEngine

    @Before
    fun setUp() {
        val cl = javaClass.classLoader!!
        val lex = LexiconLoader.loadAll(
            cl.getResourceAsStream("dict/pinyin_chars.tsv"),
            cl.getResourceAsStream("dict/pinyin_words.tsv"),
            cl.getResourceAsStream("dict/context_bigrams.tsv")
        )
        val lm = OnDeviceTinyLM.load(cl.getResourceAsStream("ai/tiny_lm_weights.bin")!!)
        engine = PinyinEngine(lex, InMemoryUserHistoryStore(), lm)
    }

    @Test
    fun testQwertyAdjacentKeyTypoCorrection() {
        // 小屏常见误触：想打 "nihao"，但 i 偏到邻键 u 打成了 "nuhao"
        "nuhao".forEach { engine.appendLetter(it) }
        val cands = engine.getCandidates()
        assertTrue("Typo 'nuhao' should recover '你好', got ${cands.take(5).map { it.text }}",
            cands.take(5).any { it.text == "你好" })

        // 双指快打按反顺序："nhiao" -> "你好"
        engine.clearComposing()
        "nhiao".forEach { engine.appendLetter(it) }
        val swapCands = engine.getCandidates()
        assertTrue("Transposition 'nhiao' should recover '你好', got ${swapCands.take(5).map { it.text }}",
            swapCands.take(5).any { it.text == "你好" })
    }

    @Test
    fun testFuzzyPinyinMatching() {
        // z/zh 与 s/sh 模糊音：zongguo -> 中国, sihou -> 时候
        val variants = FuzzyAndTypoCorrector.expandFuzzySyllable("zong")
        assertTrue("zong should expand to zhong", "zhong" in variants)

        "zongguo".forEach { engine.appendLetter(it) }
        val cands = engine.getCandidates()
        assertTrue("Fuzzy 'zongguo' should include '中国', got ${cands.take(6).map { it.text }}",
            cands.take(6).any { it.text == "中国" })

        engine.clearComposing()
        "sihou".forEach { engine.appendLetter(it) }
        val cands2 = engine.getCandidates()
        assertTrue("Fuzzy 'sihou' should include '时候', got ${cands2.take(6).map { it.text }}",
            cands2.take(6).any { it.text == "时候" })
    }

    @Test
    fun testDateTimeQuickCandidates() {
        val fixedCal = Calendar.getInstance(Locale.CHINA).apply {
            set(2026, Calendar.NOVEMBER, 28, 10, 5, 0)
        }
        val rq = SmartUtilityEngine.getDateTimeCandidates("rq", fixedCal.timeInMillis)
        assertTrue("rq should contain 2026年11月28日, got $rq", "2026年11月28日" in rq)
        assertTrue("rq should contain 2026-11-28, got $rq", "2026-11-28" in rq)

        val sj = SmartUtilityEngine.getDateTimeCandidates("sj", fixedCal.timeInMillis)
        assertTrue("sj should contain 10:05, got $sj", "10:05" in sj)

        val xq = SmartUtilityEngine.getDateTimeCandidates("xq", fixedCal.timeInMillis)
        assertTrue("xq should contain 星期六, got $xq", "星期六" in xq)
    }

    @Test
    fun testInlineChatCalculator() {
        assertEquals("484", SmartUtilityEngine.evaluateTrailingEquation("一共128+356="))
        assertEquals("60", SmartUtilityEngine.evaluateTrailingEquation("(15+5)*3="))
        assertEquals("37.5", SmartUtilityEngine.evaluateTrailingEquation("75/2＝"))
        assertEquals("297", SmartUtilityEngine.evaluateTrailingEquation("99×3="))
        assertNull(SmartUtilityEngine.evaluateTrailingEquation("没有算式="))
        assertNull(SmartUtilityEngine.evaluateTrailingEquation("12/0="))
    }
}
