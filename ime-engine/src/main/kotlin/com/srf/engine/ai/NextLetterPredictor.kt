package com.srf.engine.ai

import com.srf.engine.english.EnglishLexiconStore
import com.srf.engine.lexicon.LexiconStore
import com.srf.engine.lexicon.UserHistoryStore
import com.srf.engine.pinyin.PinyinSegmenter
import com.srf.engine.pinyin.PinyinSyllableTable

/**
 * 下一字母预测融合配置。
 */
data class PredictorConfig(
    val enableNeuralAi: Boolean = true,
    val enableJianpinBoost: Boolean = true,
    val fsmWeight: Float = 0.22f,
    val lexiconWeight: Float = 0.42f,
    val contextBigramWeight: Float = 0.24f,
    val neuralAiWeight: Float = 0.28f,
    val userHistoryWeight: Float = 0.18f,
    val jianpinWeight: Float = 0.14f
)

/**
 * 预测结果（26 个字母 a-z 概率分布 + 排名前列字母 + 耗时微秒数）。
 */
data class PredictionResult(
    val probabilities: FloatArray,
    val topChars: List<Pair<Char, Float>>,
    val latencyMicros: Long,
    val summary: String
) {
    fun probabilityOf(ch: Char): Float {
        val idx = ch.lowercaseChar() - 'a'
        return if (idx in 0..25) probabilities[idx] else 0f
    }
}

/**
 * 三层深度融合下一字母预测引擎（L1 拼音状态机 + L2 词库前缀/二元上下文 + L3 端侧轻量 AI + L4 个人习惯）。
 *
 * 典型示例行为：
 * - 中文输入 "n"：音节内合法续写 a/e/i/o/u/v 中，结合词库（你/内/呢/能/那）与 AI，显著放大 i、e、a，大幅缩小 q/p/k/f/w 等。
 * - 中文输入 "ni"：同时融合“音节内延续(nian/ning/niu)”与“音节结束开启下一字(你好/你们/你在/你呢)”，放大 h、m、a、n、z 等。
 * - 已上屏 "今天" 后敲 "t"：上下文二元词库与 AI 强推 "天气(tianqi)"，显著放大 i。
 * - 英文模式输入 "h" / "th"：使用英文高频二/三元转移，放大 e/a/i/o 等。
 */
class NextLetterPredictor(
    private val lexicon: LexiconStore,
    private val userHistory: UserHistoryStore,
    private var tinyLm: OnDeviceTinyLM? = null,
    private var englishLexicon: EnglishLexiconStore? = null,
    var config: PredictorConfig = PredictorConfig()
) {
    // 复用工作数组减少按键期间 GC
    private val fusedBuf = FloatArray(26)
    private val fsmBuf = FloatArray(26)
    private val lexBuf = FloatArray(26)
    private val abbrBuf = FloatArray(26)
    private val ctxBuf = FloatArray(26)
    private val aiBuf = FloatArray(26)
    private val userBuf = FloatArray(26)
    private val allowedMask = BooleanArray(26)

    fun attachTinyLm(model: OnDeviceTinyLM?) {
        tinyLm = model
    }

    fun predict(
        composing: String,
        prevContext: String,
        isEnglishMode: Boolean = false
    ): PredictionResult {
        val startNs = System.nanoTime()
        val clean = composing.lowercase().filter { it in 'a'..'z' }

        if (isEnglishMode) {
            return predictEnglish(clean, startNs)
        }

        fusedBuf.fill(0f)
        allowedMask.fill(false)

        val segs = PinyinSegmenter.segment(clean)
        val bestSeg = segs.first()

        // ============================================================
        // 情况 1：composing 为空（刚上屏完上一个词，如刚输入完“今天”或“你”）
        // ============================================================
        if (clean.isEmpty()) {
            // 基础中文首字母先验（i/u/v 不作为中文声母，自然缩小）
            for (i in 0 until 26) {
                fusedBuf[i] = PinyinSyllableTable.INITIAL_LETTER_PRIOR[i] * 0.35f
            }

            // 上下文二元词库强联想（如 "今天" -> 天气 t / 晚上 w / 早上 z）
            val ctxSum = lexicon.nextLetterDistributionFromContext(prevContext, "", ctxBuf)
            if (ctxSum > 0f) {
                for (i in 0 until 26) {
                    fusedBuf[i] += ctxBuf[i] * 0.65f
                }
            }

            // 用户个人上下文习惯
            val userSum = computeUserContextDist(prevContext, "", userBuf)
            if (userSum > 0f) {
                for (i in 0 until 26) {
                    fusedBuf[i] += userBuf[i] * 0.45f
                }
            }

            // 端侧神经网络上下文语义预测
            val model = tinyLm
            if (config.enableNeuralAi && model != null) {
                model.predictNextLetter(prevContext, "", "", isBoundaryReady = true, temperature = 1.0f, out = aiBuf)
                for (i in 0 until 26) {
                    // 仅保留合法中文首字母，避免 AI 噪声误放大 i/u/v
                    if (PinyinSyllableTable.INITIAL_LETTER_PRIOR[i] > 0f) {
                        fusedBuf[i] += aiBuf[i] * config.neuralAiWeight
                    }
                }
            }

            return finalizeResult(startNs, if (prevContext.isNotEmpty()) "上下文+AI" else "中文首字母先验")
        }

        // ============================================================
        // 情况 2：正在输入拼音（如 "h", "n", "ni", "nih", "jint"）
        // ============================================================
        // 收集所有合理切分假设下的合法候选项：
        // (A) 音节内继续拼写（如 n -> i/e/a/u/o/v；ni -> a/n/u/e；nih -> a/e/o/u）
        // (B) 处于完整音节边界时开启下一个字（如 ni -> h/m/z/d/s...）
        var hasBoundarySeg = false
        var primaryTrailing = bestSeg.trailingPrefix
        var anyMidSyllable = false

        fsmBuf.fill(0f)
        for ((idx, seg) in segs.take(3).withIndex()) {
            val segWeight = when (idx) {
                0 -> 1.0f
                1 -> 0.55f
                else -> 0.25f
            }
            if (seg.isBoundaryReady) {
                hasBoundarySeg = true
                // 边界处可开启任何合法中文首字母
                for (i in 0 until 26) {
                    if (PinyinSyllableTable.INITIAL_LETTER_PRIOR[i] > 0f) {
                        allowedMask[i] = true
                        fsmBuf[i] += PinyinSyllableTable.INITIAL_LETTER_PRIOR[i] * 0.45f * segWeight
                    }
                }
            } else if (seg.trailingPrefix.isNotEmpty()) {
                anyMidSyllable = true
                val subDist = FloatArray(26)
                PinyinSyllableTable.continuationDistribution(seg.trailingPrefix, subDist)
                for (i in 0 until 26) {
                    if (subDist[i] > 0f) {
                        allowedMask[i] = true
                        fsmBuf[i] += subDist[i] * 1.15f * segWeight
                    }
                }
            }
        }
        normalizeInPlace(fsmBuf)

        // L2a: 词库全拼前缀树（核心！如 "n" -> i/e/a 最高；"ni" -> h/m/a/d/n 最高；"nih" -> a 最高）
        val lexTotal = lexicon.nextLetterDistributionFromPrefix(clean, lexBuf)
        // 如果完整串过长在词库里没有整词，则回退用最后一个音节前缀查词库（例如 "jintiant" -> 查 "t"）
        if (lexTotal <= 0f && primaryTrailing.isNotEmpty()) {
            lexicon.nextLetterDistributionFromPrefix(primaryTrailing, lexBuf)
        }
        // 同时如果刚好在音节边界（例如 "ni"），补充词库在最后一个完整音节上的跨词统计，
        // 避免只有长词匹配时丢掉常见两字词
        if (hasBoundarySeg && bestSeg.completeSyllables.size >= 2) {
            val lastSyl = bestSeg.completeSyllables.last()
            val tailBuf = FloatArray(26)
            if (lexicon.nextLetterDistributionFromPrefix(lastSyl, tailBuf) > 0f) {
                for (i in 0 until 26) {
                    lexBuf[i] = lexBuf[i] * 0.72f + tailBuf[i] * 0.28f
                }
                normalizeInPlace(lexBuf)
            }
        }

        // L2b: 简拼（声母缩写）温和支持（例如敲了 "n" 也给 "h"(你好)/"m"(你们) 适量加权，但不压过主韵母 i/e）
        var abbrTotal = 0f
        if (config.enableJianpinBoost && clean.length in 1..3 && clean.all { it in PinyinSyllableTable.VALID_START_LETTERS }) {
            abbrTotal = lexicon.nextInitialDistributionFromAbbr(clean, abbrBuf)
            if (abbrTotal > 0f) {
                for (i in 0 until 26) {
                    if (abbrBuf[i] > 0.02f) allowedMask[i] = true
                }
            }
        }

        // L2c: 上下文二元词库（如 prevContext="今天", composing="t" -> 命中 "天气(tianqi)" -> 'i' 强烈提升！）
        var ctxTotal = lexicon.nextLetterDistributionFromContext(prevContext, clean, ctxBuf)

        // L2d: 音节边界隐式连打语境（例如刚输入完 "ni" 尚未选词，结合首选字「你」的二元搭配「好/们/在/看」提前放大 h/m/z！）
        if (hasBoundarySeg && ctxTotal <= 0f) {
            val impliedToken = lexicon.getExactWords(clean).firstOrNull()?.text
                ?: lexicon.getSingleChars(clean).firstOrNull()?.text
                ?: ""
            if (impliedToken.isNotEmpty()) {
                ctxTotal = lexicon.nextLetterDistributionFromContext(impliedToken, "", ctxBuf)
            }
        }

        // L4: 用户历史上下文
        val userTotal = computeUserContextDist(prevContext, clean, userBuf)

        // L3: 端侧轻量神经网络预测
        val model = tinyLm
        val useAi = config.enableNeuralAi && model != null
        if (useAi) {
            model!!.predictNextLetter(
                prevContext = prevContext,
                composing = clean,
                trailingPrefix = if (primaryTrailing.isEmpty() && bestSeg.completeSyllables.isNotEmpty()) {
                    bestSeg.completeSyllables.last()
                } else {
                    primaryTrailing
                },
                isBoundaryReady = hasBoundarySeg,
                temperature = 0.95f,
                out = aiBuf
            )
        }

        // ============================================================
        // 融合四层信号
        // ============================================================
        val wFsm = config.fsmWeight
        val wLex = if (lexTotal > 0f) config.lexiconWeight else config.lexiconWeight * 0.5f
        val wCtx = if (ctxTotal > 0f) config.contextBigramWeight else 0f
        val wAi = if (useAi) config.neuralAiWeight else 0f
        val wUser = if (userTotal > 0f) config.userHistoryWeight else 0f
        // 如果当前处于单字母（如 "n"），主路径是拼出完整韵母（i/e/a），简拼权重适度压低以符合“打了 n 放大 i/e”的直觉
        val wAbbr = if (abbrTotal > 0f) {
            if (clean.length == 1) config.jianpinWeight * 0.45f else config.jianpinWeight
        } else 0f

        for (i in 0 until 26) {
            var score = fsmBuf[i] * wFsm +
                lexBuf[i] * wLex +
                ctxBuf[i] * wCtx +
                userBuf[i] * wUser +
                abbrBuf[i] * wAbbr

            if (useAi) {
                // 如果该字母在当前音节状态下完全非法，对 AI 概率强衰减，避免非法字母误放大
                val legalityFactor = if (allowedMask[i] || !anyMidSyllable) 1.0f else 0.06f
                score += aiBuf[i] * wAi * legalityFactor
            }

            // 音节内非法字母额外压制（例如输入 "h" 后，q/x/v/p 几乎不可能按，明显缩小让位）
            if (!allowedMask[i] && anyMidSyllable && !hasBoundarySeg) {
                score *= 0.08f
            }

            fusedBuf[i] = score.coerceAtLeast(0.0005f)
        }

        val reason = buildString {
            append("拼音状态机")
            if (lexTotal > 0f) append("+词库")
            if (ctxTotal > 0f) append("+上下文")
            if (useAi) append("+端侧AI")
        }
        return finalizeResult(startNs, reason)
    }

    private fun computeUserContextDist(prevContext: String, composingPrefix: String, out: FloatArray): Float {
        out.fill(0f)
        if (prevContext.isEmpty()) return 0f
        val trans = userHistory.getContextTransitions(prevContext)
        if (trans.isEmpty()) return 0f

        var total = 0f
        for ((nextWord, count) in trans) {
            val py = lexicon.lookupPinyin(nextWord) ?: continue
            if (composingPrefix.isEmpty()) {
                val idx = py[0] - 'a'
                if (idx in 0..25) {
                    out[idx] += count.toFloat()
                    total += count.toFloat()
                }
            } else if (py.startsWith(composingPrefix) && py.length > composingPrefix.length) {
                val idx = py[composingPrefix.length] - 'a'
                if (idx in 0..25) {
                    out[idx] += count.toFloat() * 2f
                    total += count.toFloat() * 2f
                }
            }
        }
        if (total > 0f) {
            for (i in 0 until 26) out[i] /= total
        }
        return total
    }

    /**
     * 英文模式下的高频单词 Trie + 字母二元转移联想（基于 10,000 英文词库动态放大下一字母）。
     */
    private fun predictEnglish(clean: String, startNs: Long): PredictionResult {
        fusedBuf.fill(0.001f)
        val enLex = englishLexicon
        val enBuf = FloatArray(26)
        val lexWeight = if (enLex != null && enLex.wordCount > 0) {
            enLex.nextLetterDistribution(clean, enBuf)
        } else 0f

        if (lexWeight > 0f) {
            for (i in 0 until 26) {
                fusedBuf[i] += enBuf[i] * 0.82f
            }
        }

        if (clean.isEmpty()) {
            val enStart = mapOf(
                't' to 16f, 'a' to 12f, 'i' to 11f, 's' to 10f, 'w' to 9f,
                'h' to 8.5f, 'o' to 8f, 'c' to 7.5f, 'm' to 7f, 'b' to 6.5f,
                'p' to 6f, 'f' to 6f, 'd' to 5.5f, 'r' to 5.5f, 'n' to 5f,
                'l' to 5f, 'e' to 5f, 'g' to 4.5f, 'y' to 4.5f, 'u' to 3.5f
            )
            var sum = 0f
            for (w in enStart.values) sum += w
            for ((ch, w) in enStart) {
                fusedBuf[ch - 'a'] += (w / sum) * (if (lexWeight > 0f) 0.18f else 1.0f)
            }
        } else {
            val last = clean.last()
            val bigrams = ENGLISH_BIGRAMS[last]
            if (bigrams != null) {
                var sum = 0f
                for ((_, w) in bigrams) sum += w
                val bgWeight = if (lexWeight > 0f) 0.18f else 1.0f
                for ((ch, w) in bigrams) fusedBuf[ch - 'a'] += (w / sum) * bgWeight
            }
            if (lexWeight <= 0f) {
                for ((word, freq) in COMMON_EN_WORDS) {
                    if (word.startsWith(clean) && word.length > clean.length) {
                        val idx = word[clean.length] - 'a'
                        if (idx in 0..25) fusedBuf[idx] += freq * 0.05f
                    }
                }
            }
        }
        return finalizeResult(startNs, if (lexWeight > 0f) "10k英文词库联想" else "英文词缀联想")
    }

    private fun finalizeResult(startNs: Long, summary: String): PredictionResult {
        normalizeInPlace(fusedBuf)
        val resultCopy = fusedBuf.copyOf()
        val top = (0 until 26)
            .map { ('a'.code + it).toChar() to resultCopy[it] }
            .sortedByDescending { it.second }
            .take(6)
        val micros = ((System.nanoTime() - startNs) / 1000L).coerceAtLeast(1L)
        return PredictionResult(
            probabilities = resultCopy,
            topChars = top,
            latencyMicros = micros,
            summary = summary
        )
    }

    private fun normalizeInPlace(arr: FloatArray) {
        var sum = 0f
        for (v in arr) sum += v
        if (sum > 0f) {
            for (i in arr.indices) arr[i] /= sum
        }
    }

    companion object {
        private val ENGLISH_BIGRAMS: Map<Char, List<Pair<Char, Float>>> = mapOf(
            'h' to listOf('e' to 32f, 'a' to 24f, 'i' to 18f, 'o' to 16f, 'u' to 7f, 'y' to 3f),
            't' to listOf('h' to 34f, 'o' to 16f, 'i' to 14f, 'e' to 13f, 'a' to 10f, 'r' to 8f),
            'a' to listOf('n' to 20f, 'r' to 16f, 't' to 14f, 'l' to 12f, 's' to 11f, 'c' to 8f, 'd' to 7f),
            'e' to listOf('r' to 20f, 'n' to 16f, 's' to 15f, 'd' to 13f, 'a' to 11f, 'l' to 9f, 't' to 9f),
            'i' to listOf('n' to 26f, 't' to 16f, 's' to 15f, 'o' to 11f, 'c' to 9f, 'l' to 8f, 'e' to 7f),
            'o' to listOf('n' to 20f, 'r' to 18f, 'u' to 15f, 'f' to 12f, 't' to 10f, 'w' to 8f, 'm' to 8f),
            'n' to listOf('d' to 18f, 'g' to 17f, 't' to 16f, 'e' to 15f, 'o' to 11f, 'i' to 10f, 'a' to 9f),
            's' to listOf('t' to 18f, 'e' to 16f, 'h' to 14f, 'o' to 12f, 'i' to 11f, 'a' to 10f, 'u' to 8f),
            'w' to listOf('h' to 24f, 'i' to 20f, 'a' to 18f, 'e' to 17f, 'o' to 15f),
            'c' to listOf('o' to 22f, 'h' to 18f, 'a' to 17f, 'e' to 15f, 'l' to 10f, 'r' to 9f),
            'p' to listOf('r' to 20f, 'e' to 18f, 'a' to 16f, 'o' to 15f, 'l' to 12f, 'i' to 10f),
            'q' to listOf('u' to 95f)
        )

        private val COMMON_EN_WORDS: List<Pair<String, Float>> = listOf(
            "hello" to 12f, "hi" to 10f, "have" to 12f, "how" to 11f, "here" to 9f, "help" to 8f, "home" to 8f,
            "the" to 18f, "that" to 14f, "this" to 14f, "thanks" to 12f, "thank" to 11f, "time" to 10f, "today" to 10f,
            "you" to 16f, "your" to 12f, "yes" to 11f, "yeah" to 9f,
            "what" to 13f, "when" to 10f, "where" to 10f, "with" to 12f, "will" to 11f, "work" to 10f,
            "good" to 13f, "great" to 10f, "android" to 9f, "app" to 9f, "ok" to 12f, "okay" to 10f,
            "please" to 11f, "sorry" to 10f, "sure" to 10f, "see" to 9f, "send" to 9f
        )
    }
}
