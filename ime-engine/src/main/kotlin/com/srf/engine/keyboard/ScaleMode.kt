package com.srf.engine.keyboard

/**
 * 26 键动态缩放交互模式（支持用户自由切换）：
 */
enum class ScaleMode(val prefValue: String, val displayName: String) {
    /**
     * 双效推荐模式：
     * 视觉上温和放大高频联想键、适度收缩低频键（保持键位中心基本符合肌肉记忆），
     * 同时底层采用贝叶斯概率空间模型大幅扩大高频键的隐形触摸热区。
     */
    HYBRID_HITBOX("hybrid_hitbox", "双效推荐（温和放大+扩大隐形热区）"),

    /**
     * 明显弹性变形模式：
     * 行内按预测概率重新分配弹性宽度与字号，高频联想字母明显变宽变大，
     * 低频/非法字母明显变窄缩小，视觉反馈最直观。
     */
    ELASTIC_MORPH("elastic_morph", "弹性大变形（明显放大/缩小按键）"),

    /**
     * 克制纯热区模式：
     * 按键物理几何位置 100% 保持标准 26 键不动，仅用柔和背景高亮提示高概率字母，
     * 并完全通过底层隐形热区防误触。
     */
    SUBTLE_HEATMAP("subtle_heatmap", "克制热区（位置不动+隐形热区）");

    companion object {
        fun fromPref(value: String?): ScaleMode =
            entries.firstOrNull { it.prefValue == value } ?: HYBRID_HITBOX
    }
}
