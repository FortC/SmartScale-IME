package com.srf.engine.pinyin

import com.srf.engine.ai.NextLetterPredictor
import com.srf.engine.ai.OnDeviceTinyLM
import com.srf.engine.ai.PredictionResult
import com.srf.engine.english.EnglishLexiconStore
import com.srf.engine.lexicon.LexiconStore
import com.srf.engine.lexicon.UserHistoryStore
import com.srf.engine.util.SmartUtilityEngine

/**
 * 候选词条目。
 * - [consumedComposingLen] 选词上屏后消耗掉的拼音字符长度（支持长拼音串分段选词，如 nihao -> 选“你”后剩余 hao）
 */
data class Candidate(
    val text: String,
    val pinyin: String,
    val consumedComposingLen: Int,
    val score: Float,
    val source: Source
) {
    enum class Source {
        EXACT_WORD,
        PREFIX_WORD,
        JIANPIN_WORD,
        FUZZY_WORD,
        TYPO_CORRECTED,
        UTILITY_SMART,
        ENGLISH_WORD,
        SINGLE_CHAR,
        CONTEXT_NEXT,
        RAW_PINYIN
    }
}

/**
 * 选词提交结果。
 */
data class CommitResult(
    val committedText: String,
    val remainingComposing: String
)

/**
 * 完整输入会话状态机：管理正在拼写的拼音串、上文上下文、候选词排序与动态下一字母预测。
 */
class PinyinEngine(
    val lexicon: LexiconStore,
    val userHistory: UserHistoryStore,
    private val tinyLm: OnDeviceTinyLM? = null,
    val englishLexicon: EnglishLexiconStore? = null
) {
    val predictor = NextLetterPredictor(lexicon, userHistory, tinyLm, englishLexicon)

    var enableFuzzyPinyin: Boolean = true
    var enableTypoCorrection: Boolean = true

    private val composingBuilder = StringBuilder()
    // 英文模式下保留用户原始大小写（如 Hel -> Hello, HEL -> HELLO）
    private val rawEnglishBuilder = StringBuilder()
    var committedContext: String = ""
        private set

    val composing: String
        get() = composingBuilder.toString()

    val rawEnglishComposing: String
        get() = rawEnglishBuilder.toString()

    fun appendLetter(ch: Char) {
        if (ch in 'a'..'z' || ch in 'A'..'Z') {
            rawEnglishBuilder.append(ch)
        }
        val lower = ch.lowercaseChar()
        if (lower !in 'a'..'z') return

        // 端侧增量自学习：在追加前记录一次真实的 (prefix -> nextChar) 观测
        val before = composingBuilder.toString()
        val segs = PinyinSegmenter.segment(before)
        val best = segs.firstOrNull()
        if (best != null) {
            tinyLm?.observeNextLetter(
                composingBefore = before,
                trailingPrefixBefore = best.trailingPrefix,
                isBoundaryReadyBefore = best.isBoundaryReady,
                actualNextChar = lower
            )
        }
        composingBuilder.append(lower)
    }

    fun backspace(): Boolean {
        if (rawEnglishBuilder.isNotEmpty()) {
            rawEnglishBuilder.deleteCharAt(rawEnglishBuilder.length - 1)
        }
        if (composingBuilder.isEmpty()) return false
        composingBuilder.deleteCharAt(composingBuilder.length - 1)
        return true
    }

    fun clearComposing() {
        composingBuilder.setLength(0)
        rawEnglishBuilder.setLength(0)
    }

    fun setExternalContext(textBeforeCursor: String) {
        val cleaned = textBeforeCursor.trimEnd().takeLast(4)
        if (cleaned.isNotEmpty()) {
            committedContext = cleaned
        }
    }

    fun clearContext() {
        committedContext = ""
    }

    fun getDisplayComposing(): String {
        val raw = composing
        if (raw.isEmpty()) return ""
        return PinyinSegmenter.segment(raw).firstOrNull()?.displayPinyin() ?: raw
    }

    fun predictNextLetters(isEnglishMode: Boolean = false): PredictionResult {
        return predictor.predict(composing, committedContext, isEnglishMode)
    }

    /**
     * 英文模式专用：返回补全 + 拼写纠错 + 大小写跟随后的英文单词候选列表。
     */
    fun getEnglishCandidates(limit: Int = 12): List<Candidate> {
        val typed = rawEnglishBuilder.toString()
        if (typed.isEmpty()) return emptyList()
        val enLex = englishLexicon ?: return listOf(
            Candidate(typed, typed.lowercase(), typed.length, 100f, Candidate.Source.ENGLISH_WORD)
        )
        val words = enLex.getCompletions(typed, limit)
        return words.mapIndexed { idx, w ->
            Candidate(
                text = w,
                pinyin = w.lowercase(),
                consumedComposingLen = composingBuilder.length,
                score = 3000f - idx * 100f,
                source = Candidate.Source.ENGLISH_WORD
            )
        }
    }

    /**
     * 生成排序后的候选词列表（支持全拼整词、前缀补全词、简拼缩写、单字与上文联想词）。
     */
    fun getCandidates(limit: Int = 30): List<Candidate> {
        val raw = composing
        val seen = HashSet<String>()
        val list = ArrayList<Candidate>()

        fun addCandidate(c: Candidate) {
            if (seen.add(c.text)) {
                list.add(c)
            }
        }

        // 1. 若当前没有输入拼音，根据上文提供直接可点的“词组连续联想”（例如刚打完「今天」-> 天气/晚上/早上，再点「天气」-> 预报/不错/真好！）
        if (raw.isEmpty()) {
            if (committedContext.isNotEmpty()) {
                val ctxCandidates = LinkedHashSet<String>()
                // 同时查询最近 2~4 字词与末字，保障长句连续联想覆盖率
                if (committedContext.length >= 2) ctxCandidates.add(committedContext.takeLast(2))
                if (committedContext.length >= 3) ctxCandidates.add(committedContext.takeLast(3))
                ctxCandidates.add(committedContext)
                ctxCandidates.add(committedContext.takeLast(1))

                for ((ctxRank, token) in ctxCandidates.withIndex()) {
                    val decay = if (ctxRank == 0) 1.0f else 0.72f
                    val userTrans = userHistory.getContextTransitions(token)
                    for ((word, cnt) in userTrans.entries.sortedByDescending { it.value }.take(6)) {
                        addCandidate(
                            Candidate(
                                text = word,
                                pinyin = lexicon.lookupPinyin(word) ?: "",
                                consumedComposingLen = 0,
                                score = (1400f + cnt * 95f) * decay,
                                source = Candidate.Source.CONTEXT_NEXT
                            )
                        )
                    }
                    for (bg in lexicon.getBigrams(token).take(12)) {
                        addCandidate(
                            Candidate(
                                text = bg.nextWord,
                                pinyin = bg.nextCompactPinyin,
                                consumedComposingLen = 0,
                                score = (900f + bg.weight * 6f) * decay,
                                source = Candidate.Source.CONTEXT_NEXT
                            )
                        )
                    }
                }
            }
            return list.sortedByDescending { it.score }.take(limit)
        }

        // 上下文加权查找表（命中上下文二元关系时显著提权）
        val contextBoostMap = HashMap<String, Float>()
        if (committedContext.isNotEmpty()) {
            for (bg in lexicon.getBigrams(committedContext)) {
                contextBoostMap[bg.nextWord] = (contextBoostMap[bg.nextWord] ?: 0f) + bg.weight * 4.5f
            }
            for ((w, cnt) in userHistory.getContextTransitions(committedContext)) {
                contextBoostMap[w] = (contextBoostMap[w] ?: 0f) + cnt * 220f
            }
        }

        fun userBonus(word: String): Float = userHistory.getWordFrequency(word) * 140f

        // 2. 精确全拼多字词匹配（如 nihao -> 你好）
        for (w in lexicon.getExactWords(raw)) {
            val bonus = (contextBoostMap[w.text] ?: 0f) + userBonus(w.text)
            addCandidate(
                Candidate(
                    text = w.text,
                    pinyin = w.compactPinyin,
                    consumedComposingLen = raw.length,
                    score = 3000f + w.frequency * 2.2f + bonus,
                    source = Candidate.Source.EXACT_WORD
                )
            )
        }

        // 3. 切分前缀词匹配（支持如 nihaoshijie -> 先匹配 nihao "你好" 消耗 5 位，留 shijie 继续选）
        val segs = PinyinSegmenter.segment(raw)
        val bestSeg = segs.firstOrNull()
        if (bestSeg != null && bestSeg.completeSyllables.size >= 2) {
            val fullSyls = bestSeg.completeSyllables
            for (len in fullSyls.size downTo 2) {
                val subCompact = fullSyls.take(len).joinToString("")
                if (subCompact == raw) continue
                for (w in lexicon.getExactWords(subCompact).take(5)) {
                    val bonus = (contextBoostMap[w.text] ?: 0f) + userBonus(w.text)
                    addCandidate(
                        Candidate(
                            text = w.text,
                            pinyin = w.compactPinyin,
                            consumedComposingLen = subCompact.length,
                            score = 2200f + len * 180f + w.frequency + bonus,
                            source = Candidate.Source.EXACT_WORD
                        )
                    )
                }
            }
        }

        // 4. 简拼（声母缩写）词组匹配（如 nh -> 你好, jt -> 今天, tq -> 天气）
        if (raw.length in 2..4) {
            for (w in lexicon.getInitialMatches(raw).take(8)) {
                val bonus = (contextBoostMap[w.text] ?: 0f) + userBonus(w.text)
                addCandidate(
                    Candidate(
                        text = w.text,
                        pinyin = w.compactPinyin,
                        consumedComposingLen = raw.length,
                        score = 1950f + w.frequency * 1.4f + bonus,
                        source = Candidate.Source.JIANPIN_WORD
                    )
                )
            }
        }

        // 4b. 快捷实用日期/时间/星期（rq -> 2026年11月28日, sj -> 10:05, xq -> 星期六）
        for ((idx, dtText) in SmartUtilityEngine.getDateTimeCandidates(raw).withIndex()) {
            addCandidate(
                Candidate(
                    text = dtText,
                    pinyin = raw,
                    consumedComposingLen = raw.length,
                    score = 2600f - idx * 60f,
                    source = Candidate.Source.UTILITY_SMART
                )
            )
        }

        // 4c. 南北方模糊音词组匹配（如 sihou -> 时候, nimen -> 你们/里面, zongguo -> 中国）
        if (enableFuzzyPinyin && raw.length >= 3) {
            for (w in FuzzyAndTypoCorrector.findFuzzyWordMatches(raw, lexicon, limit = 5)) {
                val bonus = (contextBoostMap[w.text] ?: 0f) + userBonus(w.text)
                addCandidate(
                    Candidate(
                        text = w.text,
                        pinyin = w.compactPinyin,
                        consumedComposingLen = raw.length,
                        score = 2150f + w.frequency * 1.3f + bonus,
                        source = Candidate.Source.FUZZY_WORD
                    )
                )
            }
        }

        // 4d. 小屏 26 键邻键手滑纠错（如 nuhao -> 你好, womin -> 我们, nhiao -> 你好）
        if (enableTypoCorrection && raw.length in 3..12 && lexicon.getExactWords(raw).isEmpty()) {
            for (w in FuzzyAndTypoCorrector.findTypoCorrectedWords(raw, lexicon, limit = 5)) {
                val bonus = (contextBoostMap[w.text] ?: 0f) + userBonus(w.text)
                addCandidate(
                    Candidate(
                        text = w.text,
                        pinyin = w.compactPinyin,
                        consumedComposingLen = raw.length,
                        score = 2350f + w.frequency * 1.4f + bonus,
                        source = Candidate.Source.TYPO_CORRECTED
                    )
                )
            }
        }

        // 5. 高频前缀补全词（例如打了 "nih" 直接弹出 "你好"，少敲两个字母！）
        if (raw.length >= 2) {
            for (w in lexicon.getTopPrefixWords(raw).take(6)) {
                val bonus = (contextBoostMap[w.text] ?: 0f) + userBonus(w.text)
                addCandidate(
                    Candidate(
                        text = w.text,
                        pinyin = w.compactPinyin,
                        consumedComposingLen = raw.length,
                        score = 1650f + w.frequency * 1.1f + bonus,
                        source = Candidate.Source.PREFIX_WORD
                    )
                )
            }
        }

        // 6. 单字匹配（完整首音节，如 "ni" -> 你/泥/拟...，或 "nihao" 的首个音节 "ni" -> 你）
        val firstSyllables = LinkedHashSet<String>()
        if (PinyinSyllableTable.isValidSyllable(raw)) {
            firstSyllables.add(raw)
        }
        for (seg in segs.take(3)) {
            seg.completeSyllables.firstOrNull()?.let { firstSyllables.add(it) }
        }
        for (syl in firstSyllables) {
            val isFullMatch = (syl == raw)
            val baseScore = if (isFullMatch) 2400f else 1100f
            for (ch in lexicon.getSingleChars(syl).take(20)) {
                val bonus = (contextBoostMap[ch.text] ?: 0f) + userBonus(ch.text)
                addCandidate(
                    Candidate(
                        text = ch.text,
                        pinyin = syl,
                        consumedComposingLen = syl.length,
                        score = baseScore + ch.frequency * 2.0f + bonus,
                        source = Candidate.Source.SINGLE_CHAR
                    )
                )
            }
            // 单字模糊音补充（如打 si 也能选到「是」，打 zong 也能选到「中」）
            if (enableFuzzyPinyin && isFullMatch) {
                for (fuzzySyl in FuzzyAndTypoCorrector.expandFuzzySyllable(syl).take(2)) {
                    for (ch in lexicon.getSingleChars(fuzzySyl).take(5)) {
                        addCandidate(
                            Candidate(
                                text = ch.text,
                                pinyin = fuzzySyl,
                                consumedComposingLen = syl.length,
                                score = 1550f + ch.frequency * 1.2f,
                                source = Candidate.Source.FUZZY_WORD
                            )
                        )
                    }
                }
            }
        }

        // 7. 若只敲了单个声母（如 "n"），也给出最常见以该声母开头的单字/双字词方便一眼看到联想效果
        if (raw.length == 1) {
            val topPrefixWords = lexicon.getTopPrefixWords(raw).take(4)
            for (w in topPrefixWords) {
                addCandidate(
                    Candidate(
                        text = w.text,
                        pinyin = w.compactPinyin,
                        consumedComposingLen = 1,
                        score = 950f + w.frequency,
                        source = Candidate.Source.PREFIX_WORD
                    )
                )
            }
            // 同时列出该声母下最高频的 1~2 个常见音节首字（如 n -> 你、内、那、能）
            val validNext = PinyinSyllableTable.validNextLetters(raw)
            for (nextCh in validNext) {
                val two = "$raw$nextCh"
                lexicon.getSingleChars(two).firstOrNull()?.let { ch ->
                    addCandidate(
                        Candidate(
                            text = ch.text,
                            pinyin = two,
                            consumedComposingLen = 1,
                            score = 900f + ch.frequency * 1.5f,
                            source = Candidate.Source.SINGLE_CHAR
                        )
                    )
                }
            }
        }

        // 7b. 中英混输支持（中文模式下敲 wifi / app / ok / hello / android / demo 直接给出英文词，免切键盘！）
        englishLexicon?.let { enLex ->
            val hasChineseExact = lexicon.getExactWords(raw).isNotEmpty() || PinyinSyllableTable.isValidSyllable(raw)
            val enHits = enLex.getMixedInputSuggestions(raw, limit = 2)
            for ((idx, ew) in enHits.withIndex()) {
                // 若该输入并非合法中文拼音（如 hello / wifi / app / android），直接把英文词顶到最高优！
                val base = if (!hasChineseExact && ew.lower == raw) 3200f else if (!hasChineseExact) 2500f else 1750f
                addCandidate(
                    Candidate(
                        text = ew.display,
                        pinyin = ew.lower,
                        consumedComposingLen = raw.length,
                        score = base - idx * 120f + (ew.frequency * 0.05f),
                        source = Candidate.Source.ENGLISH_WORD
                    )
                )
            }
        }

        // 8. 保留原始拼音串作为兜底候选（方便输入英文单词或生僻拼音）
        addCandidate(
            Candidate(
                text = raw,
                pinyin = raw,
                consumedComposingLen = raw.length,
                score = 100f,
                source = Candidate.Source.RAW_PINYIN
            )
        )

        return list.sortedByDescending { it.score }.take(limit)
    }

    /**
     * 确认某个候选词上屏，更新个人词频与上下文，并裁剪已消耗的拼音串。
     */
    fun commitCandidate(candidate: Candidate): CommitResult {
        val prev = committedContext
        userHistory.recordCommit(prev, candidate.text, candidate.pinyin)

        // 更新上文窗口（保留最近 4 个汉字，优先保存刚提交的完整词）
        committedContext = if (candidate.text.length >= 2) {
            candidate.text.takeLast(4)
        } else {
            (prev + candidate.text).takeLast(4)
        }

        val consume = candidate.consumedComposingLen.coerceIn(0, composingBuilder.length)
        if (consume > 0) {
            composingBuilder.delete(0, consume)
            val enConsume = consume.coerceAtMost(rawEnglishBuilder.length)
            if (enConsume > 0) rawEnglishBuilder.delete(0, enConsume)
        }

        return CommitResult(
            committedText = candidate.text,
            remainingComposing = composingBuilder.toString()
        )
    }
}
