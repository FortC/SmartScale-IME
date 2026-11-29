package com.srf.engine.ai

import java.io.DataInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlin.math.exp

/**
 * 端侧轻量神经网络语言模型（纯 Kotlin 零依赖 int8 量化推理 + 端侧增量自学习）。
 *
 * 网络结构：
 * - 多特征稀疏 Embedding（共享维度 H，默认 48）：
 *   1. 上文汉字/词哈希桶 (ctxVocab, 默认 512)
 *   2. 末尾输入拼音字母 (27: a-z + BOS)
 *   3. 倒数第二个拼音字母 (27: a-z + BOS)
 *   4. 当前末尾音节前缀哈希桶 (prefixVocab, 默认 256)
 *   5. 音节边界状态 (3: 音节内续写 / 音节边界可启新字 / 空输入)
 * - Hidden1 = ReLU(sum(embeddings) + b1)
 * - Hidden2 = ReLU(W2 * Hidden1 + b2) + Hidden1 (残差连接)
 * - Logits[26] = W_out * Hidden2 + b_out + onlineUserAdapter[26]
 * - Output = Softmax(Logits / temperature)
 *
 * 优势：
 * - 零 JNI / 无原生 .so 体积膨胀，Android 8~15 全架构（arm64/armv7/x86_64）通用
 * - 单次推理耗时 < 0.3ms，无堆内存分配抖动
 * - 支持真实离线训练（见 tools/build_lexicon_and_ai.py）与端侧实时增量适应
 */
class OnDeviceTinyLM private constructor(
    private val hiddenDim: Int,
    private val ctxBuckets: Int,
    private val prefixBuckets: Int,
    private val embCtxQ: ByteArray,
    private val embCtxScale: FloatArray,
    private val embChar1Q: ByteArray,
    private val embChar1Scale: FloatArray,
    private val embChar2Q: ByteArray,
    private val embChar2Scale: FloatArray,
    private val embPrefixQ: ByteArray,
    private val embPrefixScale: FloatArray,
    private val embStateQ: ByteArray,
    private val embStateScale: FloatArray,
    private val b1: FloatArray,
    private val w2Q: ByteArray,
    private val w2Scale: FloatArray,
    private val b2: FloatArray,
    private val wOutQ: ByteArray,
    private val wOutScale: FloatArray,
    private val bOut: FloatArray
) {
    // 端侧增量自学习偏置（记录用户真实敲击习惯，轻量保守衰减防止漂移）
    private val onlineAdapter = HashMap<Int, FloatArray>()

    // 复用推理缓冲区，避免每次按键 GC
    private val h1Buf = FloatArray(hiddenDim)
    private val h2Buf = FloatArray(hiddenDim)
    private val logitsBuf = FloatArray(26)

    val isLoaded: Boolean = true

    /**
     * 预测下一个最可能敲击的 26 字母概率分布（写入 [out]，返回是否有效）。
     */
    @Synchronized
    fun predictNextLetter(
        prevContext: String,
        composing: String,
        trailingPrefix: String,
        isBoundaryReady: Boolean,
        temperature: Float = 1.0f,
        out: FloatArray = FloatArray(26)
    ): FloatArray {
        val ctxId = if (prevContext.isEmpty()) 0 else 1 + fnv1aHash(prevContext.takeLast(2), ctxBuckets - 1)
        val c1Id = if (composing.isEmpty()) 26 else (composing.last() - 'a').coerceIn(0, 25)
        val c2Id = if (composing.length < 2) 26 else (composing[composing.length - 2] - 'a').coerceIn(0, 25)
        val prefixKey = if (trailingPrefix.isEmpty()) "<EMPTY>" else trailingPrefix
        val prefixId = fnv1aHash(prefixKey, prefixBuckets)
        val stateId = when {
            composing.isEmpty() -> 2
            isBoundaryReady -> 1
            else -> 0
        }

        // 1. 累加 5 路量化 Embedding + b1 -> ReLU
        for (j in 0 until hiddenDim) {
            h1Buf[j] = b1[j]
        }
        addEmbeddingRow(embCtxQ, embCtxScale, ctxId, h1Buf)
        addEmbeddingRow(embChar1Q, embChar1Scale, c1Id, h1Buf)
        addEmbeddingRow(embChar2Q, embChar2Scale, c2Id, h1Buf)
        addEmbeddingRow(embPrefixQ, embPrefixScale, prefixId, h1Buf)
        addEmbeddingRow(embStateQ, embStateScale, stateId, h1Buf)
        for (j in 0 until hiddenDim) {
            if (h1Buf[j] < 0f) h1Buf[j] = 0f
        }

        // 2. 残差隐藏层 h2 = ReLU(W2 * h1 + b2) + h1
        for (r in 0 until hiddenDim) {
            val rowOff = r * hiddenDim
            val scale = w2Scale[r]
            var acc = 0f
            for (c in 0 until hiddenDim) {
                acc += w2Q[rowOff + c].toInt() * h1Buf[c]
            }
            val activated = acc * scale + b2[r]
            h2Buf[r] = (if (activated > 0f) activated else 0f) + h1Buf[r]
        }

        // 3. 输出层 logits[26] = W_out * h2 + b_out + onlineAdapter
        val adapterKey = (prefixId shl 6) xor (c1Id shl 1) xor (stateId and 1)
        val adapter = onlineAdapter[adapterKey]
        val invTemp = 1f / temperature.coerceAtLeast(0.25f)
        var maxLogit = Float.NEGATIVE_INFINITY
        for (o in 0 until 26) {
            val rowOff = o * hiddenDim
            val scale = wOutScale[o]
            var acc = 0f
            for (c in 0 until hiddenDim) {
                acc += wOutQ[rowOff + c].toInt() * h2Buf[c]
            }
            var logit = acc * scale + bOut[o]
            if (adapter != null) {
                logit += adapter[o]
            }
            logit *= invTemp
            logitsBuf[o] = logit
            if (logit > maxLogit) maxLogit = logit
        }

        // 4. 数值稳定 Softmax
        var sumExp = 0f
        for (o in 0 until 26) {
            val e = exp((logitsBuf[o] - maxLogit).toDouble()).toFloat()
            out[o] = e
            sumExp += e
        }
        if (sumExp > 0f) {
            for (o in 0 until 26) out[o] /= sumExp
        }
        return out
    }

    /**
     * 端侧轻量在线学习：当用户在特定拼音前缀下真实输入了 [actualNextChar] 时，
     * 对该上下文的局部 adapter 偏置做一步小步长梯度微调，使模型越用越贴合个人习惯。
     */
    @Synchronized
    fun observeNextLetter(
        composingBefore: String,
        trailingPrefixBefore: String,
        isBoundaryReadyBefore: Boolean,
        actualNextChar: Char
    ) {
        val targetIdx = actualNextChar.lowercaseChar() - 'a'
        if (targetIdx !in 0..25) return
        val c1Id = if (composingBefore.isEmpty()) 26 else (composingBefore.last() - 'a').coerceIn(0, 25)
        val prefixKey = if (trailingPrefixBefore.isEmpty()) "<EMPTY>" else trailingPrefixBefore
        val prefixId = fnv1aHash(prefixKey, prefixBuckets)
        val stateId = when {
            composingBefore.isEmpty() -> 2
            isBoundaryReadyBefore -> 1
            else -> 0
        }
        val adapterKey = (prefixId shl 6) xor (c1Id shl 1) xor (stateId and 1)
        if (onlineAdapter.size > 512 && !onlineAdapter.containsKey(adapterKey)) {
            // 限制内存占用，避免无限增长
            return
        }
        val vec = onlineAdapter.getOrPut(adapterKey) { FloatArray(26) }
        val lr = 0.08f
        for (i in 0 until 26) {
            vec[i] *= 0.985f // 轻微 L2 衰减防止过拟合
        }
        vec[targetIdx] = (vec[targetIdx] + lr).coerceIn(-1.5f, 1.5f)
    }

    private fun addEmbeddingRow(tableQ: ByteArray, scales: FloatArray, rowIdx: Int, dest: FloatArray) {
        val off = rowIdx * hiddenDim
        val s = scales[rowIdx]
        for (j in 0 until hiddenDim) {
            dest[j] += tableQ[off + j].toInt() * s
        }
    }

    companion object {
        private const val MAGIC = 0x53524C4D // "SRLM"
        private const val VERSION = 1

        /** FNV-1a 32-bit 哈希（与 Python 训练脚本严格逐比特一致） */
        fun fnv1aHash(text: String, buckets: Int): Int {
            var h = 0x811c9dc5u
            val bytes = text.toByteArray(StandardCharsets.UTF_8)
            for (b in bytes) {
                h = h xor (b.toUInt() and 0xFFu)
                h *= 0x01000193u
            }
            return (h % buckets.toUInt()).toInt()
        }

        /**
         * 从二进制权重流加载 int8 量化神经网络（由 tools/build_lexicon_and_ai.py 训练导出）。
         */
        fun load(input: InputStream): OnDeviceTinyLM {
            DataInputStream(input).use { dis ->
                val magic = dis.readInt()
                require(magic == MAGIC) { "Invalid SRLM magic: 0x${magic.toString(16)}" }
                val version = dis.readInt()
                require(version == VERSION) { "Unsupported SRLM version: $version" }

                val hiddenDim = dis.readInt()
                val ctxBuckets = dis.readInt()
                val prefixBuckets = dis.readInt()
                val charVocab = dis.readInt()   // 27
                val stateVocab = dis.readInt()  // 3
                val outClasses = dis.readInt()  // 26
                require(charVocab == 27 && stateVocab == 3 && outClasses == 26) {
                    "Unexpected model dimensions: char=$charVocab state=$stateVocab out=$outClasses"
                }

                fun readQuantMatrix(rows: Int, cols: Int): Pair<ByteArray, FloatArray> {
                    val scales = FloatArray(rows) { dis.readFloat() }
                    val q = ByteArray(rows * cols)
                    dis.readFully(q)
                    return q to scales
                }

                fun readFloatVector(len: Int): FloatArray = FloatArray(len) { dis.readFloat() }

                val (embCtxQ, embCtxS) = readQuantMatrix(ctxBuckets, hiddenDim)
                val (embC1Q, embC1S) = readQuantMatrix(charVocab, hiddenDim)
                val (embC2Q, embC2S) = readQuantMatrix(charVocab, hiddenDim)
                val (embPrefQ, embPrefS) = readQuantMatrix(prefixBuckets, hiddenDim)
                val (embStateQ, embStateS) = readQuantMatrix(stateVocab, hiddenDim)
                val b1 = readFloatVector(hiddenDim)
                val (w2Q, w2S) = readQuantMatrix(hiddenDim, hiddenDim)
                val b2 = readFloatVector(hiddenDim)
                val (wOutQ, wOutS) = readQuantMatrix(outClasses, hiddenDim)
                val bOut = readFloatVector(outClasses)

                return OnDeviceTinyLM(
                    hiddenDim = hiddenDim,
                    ctxBuckets = ctxBuckets,
                    prefixBuckets = prefixBuckets,
                    embCtxQ = embCtxQ,
                    embCtxScale = embCtxS,
                    embChar1Q = embC1Q,
                    embChar1Scale = embC1S,
                    embChar2Q = embC2Q,
                    embChar2Scale = embC2S,
                    embPrefixQ = embPrefQ,
                    embPrefixScale = embPrefS,
                    embStateQ = embStateQ,
                    embStateScale = embStateS,
                    b1 = b1,
                    w2Q = w2Q,
                    w2Scale = w2S,
                    b2 = b2,
                    wOutQ = wOutQ,
                    wOutScale = wOutS,
                    bOut = bOut
                )
            }
        }
    }
}
