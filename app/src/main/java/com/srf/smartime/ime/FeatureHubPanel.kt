package com.srf.smartime.ime

import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.srf.engine.keyboard.ScaleMode
import com.srf.smartime.R
import com.srf.smartime.prefs.ImePreferences
import com.srf.smartime.prefs.KeyboardTheme
import com.srf.smartime.prefs.OneHandMode
import com.srf.smartime.ui.MotionEffects

/**
 * 讯飞/搜狗同款「键盘内嵌 4×2 快捷功能中心」：
 * 一键切换 26键/九宫格/手写、机械轴体音效、震动强弱、7套精选皮肤、26键缩放模式、单手握持、DIY 动图与全部设置。
 */
class FeatureHubPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface FeatureHubListener {
        fun onHubCycleInputLayout()
        fun onHubCycleMechSound()
        fun onHubCycleVibration()
        fun onHubCycleTheme()
        fun onHubCycleScaleMode()
        fun onHubCycleOneHand()
        fun onHubLaunchDiy()
        fun onHubOpenSettings()
        fun onCloseFeatureHub()
    }

    private data class TileSpec(
        val iconRes: Int,
        val badgeColor: Int,
        val title: String,
        val onClick: () -> Unit
    )

    var listener: FeatureHubListener? = null

    private val density = resources.displayMetrics.density
    private val headerBar: LinearLayout
    private val tvHeaderTitle: TextView
    private val btnBackKb: TextView
    private val gridContainer: LinearLayout

    private val tileCards = ArrayList<LinearLayout>()
    private val tileTitles = ArrayList<TextView>()
    private val tileSubtitles = ArrayList<TextView>()

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.LIGHT_BLUE.kbBg)

        headerBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(10), dp(7))
            setBackgroundColor(KeyboardTheme.LIGHT_BLUE.barBg)
        }
        tvHeaderTitle = TextView(context).apply {
            text = "灵犀快捷功能中心"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#0F172A"))
        }
        btnBackKb = TextView(context).apply {
            text = "返回键盘"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(11), dp(5), dp(11), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = dp(13).toFloat()
            }
            setOnClickListener { listener?.onCloseFeatureHub() }
        }
        MotionEffects.attachSpringTouch(btnBackKb, 0.92f)
        headerBar.addView(tvHeaderTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerBar.addView(btnBackKb)
        addView(headerBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        gridContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        addView(gridContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        buildTiles()
    }

    private fun buildTiles() {
        val specs = listOf(
            TileSpec(R.drawable.ic_tb_t9, Color.parseColor("#2563EB"), "输入模式") {
                listener?.onHubCycleInputLayout()
            },
            TileSpec(R.drawable.ic_tb_sound, Color.parseColor("#F59E0B"), "机械音效") {
                listener?.onHubCycleMechSound()
            },
            TileSpec(R.drawable.ic_tb_otp, Color.parseColor("#10B981"), "震动反馈") {
                listener?.onHubCycleVibration()
            },
            TileSpec(R.drawable.ic_tb_theme, Color.parseColor("#7C3AED"), "精选皮肤") {
                listener?.onHubCycleTheme()
            },
            TileSpec(R.drawable.ic_tb_scale, Color.parseColor("#0EA5E9"), "26键缩放") {
                listener?.onHubCycleScaleMode()
            },
            TileSpec(R.drawable.ic_tb_onehand, Color.parseColor("#6366F1"), "单手模式") {
                listener?.onHubCycleOneHand()
            },
            TileSpec(R.drawable.ic_tb_diy, Color.parseColor("#EC4899"), "DIY 动图") {
                listener?.onHubLaunchDiy()
            },
            TileSpec(R.drawable.ic_nav_settings, Color.parseColor("#475569"), "全部设置") {
                listener?.onHubOpenSettings()
            }
        )

        gridContainer.removeAllViews()
        tileCards.clear()
        tileTitles.clear()
        tileSubtitles.clear()

        for (rowIdx in 0 until 2) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
            }
            for (colIdx in 0 until 4) {
                val spec = specs[rowIdx * 4 + colIdx]
                val card = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    setOnClickListener { spec.onClick() }
                }
                MotionEffects.attachSpringTouch(card, 0.92f)

                val iconWrap = LinearLayout(context).apply {
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(spec.badgeColor)
                    }
                }
                val iv = ImageView(context).apply {
                    setImageResource(spec.iconRes)
                    setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                }
                iconWrap.addView(iv, LayoutParams(dp(20), dp(20)))
                card.addView(iconWrap, LayoutParams(dp(38), dp(38)))

                val tvTitle = TextView(context).apply {
                    text = spec.title
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(0, dp(5), 0, 0)
                }
                val tvSub = TextView(context).apply {
                    text = ""
                    textSize = 10f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(1), 0, 0)
                }
                card.addView(tvTitle)
                card.addView(tvSub)

                tileCards.add(card)
                tileTitles.add(tvTitle)
                tileSubtitles.add(tvSub)

                val lp = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                row.addView(card, lp)
            }
            gridContainer.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    fun syncState(prefs: ImePreferences, theme: KeyboardTheme) {
        setBackgroundColor(theme.kbBg)
        headerBar.setBackgroundColor(theme.barBg)
        tvHeaderTitle.setTextColor(theme.textPrimary)
        btnBackKb.background = GradientDrawable().apply {
            setColor(theme.accentBg)
            cornerRadius = dp(13).toFloat()
        }

        val skinSub = if (prefs.customSkinPath.isNotBlank()) "照片皮肤" else theme.shortName
        val subtitles = listOf(
            prefs.inputLayoutMode.shortLabel,
            prefs.mechanicalSoundProfile.shortLabel,
            prefs.vibrationProfile.shortLabel,
            skinSub,
            when (prefs.scaleMode) {
                ScaleMode.HYBRID_HITBOX -> "双效推荐"
                ScaleMode.ELASTIC_MORPH -> "弹性大变形"
                ScaleMode.SUBTLE_HEATMAP -> "隐形热区"
            },
            when (prefs.oneHandMode) {
                OneHandMode.NORMAL -> "标准全宽"
                OneHandMode.LEFT -> "左手模式"
                OneHandMode.RIGHT -> "右手模式"
            },
            "静/动图制作",
            "壁纸/音效"
        )

        tileCards.forEachIndexed { i, card ->
            card.background = GradientDrawable().apply {
                setColor(theme.keyBg)
                cornerRadius = dp(12).toFloat()
            }
            tileTitles[i].setTextColor(theme.textPrimary)
            tileSubtitles[i].text = subtitles[i]
            tileSubtitles[i].setTextColor(theme.textBoost)
        }
    }

    private fun dp(v: Int): Int = (v * density).toInt()
}
