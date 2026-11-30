package com.srf.smartime.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.srf.engine.keyboard.ScaleMode
import com.srf.engine.otp.OtpExtractor
import com.srf.engine.update.GrayUpdateProtocol
import com.srf.engine.update.UpdateCheckResult
import com.srf.smartime.R
import com.srf.smartime.SmartImeApp
import com.srf.smartime.diy.DiyStickerActivity
import com.srf.smartime.ime.KeyFeedbackManager
import com.srf.smartime.otp.OtpSessionManager
import com.srf.smartime.prefs.CustomSkinManager
import com.srf.smartime.prefs.ImePreferences
import com.srf.smartime.prefs.InputLayoutMode
import com.srf.smartime.prefs.KeyboardHeightLevel
import com.srf.smartime.prefs.KeyboardTheme
import com.srf.smartime.prefs.MechanicalSoundProfile
import com.srf.smartime.prefs.OneHandMode
import com.srf.smartime.prefs.VibrationProfile
import com.srf.smartime.sticker.StickerAdapter
import com.srf.smartime.sticker.StickerCommitHelper
import com.srf.smartime.sticker.data.StickerItem
import com.srf.smartime.update.GrayUpdateManager
import java.io.File

/**
 * 灵犀小屏输入法 v1.6 全能旗舰 4-Tab 主界面（对标讯飞 / 搜狗 / 微信输入法）：
 * - Tab 1 首页：启用引导 + 4 宫格金刚区 + 三大输入模式三选卡（26键/九宫格/笔锋手写）+ 试打沙盒 + 防误触缩放
 * - Tab 2 皮肤手感：5 种机械轴体音效实时试听 + 4 档马达震动实时试震 + 3D 机械键帽 + 7 套精选皮肤 + 相册照片皮肤
 * - Tab 3 表情 DIY：紫色 DIY 动图工坊 Banner + 无限制本地表情包实时预览网格
 * - Tab 4 词库设置：4 宫格大词库/手写/AI 仪表盘 + 模糊音/纠错 + 验证码授权与鸿蒙兼容自检
 */
class MainActivity : AppCompatActivity() {

    private enum class MainTab { HOME, SKIN, STICKER, SETTINGS }

    private lateinit var prefs: ImePreferences
    private lateinit var grayUpdateManager: GrayUpdateManager
    private var pendingInstallApk: File? = null
    private var isCheckingUpdate: Boolean = false
    private var activeTab = MainTab.HOME

    // 页面容器
    private lateinit var pageHome: View
    private lateinit var pageSkin: View
    private lateinit var pageSticker: View
    private lateinit var pageSettings: View
    private lateinit var tvTopTitle: TextView

    // 底部导航 Tab 视图
    private lateinit var navIcons: Map<MainTab, ImageView>
    private lateinit var navLabels: Map<MainTab, TextView>

    // 首页控件
    private lateinit var tvImeActiveStatus: TextView
    private lateinit var tvHarmonyGuide: TextView
    private lateinit var tvKingStickerSub: TextView
    private lateinit var tvKingSkinSub: TextView
    private lateinit var layoutCardQwerty: LinearLayout
    private lateinit var layoutCardT9: LinearLayout
    private lateinit var layoutCardHandwriting: LinearLayout
    private lateinit var etLiveTest: EditText
    private lateinit var tvStrengthLabel: TextView
    private lateinit var modeCardHybrid: LinearLayout
    private lateinit var modeCardElastic: LinearLayout
    private lateinit var modeCardSubtle: LinearLayout

    // 皮肤与手感页控件
    private lateinit var tvSoundDesc: TextView
    private lateinit var soundProfileRow: LinearLayout
    private lateinit var tvSoundVolLabel: TextView
    private lateinit var vibProfileRow: LinearLayout
    private lateinit var skinCardsContainer: LinearLayout
    private lateinit var tvCustomSkinStatus: TextView
    private lateinit var tvSkinAlphaLabel: TextView
    private lateinit var handCardNormal: TextView
    private lateinit var handCardLeft: TextView
    private lateinit var handCardRight: TextView
    private lateinit var heightCardCompact: TextView
    private lateinit var heightCardStandard: TextView
    private lateinit var heightCardTall: TextView

    private val soundChipMap = LinkedHashMap<MechanicalSoundProfile, TextView>()
    private val vibChipMap = LinkedHashMap<VibrationProfile, TextView>()
    private val themeCardMap = LinkedHashMap<KeyboardTheme, Pair<LinearLayout, TextView>>()

    // 表情页控件
    private lateinit var tvStickerSummary: TextView
    private lateinit var homeStickerAdapter: StickerAdapter

    // 词库设置页控件
    private lateinit var tvStatCnWords: TextView
    private lateinit var tvStatBigrams: TextView
    private lateinit var tvStatEnWords: TextView
    private lateinit var tvStatAiStatus: TextView
    private lateinit var tvOtpStatus: TextView
    private lateinit var tvTopVersionPill: TextView
    private lateinit var tvAboutVersion: TextView
    private lateinit var tvUpdateCohortInfo: TextView
    private lateinit var btnCheckUpdate: Button

    // 零权限相册选图做自定义皮肤
    private val pickSkinPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val savedPath = CustomSkinManager.importPhotoFromUri(this, uri)
        if (savedPath != null) {
            prefs.customSkinPath = savedPath
            refreshSkinCards()
            Toast.makeText(this, "自定义照片皮肤已生效！拉起键盘即可查看", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "图片读取失败，请更换一张本地图片重试", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = ImePreferences(this)
        grayUpdateManager = GrayUpdateManager(this, prefs)

        bindViews()
        setupBottomNavigation()
        setupHomeTab()
        setupSkinAndFeelTab()
        setupStickerTab()
        setupSettingsTab()
        switchTab(MainTab.HOME, animated = false)

        val container = findViewById<LinearLayout>(R.id.home_cards_container)
        val cards = (0 until container.childCount).map { container.getChildAt(it) }
        if (prefs.enableSmoothMotion) {
            MotionEffects.playStaggeredEntrance(cards)
        }

        SmartImeApp.from(this).whenEngineReady {
            refreshAllDynamicData()
        }

        // 启动主界面时可选静默检查灰度更新（12 小时内不重复打扰；输入法键盘服务本体始终 100% 离线）
        val elapsedSinceCheck = System.currentTimeMillis() - prefs.lastUpdateCheckTimeMs
        if (prefs.enableAutoUpdateCheck && elapsedSinceCheck >= 12L * 3600L * 1000L) {
            triggerUpdateCheck(silent = true)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAllDynamicData()
        val pending = pendingInstallApk
        if (pending != null && pending.exists() && grayUpdateManager.canInstallPackages()) {
            pendingInstallApk = null
            grayUpdateManager.launchApkInstaller(this, pending)
        }
    }

    private fun bindViews() {
        tvTopTitle = findViewById(R.id.tv_top_bar_title)
        pageHome = findViewById(R.id.page_home)
        pageSkin = findViewById(R.id.page_skin)
        pageSticker = findViewById(R.id.page_sticker)
        pageSettings = findViewById(R.id.page_settings)

        navIcons = mapOf(
            MainTab.HOME to findViewById(R.id.iv_nav_home),
            MainTab.SKIN to findViewById(R.id.iv_nav_skin),
            MainTab.STICKER to findViewById(R.id.iv_nav_sticker),
            MainTab.SETTINGS to findViewById(R.id.iv_nav_settings)
        )
        navLabels = mapOf(
            MainTab.HOME to findViewById(R.id.tv_nav_home),
            MainTab.SKIN to findViewById(R.id.tv_nav_skin),
            MainTab.STICKER to findViewById(R.id.tv_nav_sticker),
            MainTab.SETTINGS to findViewById(R.id.tv_nav_settings)
        )

        tvImeActiveStatus = findViewById(R.id.tv_ime_active_status)
        tvHarmonyGuide = findViewById(R.id.tv_harmony_guide)
        tvKingStickerSub = findViewById(R.id.tv_king_sticker_sub)
        tvKingSkinSub = findViewById(R.id.tv_king_skin_sub)
        layoutCardQwerty = findViewById(R.id.layout_card_qwerty)
        layoutCardT9 = findViewById(R.id.layout_card_t9)
        layoutCardHandwriting = findViewById(R.id.layout_card_handwriting)
        etLiveTest = findViewById(R.id.et_live_test)
        tvStrengthLabel = findViewById(R.id.tv_strength_label)
        modeCardHybrid = findViewById(R.id.mode_card_hybrid)
        modeCardElastic = findViewById(R.id.mode_card_elastic)
        modeCardSubtle = findViewById(R.id.mode_card_subtle)

        tvSoundDesc = findViewById(R.id.tv_sound_desc)
        soundProfileRow = findViewById(R.id.sound_profile_row)
        tvSoundVolLabel = findViewById(R.id.tv_sound_vol_label)
        vibProfileRow = findViewById(R.id.vib_profile_row)
        skinCardsContainer = findViewById(R.id.skin_cards_container)
        tvCustomSkinStatus = findViewById(R.id.tv_custom_skin_status)
        tvSkinAlphaLabel = findViewById(R.id.tv_skin_alpha_label)
        handCardNormal = findViewById(R.id.hand_card_normal)
        handCardLeft = findViewById(R.id.hand_card_left)
        handCardRight = findViewById(R.id.hand_card_right)
        heightCardCompact = findViewById(R.id.height_card_compact)
        heightCardStandard = findViewById(R.id.height_card_standard)
        heightCardTall = findViewById(R.id.height_card_tall)

        tvStickerSummary = findViewById(R.id.tv_sticker_summary)
        tvStatCnWords = findViewById(R.id.tv_stat_cn_words)
        tvStatBigrams = findViewById(R.id.tv_stat_bigrams)
        tvStatEnWords = findViewById(R.id.tv_stat_en_words)
        tvStatAiStatus = findViewById(R.id.tv_stat_ai_status)
        tvOtpStatus = findViewById(R.id.tv_otp_status)
        tvTopVersionPill = findViewById(R.id.tv_top_version_pill)
        tvAboutVersion = findViewById(R.id.tv_about_version)
        tvUpdateCohortInfo = findViewById(R.id.tv_update_cohort_info)
        btnCheckUpdate = findViewById(R.id.btn_check_update)
    }

    private fun setupBottomNavigation() {
        val tabViews = mapOf(
            MainTab.HOME to findViewById<View>(R.id.nav_tab_home),
            MainTab.SKIN to findViewById<View>(R.id.nav_tab_skin),
            MainTab.STICKER to findViewById<View>(R.id.nav_tab_sticker),
            MainTab.SETTINGS to findViewById<View>(R.id.nav_tab_settings)
        )
        for ((tab, v) in tabViews) {
            MotionEffects.attachSpringTouch(v, 0.92f)
            v.setOnClickListener { switchTab(tab, animated = prefs.enableSmoothMotion) }
        }
    }

    private fun switchTab(target: MainTab, animated: Boolean) {
        activeTab = target
        tvTopTitle.text = when (target) {
            MainTab.HOME -> getString(R.string.app_name)
            MainTab.SKIN -> "皮肤 · 机械手感"
            MainTab.STICKER -> "表情包 & DIY 工坊"
            MainTab.SETTINGS -> "词库与设置"
        }

        val pages = mapOf(
            MainTab.HOME to pageHome,
            MainTab.SKIN to pageSkin,
            MainTab.STICKER to pageSticker,
            MainTab.SETTINGS to pageSettings
        )
        for ((tab, view) in pages) {
            if (tab == target) MotionEffects.showPanelSmooth(view, animated = animated)
            else view.visibility = View.GONE
        }

        val activeColor = Color.parseColor("#2563EB")
        val mutedColor = Color.parseColor("#64748B")
        for (tab in MainTab.entries) {
            val selected = (tab == target)
            navIcons[tab]?.setColorFilter(if (selected) activeColor else mutedColor, PorterDuff.Mode.SRC_IN)
            navLabels[tab]?.apply {
                setTextColor(if (selected) activeColor else mutedColor)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
        }

        if (target == MainTab.STICKER) refreshStickerPreviewGrid()
    }

    private fun setupHomeTab() {
        styleKingIcon(R.id.iv_king_sticker, "#DBEAFE", "#2563EB")
        styleKingIcon(R.id.iv_king_diy, "#EDE9FE", "#7C3AED")
        styleKingIcon(R.id.iv_king_skin, "#FEF3C7", "#D97706")
        styleKingIcon(R.id.iv_king_otp, "#DCFCE7", "#059669")

        val btnEnable = findViewById<Button>(R.id.btn_enable_ime)
        val btnSwitch = findViewById<Button>(R.id.btn_switch_ime)
        MotionEffects.attachSpringTouch(btnEnable)
        MotionEffects.attachSpringTouch(btnSwitch)

        btnEnable.setOnClickListener { openInputMethodSettingsSafely() }
        btnSwitch.setOnClickListener {
            if (!isImeEnabled()) {
                Toast.makeText(this, "请先在系统设置 → 更多输入法设置中开启「灵犀小屏输入法」", Toast.LENGTH_LONG).show()
                openInputMethodSettingsSafely()
                return@setOnClickListener
            }
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showInputMethodPicker()
            } catch (_: Throwable) {
                openInputMethodSettingsSafely()
            }
        }

        findViewById<View>(R.id.king_sticker).apply {
            MotionEffects.attachSpringTouch(this, 0.91f)
            setOnClickListener { switchTab(MainTab.STICKER, animated = prefs.enableSmoothMotion) }
        }
        findViewById<View>(R.id.king_diy).apply {
            MotionEffects.attachSpringTouch(this, 0.91f)
            setOnClickListener { startActivity(Intent(this@MainActivity, DiyStickerActivity::class.java)) }
        }
        findViewById<View>(R.id.king_skin).apply {
            MotionEffects.attachSpringTouch(this, 0.91f)
            setOnClickListener { switchTab(MainTab.SKIN, animated = prefs.enableSmoothMotion) }
        }
        findViewById<View>(R.id.king_otp).apply {
            MotionEffects.attachSpringTouch(this, 0.91f)
            setOnClickListener { triggerSimulatedOtpDemo() }
        }

        // 三大输入模式三选大卡
        listOf(
            layoutCardQwerty to InputLayoutMode.QWERTY_26,
            layoutCardT9 to InputLayoutMode.T9_9KEY,
            layoutCardHandwriting to InputLayoutMode.HANDWRITING
        ).forEach { (card, mode) ->
            MotionEffects.attachSpringTouch(card, 0.94f)
            card.setOnClickListener {
                prefs.inputLayoutMode = mode
                refreshInputLayoutCards()
                SmartImeApp.from(this).keyFeedbackManager.performVibration(prefs.vibrationProfile)
                Toast.makeText(this, "已切换输入模式：${mode.displayName}", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btn_clear_test_box).setOnClickListener {
            etLiveTest.setText("")
        }

        listOf(
            modeCardHybrid to ScaleMode.HYBRID_HITBOX,
            modeCardElastic to ScaleMode.ELASTIC_MORPH,
            modeCardSubtle to ScaleMode.SUBTLE_HEATMAP
        ).forEach { (card, mode) ->
            MotionEffects.attachSpringTouch(card, 0.94f)
            card.setOnClickListener {
                prefs.scaleMode = mode
                refreshScaleModeCards()
                Toast.makeText(this, "已切换：${mode.displayName}", Toast.LENGTH_SHORT).show()
            }
        }

        val sbStrength = findViewById<SeekBar>(R.id.sb_morph_strength)
        sbStrength.progress = prefs.morphStrengthPercent
        tvStrengthLabel.text = "缩放/热区灵敏度：${prefs.morphStrengthPercent}%"
        sbStrength.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvStrengthLabel.text = "缩放/热区灵敏度：$progress%"
                if (fromUser) prefs.morphStrengthPercent = progress
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun setupSkinAndFeelTab() {
        val d = resources.displayMetrics.density

        // 1. 机械轴体音效 5 档选择条（点击即时试听！）
        soundProfileRow.removeAllViews()
        soundChipMap.clear()
        val soundOrder = listOf(
            MechanicalSoundProfile.MAHJONG_THOCK,
            MechanicalSoundProfile.BLUE_SWITCH,
            MechanicalSoundProfile.BROWN_SWITCH,
            MechanicalSoundProfile.RED_SWITCH,
            MechanicalSoundProfile.OFF
        )
        soundOrder.forEachIndexed { idx, profile ->
            val tv = TextView(this).apply {
                text = profile.shortLabel
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setOnClickListener {
                    prefs.mechanicalSoundProfile = profile
                    refreshFeedbackChips()
                    SmartImeApp.from(this@MainActivity).keyFeedbackManager.trigger(
                        prefs.vibrationProfile,
                        profile,
                        prefs.soundVolumePercent,
                        KeyFeedbackManager.KeyRole.NORMAL,
                        ignoreRingerSilent = true
                    )
                }
            }
            MotionEffects.attachSpringTouch(tv, 0.92f)
            val lp = LinearLayout.LayoutParams(0, (38 * d).toInt(), 1f).apply {
                if (idx > 0) marginStart = (5 * d).toInt()
            }
            soundProfileRow.addView(tv, lp)
            soundChipMap[profile] = tv
        }

        val sbSoundVol = findViewById<SeekBar>(R.id.sb_sound_volume)
        sbSoundVol.progress = prefs.soundVolumePercent
        tvSoundVolLabel.text = "按键音效音量：${prefs.soundVolumePercent}%"
        sbSoundVol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvSoundVolLabel.text = "按键音效音量：$progress%"
                if (fromUser) prefs.soundVolumePercent = progress
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                SmartImeApp.from(this@MainActivity).keyFeedbackManager.performMechanicalSound(
                    prefs.mechanicalSoundProfile,
                    prefs.soundVolumePercent,
                    KeyFeedbackManager.KeyRole.NORMAL,
                    ignoreRingerSilent = true
                )
            }
        })

        // 2. 震动 4 档选择条（点击即时试震！）
        vibProfileRow.removeAllViews()
        vibChipMap.clear()
        VibrationProfile.entries.forEachIndexed { idx, profile ->
            val tv = TextView(this).apply {
                text = profile.shortLabel
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setOnClickListener {
                    prefs.vibrationProfile = profile
                    refreshFeedbackChips()
                    SmartImeApp.from(this@MainActivity).keyFeedbackManager.performVibration(profile)
                }
            }
            MotionEffects.attachSpringTouch(tv, 0.92f)
            val lp = LinearLayout.LayoutParams(0, (38 * d).toInt(), 1f).apply {
                if (idx > 0) marginStart = (6 * d).toInt()
            }
            vibProfileRow.addView(tv, lp)
            vibChipMap[profile] = tv
        }

        findViewById<SwitchCompat>(R.id.sw_mech_keycap_3d).apply {
            isChecked = prefs.mechanicalKeycap3d
            setOnCheckedChangeListener { _, checked -> prefs.mechanicalKeycap3d = checked }
        }

        // 3. 动态渲染全部 7 套旗舰键盘皮肤大色卡
        buildSevenSkinCards()

        // 4. 自定义相册照片皮肤
        findViewById<Button>(R.id.btn_pick_custom_skin).apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener {
                try {
                    pickSkinPhotoLauncher.launch(arrayOf("image/*"))
                } catch (_: Throwable) {
                    Toast.makeText(this@MainActivity, "无法拉起系统相册选择器", Toast.LENGTH_SHORT).show()
                }
            }
        }
        findViewById<Button>(R.id.btn_clear_custom_skin).apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener {
                CustomSkinManager.clearCustomSkin(this@MainActivity)
                prefs.customSkinPath = ""
                refreshSkinCards()
                Toast.makeText(this@MainActivity, "已恢复预设键盘皮肤", Toast.LENGTH_SHORT).show()
            }
        }
        val sbAlpha = findViewById<SeekBar>(R.id.sb_skin_key_alpha)
        sbAlpha.progress = (prefs.customSkinKeyAlphaPercent - 35).coerceIn(0, 60)
        tvSkinAlphaLabel.text = "照片皮肤键帽不透明度：${prefs.customSkinKeyAlphaPercent}%"
        sbAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = (progress + 35).coerceIn(35, 95)
                tvSkinAlphaLabel.text = "照片皮肤键帽不透明度：$pct%"
                if (fromUser) prefs.customSkinKeyAlphaPercent = pct
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 5. 单手模式 / 键盘高度 / 鸿蒙动效
        listOf(
            handCardNormal to OneHandMode.NORMAL,
            handCardLeft to OneHandMode.LEFT,
            handCardRight to OneHandMode.RIGHT
        ).forEach { (tv, mode) ->
            MotionEffects.attachSpringTouch(tv, 0.93f)
            tv.setOnClickListener {
                prefs.oneHandMode = mode
                refreshHandAndHeightCards()
                Toast.makeText(this, "已切换：${mode.displayName}", Toast.LENGTH_SHORT).show()
            }
        }

        listOf(
            heightCardCompact to KeyboardHeightLevel.COMPACT,
            heightCardStandard to KeyboardHeightLevel.STANDARD,
            heightCardTall to KeyboardHeightLevel.TALL
        ).forEach { (tv, level) ->
            MotionEffects.attachSpringTouch(tv, 0.93f)
            tv.setOnClickListener {
                prefs.keyboardHeightLevel = level
                refreshHandAndHeightCards()
                Toast.makeText(this, "键盘高度：${level.displayName}", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<SwitchCompat>(R.id.sw_smooth_motion).apply {
            isChecked = prefs.enableSmoothMotion
            setOnCheckedChangeListener { _, checked -> prefs.enableSmoothMotion = checked }
        }
        findViewById<SwitchCompat>(R.id.sw_prob_glow).apply {
            isChecked = prefs.showProbGlow
            setOnCheckedChangeListener { _, checked -> prefs.showProbGlow = checked }
        }
        findViewById<SwitchCompat>(R.id.sw_debug_hitbox).apply {
            isChecked = prefs.showHitboxDebug
            setOnCheckedChangeListener { _, checked -> prefs.showHitboxDebug = checked }
        }
    }

    private fun buildSevenSkinCards() {
        val d = resources.displayMetrics.density
        skinCardsContainer.removeAllViews()
        themeCardMap.clear()

        for (theme in KeyboardTheme.entries) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((12 * d).toInt(), (11 * d).toInt(), (12 * d).toInt(), (11 * d).toInt())
                setOnClickListener {
                    prefs.customSkinPath = ""
                    prefs.keyboardTheme = theme
                    refreshSkinCards()
                    SmartImeApp.from(this@MainActivity).keyFeedbackManager.performVibration(
                        prefs.vibrationProfile,
                        KeyFeedbackManager.KeyRole.LIGHT_TICK
                    )
                    Toast.makeText(this@MainActivity, "皮肤已切换：${theme.displayName}", Toast.LENGTH_SHORT).show()
                }
            }
            MotionEffects.attachSpringTouch(card, 0.96f)

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvTitle = TextView(this).apply {
                text = theme.displayName
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.textPrimary)
            }
            titleRow.addView(tvTitle)

            if (theme.isMechanical) {
                val badge = TextView(this).apply {
                    text = "3D机械"
                    textSize = 9.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    setPadding((6 * d).toInt(), (1 * d).toInt(), (6 * d).toInt(), (1 * d).toInt())
                    background = GradientDrawable().apply {
                        setColor(theme.accentBg)
                        cornerRadius = 8f * d
                    }
                }
                titleRow.addView(badge, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (6 * d).toInt() })
            }

            val tvSub = TextView(this).apply {
                text = theme.subtitle
                textSize = 11f
                setTextColor(theme.textMuted)
                setPadding(0, (2 * d).toInt(), 0, 0)
            }
            textCol.addView(titleRow)
            textCol.addView(tvSub)
            card.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            // 迷你 3 键帽预览色块（普通键 / AI高亮键 / 确认键）
            val swatchRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun makeSwatch(wDp: Int, fill: Int, bevel: Int): View = View(this).apply {
                background = GradientDrawable().apply {
                    setColor(fill)
                    cornerRadius = 5f * d
                    setStroke((1 * d).toInt(), bevel)
                }
                layoutParams = LinearLayout.LayoutParams((wDp * d).toInt(), (24 * d).toInt()).apply {
                    marginStart = (3 * d).toInt()
                }
            }
            swatchRow.addView(makeSwatch(18, theme.keyBg, theme.keyBevelColor))
            swatchRow.addView(makeSwatch(26, theme.keyBoostBg, theme.keyBoostStroke))
            swatchRow.addView(makeSwatch(18, theme.accentBg, theme.accentPressedBg))
            card.addView(swatchRow)

            val cardLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (7 * d).toInt()
            }
            skinCardsContainer.addView(card, cardLp)
            themeCardMap[theme] = card to tvTitle
        }
    }

    private fun setupStickerTab() {
        findViewById<View>(R.id.banner_diy_studio).apply {
            MotionEffects.attachSpringTouch(this, 0.96f)
            setOnClickListener { startActivity(Intent(this@MainActivity, DiyStickerActivity::class.java)) }
        }
        findViewById<Button>(R.id.btn_open_sticker_mgr).apply {
            MotionEffects.attachSpringTouch(this, 0.93f)
            setOnClickListener { startActivity(Intent(this@MainActivity, StickerManagerActivity::class.java)) }
        }

        val rv = findViewById<RecyclerView>(R.id.rv_home_stickers)
        homeStickerAdapter = StickerAdapter(
            showTagCaption = true,
            onClick = { item -> showQuickStickerDialog(item) },
            onLongClick = { item -> showQuickStickerDialog(item) }
        )
        rv.layoutManager = GridLayoutManager(this, 4)
        rv.adapter = homeStickerAdapter
    }

    private fun setupSettingsTab() {
        findViewById<SwitchCompat>(R.id.sw_enable_ai).apply {
            isChecked = prefs.enableNeuralAi
            setOnCheckedChangeListener { _, checked -> prefs.enableNeuralAi = checked }
        }
        findViewById<SwitchCompat>(R.id.sw_fuzzy_pinyin).apply {
            isChecked = prefs.enableFuzzyPinyin
            setOnCheckedChangeListener { _, checked -> prefs.enableFuzzyPinyin = checked }
        }
        findViewById<SwitchCompat>(R.id.sw_typo_correction).apply {
            isChecked = prefs.enableTypoCorrection
            setOnCheckedChangeListener { _, checked -> prefs.enableTypoCorrection = checked }
        }
        findViewById<SwitchCompat>(R.id.sw_enable_otp).apply {
            isChecked = prefs.enableOtpAutofill
            setOnCheckedChangeListener { _, checked ->
                prefs.enableOtpAutofill = checked
                refreshOtpStatus()
            }
        }

        findViewById<Button>(R.id.btn_grant_notif_otp).apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Throwable) {
                    Toast.makeText(this@MainActivity, "请在系统设置中搜索「通知使用权」并勾选灵犀验证码识别", Toast.LENGTH_LONG).show()
                }
            }
        }
        findViewById<Button>(R.id.btn_diag_check).apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener { showDiagnosticDialog() }
        }
        findViewById<Button>(R.id.btn_simulate_otp).apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener {
                switchTab(MainTab.HOME, animated = prefs.enableSmoothMotion)
                triggerSimulatedOtpDemo()
            }
        }

        // 关于 / 联系作者 & 灰度更新（版本号运行时动态读取，不硬编码）
        val runtimeVer = resolveAppVersionName()
        tvTopVersionPill.text = "v$runtimeVer"
        tvAboutVersion.text = "v$runtimeVer"
        tvUpdateCohortInfo.text = "灰度更新通道：${prefs.updateChannel} · 匿名分组 #${grayUpdateManager.cohortBucket}（仅主界面检查更新，键盘本体始终离线）"

        findViewById<SwitchCompat>(R.id.sw_auto_update_check).apply {
            isChecked = prefs.enableAutoUpdateCheck
            setOnCheckedChangeListener { _, checked -> prefs.enableAutoUpdateCheck = checked }
        }
        btnCheckUpdate.apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener { triggerUpdateCheck(silent = false) }
        }

        findViewById<Button>(R.id.btn_about_homepage).apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener { openExternalUrl(ABOUT_HOMEPAGE_URL) }
        }
        findViewById<Button>(R.id.btn_about_issues).apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener { openExternalUrl(ABOUT_ISSUES_URL) }
        }
        findViewById<Button>(R.id.btn_about_email).apply {
            MotionEffects.attachSpringTouch(this)
            setOnClickListener { openExternalUrl("mailto:$ABOUT_AUTHOR_EMAIL?subject=SmartScale-IME%20v$runtimeVer%20反馈") }
        }
    }

    private fun triggerUpdateCheck(silent: Boolean) {
        if (isCheckingUpdate) return
        isCheckingUpdate = true
        val curVer = resolveAppVersionName()
        if (!silent) {
            btnCheckUpdate.isEnabled = false
            btnCheckUpdate.text = "正在检查灰度更新…"
        }

        grayUpdateManager.checkForUpdate(currentVersion = curVer, channel = prefs.updateChannel) { outcome ->
            isCheckingUpdate = false
            btnCheckUpdate.isEnabled = true
            btnCheckUpdate.text = "检查灰度更新"
            if (isFinishing || isDestroyed) return@checkForUpdate

            when (outcome) {
                is GrayUpdateManager.CheckOutcome.UpdateAvailable -> {
                    showUpdateAvailableDialog(outcome.info)
                }
                is GrayUpdateManager.CheckOutcome.UpToDate -> {
                    if (!silent) {
                        val hasNewerGray = GrayUpdateProtocol.compareVersions(outcome.latestVersion, outcome.currentVersion) > 0
                        val msg = if (hasNewerGray && !outcome.eligible) {
                            "当前为 v${outcome.currentVersion}；新版 v${outcome.latestVersion} 正在 ${outcome.rolloutPercent}% 灰度放量中，您的匿名分组 #${outcome.bucket} 暂未命中。"
                        } else {
                            "当前已是最新版本 v${outcome.currentVersion}（匿名灰度分组 #${outcome.bucket}）"
                        }
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    }
                }
                is GrayUpdateManager.CheckOutcome.Error -> {
                    if (!silent) {
                        Toast.makeText(this, outcome.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(info: UpdateCheckResult) {
        val sizeStr = if (info.totalSizeBytes > 0) GrayUpdateProtocol.formatSizeHuman(info.totalSizeBytes) else "约 7MB"
        val body = buildString {
            appendLine("检测到新版本：v${info.latestVersion}（大小：$sizeStr）")
            appendLine("灰度通道：${info.channel} · 当前放量 ${info.rolloutPercent}% · 命中分组 #${info.bucket}")
            if (info.notes.isNotBlank()) {
                appendLine()
                appendLine("更新内容：")
                append(info.notes)
            }
        }
        AlertDialog.Builder(this)
            .setTitle("发现新版本 v${info.latestVersion}")
            .setMessage(body)
            .setPositiveButton("立即下载安装") { _, _ -> startApkDownloadFlow(info) }
            .setNegativeButton("稍后再说", null)
            .show()
    }

    private fun startApkDownloadFlow(info: UpdateCheckResult) {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (16 * d).toInt(), (20 * d).toInt(), (8 * d).toInt())
        }
        val tvStatus = TextView(this).apply {
            text = "正在连接 HTTPS 发布服务下载 v${info.latestVersion}…"
            textSize = 13f
            setTextColor(Color.parseColor("#334155"))
        }
        val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = false
        }
        box.addView(tvStatus)
        box.addView(pb, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (10 * d).toInt() })

        val dlg = AlertDialog.Builder(this)
            .setTitle("下载更新包（SHA-256 校验）")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("取消下载") { _, _ -> grayUpdateManager.cancelDownload() }
            .create()
        dlg.show()

        grayUpdateManager.downloadAndVerifyApk(
            info = info,
            onProgress = { dl, total, pct ->
                pb.progress = pct
                val dlStr = GrayUpdateProtocol.formatSizeHuman(dl)
                val totStr = if (total > 0) GrayUpdateProtocol.formatSizeHuman(total) else "?"
                tvStatus.text = "已下载 $pct%（$dlStr / $totStr），完成后自动校验 SHA-256…"
            },
            onFinished = { outcome ->
                if (dlg.isShowing) dlg.dismiss()
                if (isFinishing || isDestroyed) return@downloadAndVerifyApk
                when (outcome) {
                    is GrayUpdateManager.DownloadOutcome.Success -> {
                        if (grayUpdateManager.canInstallPackages()) {
                            if (!grayUpdateManager.launchApkInstaller(this, outcome.apkFile)) {
                                Toast.makeText(this, "无法拉起系统安装器，请检查系统设置", Toast.LENGTH_LONG).show()
                            }
                        } else {
                            pendingInstallApk = outcome.apkFile
                            AlertDialog.Builder(this)
                                .setTitle("需要允许应用内安装更新")
                                .setMessage("安装包已下载并通过 SHA-256 安全校验。请开启「允许来自此来源的应用」权限，返回后将自动继续安装 v${info.latestVersion}。")
                                .setPositiveButton("前往开启") { _, _ ->
                                    grayUpdateManager.openInstallUnknownAppsSettings(this)
                                }
                                .setNegativeButton("取消") { _, _ -> pendingInstallApk = null }
                                .show()
                        }
                    }
                    is GrayUpdateManager.DownloadOutcome.Cancelled -> {
                        Toast.makeText(this, outcome.reason, Toast.LENGTH_SHORT).show()
                    }
                    is GrayUpdateManager.DownloadOutcome.Error -> {
                        AlertDialog.Builder(this)
                            .setTitle("更新下载失败")
                            .setMessage(outcome.message)
                            .setPositiveButton("确定", null)
                            .show()
                    }
                }
            }
        )
    }

    private fun resolveAppVersionName(): String {
        return try {
            @Suppress("DEPRECATION")
            val pi = packageManager.getPackageInfo(packageName, 0)
            pi.versionName.orEmpty().ifBlank { "1.0.0" }
        } catch (_: Throwable) {
            "1.0.0"
        }
    }

    private fun openExternalUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Throwable) {
            Toast.makeText(this, "无法打开链接：$url", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshAllDynamicData() {
        refreshImeActivationStatus()
        refreshInputLayoutCards()
        refreshScaleModeCards()
        refreshFeedbackChips()
        refreshSkinCards()
        refreshHandAndHeightCards()
        refreshStickerPreviewGrid()
        refreshStatsDashboard()
        refreshOtpStatus()
    }

    private fun refreshStatsDashboard() {
        val app = SmartImeApp.from(this)
        val stkCount = app.stickerRepository.getStickerCount()
        tvKingStickerSub.text = "共 $stkCount 张"
        tvStickerSummary.text = "已本地存储 $stkCount 张（不限数量 · 支持动图 GIF 与 ZIP 备份）"

        if (app.isEngineReady) {
            val lex = app.getLexicon()
            val enCount = app.getEnglishLexicon()?.wordCount ?: 0
            val hwCount = app.getHandwritingRecognizer()?.templateCount ?: 0
            tvStatCnWords.text = String.format("%,d", lex.wordCount)
            tvStatBigrams.text = String.format("%,d", lex.bigramCount)
            tvStatEnWords.text = String.format("%,d", enCount)
            tvStatAiStatus.text = if (hwCount > 0) "${hwCount}字" else "${app.engineLoadTimeMs}ms"
        }
    }

    private fun refreshStickerPreviewGrid() {
        val items = SmartImeApp.from(this).stickerRepository.getAllStickers()
        homeStickerAdapter.submitList(items)
    }

    private fun refreshInputLayoutCards() {
        val d = resources.displayMetrics.density
        val cur = prefs.inputLayoutMode
        fun style(card: LinearLayout, active: Boolean) {
            card.background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#EFF6FF") else Color.parseColor("#F8FAFC"))
                cornerRadius = 12f * d
                setStroke(
                    if (active) (2f * d).toInt() else (1f * d).toInt(),
                    if (active) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0")
                )
            }
        }
        style(layoutCardQwerty, cur == InputLayoutMode.QWERTY_26)
        style(layoutCardT9, cur == InputLayoutMode.T9_9KEY)
        style(layoutCardHandwriting, cur == InputLayoutMode.HANDWRITING)
    }

    private fun refreshScaleModeCards() {
        val d = resources.displayMetrics.density
        val cur = prefs.scaleMode
        fun style(card: LinearLayout, active: Boolean) {
            card.background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#EFF6FF") else Color.parseColor("#F8FAFC"))
                cornerRadius = 12f * d
                setStroke(
                    if (active) (2f * d).toInt() else (1f * d).toInt(),
                    if (active) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0")
                )
            }
        }
        style(modeCardHybrid, cur == ScaleMode.HYBRID_HITBOX)
        style(modeCardElastic, cur == ScaleMode.ELASTIC_MORPH)
        style(modeCardSubtle, cur == ScaleMode.SUBTLE_HEATMAP)
    }

    private fun refreshFeedbackChips() {
        val d = resources.displayMetrics.density
        val activeSound = prefs.mechanicalSoundProfile
        tvSoundDesc.text = "${activeSound.displayName}：${activeSound.subtitle}"

        for ((profile, tv) in soundChipMap) {
            val active = (profile == activeSound)
            tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#334155"))
            tv.background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#2563EB") else Color.parseColor("#F1F5F9"))
                cornerRadius = 10f * d
            }
        }

        val activeVib = prefs.vibrationProfile
        for ((profile, tv) in vibChipMap) {
            val active = (profile == activeVib)
            tv.setTextColor(if (active) Color.parseColor("#047857") else Color.parseColor("#334155"))
            tv.background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#D1FAE5") else Color.parseColor("#F1F5F9"))
                cornerRadius = 10f * d
                if (active) setStroke((1.5f * d).toInt(), Color.parseColor("#10B981"))
            }
        }
    }

    private fun refreshSkinCards() {
        val d = resources.displayMetrics.density
        val active = prefs.keyboardTheme
        val hasCustomPhoto = prefs.customSkinPath.isNotBlank()

        tvKingSkinSub.text = if (hasCustomPhoto) "自定义照片" else active.shortName
        tvCustomSkinStatus.text = if (hasCustomPhoto) {
            "✓ 已启用自定义相册照片皮肤（键帽透明度 ${prefs.customSkinKeyAlphaPercent}%）"
        } else {
            "当前使用预设皮肤「${active.shortName}」；可点下方将任意照片设为键盘壁纸"
        }

        for ((theme, pair) in themeCardMap) {
            val (card, titleView) = pair
            val selected = (!hasCustomPhoto && active == theme)
            titleView.text = if (selected) "✓ ${theme.displayName}" else theme.displayName
            card.background = GradientDrawable().apply {
                setColor(theme.kbBg)
                cornerRadius = 14f * d
                setStroke(
                    if (selected) (2.5f * d).toInt() else (1f * d).toInt(),
                    if (selected) theme.keyBoostStroke else theme.dividerColor
                )
            }
        }
    }

    private fun refreshHandAndHeightCards() {
        val d = resources.displayMetrics.density
        fun styleOption(tv: TextView, active: Boolean) {
            tv.setTextColor(if (active) Color.parseColor("#1D4ED8") else Color.parseColor("#334155"))
            tv.background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#DBEAFE") else Color.parseColor("#F1F5F9"))
                cornerRadius = 10f * d
                if (active) setStroke((1.5f * d).toInt(), Color.parseColor("#2563EB"))
            }
        }
        styleOption(handCardNormal, prefs.oneHandMode == OneHandMode.NORMAL)
        styleOption(handCardLeft, prefs.oneHandMode == OneHandMode.LEFT)
        styleOption(handCardRight, prefs.oneHandMode == OneHandMode.RIGHT)

        styleOption(heightCardCompact, prefs.keyboardHeightLevel == KeyboardHeightLevel.COMPACT)
        styleOption(heightCardStandard, prefs.keyboardHeightLevel == KeyboardHeightLevel.STANDARD)
        styleOption(heightCardTall, prefs.keyboardHeightLevel == KeyboardHeightLevel.TALL)
    }

    private fun styleKingIcon(id: Int, bgHex: String, tintHex: String) {
        val iv = findViewById<ImageView>(id)
        iv.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(bgHex))
        }
        iv.setColorFilter(Color.parseColor(tintHex), PorterDuff.Mode.SRC_IN)
    }

    private fun refreshImeActivationStatus() {
        val enabled = isImeEnabled()
        val selected = isImeSelected()
        val isHuawei = isHuaweiOrHarmonyDevice()

        tvImeActiveStatus.text = when {
            !enabled -> "● 尚未启用：请先点下方「1. 启用输入法」"
            !selected -> "● 已启用未切换：请点下方「2. 切换输入法」"
            else -> "✓ 灵犀小屏输入法已就绪，点击下方试打框即刻体验"
        }

        tvHarmonyGuide.text = if (isHuawei) {
            "华为/荣耀设备（${Build.MODEL}）：点「1. 启用」→ 进入「更多输入法设置」开启灵犀 → 返回点「2. 切换」；如密码框切回请关闭系统安全输入。"
        } else {
            "26键防误触 · 九宫格 T9 · 离线4500字手写 · 4种机械轴体音效 · 7套皮肤与照片壁纸"
        }
    }

    private fun triggerSimulatedOtpDemo() {
        val code = (100000..999999).random().toString()
        val sampleSms = "【招商银行】您尾号8848的信用卡正在消费128.00元，动态密码 $code，5分钟内有效。"
        val match = OtpExtractor.extractFromMessage(sampleSms)
        if (match != null) {
            OtpSessionManager.publishOtp(match.code, match.sender, source = "模拟短信")
            Toast.makeText(
                this,
                "已识别验证码 ${match.code}（已自动过滤尾号8848和金额），请看键盘顶栏一键填充！",
                Toast.LENGTH_LONG
            ).show()
            etLiveTest.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(etLiveTest, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun showQuickStickerDialog(item: StickerItem) {
        val actions = arrayOf("基于此图 DIY 二次创作", "分享给好友", "前往完整表情包管理")
        AlertDialog.Builder(this)
            .setTitle(item.tags.ifBlank { item.category })
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, DiyStickerActivity::class.java).apply {
                        putExtra(DiyStickerActivity.EXTRA_SOURCE_PATH, item.filePath)
                    })
                    1 -> StickerCommitHelper.commitSticker(this, null, null, item)
                    2 -> startActivity(Intent(this, StickerManagerActivity::class.java))
                }
            }
            .show()
    }

    private fun refreshOtpStatus() {
        val notifOk = OtpSessionManager.isNotificationListenerEnabled(this)
        tvOtpStatus.text = "免敏感权限双通道（兼容鸿蒙纯净模式）\n" +
            "剪贴板识别：${if (prefs.enableOtpAutofill) "已开启 ✓" else "已关闭"} | " +
            "通知监听：${if (notifOk) "已授权 ✓" else "未授权"}"
    }

    private fun showDiagnosticDialog() {
        val app = SmartImeApp.from(this)
        val lex = app.getLexicon()
        val enWords = app.getEnglishLexicon()?.wordCount ?: 0
        val hwTemplates = app.getHandwritingRecognizer()?.templateCount ?: 0
        val info = buildString {
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")
            appendLine("输入法启用状态：${if (isImeEnabled()) "已启用 ✓" else "未启用 ✗"}")
            appendLine("当前默认输入法：${if (isImeSelected()) "灵犀小屏输入法 ✓" else "其他系统输入法"}")
            appendLine("当前模式：${prefs.inputLayoutMode.displayName} | 音效：${prefs.mechanicalSoundProfile.displayName} | 震动：${prefs.vibrationProfile.displayName}")
            appendLine("灰度更新：${prefs.updateChannel} 通道 | 匿名分组 #${grayUpdateManager.cohortBucket} | v${resolveAppVersionName()}")
            appendLine("中文词库：${lex.charCount} 字 / ${lex.wordCount} 词 / ${lex.bigramCount} 词组联想")
            appendLine("英文词库：$enWords 词 | 离线手写字库：$hwTemplates 字模板")
            appendLine("加载耗时：${app.engineLoadTimeMs}ms | AI：${if (app.getTinyLm() != null) "已加载 ✓" else "未加载"}")
            appendLine("最近异常日志：${app.lastDiagnosticError ?: "无异常 ✓"}")
        }
        AlertDialog.Builder(this)
            .setTitle("华为鸿蒙 / 安卓兼容自检")
            .setMessage(info)
            .setPositiveButton("确定", null)
            .show()
    }

    private fun isImeEnabled(): Boolean {
        return try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
            imm.enabledInputMethodList.any { it.packageName == packageName }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isImeSelected(): Boolean {
        return try {
            val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            current != null && current.startsWith("$packageName/")
        } catch (_: Throwable) {
            false
        }
    }

    private fun isHuaweiOrHarmonyDevice(): Boolean {
        val m = Build.MANUFACTURER.orEmpty()
        val b = Build.BRAND.orEmpty()
        if (m.contains("huawei", true) || m.contains("honor", true) ||
            b.contains("huawei", true) || b.contains("honor", true)
        ) {
            return true
        }
        return try {
            val cls = Class.forName("com.huawei.system.BuildEx")
            cls.getMethod("getOsBrand").invoke(null)?.toString()?.equals("harmony", true) == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun openInputMethodSettingsSafely() {
        try {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Throwable) {
                Toast.makeText(this, "请手动打开系统设置 → 语言和输入法", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private const val ABOUT_AUTHOR_EMAIL = "1245507952@qq.com"
        private const val ABOUT_HOMEPAGE_URL = "https://www.clblog.online"
        private const val ABOUT_ISSUES_URL = "https://github.com/FortC/SmartScale-IME/issues"
    }
}
