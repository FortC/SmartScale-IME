package com.srf.engine.keyboard

import com.srf.engine.lexicon.UserHistoryStore
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/**
 * 动态 26 键弹性布局与贝叶斯触摸热区引擎。
 *
 * 核心数学模型：
 * 1. 行内宽度守恒弹性分配（Row-Conserving Flex Allocation）：
 *    每一行总宽固定不变，每个按键根据预测概率 P(k) 计算权重因子 w_k，
 *    经严格上下限钳制（保证即使最低概率的键也能被手指可靠点中），
 *    在 HYBRID_HITBOX 模式下温和形变（约 0.85x ~ 1.24x），
 *    在 ELASTIC_MORPH 模式下明显形变（约 0.65x ~ 1.65x），
 *    同时高概率键略微向上视觉抬升并放大字号。
 * 2. 贝叶斯动态触摸热区（Bayesian Dynamic Hitbox）：
 *    给定手指落点 (x, y)，对附近候选键计算后验对数似然：
 *      Score(k | x, y) = -0.5 * ((x - cx_k - biasX) / sx)^2
 *                        -0.5 * ((y - cy_k - biasY) / sy)^2
 *                        + lambda * ln(P(k) + eps)
 *    相当于高频键自动向相邻低频键扩展隐形 Voronoi 热区，小屏误触率大幅降低！
 */
class DynamicLayoutEngine {

    companion object {
        val ROWS: List<String> = listOf(
            "qwertyuiop",
            "asdfghjkl",
            "zxcvbnm"
        )
    }

    val keys: List<LetterKeyState> = buildList {
        ROWS.forEachIndexed { r, rowStr ->
            rowStr.forEachIndexed { c, ch ->
                add(LetterKeyState(letter = ch, row = r, col = c))
            }
        }
    }

    private val keyByChar: Array<LetterKeyState?> = arrayOfNulls<LetterKeyState>(26).apply {
        for (k in keys) {
            this[k.letter - 'a'] = k
        }
    }

    private var areaLeft = 0f
    private var areaTop = 0f
    private var areaWidth = 0f
    private var areaHeight = 0f
    private var rowHeight = 0f
    private var keyGapX = 4f
    private var keyGapY = 6f
    private var row2SideReserve = 0f

    var scaleMode: ScaleMode = ScaleMode.HYBRID_HITBOX
    /** 形变强度 [0f, 1f]，默认 0.75 */
    var morphStrength: Float = 0.75f

    fun getKey(ch: Char): LetterKeyState? {
        val idx = ch.lowercaseChar() - 'a'
        return if (idx in 0..25) keyByChar[idx] else null
    }

    /**
     * 设置 3 行 26 字母键的整体可用绘制区域，计算标准 QWERTY 基准矩形。
     * 第 3 行左右两端各预留 [row2SideActionRatio]（约 1.45 个标准键宽）给 Shift 和 Backspace。
     */
    fun configureBounds(
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        gapX: Float = width * 0.011f,
        gapY: Float = height * 0.032f
    ) {
        areaLeft = left
        areaTop = top
        areaWidth = width
        areaHeight = height
        keyGapX = gapX
        keyGapY = gapY
        rowHeight = (height - gapY * 2f) / 3f

        val stdKeyUnit = (width - gapX * 11f) / 10f
        row2SideReserve = stdKeyUnit * 1.42f + gapX * 1.5f

        for (r in 0..2) {
            val rowKeys = keys.filter { it.row == r }
            val (rLeft, rWidth) = rowHorizontalSpan(r, stdKeyUnit)
            val n = rowKeys.size
            val cellW = (rWidth - gapX * (n - 1)) / n
            val rTop = top + r * (rowHeight + gapY)
            val rBottom = rTop + rowHeight
            rowKeys.forEachIndexed { idx, k ->
                val l = rLeft + idx * (cellW + gapX)
                k.baseLeft = l
                k.baseTop = rTop
                k.baseRight = l + cellW
                k.baseBottom = rBottom
                if (k.curRight <= k.curLeft) {
                    k.curLeft = l
                    k.curTop = rTop
                    k.curRight = l + cellW
                    k.curBottom = rBottom
                }
                k.targetLeft = l
                k.targetTop = rTop
                k.targetRight = l + cellW
                k.targetBottom = rBottom
            }
        }
    }

    private fun rowHorizontalSpan(row: Int, stdKeyUnit: Float): Pair<Float, Float> {
        return when (row) {
            0 -> (areaLeft + keyGapX) to (areaWidth - keyGapX * 2f)
            1 -> {
                val inset = stdKeyUnit * 0.45f + keyGapX
                (areaLeft + inset) to (areaWidth - inset * 2f)
            }
            else -> {
                (areaLeft + row2SideReserve) to (areaWidth - row2SideReserve * 2f)
            }
        }
    }

    /**
     * 根据 26 字母预测概率分布更新目标动态布局。
     */
    fun applyProbabilities(probabilities: FloatArray, snapImmediately: Boolean = false) {
        if (areaWidth <= 0f || areaHeight <= 0f) return

        val strength = morphStrength.coerceIn(0f, 1f)
        val uniform = 1f / 26f
        val stdKeyUnit = (areaWidth - keyGapX * 11f) / 10f

        // 先计算相对概率的归一化视觉权重 boost in [-1, 1]
        var maxProb = 0.001f
        for (p in probabilities) if (p > maxProb) maxProb = p

        for (k in keys) {
            val idx = k.letter - 'a'
            val p = if (idx in probabilities.indices) probabilities[idx] else uniform
            k.probability = p
            // 相对均匀分布的非线性映射：高概率接近 +1，极低概率接近 -1
            val ratio = (p / uniform).coerceIn(0.05f, 8.0f)
            val boost = when {
                ratio >= 1f -> ((p / maxProb).pow(0.65f)).coerceIn(0f, 1f)
                else -> -((1f - ratio).pow(0.8f)).coerceIn(0f, 1f)
            }
            k.targetVisualBoost = boost * strength
        }

        // 依据模式决定弹性形变幅度
        val (minScaleW, maxScaleW, verticalLiftRatio) = when (scaleMode) {
            ScaleMode.SUBTLE_HEATMAP -> Triple(1.0f, 1.0f, 0.0f)
            ScaleMode.HYBRID_HITBOX -> Triple(
                1f - 0.16f * strength,
                1f + 0.28f * strength,
                0.07f * strength
            )
            ScaleMode.ELASTIC_MORPH -> Triple(
                1f - 0.36f * strength,
                1f + 0.68f * strength,
                0.13f * strength
            )
        }

        for (r in 0..2) {
            val rowKeys = keys.filter { it.row == r }
            val (rLeft, rWidth) = rowHorizontalSpan(r, stdKeyUnit)
            val n = rowKeys.size
            val usableW = rWidth - keyGapX * (n - 1)
            val baseCellW = usableW / n

            if (scaleMode == ScaleMode.SUBTLE_HEATMAP || strength <= 0.01f) {
                rowKeys.forEach { k ->
                    k.targetLeft = k.baseLeft
                    k.targetTop = k.baseTop
                    k.targetRight = k.baseRight
                    k.targetBottom = k.baseBottom
                }
                continue
            }

            // 1. 计算每个按键的原始弹性权重（使用幂次压缩避免单个极端概率把整行挤没）
            val rawWeights = FloatArray(n)
            var sumW = 0f
            for (i in 0 until n) {
                val k = rowKeys[i]
                val b = k.targetVisualBoost
                val factor = if (b >= 0f) {
                    1f + b * (maxScaleW - 1f)
                } else {
                    1f + b * (1f - minScaleW) // b < 0 -> shrink toward minScaleW
                }
                rawWeights[i] = factor.coerceIn(minScaleW, maxScaleW)
                sumW += rawWeights[i]
            }

            // 2. 归一化并再次钳制单键最小/最大可点宽度，最后做一次平滑再分配确保行总宽严格守恒
            val widths = FloatArray(n)
            val minAllowedW = baseCellW * minScaleW
            val maxAllowedW = baseCellW * maxScaleW
            var totalAssigned = 0f
            for (i in 0 until n) {
                widths[i] = (usableW * (rawWeights[i] / sumW)).coerceIn(minAllowedW, maxAllowedW)
                totalAssigned += widths[i]
            }
            // 把由于 clamp 产生的微小余量按比例分摊回整行，保证左右边缘严丝合缝
            if (totalAssigned > 0f && abs(totalAssigned - usableW) > 0.01f) {
                val correction = usableW / totalAssigned
                for (i in 0 until n) widths[i] *= correction
            }

            // 3. 计算最终目标矩形（高概率键微抬顶部+微扩底部，低概率键微收上下边距）
            var cursorX = rLeft
            for (i in 0 until n) {
                val k = rowKeys[i]
                val w = widths[i]
                val vShift = k.targetVisualBoost * rowHeight * verticalLiftRatio
                k.targetLeft = cursorX
                k.targetRight = cursorX + w
                k.targetTop = (k.baseTop - vShift * 0.7f).coerceAtLeast(areaTop - rowHeight * 0.06f)
                k.targetBottom = (k.baseBottom + vShift * 0.3f).coerceAtMost(areaTop + areaHeight + rowHeight * 0.04f)
                cursorX += w + keyGapX
            }
        }

        if (snapImmediately) {
            for (k in keys) {
                k.curLeft = k.targetLeft
                k.curTop = k.targetTop
                k.curRight = k.targetRight
                k.curBottom = k.targetBottom
                k.visualBoost = k.targetVisualBoost
                k.velLeft = 0f
                k.velTop = 0f
                k.velRight = 0f
                k.velBottom = 0f
                k.velBoost = 0f
            }
        }
    }

    /**
     * 帧驱动二阶物理弹簧阻尼过渡（鸿蒙方舟动画手感：轻微自然弹性、丝滑收敛无抖动）：
     * - 弹簧刚度 stiffness = 680，阻尼 damping = 41（阻尼比 ζ ≈ 0.79，带一丝柔和自然微过冲并在 ~140ms 稳稳落位）
     * - 返回 true 表示仍在过渡中，全部静止收敛后返回 false 让视图立即停帧零耗电。
     */
    fun stepAnimation(dtSeconds: Float): Boolean {
        val dt = dtSeconds.coerceIn(0.004f, 0.025f)
        // 半隐式欧拉积分（固定小步长数值绝对稳定）
        val stiffness = 680f
        val damping = 42f
        val boostStiffness = 520f
        val boostDamping = 38f

        var stillAnimating = false
        for (k in keys) {
            val dL = k.targetLeft - k.curLeft
            val dT = k.targetTop - k.curTop
            val dR = k.targetRight - k.curRight
            val dB = k.targetBottom - k.curBottom
            val dV = k.targetVisualBoost - k.visualBoost

            val maxPosErr = maxOf(abs(dL), abs(dT), abs(dR), abs(dB))
            val maxVel = maxOf(abs(k.velLeft), abs(k.velTop), abs(k.velRight), abs(k.velBottom))

            if (maxPosErr < 0.35f && maxVel < 6f && abs(dV) < 0.008f && abs(k.velBoost) < 0.12f) {
                k.curLeft = k.targetLeft
                k.curTop = k.targetTop
                k.curRight = k.targetRight
                k.curBottom = k.targetBottom
                k.visualBoost = k.targetVisualBoost
                k.velLeft = 0f
                k.velTop = 0f
                k.velRight = 0f
                k.velBottom = 0f
                k.velBoost = 0f
            } else {
                k.velLeft += (stiffness * dL - damping * k.velLeft) * dt
                k.velTop += (stiffness * dT - damping * k.velTop) * dt
                k.velRight += (stiffness * dR - damping * k.velRight) * dt
                k.velBottom += (stiffness * dB - damping * k.velBottom) * dt
                k.velBoost += (boostStiffness * dV - boostDamping * k.velBoost) * dt

                k.curLeft += k.velLeft * dt
                k.curTop += k.velTop * dt
                k.curRight += k.velRight * dt
                k.curBottom += k.velBottom * dt
                k.visualBoost = (k.visualBoost + k.velBoost * dt).coerceIn(-1.15f, 1.15f)
                stillAnimating = true
            }
        }
        return stillAnimating
    }

    /**
     * 贝叶斯动态触摸热区判定：
     * 结合当前渲染矩形中心、用户个人手指偏移习惯、以及 26 字母实时预测概率，
     * 在手指落点位于按键交界处时智能吸附到高概率联想键，显著降低小屏 26 键误触！
     */
    fun resolveTouch(
        x: Float,
        y: Float,
        probabilities: FloatArray,
        userHistory: UserHistoryStore? = null
    ): TouchResolution? {
        if (keys.isEmpty()) return null

        // 首先查找视觉上直接落中的按键
        val rawVisual = keys.firstOrNull { k ->
            x >= k.curLeft - keyGapX * 0.6f && x <= k.curRight + keyGapX * 0.6f &&
                y >= k.curTop - keyGapY * 0.6f && y <= k.curBottom + keyGapY * 0.6f
        }

        // 不同模式下隐形贝叶斯热区的介入强度：
        // - HYBRID_HITBOX & SUBTLE_HEATMAP：强隐形热区纠偏（核心防误触）
        // - ELASTIC_MORPH：按键本身已经大幅变宽，隐形热区适度温和辅助边界
        val lambda = when (scaleMode) {
            ScaleMode.HYBRID_HITBOX -> 0.58f * morphStrength.coerceAtLeast(0.25f)
            ScaleMode.SUBTLE_HEATMAP -> 0.68f * morphStrength.coerceAtLeast(0.35f)
            ScaleMode.ELASTIC_MORPH -> 0.28f * morphStrength
        }

        var bestKey: LetterKeyState? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (k in keys) {
            // 仅考虑当前渲染中心周围合理物理距离内的键（避免跨过两个键误吸附）
            val w = k.curWidth.coerceAtLeast(1f)
            val h = k.curHeight.coerceAtLeast(1f)
            val (biasXNorm, biasYNorm) = userHistory?.getTapBias(k.letter) ?: (0f to 0f)
            val cx = k.curCenterX + biasXNorm * w * 0.6f
            val cy = k.curCenterY + biasYNorm * h * 0.6f

            val dx = (x - cx) / (w * 0.58f)
            val dy = (y - cy) / (h * 0.62f)
            val distSq = dx * dx + dy * dy
            if (distSq > 6.5f) continue

            val p = probabilities.getOrElse(k.letter - 'a') { 1f / 26f }.coerceAtLeast(0.0005f)
            val spatialLogLikelihood = -0.5f * distSq
            val languagePrior = lambda * ln(p.toDouble()).toFloat()
            val score = spatialLogLikelihood + languagePrior

            if (score > bestScore) {
                bestScore = score
                bestKey = k
            }
        }

        val resolved = bestKey ?: rawVisual ?: return null
        val normDx = ((x - resolved.curCenterX) / resolved.curWidth.coerceAtLeast(1f)).coerceIn(-0.5f, 0.5f)
        val normDy = ((y - resolved.curCenterY) / resolved.curHeight.coerceAtLeast(1f)).coerceIn(-0.5f, 0.5f)
        return TouchResolution(
            key = resolved,
            usedBayesianCorrection = (rawVisual != null && rawVisual.letter != resolved.letter),
            rawVisualKey = rawVisual,
            normDx = normDx,
            normDy = normDy
        )
    }

    /** 获取第 3 行左右功能键（Shift 与 Backspace）的对齐矩形 */
    fun getRow2LeftActionBounds(): FloatArray {
        val rTop = areaTop + 2f * (rowHeight + keyGapY)
        return floatArrayOf(
            areaLeft + keyGapX,
            rTop,
            areaLeft + row2SideReserve - keyGapX,
            rTop + rowHeight
        )
    }

    fun getRow2RightActionBounds(): FloatArray {
        val rTop = areaTop + 2f * (rowHeight + keyGapY)
        return floatArrayOf(
            areaLeft + areaWidth - row2SideReserve + keyGapX,
            rTop,
            areaLeft + areaWidth - keyGapX,
            rTop + rowHeight
        )
    }
}
