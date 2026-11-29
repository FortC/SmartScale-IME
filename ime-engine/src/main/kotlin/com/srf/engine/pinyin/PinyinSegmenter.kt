package com.srf.engine.pinyin

/**
 * 一次合法的拼音切分假设：
 * - [completeSyllables] 已完整识别的音节列表（如 "nihao" -> ["ni", "hao"]）
 * - [trailingPrefix] 末尾尚未敲完、或可能继续延长的音节前缀（如 "nih" -> complete=["ni"], trailing="h"）
 * - [isBoundaryReady] 如果为 true，表示当前末尾刚好可以结束音节并开启下一个字
 */
data class PinyinSegmentation(
    val completeSyllables: List<String>,
    val trailingPrefix: String,
    val isBoundaryReady: Boolean,
    val score: Float
) {
    fun displayPinyin(): String {
        return buildString {
            for (i in completeSyllables.indices) {
                if (i > 0) append('\'')
                append(completeSyllables[i])
            }
            if (trailingPrefix.isNotEmpty()) {
                if (completeSyllables.isNotEmpty()) append('\'')
                append(trailingPrefix)
            }
        }
    }
}

/**
 * 基于动态规划 / Beam Search 的中文全拼切分器：
 * 能够同时保留多种合理歧义切分（如 "xian" -> ["xian"] 与 ["xi", "an"]；
 * "ni" -> 完整音节 ["ni"]+边界就绪 与 未结束前缀 trailing="ni" 可继续拼 nian/ning/niu），
 * 为动态键盘的“音节内续写 + 跨音节下一字”双轨预测提供准确状态。
 */
object PinyinSegmenter {

    private const val MAX_SYLLABLE_LEN = 6
    private const val BEAM_WIDTH = 6

    fun segment(rawInput: String): List<PinyinSegmentation> {
        val input = rawInput.lowercase().filter { it in 'a'..'z' }
        if (input.isEmpty()) {
            return listOf(PinyinSegmentation(emptyList(), "", isBoundaryReady = true, score = 1f))
        }

        val n = input.length
        // dp[i] 保存前 i 个字符切分为完整音节的 top-K 路径
        val dp = Array<ArrayList<Pair<List<String>, Float>>>(n + 1) { ArrayList() }
        dp[0].add(emptyList<String>() to 0f)

        for (i in 0 until n) {
            val states = dp[i]
            if (states.isEmpty()) continue
            val maxEnd = minOf(n, i + MAX_SYLLABLE_LEN)
            for (end in (i + 1)..maxEnd) {
                val sub = input.substring(i, end)
                if (PinyinSyllableTable.isValidSyllable(sub)) {
                    // 长音节优先（减少碎片切分），例如 "xian" 略优于 "xi'an"，两者都会保留在 beam 中
                    val sylBonus = sub.length * 1.35f - 0.8f
                    for ((syls, sc) in states) {
                        dp[end].add((syls + sub) to (sc + sylBonus))
                    }
                }
            }
            // 剪枝保持每步最多 BEAM_WIDTH
            for (end in (i + 1)..maxEnd) {
                if (dp[end].size > BEAM_WIDTH) {
                    dp[end].sortByDescending { it.second }
                    while (dp[end].size > BEAM_WIDTH) {
                        dp[end].removeAt(dp[end].lastIndex)
                    }
                }
            }
        }

        val results = ArrayList<PinyinSegmentation>()

        // 1. 完整切分（末尾刚好处于音节边界，可立即开启下一字，如 "ni" -> ["ni"]）
        for ((syls, sc) in dp[n]) {
            results.add(
                PinyinSegmentation(
                    completeSyllables = syls,
                    trailingPrefix = "",
                    isBoundaryReady = true,
                    score = sc + 0.5f
                )
            )
            // 如果最后一个完整音节还可以继续延长（如 "ni" -> nian/ning/niu），也加入“继续延长”假设！
            val last = syls.lastOrNull()
            if (last != null && PinyinSyllableTable.canExtend(last)) {
                results.add(
                    PinyinSegmentation(
                        completeSyllables = syls.dropLast(1),
                        trailingPrefix = last,
                        isBoundaryReady = false,
                        score = sc + 0.2f
                    )
                )
            }
        }

        // 2. 带有末尾未完音节前缀的切分（如 "n" -> [], trailing="n"; "nih" -> ["ni"], trailing="h"）
        val startMin = maxOf(0, n - MAX_SYLLABLE_LEN)
        for (split in n - 1 downTo startMin) {
            if (dp[split].isEmpty()) continue
            val trailing = input.substring(split, n)
            if (PinyinSyllableTable.isValidPrefix(trailing) && !PinyinSyllableTable.isValidSyllable(trailing)) {
                for ((syls, sc) in dp[split]) {
                    results.add(
                        PinyinSegmentation(
                            completeSyllables = syls,
                            trailingPrefix = trailing,
                            isBoundaryReady = false,
                            score = sc + trailing.length * 0.9f
                        )
                    )
                }
            }
        }

        // 3. 简拼兜底（如果输入完全无法合法切分，如 "nh"、"jttq"，按单字母声母切分）
        if (results.isEmpty()) {
            val abbr = input.map { it.toString() }
            val lastChar = input.takeLast(1)
            results.add(
                PinyinSegmentation(
                    completeSyllables = abbr.dropLast(1),
                    trailingPrefix = lastChar,
                    isBoundaryReady = false,
                    score = -2f
                )
            )
        }

        return results.sortedByDescending { it.score }.take(BEAM_WIDTH)
    }
}
