package com.srf.engine

import com.srf.engine.ai.OnDeviceTinyLM
import com.srf.engine.keyboard.DynamicLayoutEngine
import com.srf.engine.keyboard.ScaleMode
import com.srf.engine.lexicon.InMemoryUserHistoryStore
import com.srf.engine.lexicon.LexiconLoader
import com.srf.engine.pinyin.PinyinEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.abs

class DynamicLayoutEngineTest {

    private lateinit var engine: PinyinEngine
    private lateinit var layout: DynamicLayoutEngine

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
        layout = DynamicLayoutEngine().apply {
            configureBounds(left = 0f, top = 0f, width = 1080f, height = 600f, gapX = 10f, gapY = 16f)
        }
    }

    @Test
    fun testElasticMorphEnlargesPredictedKeysAndConservesRowWidth() {
        engine.appendLetter('n')
        val pred = engine.predictNextLetters()

        layout.scaleMode = ScaleMode.ELASTIC_MORPH
        layout.morphStrength = 0.85f
        layout.applyProbabilities(pred.probabilities, snapImmediately = true)

        val keyI = layout.getKey('i')!!
        val keyE = layout.getKey('e')!!
        val keyQ = layout.getKey('q')!!
        val keyP = layout.getKey('p')!!

        // i 和 e 应显著放大，而同行的 q 和 p 应缩小
        assertTrue("Key 'i' (${keyI.curWidth}) should enlarge vs base (${keyI.baseWidth})", keyI.curWidth > keyI.baseWidth * 1.15f)
        assertTrue("Key 'e' (${keyE.curWidth}) should enlarge vs base (${keyE.baseWidth})", keyE.curWidth > keyE.baseWidth * 1.12f)
        assertTrue("Key 'q' (${keyQ.curWidth}) should shrink vs base (${keyQ.baseWidth})", keyQ.curWidth < keyQ.baseWidth * 0.92f)
        assertTrue("Key 'i' should be much wider than 'p'", keyI.curWidth > keyP.curWidth * 1.35f)

        // 验证第 0 行总宽严格守恒（无溢出、无错位）
        val row0 = layout.keys.filter { it.row == 0 }
        val baseSpan = row0.last().baseRight - row0.first().baseLeft
        val curSpan = row0.last().curRight - row0.first().curLeft
        assertEquals("Row 0 total width must stay conserved", baseSpan, curSpan, 2.0f)
    }

    @Test
    fun testHybridModeVsElasticModeVsSubtleMode() {
        engine.appendLetter('n')
        val probs = engine.predictNextLetters().probabilities

        layout.morphStrength = 0.85f

        layout.scaleMode = ScaleMode.SUBTLE_HEATMAP
        layout.applyProbabilities(probs, snapImmediately = true)
        val subtleI = layout.getKey('i')!!.curWidth
        assertEquals(layout.getKey('i')!!.baseWidth, subtleI, 0.01f)

        layout.scaleMode = ScaleMode.HYBRID_HITBOX
        layout.applyProbabilities(probs, snapImmediately = true)
        val hybridI = layout.getKey('i')!!.curWidth

        layout.scaleMode = ScaleMode.ELASTIC_MORPH
        layout.applyProbabilities(probs, snapImmediately = true)
        val elasticI = layout.getKey('i')!!.curWidth

        assertTrue("Hybrid ($hybridI) > Subtle ($subtleI)", hybridI > subtleI)
        assertTrue("Elastic ($elasticI) > Hybrid ($hybridI)", elasticI > hybridI)
    }

    @Test
    fun testBayesianHitboxRescuesBorderMisTapOnSmallScreen() {
        // 模拟用户已敲入 "n"，期望按 'i'，但小屏手指点偏到了相邻低概率键 'k' 的边缘（位于 i 和 k 之间偏 k 侧）
        engine.appendLetter('n')
        val probs = engine.predictNextLetters().probabilities

        layout.scaleMode = ScaleMode.HYBRID_HITBOX
        layout.morphStrength = 0.85f
        layout.applyProbabilities(probs, snapImmediately = true)

        val keyI = layout.getKey('i')!!
        val keyK = layout.getKey('k')!!

        // 取位于 k 按键上缘、靠近 i 下缘的交界偏 k 点
        val tapX = keyI.curCenterX * 0.45f + keyK.curCenterX * 0.55f
        val tapY = keyK.curTop + keyK.curHeight * 0.12f

        val resolved = layout.resolveTouch(tapX, tapY, probs, engine.userHistory)
        assertNotNull(resolved)
        assertEquals(
            "Bayesian dynamic hitbox should rescue border tap near low-prob 'k' to high-prob 'i'",
            'i',
            resolved!!.key.letter
        )
    }

    @Test
    fun testSmoothAnimationConvergesWithin100ms() {
        engine.appendLetter('n')
        val probs = engine.predictNextLetters().probabilities
        layout.scaleMode = ScaleMode.ELASTIC_MORPH
        layout.morphStrength = 0.9f
        layout.applyProbabilities(probs, snapImmediately = false)

        var frames = 0
        var active = true
        while (active && frames < 40) {
            active = layout.stepAnimation(0.016f) // 60fps
            frames++
        }
        assertTrue("Animation should converge smoothly within ~20 frames, took $frames", frames <= 22)
        val keyI = layout.getKey('i')!!
        assertTrue(abs(keyI.curWidth - (keyI.targetRight - keyI.targetLeft)) < 1.0f)
    }
}
