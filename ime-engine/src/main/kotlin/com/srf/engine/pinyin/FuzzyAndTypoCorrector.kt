package com.srf.engine.pinyin

import com.srf.engine.lexicon.LexiconStore
import com.srf.engine.lexicon.WordEntry

/**
 * 小屏 26 键专属智能容错器：
 * 1. 南北方模糊音扩展（z↔zh, c↔c h, s↔sh, n↔l, f↔h, an↔ang, en↔eng, in↔ing）
 * 2. QWERTY 物理邻键手滑自动纠错（例如想打 "nihao" 却误触邻键打成 "nuhao" 或 "nohao"，自动召回「你好」）
 */
object FuzzyAndTypoCorrector {

    /** 标准 26 键物理邻键映射表 */
    val QWERTY_NEIGHBORS: Map<Char, String> = mapOf(
        'q' to "wa",
        'w' to "qeas",
        'e' to "wrsd",
        'r' to "etdf",
        't' to "ryfg",
        'y' to "tugh",
        'u' to "yihj",
        'i' to "uojk",
        'o' to "ipkl",
        'p' to "ol",
        'a' to "qwsz",
        's' to "awedxz",
        'd' to "serfcx",
        'f' to "drtgvc",
        'g' to "ftyhbv",
        'h' to "gyujnb",
        'j' to "huikmn",
        'k' to "jiolm",
        'l' to "kop",
        'z' to "asx",
        'x' to "zsdc",
        'c' to "xdfv",
        'v' to "cfgb",
        'b' to "vghn",
        'n' to "bhjm",
        'm' to "njk"
    )

    /**
     * 为单个音节生成合法的模糊音变体（不含原音节本身）。
     */
    fun expandFuzzySyllable(syllable: String): List<String> {
        if (syllable.length < 2) return emptyList()
        val variants = LinkedHashSet<String>()

        fun tryAdd(candidate: String) {
            if (candidate != syllable && PinyinSyllableTable.isValidSyllable(candidate)) {
                variants.add(candidate)
            }
        }

        // 声母模糊：zh/z, ch/c, sh/s, n/l, f/h
        val initialVariants = ArrayList<String>()
        initialVariants.add(syllable)
        when {
            syllable.startsWith("zh") -> initialVariants.add("z" + syllable.substring(2))
            syllable.startsWith("ch") -> initialVariants.add("c" + syllable.substring(2))
            syllable.startsWith("sh") -> initialVariants.add("s" + syllable.substring(2))
            syllable.startsWith("z") -> initialVariants.add("zh" + syllable.substring(1))
            syllable.startsWith("c") -> initialVariants.add("ch" + syllable.substring(1))
            syllable.startsWith("s") -> initialVariants.add("sh" + syllable.substring(1))
            syllable.startsWith("n") -> initialVariants.add("l" + syllable.substring(1))
            syllable.startsWith("l") -> initialVariants.add("n" + syllable.substring(1))
            syllable.startsWith("f") -> initialVariants.add("h" + syllable.substring(1))
            syllable.startsWith("h") -> initialVariants.add("f" + syllable.substring(1))
        }

        // 韵母模糊：an/ang, en/eng, in/ing
        for (v in initialVariants) {
            tryAdd(v)
            when {
                v.endsWith("ang") -> tryAdd(v.dropLast(1))
                v.endsWith("eng") -> tryAdd(v.dropLast(1))
                v.endsWith("ing") -> tryAdd(v.dropLast(1))
                v.endsWith("an") -> tryAdd(v + "g")
                v.endsWith("en") -> tryAdd(v + "g")
                v.endsWith("in") -> tryAdd(v + "g")
            }
        }
        return variants.toList()
    }

    /**
     * 对连续拼音串生成模糊音词组候选（适用于 2~3 个音节，避免组合爆炸，耗时 < 0.2ms）。
     */
    fun findFuzzyWordMatches(rawInput: String, lexicon: LexiconStore, limit: Int = 6): List<WordEntry> {
        val segs = PinyinSegmenter.segment(rawInput)
        val best = segs.firstOrNull { it.isBoundaryReady && it.completeSyllables.size in 2..3 }
            ?: return emptyList()

        val syls = best.completeSyllables
        val perSlot = syls.map { s -> listOf(s) + expandFuzzySyllable(s).take(2) }
        val results = ArrayList<WordEntry>()
        val seen = HashSet<String>()

        fun dfs(idx: Int, acc: String, changed: Boolean) {
            if (results.size >= limit * 2) return
            if (idx == perSlot.size) {
                if (changed) {
                    for (w in lexicon.getExactWords(acc)) {
                        if (seen.add(w.text)) results.add(w)
                    }
                }
                return
            }
            for ((vIdx, v) in perSlot[idx].withIndex()) {
                dfs(idx + 1, acc + v, changed || vIdx > 0)
            }
        }
        dfs(0, "", false)
        return results.sortedByDescending { it.frequency }.take(limit)
    }

    /**
     * 小屏 26 键邻键手滑自动纠错（1-edit 物理邻键替换 + 邻位双键交换，例如 nuhao -> nihao、nihao 打成 nhiao）。
     * 仅在精确词未命中或输入包含非法拼音片段时触发，单次耗时 < 0.3ms。
     */
    fun findTypoCorrectedWords(rawInput: String, lexicon: LexiconStore, limit: Int = 5): List<WordEntry> {
        val raw = rawInput.lowercase()
        if (raw.length !in 3..12) return emptyList()

        val results = ArrayList<WordEntry>()
        val seen = HashSet<String>()
        val chars = raw.toCharArray()

        // 1. 单键物理邻键替换（如 nuhao -> nihao, womin -> women, jintoan -> jintian）
        for (i in chars.indices) {
            val orig = chars[i]
            val neighbors = QWERTY_NEIGHBORS[orig] ?: continue
            for (nb in neighbors) {
                chars[i] = nb
                val mutated = String(chars)
                val hits = lexicon.getExactWords(mutated)
                for (w in hits) {
                    if (seen.add(w.text)) results.add(w)
                }
            }
            chars[i] = orig
        }

        // 2. 相邻两字母按反顺序纠错（双指快打高频错误：例如 nihao 敲成 nhiao / nihoa）
        for (i in 0 until chars.size - 1) {
            if (chars[i] == chars[i + 1]) continue
            val tmp = chars[i]
            chars[i] = chars[i + 1]
            chars[i + 1] = tmp
            val swapped = String(chars)
            for (w in lexicon.getExactWords(swapped)) {
                if (seen.add(w.text)) results.add(w)
            }
            // 还原
            chars[i + 1] = chars[i]
            chars[i] = tmp
        }

        return results.sortedByDescending { it.frequency }.take(limit)
    }
}
