package com.srf.engine.lexicon

/**
 * 用户本地自学习数据接口（词频、上下文二元转移、个人触控偏移校准）。
 * `:ime-engine` 保持纯 Kotlin 接口，`:app` 层用 SQLite 持久化，单测层可用内存实现。
 */
interface UserHistoryStore {
    /** 获取用户对某个词的历史使用次数 */
    fun getWordFrequency(word: String): Int

    /** 获取用户上下文转移分布：prevToken -> (nextWord -> count) */
    fun getContextTransitions(prevToken: String): Map<String, Int>

    /** 记录用户选词上屏 */
    fun recordCommit(prevToken: String?, committedWord: String, pinyin: String)

    /** 获取用户针对某按键的平均触控偏移（归一化按键宽高比，dx/dy in [-0.35, 0.35]） */
    fun getTapBias(keyChar: Char): Pair<Float, Float>

    /** 记录一次成功按键的落点偏差（EMA 指数滑动更新，自动适应小屏单手大拇指习惯） */
    fun recordTapSample(keyChar: Char, normDx: Float, normDy: Float)
}

/**
 * 轻量内存实现（用于默认初始化、单元测试及无需持久化场景）。
 */
class InMemoryUserHistoryStore : UserHistoryStore {
    private val wordFreq = HashMap<String, Int>()
    private val transitions = HashMap<String, HashMap<String, Int>>()
    private val tapBiasX = FloatArray(26)
    private val tapBiasY = FloatArray(26)

    override fun getWordFrequency(word: String): Int = wordFreq[word] ?: 0

    override fun getContextTransitions(prevToken: String): Map<String, Int> =
        transitions[prevToken] ?: emptyMap()

    override fun recordCommit(prevToken: String?, committedWord: String, pinyin: String) {
        if (committedWord.isBlank()) return
        wordFreq[committedWord] = (wordFreq[committedWord] ?: 0) + 1
        if (!prevToken.isNullOrBlank()) {
            val map = transitions.getOrPut(prevToken) { HashMap() }
            map[committedWord] = (map[committedWord] ?: 0) + 1
            // 同时记录末字转移，增强长句泛化
            val lastChar = prevToken.takeLast(1)
            if (lastChar != prevToken) {
                val charMap = transitions.getOrPut(lastChar) { HashMap() }
                charMap[committedWord] = (charMap[committedWord] ?: 0) + 1
            }
        }
    }

    override fun getTapBias(keyChar: Char): Pair<Float, Float> {
        val idx = keyChar.lowercaseChar() - 'a'
        if (idx !in 0..25) return 0f to 0f
        return tapBiasX[idx] to tapBiasY[idx]
    }

    override fun recordTapSample(keyChar: Char, normDx: Float, normDy: Float) {
        val idx = keyChar.lowercaseChar() - 'a'
        if (idx !in 0..25) return
        val alpha = 0.08f
        tapBiasX[idx] = (tapBiasX[idx] * (1f - alpha) + normDx.coerceIn(-0.4f, 0.4f) * alpha)
            .coerceIn(-0.30f, 0.30f)
        tapBiasY[idx] = (tapBiasY[idx] * (1f - alpha) + normDy.coerceIn(-0.4f, 0.4f) * alpha)
            .coerceIn(-0.30f, 0.30f)
    }
}
