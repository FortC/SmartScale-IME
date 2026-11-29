package com.srf.smartime.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.srf.engine.handwriting.StrokePoint
import com.srf.smartime.prefs.CustomSkinManager
import com.srf.smartime.prefs.KeyboardTheme
import com.srf.smartime.prefs.MechanicalSoundProfile
import com.srf.smartime.prefs.VibrationProfile
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 离线笔锋手写板视图（对标讯飞/搜狗半屏手写体验）：
 * - 速度模拟硬笔/毛笔笔锋压感（落笔饱满、快笔收锋）+ 传统米字格辅助线
 * - 每抬笔一划毫秒级触发实时识别，不打断连续书写；点击候选词或按空格/回车立即上屏并丝滑淡出墨迹
 * - 右侧功能键支持「撤回上一笔 / 退格删字」「重写」「标点」「发送」；底部标点+快捷切回 26键 / 9键
 */
class HandwritingPadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface HandwritingListener {
        fun onHandwritingStrokesUpdated(strokes: List<List<StrokePoint>>)
        fun onHandwritingCommitTopOrSpace()
        fun onHandwritingCommitTopOrEnter()
        fun onHandwritingBackspaceWhenEmpty()
        fun onHandwritingSymbolPressed(symbol: String)
        fun onHandwritingSwitchToQwerty()
        fun onHandwritingSwitchToT9()
    }

    private data class InkSample(val x: Float, val y: Float, val widthPx: Float)
    private data class SideBtn(val id: String, var label: String, val rect: RectF = RectF(), val isAccent: Boolean = false)

    var listener: HandwritingListener? = null
    var feedbackManager: KeyFeedbackManager? = null

    var keyboardTheme: KeyboardTheme = KeyboardTheme.LIGHT_BLUE
        set(value) {
            field = value
            rebuildBgShader()
            invalidate()
        }

    var vibrationProfile: VibrationProfile = VibrationProfile.CRISP
    var soundProfile: MechanicalSoundProfile = MechanicalSoundProfile.MAHJONG_THOCK
    var soundVolumePercent: Int = 72
    var mechanicalKeycap3d: Boolean = true
    var customSkinPath: String = ""
    var customSkinKeyAlphaPercent: Int = 76

    var enterLabel: String = "发送"
        set(value) {
            field = value
            sideButtons.firstOrNull { it.id == ID_ENTER }?.label = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val cornerRadius = 10f * density
    private var preferredHeightPx: Int = (248f * density).roundToInt()

    private val padRect = RectF()
    private val sideButtons = ArrayList<SideBtn>()
    private val bottomButtons = ArrayList<SideBtn>()
    private var pressedBtnId: String? = null

    // 已完成笔画 + 当前绘制中的笔画
    private val completedInkStrokes = ArrayList<List<InkSample>>()
    private val completedModelStrokes = ArrayList<List<StrokePoint>>()
    private var activeInkStroke: ArrayList<InkSample>? = null
    private var activeModelStroke: ArrayList<StrokePoint>? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastTouchTimeMs = 0L
    private var lastStrokeWidth = 5f * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val padFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val inkGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val keyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bevelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
    }

    fun setPreferredHeightDp(heightDp: Int) {
        val px = (heightDp * density).roundToInt()
        if (preferredHeightPx != px) {
            preferredHeightPx = px
            requestLayout()
        }
    }

    fun hasStrokes(): Boolean = completedModelStrokes.isNotEmpty() || !activeModelStroke.isNullOrEmpty()

    fun clearCanvas(notifyEmpty: Boolean = true) {
        completedInkStrokes.clear()
        completedModelStrokes.clear()
        activeInkStroke = null
        activeModelStroke = null
        invalidate()
        if (notifyEmpty) {
            listener?.onHandwritingStrokesUpdated(emptyList())
        }
    }

    fun undoLastStroke(): Boolean {
        if (completedInkStrokes.isEmpty()) return false
        completedInkStrokes.removeAt(completedInkStrokes.lastIndex)
        completedModelStrokes.removeAt(completedModelStrokes.lastIndex)
        invalidate()
        listener?.onHandwritingStrokesUpdated(completedModelStrokes.toList())
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val wSize = MeasureSpec.getSize(widthMeasureSpec)
        val finalW = when (wMode) {
            MeasureSpec.EXACTLY -> wSize
            MeasureSpec.AT_MOST -> if (wSize > 0) wSize else screenW
            else -> screenW
        }
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        val finalH = when (hMode) {
            MeasureSpec.EXACTLY -> if (hSize > 0) hSize else preferredHeightPx
            MeasureSpec.AT_MOST -> minOf(hSize, preferredHeightPx).coerceAtLeast((180f * density).roundToInt())
            else -> preferredHeightPx
        }
        setMeasuredDimension(finalW, finalH)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        rebuildBgShader()
        recomputeGeometry(w, h)
    }

    private fun rebuildBgShader() {
        if (height <= 0) return
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            keyboardTheme.kbBg,
            keyboardTheme.bgGradientEnd,
            Shader.TileMode.CLAMP
        )
    }

    private fun recomputeGeometry(w: Int, h: Int) {
        val pad = 6f * density
        val gap = 5.5f * density
        val rightColW = (w * 0.19f).coerceIn(58f * density, 84f * density)
        val botRowH = (h * 0.195f).coerceIn(38f * density, 50f * density)

        val canvasW = w - pad * 2f - rightColW - gap
        val canvasH = h - pad * 2f - botRowH - gap
        padRect.set(pad, pad, pad + canvasW, pad + canvasH)

        // 右侧 4 个纵向操作键（撤回/退格、重写、切9键、发送）
        sideButtons.clear()
        val rightLeft = padRect.right + gap
        val totalRightH = h - pad * 2f
        val sideBtnH = (totalRightH - gap * 3f) / 4f
        val sideSpecs = listOf(
            Triple(ID_BACKSPACE, "⌫", false),
            Triple(ID_CLEAR, "重写", false),
            Triple(ID_TO_T9, "9键", false),
            Triple(ID_ENTER, enterLabel, true)
        )
        sideSpecs.forEachIndexed { idx, (id, label, accent) ->
            val top = pad + idx * (sideBtnH + gap)
            sideButtons.add(SideBtn(id, label, RectF(rightLeft, top, w - pad, top + sideBtnH), isAccent = accent))
        }

        // 底部标点与快捷栏（位于手写板正下方）
        bottomButtons.clear()
        val botTop = padRect.bottom + gap
        val botBot = h - pad
        val weights = floatArrayOf(1.15f, 0.85f, 0.85f, 0.85f, 0.85f, 1.85f)
        val labels = arrayOf("26键", "，", "。", "？", "！", "空格")
        val ids = arrayOf(ID_TO_QWERTY, "p_comma", "p_period", "p_q", "p_ex", ID_SPACE)
        val sumW = weights.sum()
        val usableW = canvasW - gap * (weights.size - 1)
        var curX = pad
        for (i in weights.indices) {
            val bw = usableW * (weights[i] / sumW)
            bottomButtons.add(SideBtn(ids[i], labels[i], RectF(curX, botTop, curX + bw, botBot)))
            curX += bw + gap
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val theme = keyboardTheme
        val hasCustomSkin = drawBackdrop(canvas, theme)
        val use3d = mechanicalKeycap3d || theme.isMechanical
        val keyAlpha = if (hasCustomSkin) (customSkinKeyAlphaPercent * 255 / 100).coerceIn(95, 245) else 255

        // 1. 绘制米字格手写区
        padFillPaint.color = withAlpha(theme.keyBg, if (hasCustomSkin) (keyAlpha + 25).coerceAtMost(240) else 255)
        canvas.drawRoundRect(padRect, cornerRadius, cornerRadius, padFillPaint)
        borderPaint.color = theme.dividerColor
        canvas.drawRoundRect(padRect, cornerRadius, cornerRadius, borderPaint)

        // 米字格虚线
        gridLinePaint.color = withAlpha(theme.textMuted, 68)
        val cx = padRect.centerX()
        val cy = padRect.centerY()
        canvas.drawLine(padRect.left + 8f * density, cy, padRect.right - 8f * density, cy, gridLinePaint)
        canvas.drawLine(cx, padRect.top + 8f * density, cx, padRect.bottom - 8f * density, gridLinePaint)
        canvas.drawLine(padRect.left + 12f * density, padRect.top + 12f * density, padRect.right - 12f * density, padRect.bottom - 12f * density, gridLinePaint)
        canvas.drawLine(padRect.right - 12f * density, padRect.top + 12f * density, padRect.left + 12f * density, padRect.bottom - 12f * density, gridLinePaint)

        if (!hasStrokes()) {
            hintPaint.color = withAlpha(theme.textMuted, 130)
            canvas.drawText("在此手写汉字（支持连笔 · 倒笔顺容错）", cx, cy + 4f * density, hintPaint)
        } else {
            // 绘制已完成和正在书写的笔锋墨迹
            val mainInkColor = if (theme.isDark) theme.textBoost else theme.textPrimary
            val glowColor = withAlpha(theme.keyBoostStroke, if (theme.isDark) 75 else 35)
            for (st in completedInkStrokes) {
                drawCalligraphicStroke(canvas, st, mainInkColor, glowColor)
            }
            activeInkStroke?.let { drawCalligraphicStroke(canvas, it, mainInkColor, glowColor) }
        }

        // 2. 绘制右侧键与底部键
        for (btn in sideButtons) {
            drawButton(canvas, btn, pressedBtnId == btn.id, theme, use3d, keyAlpha)
        }
        for (btn in bottomButtons) {
            drawButton(canvas, btn, pressedBtnId == btn.id, theme, use3d, keyAlpha)
        }
    }

    private fun drawCalligraphicStroke(
        canvas: Canvas,
        samples: List<InkSample>,
        mainColor: Int,
        glowColor: Int
    ) {
        if (samples.isEmpty()) return
        if (samples.size == 1) {
            inkPaint.color = mainColor
            inkPaint.style = Paint.Style.FILL
            canvas.drawCircle(samples[0].x, samples[0].y, samples[0].widthPx * 0.55f, inkPaint)
            inkPaint.style = Paint.Style.STROKE
            return
        }
        inkGlowPaint.color = glowColor
        inkPaint.color = mainColor
        for (i in 1 until samples.size) {
            val a = samples[i - 1]
            val b = samples[i]
            val w = (a.widthPx + b.widthPx) * 0.5f
            inkGlowPaint.strokeWidth = w + 3.2f * density
            canvas.drawLine(a.x, a.y, b.x, b.y, inkGlowPaint)
            inkPaint.strokeWidth = w
            canvas.drawLine(a.x, a.y, b.x, b.y, inkPaint)
        }
    }

    private fun drawBackdrop(canvas: Canvas, theme: KeyboardTheme): Boolean {
        val bmp = CustomSkinManager.getWallpaperBitmap(customSkinPath)
        if (bmp != null) {
            CustomSkinManager.drawWallpaperBackground(canvas, width.toFloat(), height.toFloat(), bmp, theme.isDark)
            return true
        }
        if (bgPaint.shader == null) rebuildBgShader()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        return false
    }

    private fun drawButton(
        canvas: Canvas,
        btn: SideBtn,
        pressed: Boolean,
        theme: KeyboardTheme,
        use3d: Boolean,
        keyAlpha: Int
    ) {
        val r = btn.rect
        val pressDrop = if (pressed && use3d) 1.8f * density else 0f
        val bevelDepth = if (use3d) (if (pressed) 0.7f else 2.6f) * density else 1.4f * density

        bevelPaint.color = if (btn.isAccent) withAlpha(theme.accentPressedBg, keyAlpha) else withAlpha(theme.keyBevelColor, keyAlpha)
        canvas.drawRoundRect(r.left, r.top + bevelDepth, r.right, r.bottom + bevelDepth, 8f * density, 8f * density, bevelPaint)

        val fill = when {
            btn.isAccent && pressed -> theme.accentPressedBg
            btn.isAccent -> theme.accentBg
            pressed -> theme.actionPressedBg
            btn.id == ID_SPACE || btn.id.startsWith("p_") -> theme.keyBg
            else -> theme.actionKeyBg
        }
        keyFillPaint.color = withAlpha(fill, if (btn.isAccent) 245 else keyAlpha)
        canvas.drawRoundRect(r.left, r.top + pressDrop, r.right, r.bottom + pressDrop, 8f * density, 8f * density, keyFillPaint)

        textPaint.textSize = when (btn.id) {
            ID_BACKSPACE -> 18f * density
            ID_SPACE -> 12.5f * density
            else -> 13.5f * density
        }
        textPaint.color = if (btn.isAccent) Color.WHITE else theme.textPrimary
        val fm = textPaint.fontMetrics
        canvas.drawText(btn.label, r.centerX(), r.centerY() + pressDrop - (fm.ascent + fm.descent) * 0.5f, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressedBtnId = null
                val hitBtn = (sideButtons + bottomButtons).firstOrNull { it.rect.contains(x, y) }
                if (hitBtn != null) {
                    pressedBtnId = hitBtn.id
                    val role = when (hitBtn.id) {
                        ID_ENTER -> KeyFeedbackManager.KeyRole.ENTER
                        ID_SPACE -> KeyFeedbackManager.KeyRole.SPACE
                        ID_BACKSPACE -> KeyFeedbackManager.KeyRole.BACKSPACE
                        else -> KeyFeedbackManager.KeyRole.NORMAL
                    }
                    feedbackManager?.trigger(vibrationProfile, soundProfile, soundVolumePercent, role)
                    invalidate()
                    return true
                }

                if (padRect.contains(x, y)) {
                    val now = System.currentTimeMillis()
                    lastTouchX = x
                    lastTouchY = y
                    lastTouchTimeMs = now
                    lastStrokeWidth = 5.6f * density
                    activeInkStroke = ArrayList<InkSample>(32).apply { add(InkSample(x, y, lastStrokeWidth)) }
                    activeModelStroke = ArrayList<StrokePoint>(32).apply { add(StrokePoint(x, y)) }
                    // 落笔轻微触感反馈
                    feedbackManager?.performVibration(vibrationProfile, KeyFeedbackManager.KeyRole.LIGHT_TICK)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val ink = activeInkStroke
                val model = activeModelStroke
                if (ink != null && model != null) {
                    val cx = x.coerceIn(padRect.left + 3f * density, padRect.right - 3f * density)
                    val cy = y.coerceIn(padRect.top + 3f * density, padRect.bottom - 3f * density)
                    val dist = hypot(cx - lastTouchX, cy - lastTouchY)
                    if (dist >= 2.2f * density) {
                        val now = System.currentTimeMillis()
                        val dt = (now - lastTouchTimeMs).coerceAtLeast(4L).toFloat()
                        val velocity = dist / dt // px per ms
                        // 速度越快笔锋越细，慢写顿笔更饱满
                        val targetW = (6.4f - velocity * 1.65f).coerceIn(2.6f, 6.8f) * density
                        lastStrokeWidth = lastStrokeWidth * 0.65f + targetW * 0.35f
                        ink.add(InkSample(cx, cy, lastStrokeWidth))
                        model.add(StrokePoint(cx, cy))
                        lastTouchX = cx
                        lastTouchY = cy
                        lastTouchTimeMs = now
                        invalidate()
                    }
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                val bid = pressedBtnId
                pressedBtnId = null
                if (bid != null) {
                    handleButtonAction(bid)
                    invalidate()
                    return true
                }
                val ink = activeInkStroke
                val model = activeModelStroke
                activeInkStroke = null
                activeModelStroke = null
                if (ink != null && model != null && model.isNotEmpty()) {
                    completedInkStrokes.add(ink)
                    completedModelStrokes.add(model)
                    invalidate()
                    listener?.onHandwritingStrokesUpdated(completedModelStrokes.toList())
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedBtnId = null
                activeInkStroke = null
                activeModelStroke = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleButtonAction(bid: String) {
        when (bid) {
            ID_BACKSPACE -> {
                if (!undoLastStroke()) {
                    listener?.onHandwritingBackspaceWhenEmpty()
                }
            }
            ID_CLEAR -> clearCanvas(notifyEmpty = true)
            ID_TO_T9 -> listener?.onHandwritingSwitchToT9()
            ID_TO_QWERTY -> listener?.onHandwritingSwitchToQwerty()
            ID_SPACE -> listener?.onHandwritingCommitTopOrSpace()
            ID_ENTER -> listener?.onHandwritingCommitTopOrEnter()
            "p_comma" -> listener?.onHandwritingSymbolPressed("，")
            "p_period" -> listener?.onHandwritingSymbolPressed("。")
            "p_q" -> listener?.onHandwritingSymbolPressed("？")
            "p_ex" -> listener?.onHandwritingSymbolPressed("！")
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    companion object {
        private const val ID_BACKSPACE = "hw_bs"
        private const val ID_CLEAR = "hw_clear"
        private const val ID_TO_T9 = "hw_to_t9"
        private const val ID_TO_QWERTY = "hw_to_qwerty"
        private const val ID_SPACE = "hw_space"
        private const val ID_ENTER = "hw_enter"
    }
}
