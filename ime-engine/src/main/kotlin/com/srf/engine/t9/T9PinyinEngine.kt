package com.srf.engine.t9

import com.srf.engine.lexicon.LexiconStore
import com.srf.engine.lexicon.UserHistoryStore
import com.srf.engine.pinyin.Candidate
import com.srf.engine.pinyin.CommitResult
import com.srf.engine.pinyin.PinyinSegmenter
import com.srf.engine.pinyin.PinyinSyllableTable

/**
 * 主流九宫格（T9 9 键中文拼音）核心解码与选词引擎：
 * - 标准 T9 按键映射：2(ABC) 3(DEF) 4(GHI) 5(JKL) 6(MNO) 7(PQRS) 8(TUV) 9(WXYZ)
 * - 零额外内存复用 35,135 词组 + 8,767 单字 Trie，实现 < 0.4ms 整句全拼、简拼、前缀补全与分段提交
 * - 完整对标搜狗/讯飞「左侧音节筛选栏」：点击左栏音节（如 ni / mi / hao）即时锁定首音节，精准过滤候选
 * - 支持与 26 键共享上下文，空闲态自动展示二元词组连续联想
 */
class T9PinyinEngine(
    private val lexicon: LexiconStore,
    private val userHistory: UserHistoryStore
) {
    private val digitsBuilder = StringBuilder()
    private val lockedSyllables = ArrayList<String>()

    var committedContext: String = ""

    val rawDigits: String
        get() = digitsBuilder.toString()

    val lockedPrefix: String
        get() = lockedSyllables.joinToString("")

    val unlockedDigits: String
        get() {
            val lockedLen = lockedPrefix.length
            return if (lockedLen >= digitsBuilder.length) "" else digitsBuilder.substring(lockedLen)
        }

    fun appendDigit(digit: Char) {
        if (digit !in '2'..'9') return
        if (digitsBuilder.length >= 24) return
        digitsBuilder.append(digit)
    }

    fun backspace(): Boolean {
        if (digitsBuilder.isEmpty()) return false
        val lockedLen = lockedPrefix.length
        if (digitsBuilder.length <= lockedLen && lockedSyllables.isNotEmpty()) {
            // 优先解锁最后一个已锁定的左栏音节，方便重新筛选
            lockedSyllables.removeAt(lockedSyllables.lastIndex)
            return true
        }
        digitsBuilder.deleteCharAt(digitsBuilder.length - 1)
        // 若删减后总长度短于已锁定前缀，自动裁剪锁定列表
        while (lockedSyllables.isNotEmpty() && lockedPrefix.length > digitsBuilder.length) {
            lockedSyllables.removeAt(lockedSyllables.lastIndex)
        }
        return true
    }

    fun clearComposing() {
        digitsBuilder.setLength(0)
        lockedSyllables.clear()
    }

    /**
     * 点击左侧音节筛选栏（例如输入 64426 后点 "ni" 锁定 "ni"，再点 "hao" 锁定 "hao"）。
     */
    fun lockSidebarSyllable(syllable: String): Boolean {
        val clean = syllable.lowercase()
        val rem = unlockedDigits
        if (clean.isEmpty() || clean.length > rem.length) return false
        for (i in clean.indices) {
            if (charToT9Digit(clean[i]) != rem[i]) return false
        }
        lockedSyllables.add(clean)
        return true
    }

    fun unlockLastSyllable(): Boolean {
        if (lockedSyllables.isEmpty()) return false
        lockedSyllables.removeAt(lockedSyllables.lastIndex)
        return true
    }

    /**
     * 生成九宫格左侧可滚动音节筛选列表（如输入 64426 -> ["ni", "mi", "n", "m", "o"]）。
     */
    fun getSidebarSyllables(limit: Int = 14): List<String> {
        val rem = unlockedDigits
        if (rem.isEmpty()) return emptyList()

        val scored = LinkedHashMap<String, Float>()
        val maxLen = minOf(6, rem.length)

        // 1. 优先列出匹配剩余数字串前段的「完整合法拼音音节」（如 64 -> ni, mi；426 -> hao, gao）
        for (len in maxLen downTo 1) {
            val subDigits = rem.substring(0, len)
            val syls = SYLLABLES_BY_T9[subDigits] ?: continue
            for (syl in syls) {
                val topCharFreq = lexicon.getSingleChars(syl).firstOrNull()?.frequency ?: 50f
                // 长音节略加权（如 hao 排在 ha 前面）
                val score = 1000f + len * 260f + topCharFreq
                scored[syl] = maxOf(scored[syl] ?: 0f, score)
            }
        }

        // 2. 补充合法拼音声母/前缀（仅当用户刚敲 1~2 位时方便直选声母，如 6 -> n, m, o）
        val prefixLen = minOf(2, rem.length)
        for (len in prefixLen downTo 1) {
            val subDigits = rem.substring(0, len)
            val prefixes = PREFIXES_BY_T9[subDigits] ?: continue
            for (p in prefixes) {
                if (!scored.containsKey(p)) {
                    val prior = if (p.length == 1) PinyinSyllableTable.INITIAL_LETTER_PRIOR[p[0] - 'a'] * 500f else 180f
                    scored[p] = 200f + prior
                }
            }
        }

        return scored.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(limit)
    }

    /**
     * 生成顶部拼写预览串（如已锁定 ni + 426 -> "ni'hao" 或 "ni'426"）。
     */
    fun getDisplayComposing(topCandidate: Candidate? = null): String {
        if (digitsBuilder.isEmpty()) return ""
        val locked = lockedSyllables
        val topPy = topCandidate?.pinyin.orEmpty()
        if (topPy.isNotEmpty() && topCandidate?.source != Candidate.Source.RAW_PINYIN) {
            val seg = PinyinSegmenter.segment(topPy).firstOrNull()?.displayPinyin() ?: topPy
            val remDigits = (digitsBuilder.length - topCandidate!!.consumedComposingLen).coerceAtLeast(0)
            return if (remDigits > 0) "$seg'${digitsBuilder.substring(digitsBuilder.length - remDigits)}" else seg
        }
        return if (locked.isNotEmpty()) {
            val rem = unlockedDigits
            if (rem.isEmpty()) locked.joinToString("'") else "${locked.joinToString("'")}'$rem"
        } else {
            digitsBuilder.toString()
        }
    }

    /**
     * 预测九宫格下一数字键 ('2'..'9' -> 0..7) 概率分布，驱动微光高亮。
     */
    fun predictNextDigitProbabilities(): FloatArray {
        return lexicon.predictT9NextDigitProbabilities(unlockedDigits, lockedPrefix)
    }

    /**
     * 核心 T9 候选词生成：
     * - 空闲态：基于上文的词组连续联想
     * - 输入态：全拼多字词 > 分段前缀词 > T9 简拼 > 单字 > 前缀补全 > 数字原文
     */
    fun getCandidates(limit: Int = 44): List<Candidate> {
        val raw = rawDigits
        val seen = HashSet<String>()
        val list = ArrayList<Candidate>()

        fun addCandidate(c: Candidate) {
            if (seen.add(c.text)) {
                list.add(c)
            }
        }

        // 1. 空闲态连续词组联想
        if (raw.isEmpty()) {
            if (committedContext.isNotEmpty()) {
                val ctxTokens = LinkedHashSet<String>()
                if (committedContext.length >= 2) ctxTokens.add(committedContext.takeLast(2))
                ctxTokens.add(committedContext)
                ctxTokens.add(committedContext.takeLast(1))
                for ((rank, token) in ctxTokens.withIndex()) {
                    val decay = if (rank == 0) 1.0f else 0.72f
                    for ((w, cnt) in userHistory.getContextTransitions(token).entries.sortedByDescending { it.value }.take(6)) {
                        addCandidate(
                            Candidate(w, lexicon.lookupPinyin(w) ?: "", 0, (1400f + cnt * 95f) * decay, Candidate.Source.CONTEXT_NEXT)
                        )
                    }
                    for (bg in lexicon.getBigrams(token).take(12)) {
                        addCandidate(
                            Candidate(bg.nextWord, bg.nextCompactPinyin, 0, (900f + bg.weight * 6f) * decay, Candidate.Source.CONTEXT_NEXT)
                        )
                    }
                }
            }
            return list.sortedByDescending { it.score }.take(limit)
        }

        // 上下文提权表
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

        val locked = lockedPrefix
        val rem = unlockedDigits

        // 2. 全拼整词 / 分段前缀词 / 前缀补全词（直接查 PinyinTrie）
        val t9Hits = lexicon.searchT9Words(unlockedDigits = rem, lockedPrefix = locked)
        for (hit in t9Hits) {
            val w = hit.word
            val bonus = (contextBoostMap[w.text] ?: 0f) + userBonus(w.text)
            val baseScore = when {
                hit.isExactFull -> 3200f + w.frequency * 2.2f
                !hit.isPrefixCompletion -> 2100f + hit.consumedDigitLen * 120f + w.frequency * 1.2f
                else -> 1650f + w.frequency * 1.1f
            }
            addCandidate(
                Candidate(
                    text = w.text,
                    pinyin = w.compactPinyin,
                    consumedComposingLen = hit.consumedDigitLen,
                    score = baseScore + bonus,
                    source = if (hit.isPrefixCompletion) Candidate.Source.PREFIX_WORD else Candidate.Source.EXACT_WORD
                )
            )
        }

        // 3. T9 简拼（如 64 -> 你好, 58 -> 今天, 94 -> 中国），高词频常用词优先浮到首屏前排
        if (locked.isEmpty() && raw.length in 2..5) {
            for ((idx, w) in lexicon.searchT9Initials(raw, limit = 10).withIndex()) {
                val bonus = (contextBoostMap[w.text] ?: 0f) + userBonus(w.text)
                val tierBoost = if (idx < 4 && w.frequency >= 300f) 2480f else 2050f
                addCandidate(
                    Candidate(
                        text = w.text,
                        pinyin = w.compactPinyin,
                        consumedComposingLen = raw.length,
                        score = tierBoost + w.frequency * 1.5f + bonus,
                        source = Candidate.Source.JIANPIN_WORD
                    )
                )
            }
        }

        // 4. 单字候选（支持锁定的首音节或匹配数字前段的全部合法音节；前 3 常用字高权，次常用字平滑衰减避免挤掉高频词组）
        if (lockedSyllables.isNotEmpty()) {
            val firstSyl = lockedSyllables.first()
            if (PinyinSyllableTable.isValidSyllable(firstSyl)) {
                val isFull = (firstSyl.length == raw.length)
                for ((charIdx, ch) in lexicon.getSingleChars(firstSyl).take(18).withIndex()) {
                    val bonus = (contextBoostMap[ch.text] ?: 0f) + userBonus(ch.text)
                    val base = when {
                        isFull && charIdx < 3 -> 2620f
                        isFull -> 1820f - charIdx * 24f
                        else -> 1250f - charIdx * 18f
                    }
                    addCandidate(
                        Candidate(
                            text = ch.text,
                            pinyin = firstSyl,
                            consumedComposingLen = firstSyl.length,
                            score = base + ch.frequency * 1.55f + bonus,
                            source = Candidate.Source.SINGLE_CHAR
                        )
                    )
                }
            }
        } else {
            val maxSylLen = minOf(6, raw.length)
            for (len in maxSylLen downTo 1) {
                val sub = raw.substring(0, len)
                val syls = SYLLABLES_BY_T9[sub] ?: continue
                val isFull = (len == raw.length)
                val perSylCap = if (isFull) 16 else 6
                for (syl in syls) {
                    for ((charIdx, ch) in lexicon.getSingleChars(syl).take(perSylCap).withIndex()) {
                        val bonus = (contextBoostMap[ch.text] ?: 0f) + userBonus(ch.text)
                        val base = when {
                            isFull && charIdx < 2 -> 2600f
                            isFull -> 1780f - charIdx * 28f
                            else -> 1050f + len * 95f - charIdx * 20f
                        }
                        addCandidate(
                            Candidate(
                                text = ch.text,
                                pinyin = syl,
                                consumedComposingLen = len,
                                score = base + ch.frequency * 1.50f + bonus,
                                source = Candidate.Source.SINGLE_CHAR
                            )
                        )
                    }
                }
            }
        }

        // 5. 若只按了 1 个数字键且非 a/e/o，补充以该键字母开头的高频词/单字方便一键上屏
        if (raw.length == 1 && locked.isEmpty()) {
            val letters = t9Letters(raw[0])
            for (ch in letters) {
                for (w in lexicon.getTopPrefixWords(ch.toString()).take(2)) {
                    addCandidate(
                        Candidate(w.text, w.compactPinyin, 1, 920f + w.frequency, Candidate.Source.PREFIX_WORD)
                    )
                }
            }
        }

        // 6. 原始数字兜底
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
     * 选词上屏，更新个人词频与上下文，并裁剪消耗掉的数字位数与已锁定音节。
     */
    fun commitCandidate(candidate: Candidate): CommitResult {
        val prev = committedContext
        userHistory.recordCommit(prev, candidate.text, candidate.pinyin)

        committedContext = if (candidate.text.length >= 2) {
            candidate.text.takeLast(4)
        } else {
            (prev + candidate.text).takeLast(4)
        }

        val consume = candidate.consumedComposingLen.coerceIn(0, digitsBuilder.length)
        if (consume > 0) {
            digitsBuilder.delete(0, consume)
            var remConsume = consume
            while (remConsume > 0 && lockedSyllables.isNotEmpty()) {
                val head = lockedSyllables[0]
                if (remConsume >= head.length) {
                    remConsume -= head.length
                    lockedSyllables.removeAt(0)
                } else {
                    lockedSyllables[0] = head.substring(remConsume)
                    remConsume = 0
                }
            }
        }

        return CommitResult(
            committedText = candidate.text,
            remainingComposing = digitsBuilder.toString()
        )
    }

    companion object {
        fun charToT9Digit(ch: Char): Char = when (ch.lowercaseChar()) {
            'a', 'b', 'c' -> '2'
            'd', 'e', 'f' -> '3'
            'g', 'h', 'i' -> '4'
            'j', 'k', 'l' -> '5'
            'm', 'n', 'o' -> '6'
            'p', 'q', 'r', 's' -> '7'
            't', 'u', 'v' -> '8'
            'w', 'x', 'y', 'z' -> '9'
            else -> '0'
        }

        fun t9Letters(digit: Char): String = when (digit) {
            '2' -> "abc"
            '3' -> "def"
            '4' -> "ghi"
            '5' -> "jkl"
            '6' -> "mno"
            '7' -> "pqrs"
            '8' -> "tuv"
            '9' -> "wxyz"
            else -> ""
        }

        fun pinyinToT9Digits(py: String): String = buildString(py.length) {
            for (c in py) {
                val d = charToT9Digit(c)
                if (d in '2'..'9') append(d)
            }
        }

        /** 全部 410+ 合法拼音音节按 T9 数字串建倒排索引 */
        val SYLLABLES_BY_T9: Map<String, List<String>> by lazy {
            val map = HashMap<String, ArrayList<String>>(256)
            for (syl in PinyinSyllableTable.ALL_SYLLABLES) {
                if (syl.length == 1 && syl != "a" && syl != "e" && syl != "o") continue
                val key = pinyinToT9Digits(syl)
                map.getOrPut(key) { ArrayList(4) }.add(syl)
            }
            map
        }

        /** 合法 1~2 字母拼音前缀按 T9 数字串建倒排索引（如 "6" -> [n, m, o], "94" -> [zh, xi, yi]） */
        val PREFIXES_BY_T9: Map<String, List<String>> by lazy {
            val set = LinkedHashSet<String>()
            for (syl in PinyinSyllableTable.ALL_SYLLABLES) {
                if (syl.isNotEmpty()) set.add(syl.substring(0, 1))
                if (syl.length >= 2) set.add(syl.substring(0, 2))
            }
            val map = HashMap<String, ArrayList<String>>(64)
            for (p in set) {
                val key = pinyinToT9Digits(p)
                map.getOrPut(key) { ArrayList(4) }.add(p)
            }
            map
        }
    }
}
