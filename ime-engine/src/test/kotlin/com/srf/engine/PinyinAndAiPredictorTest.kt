package com.srf.engine

import com.srf.engine.ai.OnDeviceTinyLM
import com.srf.engine.lexicon.InMemoryUserHistoryStore
import com.srf.engine.lexicon.LexiconLoader
import com.srf.engine.lexicon.LexiconStore
import com.srf.engine.pinyin.PinyinEngine
import com.srf.engine.pinyin.PinyinSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PinyinAndAiPredictorTest {

    private lateinit var lexicon: LexiconStore
    private lateinit var tinyLm: OnDeviceTinyLM
    private lateinit var history: InMemoryUserHistoryStore
    private lateinit var engine: PinyinEngine

    @Before
    fun setUp() {
        val cl = javaClass.classLoader!!
        lexicon = LexiconLoader.loadAll(
            cl.getResourceAsStream("dict/pinyin_chars.tsv"),
            cl.getResourceAsStream("dict/pinyin_words.tsv"),
            cl.getResourceAsStream("dict/context_bigrams.tsv")
        )
        val modelStream = cl.getResourceAsStream("ai/tiny_lm_weights.bin")
        assertNotNull("Expected trained tiny_lm_weights.bin in test resources", modelStream)
        tinyLm = OnDeviceTinyLM.load(modelStream!!)
        history = InMemoryUserHistoryStore()
        engine = PinyinEngine(lexicon, history, tinyLm)
    }

    @Test
    fun testLexiconAndModelLoaded() {
        assertTrue("Expected >7000 char-pinyin entries, got ${lexicon.charCount}", lexicon.charCount > 7000)
        assertTrue("Expected >30000 words (10x+ expanded!), got ${lexicon.wordCount}", lexicon.wordCount > 30000)
        assertTrue("Expected >100 bigrams", lexicon.bigramCount > 100)
        assertTrue(tinyLm.isLoaded)
    }

    @Test
    fun testTypingNBoostsIAndEAndShrinksUnlikelyLetters() {
        engine.appendLetter('n')
        val pred = engine.predictNextLetters(isEnglishMode = false)

        val pI = pred.probabilityOf('i')
        val pE = pred.probabilityOf('e')
        val pA = pred.probabilityOf('a')
        val pQ = pred.probabilityOf('q')
        val pP = pred.probabilityOf('p')
        val pF = pred.probabilityOf('f')

        val top4 = pred.topChars.take(4).map { it.first }
        assertTrue("Typing 'n' should rank 'i' in top 4, got $top4", 'i' in top4)
        assertTrue("Typing 'n' should rank 'e' in top 4, got $top4", 'e' in top4)
        assertTrue("p(i)=$pI should vastly exceed p(q)=$pQ", pI > pQ * 10f)
        assertTrue("p(e)=$pE should vastly exceed p(p)=$pP", pE > pP * 10f)
        assertTrue("p(a)=$pA should vastly exceed p(f)=$pF", pA > pF * 5f)
    }

    @Test
    fun testNihaoFullFlowAndCandidates() {
        // n -> ni -> nih -> niha -> nihao
        engine.appendLetter('n')
        engine.appendLetter('i')
        val afterNi = engine.predictNextLetters()
        val topNi = afterNi.topChars.take(6).map { it.first }
        assertTrue("After 'ni', 'h' (你好) should be in top 6, got $topNi", 'h' in topNi)

        engine.appendLetter('h')
        val afterNih = engine.predictNextLetters()
        assertEquals("After 'nih', 'a' (hao/hai) should be #1", 'a', afterNih.topChars.first().first)

        engine.appendLetter('a')
        val afterNiha = engine.predictNextLetters()
        assertEquals("After 'niha', 'o' (nihao) should be #1", 'o', afterNiha.topChars.first().first)

        engine.appendLetter('o')
        val candidates = engine.getCandidates()
        assertTrue("Candidates should not be empty", candidates.isNotEmpty())
        assertEquals("Top candidate for 'nihao' must be 你好", "你好", candidates.first().text)
    }

    @Test
    fun testTypingHBoostsValidFinals() {
        engine.appendLetter('h')
        val pred = engine.predictNextLetters()
        val top4 = pred.topChars.take(4).map { it.first }.toSet()
        // h 后标准合法韵母首字母为 a, e, o, u
        assertTrue("Expected 'a' in top 4 after 'h', got $top4", 'a' in top4)
        assertTrue("Expected 'e' in top 4 after 'h', got $top4", 'e' in top4)
        assertTrue("Expected 'u' or 'o' in top 4 after 'h', got $top4", 'u' in top4 || 'o' in top4)
        assertTrue(pred.probabilityOf('a') > pred.probabilityOf('q') * 10f)
    }

    @Test
    fun testContextBigramAndAiPrediction() {
        // 模拟刚刚输入完 "今天"，接着打 "t" -> 强联想 "天气(tianqi)"，放大 'i'
        engine.setExternalContext("今天")
        val beforeLetter = engine.predictNextLetters()
        val topAfterJintian = beforeLetter.topChars.take(5).map { it.first }
        assertTrue("After '今天', 't' (天气) should be in top 5, got $topAfterJintian", 't' in topAfterJintian)

        engine.appendLetter('t')
        val afterT = engine.predictNextLetters()
        assertEquals("After '今天' + 't', 'i' (天气) should be #1", 'i', afterT.topChars.first().first)
    }

    @Test
    fun testJianpinAbbreviationAndPartialCommit() {
        // 简拼 nh -> 你好
        engine.appendLetter('n')
        engine.appendLetter('h')
        val cands = engine.getCandidates()
        assertTrue("Jianpin 'nh' should suggest 你好", cands.any { it.text == "你好" })

        // 长串分段选词：nihaoshijie -> 先选 "你好"，剩余 "shijie"
        engine.clearComposing()
        "nihaoshijie".forEach { engine.appendLetter(it) }
        val segs = PinyinSegmenter.segment(engine.composing)
        assertTrue(segs.first().completeSyllables.contains("ni"))
        val nihaoCand = engine.getCandidates().first { it.text == "你好" }
        val res = engine.commitCandidate(nihaoCand)
        assertEquals("你好", res.committedText)
        assertEquals("shijie", res.remainingComposing)
    }

    @Test
    fun testEnglishNextLetterPrediction() {
        engine.appendLetter('h')
        val pred = engine.predictNextLetters(isEnglishMode = true)
        val top3 = pred.topChars.take(3).map { it.first }
        assertTrue("English 'h' should boost 'e' in top 3, got $top3", 'e' in top3)
        assertTrue("English 'h' should boost 'a' in top 3, got $top3", 'a' in top3)
    }

    @Test
    fun testPredictionLatencyIsSubFiveMilliseconds() {
        val inputs = listOf("", "n", "ni", "nih", "niha", "h", "j", "jin", "jint", "w", "wo")
        // 预热 JIT
        repeat(50) { i ->
            engine.clearComposing()
            inputs[i % inputs.size].forEach { engine.appendLetter(it) }
            engine.predictNextLetters()
        }

        val startNs = System.nanoTime()
        val runs = 300
        repeat(runs) { i ->
            engine.clearComposing()
            inputs[i % inputs.size].forEach { engine.appendLetter(it) }
            engine.predictNextLetters()
        }
        val avgMs = (System.nanoTime() - startNs) / 1_000_000.0 / runs
        println("Average fused (FSM + Lexicon + TinyLM AI) prediction latency: ${"%.3f".format(avgMs)} ms")
        assertTrue("Prediction latency ($avgMs ms) should be < 5.0 ms", avgMs < 5.0)
    }
}
