package com.srf.smartime.ime

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.srf.engine.pinyin.Candidate
import com.srf.smartime.R
import com.srf.smartime.otp.OtpSessionManager
import com.srf.smartime.prefs.InputLayoutMode
import com.srf.smartime.prefs.KeyboardTheme
import com.srf.smartime.sticker.data.StickerItem
import com.srf.smartime.ui.MotionEffects

/**
 * 主流旗舰风（对标讯飞/搜狗/微信输入法）顶栏功能区 & 候选词条：
 * - 空闲态：48dp 均分布局的 6 大高清矢量图标 + 清晰微字工具栏：
 *   [功能] [26键/9键] [手写] [表情] [剪贴板] [皮肤] + 右侧收起键
 * - 输入/手写/联想态：带「联想」微标、细竖线分隔候选词、右侧「∨」一键展开多行选字、表情包直发胶囊
 */
class CandidateBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    enum class HighlightTab { NONE, HUB, STICKERS, CLIPBOARD }

    interface CandidateBarListener {
        fun onCandidateSelected(candidate: Candidate)
        fun onSuggestedStickerClicked(sticker: StickerItem)
        fun onOtpFillClicked(otp: OtpSessionManager.ActiveOtp)
        fun onOtpDismissClicked(otp: OtpSessionManager.ActiveOtp)
        fun onCalcResultClicked(result: String)
        fun onToggleExpandCandidates()
        fun onDismissAssociationToToolbar()
        fun onToggleFeatureHub()
        fun onToggleQwertyOrT9()
        fun onToggleHandwriting()
        fun onCycleTheme()
        fun onToggleClipboardPanel()
        fun onToggleStickerPanel()
        fun onHideKeyboard()
    }

    private data class ToolbarButton(
        val id: String,
        val container: LinearLayout,
        val iconView: ImageView,
        val labelView: TextView,
        val isBrandBadge: Boolean = false
    )

    var listener: CandidateBarListener? = null
    var enableSmoothMotion: Boolean = true

    private val density = resources.displayMetrics.density
    private val otpRow: LinearLayout
    private val otpFillBtn: TextView
    private val otpDismissBtn: TextView
    private var currentActiveOtp: OtpSessionManager.ActiveOtp? = null

    private val calcRow: LinearLayout
    private val calcFillBtn: TextView
    private var currentCalcResult: String? = null

    private var activeTheme: KeyboardTheme = KeyboardTheme.LIGHT_BLUE
    private var activeLayoutMode: InputLayoutMode = InputLayoutMode.QWERTY_26
    private var highlightedTab: HighlightTab = HighlightTab.NONE
    private val dividerView: View

    private val composingRow: LinearLayout
    private val composingTextView: TextView
    private val aiHintTextView: TextView

    private val mainStrip: LinearLayout
    private val candidateArea: LinearLayout
    private val assocBadge: TextView
    private val candidateScroll: HorizontalScrollView
    private val candidateContainer: LinearLayout
    private val expandBtn: TextView
    private val dismissAssocBtn: TextView

    private val stickerHintContainer: LinearLayout
    private val toolbarRow: LinearLayout
    private val toolbarButtons = ArrayList<ToolbarButton>()
    private val hideDivider: View
    private val hideBtn: ImageView

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.LIGHT_BLUE.barBg)

        // 0. 验证码一键填充高亮条
        otpRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#ECFDF5"))
            setPadding(dp(10), dp(5), dp(8), dp(5))
            visibility = GONE
        }
        otpFillBtn = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#065F46"))
            setPadding(dp(10), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D1FAE5"))
                setStroke(dp(1), Color.parseColor("#10B981"))
                cornerRadius = dp(16).toFloat()
            }
            setOnClickListener {
                currentActiveOtp?.let { otp -> listener?.onOtpFillClicked(otp) }
            }
        }
        otpDismissBtn = TextView(context).apply {
            text = "✕"
            textSize = 13f
            setTextColor(Color.parseColor("#047857"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(8), dp(4))
            setOnClickListener {
                currentActiveOtp?.let { otp -> listener?.onOtpDismissClicked(otp) }
            }
        }
        otpRow.addView(otpFillBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        otpRow.addView(otpDismissBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(otpRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 0b. 聊天内联计算器快捷结果条
        calcRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#FEF3C7"))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = GONE
        }
        calcFillBtn = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#92400E"))
            setPadding(dp(10), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FDE68A"))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener {
                currentCalcResult?.let { res -> listener?.onCalcResultClicked(res) }
            }
        }
        calcRow.addView(calcFillBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(calcRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 1. 拼写预览与 AI 提示微条
        composingRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(1))
            visibility = GONE
        }
        composingTextView = TextView(context).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#1D4ED8"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(1), dp(8), dp(1))
        }
        aiHintTextView = TextView(context).apply {
            textSize = 10.5f
            setTextColor(Color.parseColor("#64748B"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
            setPadding(dp(8), 0, 0, 0)
        }
        composingRow.addView(composingTextView)
        composingRow.addView(aiHintTextView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(composingRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 2. 主工具/候选区（48dp 旗舰高度）
        mainStrip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }

        candidateArea = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
        }
        assocBadge = TextView(context).apply {
            text = "联想"
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(6), dp(3), dp(6), dp(3))
            visibility = GONE
        }
        candidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        candidateContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        candidateScroll.addView(candidateContainer)

        expandBtn = TextView(context).apply {
            text = "∨"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(4), dp(9), dp(4))
            setOnClickListener { listener?.onToggleExpandCandidates() }
        }
        dismissAssocBtn = TextView(context).apply {
            text = "功能栏"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(4), dp(7), dp(4))
            visibility = GONE
            setOnClickListener { listener?.onDismissAssociationToToolbar() }
        }

        candidateArea.addView(assocBadge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(4)
            marginEnd = dp(5)
        })
        candidateArea.addView(candidateScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        candidateArea.addView(dismissAssocBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        candidateArea.addView(expandBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))

        stickerHintContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            setPadding(dp(3), 0, dp(2), 0)
        }

        // 旗舰 6 项均分「高清矢量图标 + 清晰小字」功能栏
        toolbarRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addIconToolButton(ID_HUB, R.drawable.ic_tb_hub, "功能", isBrandBadge = true) {
            listener?.onToggleFeatureHub()
        }
        addIconToolButton(ID_MODE, R.drawable.ic_tb_t9, "9键") {
            listener?.onToggleQwertyOrT9()
        }
        addIconToolButton(ID_HANDWRITING, R.drawable.ic_tb_handwriting, "手写") {
            listener?.onToggleHandwriting()
        }
        addIconToolButton(ID_STICKER, R.drawable.ic_tb_sticker, "表情") {
            listener?.onToggleStickerPanel()
        }
        addIconToolButton(ID_CLIPBOARD, R.drawable.ic_tb_clipboard, "剪贴板") {
            listener?.onToggleClipboardPanel()
        }
        addIconToolButton(ID_THEME, R.drawable.ic_tb_theme, "皮肤") {
            listener?.onCycleTheme()
        }

        hideDivider = View(context).apply {
            setBackgroundColor(KeyboardTheme.LIGHT_BLUE.dividerColor)
        }
        hideBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_tb_hide)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(11), dp(8), dp(11))
            setOnClickListener { listener?.onHideKeyboard() }
        }
        MotionEffects.attachSpringTouch(hideBtn, 0.90f)

        mainStrip.addView(candidateArea, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        mainStrip.addView(toolbarRow, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        mainStrip.addView(stickerHintContainer, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        mainStrip.addView(hideDivider, LayoutParams(1, dp(22)).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        })
        mainStrip.addView(hideBtn, LayoutParams(dp(40), LayoutParams.MATCH_PARENT))
        addView(mainStrip, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))

        dividerView = View(context).apply {
            setBackgroundColor(KeyboardTheme.LIGHT_BLUE.dividerColor)
        }
        addView(dividerView, LayoutParams(LayoutParams.MATCH_PARENT, 1))
    }

    private fun addIconToolButton(
        id: String,
        iconRes: Int,
        label: String,
        isBrandBadge: Boolean = false,
        onClick: () -> Unit
    ) {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(3), dp(2), dp(2))
            setOnClickListener { onClick() }
        }
        MotionEffects.attachSpringTouch(box, 0.90f)

        val iv = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            if (isBrandBadge) {
                setPadding(dp(5), dp(5), dp(5), dp(5))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#2563EB"))
                }
            }
        }
        val iconSize = if (isBrandBadge) dp(24) else dp(20)
        box.addView(iv, LayoutParams(iconSize, iconSize))

        val tv = TextView(context).apply {
            text = label
            textSize = 9.5f
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, dp(2), 0, 0)
        }
        box.addView(tv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        toolbarButtons.add(ToolbarButton(id, box, iv, tv, isBrandBadge))
        toolbarRow.addView(box, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    fun setHighlightedTab(tab: HighlightTab) {
        highlightedTab = tab
        refreshToolbarColors()
    }

    fun updateInputLayoutMode(mode: InputLayoutMode) {
        activeLayoutMode = mode
        val modeBtn = toolbarButtons.firstOrNull { it.id == ID_MODE }
        if (modeBtn != null) {
            modeBtn.labelView.text = when (mode) {
                InputLayoutMode.QWERTY_26 -> "切9键"
                InputLayoutMode.T9_9KEY -> "切26键"
                InputLayoutMode.HANDWRITING -> "9键"
            }
        }
        refreshToolbarColors()
    }

    fun applyTheme(theme: KeyboardTheme) {
        activeTheme = theme
        setBackgroundColor(theme.barBg)
        dividerView.setBackgroundColor(theme.dividerColor)
        hideDivider.setBackgroundColor(theme.dividerColor)

        composingTextView.setTextColor(theme.textBoost)
        composingTextView.background = GradientDrawable().apply {
            setColor(theme.keyBoostBg)
            cornerRadius = dp(10).toFloat()
        }
        aiHintTextView.setTextColor(theme.textMuted)
        expandBtn.setTextColor(theme.textBoost)
        dismissAssocBtn.setTextColor(theme.textBoost)
        hideBtn.setColorFilter(theme.textMuted, PorterDuff.Mode.SRC_IN)

        assocBadge.setTextColor(theme.textBoost)
        assocBadge.background = GradientDrawable().apply {
            setColor(theme.keyBoostBg)
            cornerRadius = dp(10).toFloat()
        }

        refreshToolbarColors()
    }

    private fun refreshToolbarColors() {
        val theme = activeTheme
        for (tb in toolbarButtons) {
            val isHighlighted = (tb.id == ID_HUB && highlightedTab == HighlightTab.HUB) ||
                (tb.id == ID_STICKER && highlightedTab == HighlightTab.STICKERS) ||
                (tb.id == ID_CLIPBOARD && highlightedTab == HighlightTab.CLIPBOARD) ||
                (tb.id == ID_MODE && highlightedTab == HighlightTab.NONE && activeLayoutMode == InputLayoutMode.T9_9KEY) ||
                (tb.id == ID_HANDWRITING && highlightedTab == HighlightTab.NONE && activeLayoutMode == InputLayoutMode.HANDWRITING)

            if (tb.isBrandBadge) {
                tb.iconView.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isHighlighted) theme.accentPressedBg else theme.accentBg)
                }
                tb.iconView.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                tb.labelView.setTextColor(theme.textBoost)
                tb.labelView.typeface = Typeface.DEFAULT_BOLD
            } else if (isHighlighted) {
                tb.iconView.setColorFilter(theme.textBoost, PorterDuff.Mode.SRC_IN)
                tb.labelView.setTextColor(theme.textBoost)
                tb.labelView.typeface = Typeface.DEFAULT_BOLD
                tb.container.background = GradientDrawable().apply {
                    setColor(theme.keyBoostBg)
                    cornerRadius = dp(10).toFloat()
                }
            } else {
                tb.iconView.setColorFilter(theme.textPrimary, PorterDuff.Mode.SRC_IN)
                tb.labelView.setTextColor(theme.textMuted)
                tb.labelView.typeface = Typeface.DEFAULT
                tb.container.background = null
            }
        }
    }

    fun updateActiveOtp(otp: OtpSessionManager.ActiveOtp?) {
        currentActiveOtp = otp
        if (otp != null) {
            otpFillBtn.text = "一键填充验证码：${otp.code}（${otp.sender} · ${otp.source}）"
            MotionEffects.revealBannerSmooth(otpRow, animated = enableSmoothMotion)
        } else {
            MotionEffects.hidePanelSmooth(otpRow, animated = enableSmoothMotion)
        }
    }

    fun updateCalcResult(result: String?) {
        currentCalcResult = result
        if (!result.isNullOrBlank()) {
            calcFillBtn.text = "计算结果：$result（点此一键填入）"
            MotionEffects.revealBannerSmooth(calcRow, animated = enableSmoothMotion)
        } else {
            MotionEffects.hidePanelSmooth(calcRow, animated = enableSmoothMotion)
        }
    }

    fun updateState(
        displayComposing: String,
        aiHint: String,
        candidates: List<Candidate>,
        matchedStickers: List<StickerItem>,
        isPhraseAssociationOnly: Boolean = false
    ) {
        val hasComposing = displayComposing.isNotEmpty()
        composingRow.visibility = if (hasComposing) VISIBLE else GONE
        composingTextView.text = displayComposing
        aiHintTextView.text = aiHint

        if (candidates.isNotEmpty()) {
            toolbarRow.visibility = GONE
            candidateArea.visibility = VISIBLE
            assocBadge.visibility = if (isPhraseAssociationOnly) VISIBLE else GONE
            dismissAssocBtn.visibility = if (isPhraseAssociationOnly) VISIBLE else GONE
            expandBtn.visibility = if (candidates.size > 4) VISIBLE else GONE

            candidateContainer.removeAllViews()
            candidates.forEachIndexed { index, cand ->
                if (index > 0) {
                    val sep = View(context).apply {
                        setBackgroundColor(activeTheme.dividerColor)
                    }
                    candidateContainer.addView(sep, LayoutParams(1, dp(16)).apply {
                        marginStart = dp(2)
                        marginEnd = dp(2)
                    })
                }

                val isFirstHighlight = (index == 0 && !isPhraseAssociationOnly)
                val tv = TextView(context).apply {
                    text = cand.text
                    textSize = if (isFirstHighlight) 17f else 16f
                    typeface = if (isFirstHighlight) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(
                        if (isFirstHighlight) activeTheme.textBoost else activeTheme.textPrimary
                    )
                    setPadding(dp(11), dp(5), dp(11), dp(5))
                    if (isFirstHighlight) {
                        background = GradientDrawable().apply {
                            setColor(activeTheme.keyBoostBg)
                            cornerRadius = dp(9).toFloat()
                        }
                    }
                    setOnClickListener { listener?.onCandidateSelected(cand) }
                }
                if (enableSmoothMotion) {
                    MotionEffects.attachSpringTouch(tv, pressedScale = 0.92f)
                }
                candidateContainer.addView(
                    tv,
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                )
            }
            candidateScroll.scrollTo(0, 0)
            if (enableSmoothMotion) {
                candidateContainer.animate().cancel()
                candidateContainer.alpha = 0.72f
                candidateContainer.translationX = dp(7).toFloat()
                candidateContainer.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(105L)
                    .setInterpolator(MotionEffects.HARMONY_SMOOTH)
                    .start()
            }
        } else {
            candidateArea.visibility = GONE
            toolbarRow.visibility = VISIBLE
        }

        stickerHintContainer.removeAllViews()
        if (matchedStickers.isNotEmpty()) {
            stickerHintContainer.visibility = VISIBLE
            for (sticker in matchedStickers.take(2)) {
                val iv = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    background = GradientDrawable().apply {
                        setColor(activeTheme.keyBoostBg)
                        setStroke(dp(1), activeTheme.keyBoostStroke)
                        cornerRadius = dp(7).toFloat()
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    val bmp = try {
                        BitmapFactory.decodeFile(sticker.filePath, opts)
                    } catch (_: Throwable) {
                        null
                    }
                    if (bmp != null) setImageBitmap(bmp)
                    setOnClickListener { listener?.onSuggestedStickerClicked(sticker) }
                }
                val lp = LayoutParams(dp(34), dp(34)).apply {
                    marginStart = dp(4)
                }
                stickerHintContainer.addView(iv, lp)
            }
        } else {
            stickerHintContainer.visibility = GONE
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val ID_HUB = "hub"
        private const val ID_MODE = "mode"
        private const val ID_HANDWRITING = "handwriting"
        private const val ID_STICKER = "sticker"
        private const val ID_CLIPBOARD = "clipboard"
        private const val ID_THEME = "theme"
    }
}
