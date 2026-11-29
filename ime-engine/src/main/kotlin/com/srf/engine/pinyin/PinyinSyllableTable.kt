package com.srf.engine.pinyin

/**
 * 标准普通话拼音音节表与前缀 Trie 状态机（L1 硬约束 + 音节先验分布）。
 * 支持全部 410+ 标准合法音节（含 v 代替 ü：nv/lv/nve/lve）。
 * 所有查询均为 O(L) / 零堆分配级速度（< 0.1ms）。
 */
object PinyinSyllableTable {

    /**
     * 标准普通话合法拼音音节及大致语料先验权重（用于无词库覆盖时的兜底平滑）。
     * 高频音节赋予更高权重，避免生僻音节干扰首字母续写放大。
     */
    val ALL_SYLLABLES: Set<String> = linkedSetOf(
        // a
        "a", "ai", "an", "ang", "ao",
        // b
        "ba", "bai", "ban", "bang", "bao", "bei", "ben", "beng",
        "bi", "bian", "biao", "bie", "bin", "bing", "bo", "bu",
        // c
        "ca", "cai", "can", "cang", "cao", "ce", "cen", "ceng",
        "cha", "chai", "chan", "chang", "chao", "che", "chen", "cheng",
        "chi", "chong", "chou", "chu", "chua", "chuai", "chuan", "chuang", "chui", "chun", "chuo",
        "ci", "cong", "cou", "cu", "cuan", "cui", "cun", "cuo",
        // d
        "da", "dai", "dan", "dang", "dao", "de", "dei", "den", "deng",
        "di", "dia", "dian", "diao", "die", "ding", "diu",
        "dong", "dou", "du", "duan", "dui", "dun", "duo",
        // e
        "e", "ei", "en", "eng", "er",
        // f
        "fa", "fan", "fang", "fei", "fen", "feng", "fiao", "fo", "fou", "fu",
        // g
        "ga", "gai", "gan", "gang", "gao", "ge", "gei", "gen", "geng",
        "gong", "gou", "gu", "gua", "guai", "guan", "guang", "gui", "gun", "guo",
        // h
        "ha", "hai", "han", "hang", "hao", "he", "hei", "hen", "heng",
        "hong", "hou", "hu", "hua", "huai", "huan", "huang", "hui", "hun", "huo",
        // j
        "ji", "jia", "jian", "jiang", "jiao", "jie", "jin", "jing", "jiong", "jiu",
        "ju", "juan", "jue", "jun",
        // k
        "ka", "kai", "kan", "kang", "kao", "ke", "kei", "ken", "keng",
        "kong", "kou", "ku", "kua", "kuai", "kuan", "kuang", "kui", "kun", "kuo",
        // l
        "la", "lai", "lan", "lang", "lao", "le", "lei", "leng",
        "li", "lia", "lian", "liang", "liao", "lie", "lin", "ling", "liu",
        "lo", "long", "lou", "lu", "luan", "lun", "luo", "lv", "lve",
        // m
        "m", "ma", "mai", "man", "mang", "mao", "me", "mei", "men", "meng",
        "mi", "mian", "miao", "mie", "min", "ming", "miu", "mo", "mou", "mu",
        // n
        "n", "na", "nai", "nan", "nang", "nao", "ne", "nei", "nen", "neng",
        "ni", "nian", "niang", "niao", "nie", "nin", "ning", "niu",
        "nong", "nou", "nu", "nuan", "nun", "nuo", "nv", "nve",
        // o
        "o", "ou",
        // p
        "pa", "pai", "pan", "pang", "pao", "pei", "pen", "peng",
        "pi", "pian", "piao", "pie", "pin", "ping", "po", "pou", "pu",
        // q
        "qi", "qia", "qian", "qiang", "qiao", "qie", "qin", "qing", "qiong", "qiu",
        "qu", "quan", "que", "qun",
        // r
        "ran", "rang", "rao", "re", "ren", "reng", "ri",
        "rong", "rou", "ru", "rua", "ruan", "rui", "run", "ruo",
        // s
        "sa", "sai", "san", "sang", "sao", "se", "sen", "seng",
        "sha", "shai", "shan", "shang", "shao", "she", "shei", "shen", "sheng",
        "shi", "shou", "shu", "shua", "shuai", "shuan", "shuang", "shui", "shun", "shuo",
        "si", "song", "sou", "su", "suan", "sui", "sun", "suo",
        // t
        "ta", "tai", "tan", "tang", "tao", "te", "tei", "teng",
        "ti", "tian", "tiao", "tie", "ting", "tong", "tou",
        "tu", "tuan", "tui", "tun", "tuo",
        // w
        "wa", "wai", "wan", "wang", "wei", "wen", "weng", "wo", "wu",
        // x
        "xi", "xia", "xian", "xiang", "xiao", "xie", "xin", "xing", "xiong", "xiu",
        "xu", "xuan", "xue", "xun",
        // y
        "ya", "yan", "yang", "yao", "ye", "yi", "yin", "ying", "yo", "yong", "you",
        "yu", "yuan", "yue", "yun",
        // z
        "za", "zai", "zan", "zang", "zao", "ze", "zei", "zen", "zeng",
        "zha", "zhai", "zhan", "zhang", "zhao", "zhe", "zhei", "zhen", "zheng",
        "zhi", "zhong", "zhou", "zhu", "zhua", "zhuai", "zhuan", "zhuang", "zhui", "zhun", "zhuo",
        "zi", "zong", "zou", "zu", "zuan", "zui", "zun", "zuo"
    )

    /** 合法可作为拼音首字母的 23 个字母（中文拼音不会以 i, u, v 开头） */
    val VALID_START_LETTERS: Set<Char> = ALL_SYLLABLES.map { it[0] }.toSet()

    /** 中文首字母全局先验频率分布（用于空白输入时的温和基线） */
    val INITIAL_LETTER_PRIOR: FloatArray = FloatArray(26).apply {
        val weights = mapOf(
            's' to 0.110f, 'z' to 0.105f, 'y' to 0.090f, 'j' to 0.082f,
            'd' to 0.080f, 'w' to 0.075f, 'b' to 0.068f, 'x' to 0.066f,
            'h' to 0.064f, 'g' to 0.060f, 'l' to 0.058f, 't' to 0.056f,
            'c' to 0.055f, 'm' to 0.054f, 'q' to 0.052f, 'n' to 0.050f,
            'k' to 0.044f, 'f' to 0.042f, 'r' to 0.030f, 'p' to 0.028f,
            'a' to 0.015f, 'e' to 0.012f, 'o' to 0.004f
        )
        var sum = 0f
        for ((ch, w) in weights) {
            this[ch - 'a'] = w
            sum += w
        }
        if (sum > 0f) {
            for (i in 0 until 26) this[i] /= sum
        }
    }

    /** 常见高权重音节（用于无词库时的平滑先验） */
    private val HIGH_FREQ_SYLLABLES: Map<String, Float> = mapOf(
        "de" to 10f, "shi" to 9.5f, "bu" to 8.5f, "wo" to 9f, "ni" to 9f,
        "ta" to 7f, "le" to 8.5f, "zai" to 8f, "you" to 8f, "he" to 7.5f,
        "zhe" to 7.5f, "yi" to 8.5f, "ren" to 7f, "dao" to 6.5f, "shuo" to 6.5f,
        "yao" to 7f, "jiu" to 7f, "hui" to 6.5f, "ke" to 6.5f, "hao" to 8.5f,
        "ne" to 6.5f, "nei" to 6.2f, "na" to 6.8f, "neng" to 6.5f, "nian" to 6f,
        "hai" to 7f, "hen" to 7.5f, "hua" to 6f, "hou" to 6f, "han" to 5.5f,
        "men" to 7.5f, "mei" to 7f, "ma" to 6.5f, "ming" to 5.5f,
        "tian" to 7f, "jin" to 6.8f, "qi" to 6.8f, "qu" to 6.5f, "lai" to 6.8f,
        "kan" to 6.8f, "xiang" to 7f, "xian" to 6.5f, "xin" to 6.2f, "xiao" to 6.2f,
        "shen" to 6.8f, "shang" to 6.8f, "ge" to 7.5f, "guo" to 6.5f, "gei" to 6f,
        "duo" to 6f, "da" to 6.8f, "dou" to 6.8f, "dui" to 6.5f,
        "zen" to 6f, "zi" to 6.2f, "zuo" to 6.5f, "zui" to 6f, "zhong" to 6.5f,
        "zhi" to 7f, "zhao" to 5.8f, "zhen" to 6f, "chi" to 6f, "chu" to 6.2f,
        "wei" to 6.8f, "wen" to 6f, "wan" to 6f, "ba" to 6.5f, "bei" to 6f, "bie" to 5.5f,
        "fa" to 6f, "fang" to 6f, "fen" to 5.8f, "fu" to 5.5f
    )

    private class TrieNode {
        val children = arrayOfNulls<TrieNode>(26)
        var isSyllable = false
        var subtreeWeight = 0f
    }

    private val root = TrieNode()

    init {
        for (syllable in ALL_SYLLABLES) {
            if (syllable.length == 1 && (syllable == "m" || syllable == "n")) {
                // 单字母 m/n 仅作感叹词极低权重，避免压过 ni/ne/ma/me
                insert(syllable, 0.2f)
            } else {
                val weight = HIGH_FREQ_SYLLABLES[syllable] ?: 1.5f
                insert(syllable, weight)
            }
        }
    }

    private fun insert(syllable: String, weight: Float) {
        var cur = root
        cur.subtreeWeight += weight
        for (ch in syllable) {
            val idx = ch - 'a'
            if (idx !in 0..25) return
            var next = cur.children[idx]
            if (next == null) {
                next = TrieNode()
                cur.children[idx] = next
            }
            next.subtreeWeight += weight
            cur = next
        }
        cur.isSyllable = true
    }

    fun isValidSyllable(s: String): Boolean {
        if (s.isEmpty()) return false
        // 单字母 m/n 不作为常规切分完整音节，以免干扰 ni/na/ma 正常输入
        if (s.length == 1 && s != "a" && s != "e" && s != "o") return false
        return findNode(s)?.isSyllable == true
    }

    fun isValidPrefix(prefix: String): Boolean {
        if (prefix.isEmpty()) return true
        return findNode(prefix) != null
    }

    /**
     * 获取当前音节前缀 [prefix] 在同一音节内合法的下一字母集合。
     */
    fun validNextLetters(prefix: String): Set<Char> {
        val node = findNode(prefix) ?: return emptySet()
        val result = LinkedHashSet<Char>()
        for (i in 0 until 26) {
            if (node.children[i] != null) {
                result.add(('a'.code + i).toChar())
            }
        }
        return result
    }

    /**
     * 返回当前音节前缀 [prefix] 的 26 字母续写概率分布（已归一化，无合法续写则全 0）。
     */
    fun continuationDistribution(prefix: String, out: FloatArray = FloatArray(26)): FloatArray {
        out.fill(0f)
        val node = findNode(prefix) ?: return out
        var total = 0f
        for (i in 0 until 26) {
            val child = node.children[i]
            if (child != null) {
                out[i] = child.subtreeWeight
                total += child.subtreeWeight
            }
        }
        if (total > 0f) {
            for (i in 0 until 26) out[i] /= total
        }
        return out
    }

    /** 是否还可以继续延长构成更长的合法音节（例如 ni -> nian/ning/niu） */
    fun canExtend(prefix: String): Boolean {
        val node = findNode(prefix) ?: return false
        for (i in 0 until 26) {
            if (node.children[i] != null) return true
        }
        return false
    }

    private fun findNode(s: String): TrieNode? {
        var cur: TrieNode? = root
        for (ch in s) {
            val idx = ch - 'a'
            if (idx !in 0..25) return null
            cur = cur?.children?.get(idx) ?: return null
        }
        return cur
    }
}
