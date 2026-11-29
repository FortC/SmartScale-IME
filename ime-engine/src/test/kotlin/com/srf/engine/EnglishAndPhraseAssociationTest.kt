package com.srf.engine

import com.srf.engine.ai.OnDeviceTinyLM
import com.srf.engine.english.EnglishLexiconStore
import com.srf.engine.lexicon.InMemoryUserHistoryStore
import com.srf.engine.lexicon.LexiconLoader
import com.srf.engine.pinyin.PinyinEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EnglishAndPhraseAssociationTest {

    private lateinit var engine: PinyinEngine
    private lateinit var enLex: EnglishLexiconStore

    @Before
    fun setUp() {
        val cl = javaClass.classLoader!!
        val lex = LexiconLoader.loadAll(
            cl.getResourceAsStream("dict/pinyin_chars.tsv"),
            cl.getResourceAsStream("dict/pinyin_words.tsv"),
            cl.getResourceAsStream("dict/context_bigrams.tsv")
        )
        val enStream = cl.getResourceAsStream("dict/english_words.tsv")
        assertNotNull("Expected english_words.tsv in test resources", enStream)
        enLex = EnglishLexiconStore.load(enStream!!)
        val lm = OnDeviceTinyLM.load(cl.getResourceAsStream("ai/tiny_lm_weights.bin")!!)
        engine = PinyinEngine(lex, InMemoryUserHistoryStore(), lm, enLex)
    }

    @Test
    fun testEnglishLexiconAndPhraseBigramScale() {
        assertTrue("Expected >9000 English words, got ${enLex.wordCount}", enLex.wordCount > 9000)
        assertTrue("Expected >1500 phrase bigrams, got ${engine.lexicon.bigramCount}", engine.lexicon.bigramCount > 1500)
    }

    @Test
    fun testEnglishWordCompletionCasingAndSpellCorrection() {
        // 1. 前缀补全：hel -> hello / help
        "hel".forEach { engine.appendLetter(it) }
        val helCands = engine.getEnglishCandidates().map { it.text }
        assertTrue("Expected 'hello' in completions for 'hel', got $helCands", "hello" in helCands)
        assertTrue("Expected 'help' in completions for 'hel', got $helCands", "help" in helCands)

        // 2. 首字母大写跟随：Hel -> Hello
        engine.clearComposing()
        "Hel".forEach { engine.appendLetter(it) }
        val capCands = engine.getEnglishCandidates().map { it.text }
        assertTrue("Expected TitleCase 'Hello' for 'Hel', got $capCands", "Hello" in capCands)

        // 3. 拼写纠错：teh -> the, thnaks -> thanks, helo -> hello
        engine.clearComposing()
        "teh".forEach { engine.appendLetter(it) }
        val tehCands = engine.getEnglishCandidates().map { it.text }
        assertTrue("Expected 'the' spell-correction for 'teh', got $tehCands", "the" in tehCands)

        engine.clearComposing()
        "thnaks".forEach { engine.appendLetter(it) }
        val thanksCands = engine.getEnglishCandidates().map { it.text }
        assertTrue("Expected 'thanks' spell-correction for 'thnaks', got $thanksCands", "thanks" in thanksCands)
    }

    @Test
    fun testMixedChineseEnglishWithoutSwitchingKeyboard() {
        // 中文模式下直接输入 wifi / hello / android 自动召回对应英文词
        "wifi".forEach { engine.appendLetter(it) }
        val wifiCands = engine.getCandidates().take(4).map { it.text }
        assertTrue("Chinese mode typing 'wifi' should suggest WiFi, got $wifiCands", "WiFi" in wifiCands)

        engine.clearComposing()
        "hello".forEach { engine.appendLetter(it) }
        val helloCands = engine.getCandidates().take(4).map { it.text }
        assertTrue("Chinese mode typing 'hello' should suggest hello, got $helloCands", "hello" in helloCands)
    }

    @Test
    fun testMultiStepChinesePhraseAssociationChain() {
        // 连续词组联想链：打完「今天」 -> 零敲键联想「天气」 -> 点选「天气」 -> 零敲键继续联想「真好」/「预报」/「不错」！
        "jintian".forEach { engine.appendLetter(it) }
        val jintian = engine.getCandidates().first { it.text == "今天" }
        engine.commitCandidate(jintian)
        assertEquals("", engine.composing)

        val step1Assoc = engine.getCandidates(limit = 10)
        assertTrue(
            "After committing '今天', should associate '天气', got ${step1Assoc.map { it.text }}",
            step1Assoc.any { it.text == "天气" }
        )

        val tianqi = step1Assoc.first { it.text == "天气" }
        engine.commitCandidate(tianqi)
        val step2Assoc = engine.getCandidates(limit = 10).map { it.text }
        assertTrue(
            "After chaining '天气', should associate '真好'/'不错'/'预报', got $step2Assoc",
            step2Assoc.any { it == "真好" || it == "不错" || it == "预报" }
        )
    }

    @Test
    fun testEnglishDynamicNextLetterBoostFrom10kLexicon() {
        "tomor".forEach { engine.appendLetter(it) }
        val pred = engine.predictNextLetters(isEnglishMode = true)
        assertEquals("After English 'tomor', 'r' (tomorrow) should be #1", 'r', pred.topChars.first().first)
    }
}
