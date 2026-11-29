package com.srf.smartime.ime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.srf.smartime.prefs.MechanicalSoundProfile
import com.srf.smartime.prefs.VibrationProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Random
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * 旗舰级多档震动 + 纯内存 DSP 合成机械键盘轴体音效管理器：
 * - 零外置音频包，后台生成 22.05kHz 16-bit PCM WAV 载入低延迟 SoundPool（8 复音并行不卡顿）
 * - 使用 USAGE_ASSISTANCE_SONIFICATION，打字音效绝不打断音乐/视频播放，自动尊重系统静音状态
 * - 支持 4 种机械轴体（HiFi 麻将音 / 青轴 / 茶轴 / 红轴）× 3 类按键音色（普通键 / 空格卫星轴 / 回车确认）
 * - 每次击键附带 ±3.5% 微音高随机抖动，还原真实物理机械轴的有机敲击感
 */
class KeyFeedbackManager(context: Context) {

    enum class KeyRole { NORMAL, SPACE, ENTER, BACKSPACE, LIGHT_TICK }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val vibrator: Vibrator? by lazy {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Throwable) {
            null
        }
    }

    private val soundPool: SoundPool = SoundPool.Builder()
        .setMaxStreams(8)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()

    // key = "${profile.prefValue}_${variant}" -> soundId
    private val soundIds = HashMap<String, Int>()
    private val rng = Random(20261129L)
    private val initExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var isSoundLoaded = false

    init {
        initExecutor.execute { prepareSynthesizedSounds() }
    }

    private fun prepareSynthesizedSounds() {
        try {
            val dir = File(appContext.cacheDir, "mech_sounds_v1").apply { mkdirs() }
            val profiles = listOf(
                MechanicalSoundProfile.MAHJONG_THOCK,
                MechanicalSoundProfile.BLUE_SWITCH,
                MechanicalSoundProfile.BROWN_SWITCH,
                MechanicalSoundProfile.RED_SWITCH
            )
            val variants = listOf("normal", "space", "enter")
            for (p in profiles) {
                for (v in variants) {
                    val file = File(dir, "${p.prefValue}_$v.wav")
                    if (!file.exists() || file.length() < 128) {
                        val wavBytes = synthesizeSwitchWav(p, v)
                        FileOutputStream(file).use { it.write(wavBytes) }
                    }
                    val sid = soundPool.load(file.absolutePath, 1)
                    synchronized(soundIds) {
                        soundIds["${p.prefValue}_$v"] = sid
                    }
                }
            }
            isSoundLoaded = true
        } catch (_: Throwable) {
        }
    }

    /**
     * 触发按键复合反馈（震动 + 机械轴体音效）。
     */
    fun trigger(
        vibrationProfile: VibrationProfile,
        soundProfile: MechanicalSoundProfile,
        soundVolumePercent: Int,
        role: KeyRole = KeyRole.NORMAL,
        ignoreRingerSilent: Boolean = false
    ) {
        performVibration(vibrationProfile, role)
        performMechanicalSound(soundProfile, soundVolumePercent, role, ignoreRingerSilent)
    }

    fun performVibration(profile: VibrationProfile, role: KeyRole = KeyRole.NORMAL) {
        if (profile == VibrationProfile.OFF) return
        val v = vibrator ?: return
        try {
            if (!v.hasVibrator()) return
            val baseDur = profile.durationMs
            val baseAmp = profile.amplitude
            val (dur, amp) = when (role) {
                KeyRole.LIGHT_TICK -> (baseDur * 0.55f).toLong().coerceAtLeast(5L) to (baseAmp * 0.58f).toInt().coerceIn(25, 255)
                KeyRole.BACKSPACE -> (baseDur * 0.85f).toLong().coerceAtLeast(6L) to (baseAmp * 0.85f).toInt().coerceIn(30, 255)
                KeyRole.SPACE, KeyRole.ENTER -> (baseDur + 3L) to (baseAmp + 22).coerceIn(40, 255)
                KeyRole.NORMAL -> baseDur to baseAmp
            }
            v.vibrate(VibrationEffect.createOneShot(dur, amp))
        } catch (_: Throwable) {
        }
    }

    fun performMechanicalSound(
        profile: MechanicalSoundProfile,
        volumePercent: Int,
        role: KeyRole = KeyRole.NORMAL,
        ignoreRingerSilent: Boolean = false
    ) {
        if (profile == MechanicalSoundProfile.OFF || volumePercent <= 0 || !isSoundLoaded) return
        if (!ignoreRingerSilent) {
            val ringer = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
            if (ringer != AudioManager.RINGER_MODE_NORMAL) return
        }

        val variant = when (role) {
            KeyRole.SPACE -> "space"
            KeyRole.ENTER -> "enter"
            else -> "normal"
        }
        val sid = synchronized(soundIds) { soundIds["${profile.prefValue}_$variant"] } ?: return
        val baseVol = (volumePercent / 100f).coerceIn(0f, 1f)
        val vol = when (role) {
            KeyRole.LIGHT_TICK -> baseVol * 0.45f
            KeyRole.BACKSPACE -> baseVol * 0.88f
            else -> baseVol
        }
        // 微量随机音高抖动（0.965~1.035），避免机械感死板循环
        val rate = when (role) {
            KeyRole.BACKSPACE -> 0.91f + (rng.nextFloat() - 0.5f) * 0.04f
            KeyRole.LIGHT_TICK -> 1.12f
            else -> 1.0f + (rng.nextFloat() - 0.5f) * 0.07f
        }.coerceIn(0.8f, 1.35f)

        try {
            soundPool.play(sid, vol, vol, 1, 0, rate)
        } catch (_: Throwable) {
        }
    }

    fun release() {
        try {
            soundPool.release()
        } catch (_: Throwable) {
        }
    }

    /**
     * 基于声学瞬态 + 腔体共振模型，纯算法合成 16-bit 22050Hz 单声道机械轴体 WAV。
     */
    private fun synthesizeSwitchWav(profile: MechanicalSoundProfile, variant: String): ByteArray {
        val sampleRate = 22050
        val durationMs = when (variant) {
            "space" -> 64
            "enter" -> 68
            else -> 50
        }
        val numSamples = (sampleRate * durationMs) / 1000
        val pcm = ShortArray(numSamples)
        val noiseRng = Random(profile.ordinal * 997L + variant.hashCode())

        val pitchScale = when (variant) {
            "space" -> 0.72f
            "enter" -> 0.86f
            else -> 1.0f
        }

        var prevLp = 0.0
        var prevNoise = 0.0

        for (i in 0 until numSamples) {
            val t = i.toDouble() / sampleRate
            val rawNoise = noiseRng.nextDouble() * 2.0 - 1.0
            // 一阶低通 / 高通滤波噪声
            prevLp = prevLp * 0.76 + rawNoise * 0.24
            val prevHp = rawNoise - prevNoise
            prevNoise = rawNoise

            val sample: Double = when (profile) {
                MechanicalSoundProfile.MAHJONG_THOCK -> {
                    // 客制化 PBT 麻将音：饱满温润的中低频“啵-哒”石子共振
                    val thockEnv = exp(-t * 115.0)
                    val popEnv = exp(-t * 280.0)
                    val body = sin(2.0 * PI * (460.0 * pitchScale) * t) * 0.48 +
                        sin(2.0 * PI * (1080.0 * pitchScale) * t) * 0.34 +
                        sin(2.0 * PI * (1850.0 * pitchScale) * t) * 0.16 * popEnv
                    val thump = sin(2.0 * PI * (175.0 * pitchScale) * t) * exp(-t * 72.0) * 0.42
                    val click = prevLp * exp(-t * 360.0) * 0.55
                    (body * thockEnv + thump + click) * 0.92
                }
                MechanicalSoundProfile.BLUE_SWITCH -> {
                    // 青轴：前段高频金属弹片清脆 Click + 6ms 后触底微弹声
                    val clickEnv = exp(-t * 520.0)
                    val clickTone = (sin(2.0 * PI * (3350.0 * pitchScale) * t) * 0.55 +
                        sin(2.0 * PI * (5100.0 * pitchScale) * t) * 0.30 +
                        prevHp * 0.55) * clickEnv
                    val t2 = (t - 0.0065).coerceAtLeast(0.0)
                    val secondHit = if (t >= 0.0065) {
                        (sin(2.0 * PI * (1420.0 * pitchScale) * t2) * 0.42 +
                            sin(2.0 * PI * (680.0 * pitchScale) * t2) * 0.30 +
                            prevLp * 0.35) * exp(-t2 * 185.0)
                    } else 0.0
                    (clickTone * 0.85 + secondHit * 0.65)
                }
                MechanicalSoundProfile.BROWN_SWITCH -> {
                    // 茶轴：柔和微段落感 + 均衡中频壳体声
                    val bumpEnv = exp(-t * 340.0)
                    val bump = (sin(2.0 * PI * (2150.0 * pitchScale) * t) * 0.36 + prevHp * 0.28) * bumpEnv
                    val t2 = (t - 0.0045).coerceAtLeast(0.0)
                    val bottom = if (t >= 0.0045) {
                        (sin(2.0 * PI * (720.0 * pitchScale) * t2) * 0.45 +
                            sin(2.0 * PI * (290.0 * pitchScale) * t2) * 0.38 +
                            prevLp * 0.40) * exp(-t2 * 135.0)
                    } else 0.0
                    (bump * 0.68 + bottom * 0.78)
                }
                MechanicalSoundProfile.RED_SWITCH -> {
                    // 红轴：零尖锐高频，平滑直上直下的温润低沉触底声
                    val env = exp(-t * 108.0)
                    val low = sin(2.0 * PI * (230.0 * pitchScale) * t) * 0.52 +
                        sin(2.0 * PI * (560.0 * pitchScale) * t) * 0.30
                    val softTap = prevLp * exp(-t * 240.0) * 0.42
                    (low * env + softTap) * 0.85
                }
                MechanicalSoundProfile.OFF -> 0.0
            }

            // 1.5ms 快速淡入防爆音 + 结尾 5ms 柔和淡出
            val fadeIn = (i / (sampleRate * 0.0012)).coerceIn(0.0, 1.0)
            val fadeOut = ((numSamples - 1 - i) / (sampleRate * 0.005)).coerceIn(0.0, 1.0)
            val enterBell = if (variant == "enter" && profile != MechanicalSoundProfile.RED_SWITCH) {
                sin(2.0 * PI * 1580.0 * t) * exp(-t * 95.0) * 0.12
            } else 0.0

            val clamped = ((sample + enterBell) * fadeIn * fadeOut).coerceIn(-0.98, 0.98)
            pcm[i] = (clamped * 32767.0).toInt().toShort()
        }

        return encodePcm16ToWav(pcm, sampleRate)
    }

    private fun encodePcm16ToWav(samples: ShortArray, sampleRate: Int): ByteArray {
        val dataBytes = samples.size * 2
        val byteRate = sampleRate * 2
        val out = ByteArrayOutputStream(44 + dataBytes)

        fun writeStr(s: String) {
            for (c in s) out.write(c.code)
        }
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        writeStr("RIFF")
        writeIntLE(36 + dataBytes)
        writeStr("WAVE")
        writeStr("fmt ")
        writeIntLE(16)
        writeShortLE(1) // PCM
        writeShortLE(1) // Mono
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(2) // Block align
        writeShortLE(16) // Bits per sample
        writeStr("data")
        writeIntLE(dataBytes)

        for (s in samples) {
            writeShortLE(s.toInt())
        }
        return out.toByteArray()
    }
}
