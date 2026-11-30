package com.srf.smartime.prefs

import android.content.Context
import android.content.SharedPreferences
import com.srf.engine.keyboard.ScaleMode
import java.util.UUID

/**
 * 输入法全局偏好配置（使用标准 SharedPreferences，Android 8~15 全兼容且实时生效）。
 */
class ImePreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var inputLayoutMode: InputLayoutMode
        get() = InputLayoutMode.fromPref(prefs.getString(KEY_INPUT_LAYOUT, InputLayoutMode.QWERTY_26.prefValue))
        set(value) = prefs.edit().putString(KEY_INPUT_LAYOUT, value.prefValue).apply()

    var scaleMode: ScaleMode
        get() = ScaleMode.fromPref(prefs.getString(KEY_SCALE_MODE, ScaleMode.HYBRID_HITBOX.prefValue))
        set(value) = prefs.edit().putString(KEY_SCALE_MODE, value.prefValue).apply()

    /** 形变与热区灵敏度 [0, 100]，默认 78 */
    var morphStrengthPercent: Int
        get() = prefs.getInt(KEY_MORPH_STRENGTH, 78).coerceIn(0, 100)
        set(value) = prefs.edit().putInt(KEY_MORPH_STRENGTH, value.coerceIn(0, 100)).apply()

    val morphStrengthFloat: Float
        get() = morphStrengthPercent / 100f

    var enableNeuralAi: Boolean
        get() = prefs.getBoolean(KEY_ENABLE_AI, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLE_AI, value).apply()

    var enableVibration: Boolean
        get() = vibrationProfile != VibrationProfile.OFF
        set(value) {
            if (!value) {
                vibrationProfile = VibrationProfile.OFF
            } else if (vibrationProfile == VibrationProfile.OFF) {
                vibrationProfile = VibrationProfile.CRISP
            }
        }

    var vibrationProfile: VibrationProfile
        get() {
            val saved = prefs.getString(KEY_VIBRATION_PROFILE, null)
            if (saved != null) return VibrationProfile.fromPref(saved)
            val legacyEnabled = prefs.getBoolean(KEY_ENABLE_VIBRATION, true)
            return if (legacyEnabled) VibrationProfile.CRISP else VibrationProfile.OFF
        }
        set(value) = prefs.edit()
            .putString(KEY_VIBRATION_PROFILE, value.prefValue)
            .putBoolean(KEY_ENABLE_VIBRATION, value != VibrationProfile.OFF)
            .apply()

    var mechanicalSoundProfile: MechanicalSoundProfile
        get() = MechanicalSoundProfile.fromPref(
            prefs.getString(KEY_MECH_SOUND, MechanicalSoundProfile.MAHJONG_THOCK.prefValue)
        )
        set(value) = prefs.edit().putString(KEY_MECH_SOUND, value.prefValue).apply()

    var soundVolumePercent: Int
        get() = prefs.getInt(KEY_SOUND_VOLUME, 72).coerceIn(0, 100)
        set(value) = prefs.edit().putInt(KEY_SOUND_VOLUME, value.coerceIn(0, 100)).apply()

    /** 机械立体键帽手感（3D 厚键帽裙边 + 真实键程下沉） */
    var mechanicalKeycap3d: Boolean
        get() = prefs.getBoolean(KEY_MECH_KEYCAP_3D, true)
        set(value) = prefs.edit().putBoolean(KEY_MECH_KEYCAP_3D, value).apply()

    /** 自定义相册照片皮肤本地路径（空字符串代表使用纯色/主题预设皮肤） */
    var customSkinPath: String
        get() = prefs.getString(KEY_CUSTOM_SKIN_PATH, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_SKIN_PATH, value).apply()

    /** 自定义照片皮肤上键帽不透明度 [35, 95]，默认 76 */
    var customSkinKeyAlphaPercent: Int
        get() = prefs.getInt(KEY_CUSTOM_SKIN_KEY_ALPHA, 76).coerceIn(35, 95)
        set(value) = prefs.edit().putInt(KEY_CUSTOM_SKIN_KEY_ALPHA, value.coerceIn(35, 95)).apply()

    var showProbGlow: Boolean
        get() = prefs.getBoolean(KEY_SHOW_PROB_GLOW, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_PROB_GLOW, value).apply()

    /** 调试可视化开关：在按键角标显示 AI 预测概率与贝叶斯纠偏提示 */
    var showHitboxDebug: Boolean
        get() = prefs.getBoolean(KEY_SHOW_HITBOX_DEBUG, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_HITBOX_DEBUG, value).apply()

    var englishMode: Boolean
        get() = prefs.getBoolean(KEY_ENGLISH_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_ENGLISH_MODE, value).apply()

    /** 是否启用短信/通知/剪贴板验证码智能识别与一键填充 */
    var enableOtpAutofill: Boolean
        get() = prefs.getBoolean(KEY_ENABLE_OTP_AUTOFILL, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLE_OTP_AUTOFILL, value).apply()

    var keyboardTheme: KeyboardTheme
        get() = KeyboardTheme.fromPref(prefs.getString(KEY_THEME, KeyboardTheme.LIGHT_BLUE.prefValue))
        set(value) = prefs.edit().putString(KEY_THEME, value.prefValue).apply()

    var oneHandMode: OneHandMode
        get() = OneHandMode.fromPref(prefs.getString(KEY_ONE_HAND, OneHandMode.NORMAL.prefValue))
        set(value) = prefs.edit().putString(KEY_ONE_HAND, value.prefValue).apply()

    var keyboardHeightLevel: KeyboardHeightLevel
        get() = KeyboardHeightLevel.fromPref(prefs.getString(KEY_HEIGHT_LEVEL, KeyboardHeightLevel.STANDARD.prefValue))
        set(value) = prefs.edit().putString(KEY_HEIGHT_LEVEL, value.prefValue).apply()

    var enableFuzzyPinyin: Boolean
        get() = prefs.getBoolean(KEY_FUZZY_PINYIN, true)
        set(value) = prefs.edit().putBoolean(KEY_FUZZY_PINYIN, value).apply()

    var enableTypoCorrection: Boolean
        get() = prefs.getBoolean(KEY_TYPO_CORRECTION, true)
        set(value) = prefs.edit().putBoolean(KEY_TYPO_CORRECTION, value).apply()

    /** 是否启用鸿蒙风丝滑物理弹簧动画与按键光晕水波纹特效 */
    var enableSmoothMotion: Boolean
        get() = prefs.getBoolean(KEY_SMOOTH_MOTION, true)
        set(value) = prefs.edit().putBoolean(KEY_SMOOTH_MOTION, value).apply()

    /** 本地随机匿名灰度更新标识（仅用于计算 0~99 灰度分组，不采集任何硬件/设备 ID） */
    val anonymousUpdateClientId: String
        get() {
            val existing = prefs.getString(KEY_UPDATE_CLIENT_ID, null)
            if (!existing.isNullOrBlank()) return existing
            val generated = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_UPDATE_CLIENT_ID, generated).apply()
            return generated
        }

    /** 启动主界面时是否静默检查灰度更新（仅主 App 生效，输入法键盘服务本体始终 100% 离线） */
    var enableAutoUpdateCheck: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATE_CHECK, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UPDATE_CHECK, value).apply()

    var lastUpdateCheckTimeMs: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, value).apply()

    var updateChannel: String
        get() = prefs.getString(KEY_UPDATE_CHANNEL, "stable").orEmpty().ifBlank { "stable" }
        set(value) = prefs.edit().putString(KEY_UPDATE_CHANNEL, value).apply()

    fun cycleInputLayoutMode(): InputLayoutMode {
        val next = inputLayoutMode.next()
        inputLayoutMode = next
        return next
    }

    fun cycleVibrationProfile(): VibrationProfile {
        val next = vibrationProfile.next()
        vibrationProfile = next
        return next
    }

    fun cycleMechanicalSoundProfile(): MechanicalSoundProfile {
        val next = mechanicalSoundProfile.next()
        mechanicalSoundProfile = next
        return next
    }

    fun cycleOneHandMode(): OneHandMode {
        val next = when (oneHandMode) {
            OneHandMode.NORMAL -> OneHandMode.RIGHT
            OneHandMode.RIGHT -> OneHandMode.LEFT
            OneHandMode.LEFT -> OneHandMode.NORMAL
        }
        oneHandMode = next
        return next
    }

    fun cycleScaleMode(): ScaleMode {
        val next = when (scaleMode) {
            ScaleMode.HYBRID_HITBOX -> ScaleMode.ELASTIC_MORPH
            ScaleMode.ELASTIC_MORPH -> ScaleMode.SUBTLE_HEATMAP
            ScaleMode.SUBTLE_HEATMAP -> ScaleMode.HYBRID_HITBOX
        }
        scaleMode = next
        return next
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val PREFS_NAME = "smart_scale_ime_prefs"
        const val KEY_INPUT_LAYOUT = "input_layout_mode"
        const val KEY_SCALE_MODE = "scale_mode"
        const val KEY_MORPH_STRENGTH = "morph_strength"
        const val KEY_ENABLE_AI = "enable_neural_ai"
        const val KEY_ENABLE_VIBRATION = "enable_vibration"
        const val KEY_VIBRATION_PROFILE = "vibration_profile"
        const val KEY_MECH_SOUND = "mechanical_sound_profile"
        const val KEY_SOUND_VOLUME = "sound_volume_percent"
        const val KEY_MECH_KEYCAP_3D = "mechanical_keycap_3d"
        const val KEY_CUSTOM_SKIN_PATH = "custom_skin_path"
        const val KEY_CUSTOM_SKIN_KEY_ALPHA = "custom_skin_key_alpha"
        const val KEY_SHOW_PROB_GLOW = "show_prob_glow"
        const val KEY_SHOW_HITBOX_DEBUG = "show_hitbox_debug"
        const val KEY_ENGLISH_MODE = "english_mode"
        const val KEY_ENABLE_OTP_AUTOFILL = "enable_otp_autofill"
        const val KEY_THEME = "keyboard_theme"
        const val KEY_ONE_HAND = "one_hand_mode"
        const val KEY_HEIGHT_LEVEL = "keyboard_height_level"
        const val KEY_FUZZY_PINYIN = "enable_fuzzy_pinyin"
        const val KEY_TYPO_CORRECTION = "enable_typo_correction"
        const val KEY_SMOOTH_MOTION = "enable_smooth_motion"
        const val KEY_UPDATE_CLIENT_ID = "anonymous_update_client_id"
        const val KEY_AUTO_UPDATE_CHECK = "enable_auto_update_check"
        const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        const val KEY_UPDATE_CHANNEL = "update_channel"
    }
}
