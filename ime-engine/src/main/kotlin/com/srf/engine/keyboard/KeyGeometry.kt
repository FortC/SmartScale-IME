package com.srf.engine.keyboard

/**
 * 单个字母按键的动态几何与动画状态（纯数值结构，供 Canvas View 高帧率直接渲染）。
 */
data class LetterKeyState(
    val letter: Char,
    val row: Int,
    val col: Int,
    // 静态标准 QWERTY 几何（作为基线与肌肉记忆参考中心）
    var baseLeft: Float = 0f,
    var baseTop: Float = 0f,
    var baseRight: Float = 0f,
    var baseBottom: Float = 0f,
    // 当前渲染帧插值后的动态视觉矩形
    var curLeft: Float = 0f,
    var curTop: Float = 0f,
    var curRight: Float = 0f,
    var curBottom: Float = 0f,
    // 目标动态视觉矩形
    var targetLeft: Float = 0f,
    var targetTop: Float = 0f,
    var targetRight: Float = 0f,
    var targetBottom: Float = 0f,
    // 当前预测概率 [0, 1] 与视觉强调程度 [-1, 1]（正值=放大高亮，负值=缩小淡化）
    var probability: Float = 1f / 26f,
    var visualBoost: Float = 0f,
    var targetVisualBoost: Float = 0f,
    // 二阶弹簧物理速度（实现鸿蒙风自然微弹性过渡）
    var velLeft: Float = 0f,
    var velTop: Float = 0f,
    var velRight: Float = 0f,
    var velBottom: Float = 0f,
    var velBoost: Float = 0f
) {
    val curWidth: Float get() = curRight - curLeft
    val curHeight: Float get() = curBottom - curTop
    val curCenterX: Float get() = (curLeft + curRight) * 0.5f
    val curCenterY: Float get() = (curTop + curBottom) * 0.5f
    val baseWidth: Float get() = baseRight - baseLeft
    val baseHeight: Float get() = baseBottom - baseTop
    val baseCenterX: Float get() = (baseLeft + baseRight) * 0.5f
    val baseCenterY: Float get() = (baseTop + baseBottom) * 0.5f
}

/**
 * 触摸解析结果（包含命中的字母键以及用于在线偏移学习的归一化落点偏差）。
 */
data class TouchResolution(
    val key: LetterKeyState,
    val usedBayesianCorrection: Boolean,
    val rawVisualKey: LetterKeyState?,
    val normDx: Float,
    val normDy: Float
)
