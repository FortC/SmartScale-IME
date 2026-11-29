package com.srf.engine.lexicon

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * 词库加载器：从 assets / resources 读取 TSV 格式的单字表、词组表与二元上下文表。
 * 格式简洁、无第三方序列化依赖，启动加载 < 30ms。
 */
object LexiconLoader {

    /**
     * 单字表格式：`pinyin<TAB>char<TAB>freq` 或 `pinyin<TAB>char1,char2,...`
     */
    fun loadChars(stream: InputStream, store: LexiconStore) {
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8), 32768).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                val trimmed = line.trim()
                if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                    val tab1 = trimmed.indexOf('\t')
                    if (tab1 > 0) {
                        val syl = trimmed.substring(0, tab1)
                        val tab2 = trimmed.indexOf('\t', tab1 + 1)
                        if (tab2 > tab1) {
                            val ch = trimmed.substring(tab1 + 1, tab2)
                            val freq = trimmed.substring(tab2 + 1).toFloatOrNull() ?: 10f
                            store.addSingleChar(ch, syl, freq)
                        } else {
                            val chars = trimmed.substring(tab1 + 1)
                            var rank = 0
                            for (c in chars) {
                                if (!c.isWhitespace() && c != ',') {
                                    val freq = (120f / (1f + rank * 0.35f)).coerceAtLeast(1f)
                                    store.addSingleChar(c.toString(), syl, freq)
                                    rank++
                                }
                            }
                        }
                    }
                }
                line = reader.readLine()
            }
        }
    }

    /**
     * 词组表格式：`word<TAB>pinyin_with_apostrophe_or_space<TAB>freq`
     * 示例：`你好\tni'hao\t980`
     */
    fun loadWords(stream: InputStream, store: LexiconStore) {
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8), 65536).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                if (line.isNotEmpty() && line[0] != '#') {
                    val tab1 = line.indexOf('\t')
                    if (tab1 > 0) {
                        val word = line.substring(0, tab1)
                        val tab2 = line.indexOf('\t', tab1 + 1)
                        val pyStr = if (tab2 > tab1) line.substring(tab1 + 1, tab2) else line.substring(tab1 + 1)
                        val freq = if (tab2 > tab1) line.substring(tab2 + 1).toFloatOrNull() ?: 50f else 50f
                        val syllables = splitSyllablesFast(pyStr)
                        if (word.isNotEmpty() && syllables.isNotEmpty()) {
                            store.addWord(word, syllables, freq)
                        }
                    }
                }
                line = reader.readLine()
            }
        }
    }

    private fun splitSyllablesFast(pyStr: String): List<String> {
        val out = ArrayList<String>(4)
        var start = 0
        for (i in pyStr.indices) {
            val c = pyStr[i]
            if (c == '\'' || c == ' ') {
                if (i > start) out.add(pyStr.substring(start, i))
                start = i + 1
            }
        }
        if (start < pyStr.length) {
            out.add(pyStr.substring(start))
        }
        return out
    }

    /**
     * 二元上下文表格式：`prevToken<TAB>nextWord<TAB>nextPinyin<TAB>weight`
     * 示例：`今天\t天气\ttian'qi\t95`
     */
    fun loadBigrams(stream: InputStream, store: LexiconStore) {
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                val trimmed = line.trim()
                if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                    val parts = trimmed.split('\t')
                    if (parts.size >= 3) {
                        val prev = parts[0].trim()
                        val nextWord = parts[1].trim()
                        val nextPy = parts[2].trim()
                        val weight = parts.getOrNull(3)?.trim()?.toFloatOrNull() ?: 30f
                        store.addBigram(prev, nextWord, nextPy, weight)
                    }
                }
                line = reader.readLine()
            }
        }
    }

    fun loadAll(
        charsStream: InputStream?,
        wordsStream: InputStream?,
        bigramsStream: InputStream?
    ): LexiconStore {
        val store = LexiconStore()
        charsStream?.let { loadChars(it, store) }
        wordsStream?.let { loadWords(it, store) }
        bigramsStream?.let { loadBigrams(it, store) }
        store.finalizeIndex()
        return store
    }
}
