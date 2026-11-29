package com.srf.smartime.prefs

import android.graphics.Color

/**
 * 7 套主流旗舰键盘皮肤（包含常规护眼皮肤 + 赛博 RGB 机械键盘 + 复古客制化 PBT 打字机 + 樱花粉/抹茶绿）。
 */
enum class KeyboardTheme(
    val prefValue: String,
    val displayName: String,
    val shortName: String,
    val subtitle: String,
    val isDark: Boolean,
    val isMechanical: Boolean,
    val kbBg: Int,
    val bgGradientEnd: Int,
    val barBg: Int,
    val keyBg: Int,
    val keyBevelColor: Int,
    val keyBorderColor: Int,
    val keyMutedBg: Int,
    val keyPressedBg: Int,
    val keyBoostBg: Int,
    val keyBoostStroke: Int,
    val actionKeyBg: Int,
    val actionPressedBg: Int,
    val accentBg: Int,
    val accentPressedBg: Int,
    val textPrimary: Int,
    val textBoost: Int,
    val textMuted: Int,
    val dividerColor: Int
) {
    LIGHT_BLUE(
        prefValue = "light_blue",
        displayName = "清风浅蓝（默认）",
        shortName = "清风浅蓝",
        subtitle = "纯净白键帽 + 晴空蓝能量条，白天清晰锐利",
        isDark = false,
        isMechanical = false,
        kbBg = Color.parseColor("#E9EEF5"),
        bgGradientEnd = Color.parseColor("#DFE7F2"),
        barBg = Color.parseColor("#F8FAFC"),
        keyBg = Color.WHITE,
        keyBevelColor = Color.parseColor("#CBD5E1"),
        keyBorderColor = Color.parseColor("#FFFFFF"),
        keyMutedBg = Color.parseColor("#F4F6FA"),
        keyPressedBg = Color.parseColor("#BFDBFE"),
        keyBoostBg = Color.parseColor("#DBEAFE"),
        keyBoostStroke = Color.parseColor("#3B82F6"),
        actionKeyBg = Color.parseColor("#D4DCE7"),
        actionPressedBg = Color.parseColor("#94A3B8"),
        accentBg = Color.parseColor("#2563EB"),
        accentPressedBg = Color.parseColor("#1D4ED8"),
        textPrimary = Color.parseColor("#0F172A"),
        textBoost = Color.parseColor("#1D4ED8"),
        textMuted = Color.parseColor("#64748B"),
        dividerColor = Color.parseColor("#E2E8F0")
    ),
    CYBER_MECH(
        prefValue = "cyber_mech",
        displayName = "赛博机械（RGB 电竞）",
        shortName = "赛博机械",
        subtitle = "曜石立体机械键帽 + 霓虹青/紫电竞氛围光",
        isDark = true,
        isMechanical = true,
        kbBg = Color.parseColor("#0A0F1E"),
        bgGradientEnd = Color.parseColor("#121933"),
        barBg = Color.parseColor("#11182C"),
        keyBg = Color.parseColor("#1B2542"),
        keyBevelColor = Color.parseColor("#060A15"),
        keyBorderColor = Color.parseColor("#4D22D3EE"),
        keyMutedBg = Color.parseColor("#131B31"),
        keyPressedBg = Color.parseColor("#0891B2"),
        keyBoostBg = Color.parseColor("#164E63"),
        keyBoostStroke = Color.parseColor("#22D3EE"),
        actionKeyBg = Color.parseColor("#262047"),
        actionPressedBg = Color.parseColor("#4C1D95"),
        accentBg = Color.parseColor("#7C3AED"),
        accentPressedBg = Color.parseColor("#6D28D9"),
        textPrimary = Color.parseColor("#ECFEFF"),
        textBoost = Color.parseColor("#67E8F9"),
        textMuted = Color.parseColor("#7DD3FC"),
        dividerColor = Color.parseColor("#1E293B")
    ),
    RETRO_KEYCAP(
        prefValue = "retro_keycap",
        displayName = "复古机械（客制化 PBT）",
        shortName = "复古机械",
        subtitle = "经典客制化奶白 PBT 厚键帽 + 焦糖橘确认键",
        isDark = false,
        isMechanical = true,
        kbBg = Color.parseColor("#D6D2C9"),
        bgGradientEnd = Color.parseColor("#C9C4B9"),
        barBg = Color.parseColor("#EAE6DD"),
        keyBg = Color.parseColor("#F8F6F0"),
        keyBevelColor = Color.parseColor("#A8A297"),
        keyBorderColor = Color.parseColor("#FFFFFF"),
        keyMutedBg = Color.parseColor("#ECE9E1"),
        keyPressedBg = Color.parseColor("#FED7AA"),
        keyBoostBg = Color.parseColor("#FFEDD5"),
        keyBoostStroke = Color.parseColor("#EA580C"),
        actionKeyBg = Color.parseColor("#B6B1A6"),
        actionPressedBg = Color.parseColor("#8F8A7F"),
        accentBg = Color.parseColor("#EA580C"),
        accentPressedBg = Color.parseColor("#C2410C"),
        textPrimary = Color.parseColor("#1C1917"),
        textBoost = Color.parseColor("#C2410C"),
        textMuted = Color.parseColor("#57534E"),
        dividerColor = Color.parseColor("#C7C2B8")
    ),
    DARK_OLED(
        prefValue = "dark_oled",
        displayName = "深邃暗夜（OLED 护眼）",
        shortName = "深邃暗夜",
        subtitle = "深海炭灰底 + 霓虹冰蓝高亮，夜间打字极度舒适",
        isDark = true,
        isMechanical = false,
        kbBg = Color.parseColor("#0F172A"),
        bgGradientEnd = Color.parseColor("#0B1120"),
        barBg = Color.parseColor("#1E293B"),
        keyBg = Color.parseColor("#334155"),
        keyBevelColor = Color.parseColor("#090E1A"),
        keyBorderColor = Color.parseColor("#3094A3B8"),
        keyMutedBg = Color.parseColor("#1E293B"),
        keyPressedBg = Color.parseColor("#2563EB"),
        keyBoostBg = Color.parseColor("#1E3A8A"),
        keyBoostStroke = Color.parseColor("#60A5FA"),
        actionKeyBg = Color.parseColor("#243045"),
        actionPressedBg = Color.parseColor("#475569"),
        accentBg = Color.parseColor("#3B82F6"),
        accentPressedBg = Color.parseColor("#2563EB"),
        textPrimary = Color.parseColor("#F8FAFC"),
        textBoost = Color.parseColor("#93C5FD"),
        textMuted = Color.parseColor("#94A3B8"),
        dividerColor = Color.parseColor("#334155")
    ),
    WARM_PAPER(
        prefValue = "warm_paper",
        displayName = "暖纸护眼（温和米纸）",
        shortName = "暖纸护眼",
        subtitle = "低蓝光暖米纸质 + 琥珀金高亮，久打不累眼",
        isDark = false,
        isMechanical = false,
        kbBg = Color.parseColor("#EFE9DD"),
        bgGradientEnd = Color.parseColor("#E6DEC9"),
        barBg = Color.parseColor("#F8F4EC"),
        keyBg = Color.parseColor("#FFFDF9"),
        keyBevelColor = Color.parseColor("#D0C6B2"),
        keyBorderColor = Color.parseColor("#FFFFFF"),
        keyMutedBg = Color.parseColor("#F5F0E6"),
        keyPressedBg = Color.parseColor("#FDE68A"),
        keyBoostBg = Color.parseColor("#FEF3C7"),
        keyBoostStroke = Color.parseColor("#D97706"),
        actionKeyBg = Color.parseColor("#DFD7C8"),
        actionPressedBg = Color.parseColor("#C6BCA9"),
        accentBg = Color.parseColor("#D97706"),
        accentPressedBg = Color.parseColor("#B45309"),
        textPrimary = Color.parseColor("#292524"),
        textBoost = Color.parseColor("#B45309"),
        textMuted = Color.parseColor("#78716C"),
        dividerColor = Color.parseColor("#E5DEC9")
    ),
    SAKURA_PINK(
        prefValue = "sakura_pink",
        displayName = "樱花粉黛（柔美渐变）",
        shortName = "樱花粉黛",
        subtitle = "樱花柔粉底板 + 奶白键帽 + 玫红活力点缀",
        isDark = false,
        isMechanical = false,
        kbBg = Color.parseColor("#FCE7F3"),
        bgGradientEnd = Color.parseColor("#FBCFE8"),
        barBg = Color.parseColor("#FFF5F9"),
        keyBg = Color.parseColor("#FFFFFF"),
        keyBevelColor = Color.parseColor("#F4B6D2"),
        keyBorderColor = Color.parseColor("#FFFFFF"),
        keyMutedBg = Color.parseColor("#FDF2F8"),
        keyPressedBg = Color.parseColor("#F9A8D4"),
        keyBoostBg = Color.parseColor("#FCE7F3"),
        keyBoostStroke = Color.parseColor("#EC4899"),
        actionKeyBg = Color.parseColor("#F9D2E6"),
        actionPressedBg = Color.parseColor("#F472B6"),
        accentBg = Color.parseColor("#EC4899"),
        accentPressedBg = Color.parseColor("#DB2777"),
        textPrimary = Color.parseColor("#500724"),
        textBoost = Color.parseColor("#BE185D"),
        textMuted = Color.parseColor("#9D174D"),
        dividerColor = Color.parseColor("#FBCFE8")
    ),
    MATCHA_GREEN(
        prefValue = "matcha_green",
        displayName = "森系抹茶（清新治愈）",
        shortName = "森系抹茶",
        subtitle = "治愈系浅抹茶绿底 + 奶油米白键帽 + 翡翠高光",
        isDark = false,
        isMechanical = false,
        kbBg = Color.parseColor("#E4EFE8"),
        bgGradientEnd = Color.parseColor("#D5E6DC"),
        barBg = Color.parseColor("#F4F9F6"),
        keyBg = Color.parseColor("#FCFDFC"),
        keyBevelColor = Color.parseColor("#B6CFC0"),
        keyBorderColor = Color.parseColor("#FFFFFF"),
        keyMutedBg = Color.parseColor("#EFF6F1"),
        keyPressedBg = Color.parseColor("#A7F3D0"),
        keyBoostBg = Color.parseColor("#D1FAE5"),
        keyBoostStroke = Color.parseColor("#059669"),
        actionKeyBg = Color.parseColor("#C7DDD0"),
        actionPressedBg = Color.parseColor("#86B69C"),
        accentBg = Color.parseColor("#059669"),
        accentPressedBg = Color.parseColor("#047857"),
        textPrimary = Color.parseColor("#064E3B"),
        textBoost = Color.parseColor("#047857"),
        textMuted = Color.parseColor("#4B7261"),
        dividerColor = Color.parseColor("#CFE3D7")
    );

    companion object {
        fun fromPref(value: String?): KeyboardTheme =
            entries.firstOrNull { it.prefValue == value } ?: LIGHT_BLUE
    }
}

/**
 * 主流输入法三大输入模式：26键动态全拼 / 九宫格拼音 / 离线笔锋手写。
 */
enum class InputLayoutMode(
    val prefValue: String,
    val displayName: String,
    val shortLabel: String
) {
    QWERTY_26("qwerty_26", "26键动态全拼", "26键"),
    T9_9KEY("t9_9key", "九宫格拼音", "9键"),
    HANDWRITING("handwriting", "离线笔锋手写", "手写");

    fun next(): InputLayoutMode = when (this) {
        QWERTY_26 -> T9_9KEY
        T9_9KEY -> HANDWRITING
        HANDWRITING -> QWERTY_26
    }

    companion object {
        fun fromPref(value: String?): InputLayoutMode =
            entries.firstOrNull { it.prefValue == value } ?: QWERTY_26
    }
}

/**
 * 多档精细震动触感配置（兼容 Android 8~15 马达振幅分级）。
 */
enum class VibrationProfile(
    val prefValue: String,
    val displayName: String,
    val shortLabel: String,
    val durationMs: Long,
    val amplitude: Int
) {
    OFF("off", "关闭震动", "关闭", 0L, 0),
    SOFT("soft", "轻柔微震", "轻柔", 8L, 48),
    CRISP("crisp", "清脆线性", "清脆", 13L, 118),
    MECHANICAL("mechanical", "机械重锤", "重锤", 21L, 210);

    fun next(): VibrationProfile = when (this) {
        OFF -> SOFT
        SOFT -> CRISP
        CRISP -> MECHANICAL
        MECHANICAL -> OFF
    }

    companion object {
        fun fromPref(value: String?): VibrationProfile =
            entries.firstOrNull { it.prefValue == value } ?: CRISP
    }
}

/**
 * 机械键盘轴体音效配置（纯内存 DSP 实时合成，零外置音频包，超低延迟）。
 */
enum class MechanicalSoundProfile(
    val prefValue: String,
    val displayName: String,
    val shortLabel: String,
    val subtitle: String
) {
    OFF("off", "静音模式", "静音", "关闭按键声音，安静办公场景"),
    MAHJONG_THOCK("mahjong", "HiFi 麻将音", "麻将音", "温润厚重客制化 PBT 麻将石子声，主流爆款"),
    BLUE_SWITCH("blue", "青轴清脆", "青轴", "标志性清脆段落 Click 咔哒声，节奏感极强"),
    BROWN_SWITCH("brown", "茶轴微段落", "茶轴", "柔中带脆均衡手感，适合长时间快速打字"),
    RED_SWITCH("red", "红轴轻柔", "红轴", "直上直下低沉线性触底声，柔和不吵人");

    fun next(): MechanicalSoundProfile = when (this) {
        OFF -> MAHJONG_THOCK
        MAHJONG_THOCK -> BLUE_SWITCH
        BLUE_SWITCH -> BROWN_SWITCH
        BROWN_SWITCH -> RED_SWITCH
        RED_SWITCH -> OFF
    }

    companion object {
        fun fromPref(value: String?): MechanicalSoundProfile =
            entries.firstOrNull { it.prefValue == value } ?: MAHJONG_THOCK
    }
}

enum class OneHandMode(val prefValue: String, val displayName: String) {
    NORMAL("normal", "标准全宽"),
    LEFT("left", "左手单手"),
    RIGHT("right", "右手单手");

    companion object {
        fun fromPref(value: String?): OneHandMode =
            entries.firstOrNull { it.prefValue == value } ?: NORMAL
    }
}

enum class KeyboardHeightLevel(val prefValue: String, val displayName: String, val heightDp: Int) {
    COMPACT("compact", "紧凑省屏 (218dp)", 218),
    STANDARD("standard", "标准均衡 (248dp)", 248),
    TALL("tall", "舒适大键 (282dp)", 282);

    companion object {
        fun fromPref(value: String?): KeyboardHeightLevel =
            entries.firstOrNull { it.prefValue == value } ?: STANDARD
    }
}
