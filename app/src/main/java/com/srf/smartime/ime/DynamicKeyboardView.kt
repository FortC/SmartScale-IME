package com.srf.smartime.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.srf.engine.keyboard.DynamicLayoutEngine
import com.srf.engine.keyboard.LetterKeyState
import com.srf.engine.keyboard.ScaleMode
import com.srf.engine.lexicon.UserHistoryStore
import com.srf.smartime.prefs.CustomSkinManager
import com.srf.smartime.prefs.KeyboardTheme
import com.srf.smartime.prefs.MechanicalSoundProfile
import com.srf.smartime.prefs.OneHandMode
import com.srf.smartime.prefs.VibrationProfile
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 鸿蒙丝滑物理动效 × 讯飞精工自定义 Canvas 动态缩放 26 键键盘视图：
 * - 二阶物理弹簧动态键位缩放（自然微弹性舒展，静止立即停帧 0 耗电）
 * - 逐键物理微压回弹（按下 0.915x，抬指弹性回弹至 1.03x → 1.00x）
 * - 零 GC 对象池柔光水波纹（在圆角键帽内绽放扩散，240ms 三次缓出）
 * - 悬浮水滴气泡弹簧弹出 + 75ms 顺滑淡出尾迹 + 上滑副标脉冲变色
 * - 高概率放大键底部动态流光能量条 + 空格键滑移光标随指柔光光球
 */
class DynamicKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface KeyboardActionListener {
        fun onLetterPressed(letter: Char, shifted: Boolean, usedBayesianFix: Boolean)
        fun onSymbolPressed(text: String)
        fun onBackspace()
        fun onClearComposing()
        fun onSpace()
        fun onMoveCursor(delta: Int)
        fun onEnter()
        fun onToggleLanguage()
        fun onOpenStickers()
        fun onOneHandModeChanged(mode: OneHandMode)
    }

    private enum class KeyboardLayer { LETTERS, SYMBOLS }

    private data class ActionKey(
        val id: String,
        var label: String,
        val rect: RectF = RectF(),
        val isAccent: Boolean = false,
        var pressScale: Float = 1f,
        var pressVel: Float = 0f
    )

    /** 零 GC 复用柔光水波纹槽位 */
    private class RippleSlot {
        var active = false
        var cx = 0f
        var cy = 0f
        var maxRadius = 0f
        var clipLeft = 0f
        var clipTop = 0f
        var clipRight = 0f
        var clipBottom = 0f
        var progress = 0f // 0..1
        var color = Color.parseColor("#3B82F6")
    }

    val layoutEngine = DynamicLayoutEngine()
    var listener: KeyboardActionListener? = null
    var userHistoryStore: UserHistoryStore? = null
    var feedbackManager: KeyFeedbackManager? = null

    var isEnglishMode: Boolean = false
        set(value) {
            field = value
            updateBottomLabels()
            invalidate()
        }

    var isShifted: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var vibrationProfile: VibrationProfile = VibrationProfile.CRISP
    var soundProfile: MechanicalSoundProfile = MechanicalSoundProfile.MAHJONG_THOCK
    var soundVolumePercent: Int = 72
    var mechanicalKeycap3d: Boolean = true
    var customSkinPath: String = ""
    var customSkinKeyAlphaPercent: Int = 76
    var showProbGlow: Boolean = true
    var enableSmoothMotion: Boolean = true
    var showHitboxDebug: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var keyboardTheme: KeyboardTheme = KeyboardTheme.LIGHT_BLUE
        set(value) {
            field = value
            bgPaint.color = value.kbBg
            rebuildBgShader()
            invalidate()
        }

    var oneHandMode: OneHandMode = OneHandMode.NORMAL
        set(value) {
            if (field != value) {
                field = value
                if (width > 0 && height > 0) {
                    recomputeGeometry(width, height)
                }
                invalidate()
            }
        }

    var enterLabel: String = "发送"
        set(value) {
            field = value
            actionKeys.firstOrNull { it.id == ID_ENTER }?.label = value
            invalidate()
        }

    private var currentLayer = KeyboardLayer.LETTERS
    private var currentProbs: FloatArray = FloatArray(26) { 1f / 26f }

    private var pressedLetter: LetterKeyState? = null
    private var pressedActionId: String? = null
    private var pressedSymbolIndex: Int = -1
    private var lastBayesianNotice: String = ""
    private var lastBayesianNoticeUntil: Long = 0L

    // 逐键物理微压回弹状态（26 字母键）
    private val keyPressScale = FloatArray(26) { 1f }
    private val keyPressVel = FloatArray(26)

    // 零 GC 水波纹对象池（最多 6 个并发波纹）
    private val ripplePool = Array(6) { RippleSlot() }
    private var rippleCursor = 0

    // 悬浮水滴气泡弹性弹出/淡出尾迹状态
    private var popupKey: LetterKeyState? = null
    private var popupTextCached: String = ""
    private var popupIsSwipeSub: Boolean = false
    private var popupAlpha: Float = 0f
    private var popupScale: Float = 0.7f
    private var popupScaleVel: Float = 0f
    private var popupVisibleTarget: Boolean = false

    // 能量条微光扫光相位（仅在动画过渡期平滑推进，静止时归零停帧）
    private var shimmerPhase: Float = 0f

    // 讯飞招牌「上滑输数字/符号」手势状态
    private var letterDownY: Float = 0f
    private var swipeOriginLetter: LetterKeyState? = null
    private var isSwipeUpSymbolActive: Boolean = false

    // 空格键左右滑移光标状态与流光光球位置
    private var spaceDownX: Float = 0f
    private var spaceLastStepX: Float = 0f
    private var spaceThumbX: Float = 0f
    private var isSpaceCursorSliding: Boolean = false

    private var lastFrameNs: Long = 0L
    private var isAnimating: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isRepeatingBackspace = false
    private val backspaceRepeater = object : Runnable {
        override fun run() {
            if (!isRepeatingBackspace) return
            performFeedback(KeyFeedbackManager.KeyRole.BACKSPACE)
            listener?.onBackspace()
            mainHandler.postDelayed(this, 65L)
        }
    }

    private val shiftKey = ActionKey(ID_SHIFT, "⇧")
    private val backspaceKey = ActionKey(ID_BACKSPACE, "⌫")
    private val oneHandExpandKey = ActionKey(ID_ONE_HAND_EXPAND, "全宽")
    private val oneHandFlipKey = ActionKey(ID_ONE_HAND_FLIP, "换边")
    private val actionKeys = listOf(
        ActionKey(ID_SYMBOLS, "123"),
        ActionKey(ID_LANG, "中/EN"),
        ActionKey(ID_STICKER, "表情"),
        ActionKey(ID_SPACE, "‹ 空格 · 双效 ›"),
        ActionKey(ID_COMMA, "，"),
        ActionKey(ID_ENTER, "发送", isAccent = true)
    )
    private val allActionKeys: List<ActionKey> = actionKeys + listOf(
        shiftKey, backspaceKey, oneHandExpandKey, oneHandFlipKey
    )

    private val symbolRowsZh = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
        listOf("，", "。", "？", "！", "、", "：", "；", "“", "”", "…"),
        listOf("+", "-", "*", "/", "=", "(", ")", "@", "￥", ".")
    )
    private val symbolRowsEn = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
        listOf(",", ".", "?", "!", "'", ":", ";", "\"", "~", "#"),
        listOf("+", "-", "*", "/", "=", "(", ")", "@", "$", "%")
    )
    private val symbolRects = ArrayList<Pair<String, RectF>>()

    private val density = resources.displayMetrics.density
    private val cornerRadius = 8.5f * density
    private val tempRect = RectF()
    private val clipRect = RectF()
    private val clipPath = Path()
    private var preferredHeightPx: Int = (248f * density).roundToInt()

    fun setPreferredHeightDp(heightDp: Int) {
        val px = (heightDp * density).roundToInt()
        if (preferredHeightPx != px) {
            preferredHeightPx = px
            requestLayout()
        }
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

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.LIGHT_BLUE.kbBg
    }
    private val keyShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A0F172A")
    }
    private val keyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
    }
    private val energyBarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val keyBoldTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        textSize = 8.5f * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val debugTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 8.2f * density
        color = Color.parseColor("#2563EB")
    }
    private val popupShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#380F172A")
    }
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        textAlign = Paint.Align.CENTER
        textSize = 25f * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val popupHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DBEAFE")
        textAlign = Paint.Align.CENTER
        textSize = 9f * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val bevelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var currentFrameHasCustomSkin: Boolean = false
    private var currentFrameKeyAlpha: Int = 255

    private fun rebuildBgShader() {
        if (height <= 0) return
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            keyboardTheme.kbBg,
            keyboardTheme.bgGradientEnd,
            Shader.TileMode.CLAMP
        )
    }

    fun updateStyleConfig(
        mode: ScaleMode,
        morphStrength: Float,
        showGlow: Boolean,
        debugHitbox: Boolean,
        vibProfile: VibrationProfile,
        mechSound: MechanicalSoundProfile,
        soundVol: Int,
        mech3d: Boolean,
        theme: KeyboardTheme,
        handMode: OneHandMode,
        smoothMotion: Boolean = true,
        skinPath: String = "",
        skinKeyAlpha: Int = 76
    ) {
        layoutEngine.scaleMode = mode
        layoutEngine.morphStrength = morphStrength.coerceIn(0f, 1f)
        showProbGlow = showGlow
        showHitboxDebug = debugHitbox
        vibrationProfile = vibProfile
        soundProfile = mechSound
        soundVolumePercent = soundVol
        mechanicalKeycap3d = mech3d
        customSkinPath = skinPath
        customSkinKeyAlphaPercent = skinKeyAlpha
        keyboardTheme = theme
        oneHandMode = handMode
        enableSmoothMotion = smoothMotion
        updateBottomLabels()
        layoutEngine.applyProbabilities(currentProbs, snapImmediately = !smoothMotion)
        if (smoothMotion) startAnimationLoop() else invalidate()
    }

    fun updatePredictions(probabilities: FloatArray, snapImmediately: Boolean = false) {
        if (probabilities.size == 26) {
            System.arraycopy(probabilities, 0, currentProbs, 0, 26)
        }
        val instant = snapImmediately || !enableSmoothMotion
        layoutEngine.applyProbabilities(currentProbs, snapImmediately = instant)
        if (instant) {
            invalidate()
        } else {
            shimmerPhase = 0f
            startAnimationLoop()
        }
    }

    private fun spawnRipple(x: Float, y: Float, l: Float, t: Float, r: Float, b: Float, accent: Boolean = false) {
        if (!enableSmoothMotion) return
        val slot = ripplePool[rippleCursor]
        rippleCursor = (rippleCursor + 1) % ripplePool.size
        slot.active = true
        slot.cx = x.coerceIn(l, r)
        slot.cy = y.coerceIn(t, b)
        slot.clipLeft = l
        slot.clipTop = t
        slot.clipRight = r
        slot.clipBottom = b
        slot.maxRadius = maxOf(r - l, b - t) * 1.15f
        slot.progress = 0f
        slot.color = if (accent) Color.WHITE else keyboardTheme.keyBoostStroke
        startAnimationLoop()
    }

    private fun updateBottomLabels() {
        actionKeys.firstOrNull { it.id == ID_LANG }?.label = if (isEnglishMode) "EN/中" else "中/EN"
        actionKeys.firstOrNull { it.id == ID_COMMA }?.label = if (isEnglishMode) "," else "，"
        actionKeys.firstOrNull { it.id == ID_SYMBOLS }?.label =
            if (currentLayer == KeyboardLayer.LETTERS) "123" else "ABC"
        val modeTag = when (layoutEngine.scaleMode) {
            ScaleMode.HYBRID_HITBOX -> "双效"
            ScaleMode.ELASTIC_MORPH -> "大变形"
            ScaleMode.SUBTLE_HEATMAP -> "热区"
        }
        actionKeys.firstOrNull { it.id == ID_SPACE }?.label = when {
            isSpaceCursorSliding -> "‹‹ 滑动移光标 ››"
            isEnglishMode -> "‹ Space · $modeTag ›"
            else -> "‹ 空格 · $modeTag ›"
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        rebuildBgShader()
        recomputeGeometry(w, h)
    }

    private fun recomputeGeometry(w: Int, h: Int) {
        val padX = 4.5f * density
        val padTop = 7f * density
        val padBottom = 6f * density
        val gapX = 4f * density
        val gapY = 6.5f * density

        val totalUsableH = h - padTop - padBottom
        val bottomRowH = totalUsableH * 0.225f
        val letterAreaH = totalUsableH - bottomRowH - gapY

        val kbLeft: Float
        val kbWidth: Float
        when (oneHandMode) {
            OneHandMode.NORMAL -> {
                kbLeft = padX
                kbWidth = w - padX * 2f
                oneHandExpandKey.rect.setEmpty()
                oneHandFlipKey.rect.setEmpty()
            }
            OneHandMode.RIGHT -> {
                val sideW = w * 0.165f
                kbLeft = sideW + padX
                kbWidth = w - sideW - padX * 2f
                val btnL = padX
                val btnR = sideW - padX * 0.5f
                val midY = padTop + totalUsableH * 0.5f
                oneHandExpandKey.rect.set(btnL, padTop + 18f * density, btnR, midY - 6f * density)
                oneHandFlipKey.rect.set(btnL, midY + 6f * density, btnR, h - padBottom - 18f * density)
            }
            OneHandMode.LEFT -> {
                val sideW = w * 0.165f
                kbLeft = padX
                kbWidth = w - sideW - padX * 2f
                val btnL = w - sideW + padX * 0.5f
                val btnR = w - padX
                val midY = padTop + totalUsableH * 0.5f
                oneHandExpandKey.rect.set(btnL, padTop + 18f * density, btnR, midY - 6f * density)
                oneHandFlipKey.rect.set(btnL, midY + 6f * density, btnR, h - padBottom - 18f * density)
            }
        }

        layoutEngine.configureBounds(
            left = kbLeft,
            top = padTop,
            width = kbWidth,
            height = letterAreaH,
            gapX = gapX,
            gapY = gapY
        )
        layoutEngine.applyProbabilities(currentProbs, snapImmediately = true)

        val leftB = layoutEngine.getRow2LeftActionBounds()
        shiftKey.rect.set(leftB[0], leftB[1], leftB[2], leftB[3])
        val rightB = layoutEngine.getRow2RightActionBounds()
        backspaceKey.rect.set(rightB[0], rightB[1], rightB[2], rightB[3])

        val bottomTop = padTop + letterAreaH + gapY
        val bottomBottom = bottomTop + bottomRowH
        val weights = floatArrayOf(1.22f, 1.32f, 1.22f, 3.44f, 1.02f, 1.78f)
        val totalW = kbWidth - gapX * (weights.size - 1)
        val weightSum = weights.sum()
        var curX = kbLeft
        actionKeys.forEachIndexed { idx, key ->
            val kw = totalW * (weights[idx] / weightSum)
            key.rect.set(curX, bottomTop, curX + kw, bottomBottom)
            curX += kw + gapX
        }

        rebuildSymbolRects(kbLeft, padTop, kbWidth, letterAreaH, gapX, gapY)
        updateBottomLabels()
    }

    private fun rebuildSymbolRects(
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        gapX: Float,
        gapY: Float
    ) {
        symbolRects.clear()
        val rows = if (isEnglishMode) symbolRowsEn else symbolRowsZh
        val rowH = (height - gapY * 2f) / 3f
        rows.forEachIndexed { r, items ->
            val n = items.size
            val cellW = (width - gapX * (n - 1)) / n
            val rTop = top + r * (rowH + gapY)
            items.forEachIndexed { c, sym ->
                val l = left + c * (cellW + gapX)
                symbolRects.add(sym to RectF(l, rTop, l + cellW, rTop + rowH))
            }
        }
    }

    private fun startAnimationLoop() {
        if (!isAnimating) {
            isAnimating = true
            lastFrameNs = System.nanoTime()
            postInvalidateOnAnimation()
        }
    }

    /** 推进全链路物理动画（二阶弹簧键位 + 逐键微压回弹 + 水波纹 + 水滴气泡 + 能量扫光） */
    private fun stepAllEffects(dt: Float): Boolean {
        var needMore = layoutEngine.stepAnimation(dt)

        if (!enableSmoothMotion) {
            keyPressScale.fill(1f)
            keyPressVel.fill(0f)
            for (ak in allActionKeys) {
                ak.pressScale = 1f
                ak.pressVel = 0f
            }
            for (slot in ripplePool) slot.active = false
            popupAlpha = if (popupVisibleTarget) 1f else 0f
            popupScale = 1f
            return needMore
        }

        // 1. 逐键微压与弹性回弹物理弹簧
        val pressStiff = 820f
        val pressDamp = 36f
        val activeLetterIdx = pressedLetter?.let { it.letter - 'a' } ?: -1
        for (i in 0 until 26) {
            val target = if (i == activeLetterIdx) 0.915f else 1.0f
            val err = target - keyPressScale[i]
            if (abs(err) < 0.002f && abs(keyPressVel[i]) < 0.02f) {
                keyPressScale[i] = target
                keyPressVel[i] = 0f
            } else {
                keyPressVel[i] += (pressStiff * err - pressDamp * keyPressVel[i]) * dt
                keyPressScale[i] = (keyPressScale[i] + keyPressVel[i] * dt).coerceIn(0.84f, 1.08f)
                needMore = true
            }
        }

        // 2. 功能键按压回弹
        for (ak in allActionKeys) {
            val target = if (pressedActionId == ak.id) 0.93f else 1.0f
            val err = target - ak.pressScale
            if (abs(err) < 0.002f && abs(ak.pressVel) < 0.02f) {
                ak.pressScale = target
                ak.pressVel = 0f
            } else {
                ak.pressVel += (pressStiff * err - pressDamp * ak.pressVel) * dt
                ak.pressScale = (ak.pressScale + ak.pressVel * dt).coerceIn(0.86f, 1.06f)
                needMore = true
            }
        }

        // 3. 柔光水波纹扩散（240ms 完成）
        for (slot in ripplePool) {
            if (!slot.active) continue
            slot.progress += dt / 0.24f
            if (slot.progress >= 1f) {
                slot.active = false
            } else {
                needMore = true
            }
        }

        // 4. 悬浮水滴气泡弹性弹出 + 75ms 顺滑淡出尾迹
        if (popupVisibleTarget) {
            val targetA = 1f
            val targetS = 1f
            popupAlpha = (popupAlpha + dt / 0.065f).coerceAtMost(targetA)
            val errS = targetS - popupScale
            if (abs(errS) > 0.004f || abs(popupScaleVel) > 0.03f || popupAlpha < 0.99f) {
                popupScaleVel += (960f * errS - 38f * popupScaleVel) * dt
                popupScale = (popupScale + popupScaleVel * dt).coerceIn(0.60f, 1.18f)
                needMore = true
            } else {
                popupScale = 1f
                popupScaleVel = 0f
            }
        } else if (popupAlpha > 0f) {
            popupAlpha = (popupAlpha - dt / 0.085f).coerceAtLeast(0f)
            popupScale = (popupScale - dt * 1.4f).coerceAtLeast(0.82f)
            if (popupAlpha > 0f) {
                needMore = true
            } else {
                popupKey = null
            }
        }

        // 5. 高概率能量微光扫光（过渡后完成一次优雅流光即静止）
        if (shimmerPhase < 1f) {
            shimmerPhase = (shimmerPhase + dt / 0.42f).coerceAtMost(1f)
            if (shimmerPhase < 1f) needMore = true
        }

        return needMore
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val theme = keyboardTheme
        val customBmp = CustomSkinManager.getWallpaperBitmap(customSkinPath)
        if (customBmp != null) {
            CustomSkinManager.drawWallpaperBackground(canvas, width.toFloat(), height.toFloat(), customBmp, theme.isDark)
            currentFrameHasCustomSkin = true
            currentFrameKeyAlpha = (customSkinKeyAlphaPercent * 255 / 100).coerceIn(90, 245)
        } else {
            currentFrameHasCustomSkin = false
            currentFrameKeyAlpha = 255
            if (bgPaint.shader == null) rebuildBgShader()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        }

        if (isAnimating) {
            val now = System.nanoTime()
            val dt = ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.025f)
            lastFrameNs = now
            val needMore = stepAllEffects(dt)
            if (needMore) {
                postInvalidateOnAnimation()
            } else {
                isAnimating = false
            }
        }

        if (currentLayer == KeyboardLayer.LETTERS) {
            drawLetterLayer(canvas, theme)
        } else {
            drawSymbolLayer(canvas, theme)
        }

        for (ak in actionKeys) {
            drawActionKey(canvas, ak, pressed = (pressedActionId == ak.id), theme = theme)
        }

        if (oneHandMode != OneHandMode.NORMAL) {
            drawActionKey(canvas, oneHandExpandKey, pressed = (pressedActionId == ID_ONE_HAND_EXPAND), theme = theme)
            drawActionKey(canvas, oneHandFlipKey, pressed = (pressedActionId == ID_ONE_HAND_FLIP), theme = theme)
        }

        // 绘制所有活跃柔光水波纹（严格裁切在对应键帽圆角内）
        drawActiveRipples(canvas)

        // 绘制弹性悬浮水滴气泡
        if (popupAlpha > 0.01f && popupKey != null) {
            drawKeyPopup(canvas, popupKey!!, theme)
        }

        if (showHitboxDebug && System.currentTimeMillis() < lastBayesianNoticeUntil && lastBayesianNotice.isNotEmpty()) {
            val noticePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC1D4ED8")
            }
            val textW = debugTextPaint.measureText(lastBayesianNotice) + 18f * density
            val cx = width * 0.5f
            tempRect.set(cx - textW * 0.5f, 3f * density, cx + textW * 0.5f, 20f * density)
            canvas.drawRoundRect(tempRect, 8f * density, 8f * density, noticePaint)
            val whiteDebug = Paint(debugTextPaint).apply { color = Color.WHITE }
            canvas.drawText(lastBayesianNotice, cx, 14.5f * density, whiteDebug)
        }
    }

    private fun drawActiveRipples(canvas: Canvas) {
        if (!enableSmoothMotion) return
        for (slot in ripplePool) {
            if (!slot.active) continue
            val t = slot.progress.coerceIn(0f, 1f)
            // 三次缓出：起势快、尾韵丝滑消散
            val inv = 1f - t
            val eased = 1f - inv * inv * inv
            val radius = slot.maxRadius * (0.16f + 0.84f * eased)
            val alpha = ((1f - t) * (1f - t) * 88f).roundToInt().coerceIn(0, 100)
            if (alpha <= 1) continue

            clipRect.set(slot.clipLeft, slot.clipTop, slot.clipRight, slot.clipBottom)
            clipPath.reset()
            clipPath.addRoundRect(clipRect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)
            ripplePaint.color = Color.argb(
                alpha,
                Color.red(slot.color),
                Color.green(slot.color),
                Color.blue(slot.color)
            )
            canvas.drawCircle(slot.cx, slot.cy, radius, ripplePaint)
            canvas.restore()
        }
    }

    private fun drawLetterLayer(canvas: Canvas, theme: KeyboardTheme) {
        val sortedKeys = layoutEngine.keys.sortedBy { it.visualBoost }
        for (k in sortedKeys) {
            val idx = k.letter - 'a'
            val isPressed = (pressedLetter?.letter == k.letter)
            val boost = k.visualBoost
            val pScale = if (enableSmoothMotion) keyPressScale[idx] else 1f

            val use3d = mechanicalKeycap3d || theme.isMechanical
            val pressDrop = if (isPressed && use3d) 2.0f * density else 0f
            val bevelDepth = if (use3d) (if (isPressed) 0.7f else 2.8f) * density else 1.8f * density
            val keyAlpha = currentFrameKeyAlpha

            tempRect.set(k.curLeft, k.curTop, k.curRight, k.curBottom)

            val needScaleCanvas = abs(pScale - 1f) > 0.002f
            if (needScaleCanvas) {
                canvas.save()
                canvas.scale(pScale, pScale, tempRect.centerX(), tempRect.centerY())
            }

            if (use3d || !theme.isDark) {
                bevelPaint.color = withAlpha(
                    if (use3d) theme.keyBevelColor else Color.parseColor("#2A0F172A"),
                    if (use3d) keyAlpha else 42
                )
                canvas.drawRoundRect(
                    tempRect.left + 0.3f * density,
                    tempRect.top + bevelDepth,
                    tempRect.right - 0.3f * density,
                    tempRect.bottom + bevelDepth,
                    cornerRadius,
                    cornerRadius,
                    bevelPaint
                )
            }

            if (pressDrop != 0f) {
                tempRect.offset(0f, pressDrop)
            }

            val rawFill = when {
                isPressed -> theme.keyPressedBg
                showProbGlow && boost > 0.20f -> blendColor(
                    theme.keyBg,
                    theme.keyBoostBg,
                    ((boost - 0.18f) / 0.82f).coerceIn(0f, 1f)
                )
                boost < -0.35f -> theme.keyMutedBg
                else -> theme.keyBg
            }
            keyFillPaint.color = withAlpha(rawFill, keyAlpha)
            canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, keyFillPaint)

            if (theme.isMechanical && !isPressed && !(showProbGlow && boost > 0.26f)) {
                keyStrokePaint.color = theme.keyBorderColor
                canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, keyStrokePaint)
            }

            // 高概率联想键柔光描边 + 底部流光能量条
            if (showProbGlow && boost > 0.26f && !isPressed) {
                val strengthRatio = ((boost - 0.24f) / 0.76f).coerceIn(0f, 1f)
                val alpha = (strengthRatio * 185f).roundToInt().coerceIn(35, 200)
                keyStrokePaint.color = Color.argb(
                    alpha,
                    Color.red(theme.keyBoostStroke),
                    Color.green(theme.keyBoostStroke),
                    Color.blue(theme.keyBoostStroke)
                )
                canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, keyStrokePaint)

                val barW = (tempRect.width() * (0.28f + 0.38f * strengthRatio))
                    .coerceAtMost(tempRect.width() - 8f * density)
                val barH = 2.5f * density
                val barCx = tempRect.centerX()
                val barLeft = barCx - barW * 0.5f
                val barBottom = tempRect.bottom - 2.6f * density
                energyBarPaint.color = Color.argb(
                    (115 + strengthRatio * 130).roundToInt().coerceIn(95, 245),
                    Color.red(theme.keyBoostStroke),
                    Color.green(theme.keyBoostStroke),
                    Color.blue(theme.keyBoostStroke)
                )
                canvas.drawRoundRect(
                    barLeft,
                    barBottom - barH,
                    barLeft + barW,
                    barBottom,
                    barH * 0.5f,
                    barH * 0.5f,
                    energyBarPaint
                )

                // 鸿蒙细腻流光高光点（在放大过渡期轻柔划过能量条）
                if (enableSmoothMotion && shimmerPhase < 0.98f && strengthRatio > 0.45f) {
                    val glintX = barLeft + barW * shimmerPhase
                    val glintAlpha = ((1f - abs(shimmerPhase - 0.5f) * 2f) * 200f).roundToInt().coerceIn(0, 210)
                    shimmerPaint.color = Color.argb(glintAlpha, 255, 255, 255)
                    canvas.drawCircle(glintX, barBottom - barH * 0.5f, barH * 1.15f, shimmerPaint)
                }
            }

            // 右上角数字/符号副标
            val sub = SWIPE_UP_SUBLABELS[k.letter]
            if (sub != null && k.curWidth >= 24f * density) {
                val subAlpha = if (boost < -0.35f) 105 else 165
                subLabelPaint.color = Color.argb(
                    subAlpha,
                    Color.red(theme.textMuted),
                    Color.green(theme.textMuted),
                    Color.blue(theme.textMuted)
                )
                canvas.drawText(
                    sub,
                    tempRect.right - 3.6f * density,
                    tempRect.top + 10.5f * density,
                    subLabelPaint
                )
            }

            // 主字母
            val baseSp = 18.2f * density
            val scaleFactor = (1f + boost * 0.22f).coerceIn(0.76f, 1.28f)
            val textPaint = if (boost > 0.28f) keyBoldTextPaint else keyTextPaint
            textPaint.textSize = (baseSp * scaleFactor).coerceAtMost(k.curWidth * 0.66f)
            textPaint.color = when {
                boost > 0.30f -> theme.textBoost
                boost < -0.45f -> theme.textMuted
                else -> theme.textPrimary
            }

            val label = if (isEnglishMode && isShifted) {
                k.letter.uppercaseChar().toString()
            } else {
                k.letter.toString()
            }
            val fm = textPaint.fontMetrics
            val textY = tempRect.centerY() + 1.8f * density - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(label, tempRect.centerX(), textY, textPaint)

            if (showHitboxDebug && k.probability >= 0.03f) {
                debugTextPaint.color = theme.textBoost
                val pct = "${(k.probability * 100f).roundToInt()}%"
                canvas.drawText(pct, tempRect.centerX(), tempRect.bottom - 5.5f * density, debugTextPaint)
            }

            if (needScaleCanvas) {
                canvas.restore()
            }
        }

        shiftKey.label = if (isShifted) "⬆" else "⇧"
        drawActionKey(canvas, shiftKey, pressed = (pressedActionId == ID_SHIFT || isShifted), theme = theme)
        drawActionKey(canvas, backspaceKey, pressed = (pressedActionId == ID_BACKSPACE), theme = theme)
    }

    private fun drawSymbolLayer(canvas: Canvas, theme: KeyboardTheme) {
        symbolRects.forEachIndexed { idx, (sym, rect) ->
            val pressed = (idx == pressedSymbolIndex)
            if (pressed && enableSmoothMotion) {
                canvas.save()
                canvas.scale(0.92f, 0.92f, rect.centerX(), rect.centerY())
            }
            if (!theme.isDark) {
                canvas.drawRoundRect(
                    rect.left,
                    rect.top + 1.6f * density,
                    rect.right,
                    rect.bottom + 1.6f * density,
                    cornerRadius,
                    cornerRadius,
                    keyShadowPaint
                )
            }
            keyFillPaint.color = if (pressed) theme.keyPressedBg else theme.keyBg
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, keyFillPaint)

            keyTextPaint.textSize = 17.5f * density
            keyTextPaint.color = theme.textPrimary
            val fm = keyTextPaint.fontMetrics
            val ty = rect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(sym, rect.centerX(), ty, keyTextPaint)

            if (pressed && enableSmoothMotion) {
                canvas.restore()
            }
        }
    }

    private fun drawActionKey(canvas: Canvas, ak: ActionKey, pressed: Boolean, theme: KeyboardTheme) {
        val r = ak.rect
        if (r.isEmpty) return

        val pScale = if (enableSmoothMotion) ak.pressScale else 1f
        val needScale = abs(pScale - 1f) > 0.002f
        if (needScale) {
            canvas.save()
            canvas.scale(pScale, pScale, r.centerX(), r.centerY())
        }

        val use3d = mechanicalKeycap3d || theme.isMechanical
        val pressDrop = if (pressed && use3d) 1.9f * density else 0f
        val bevelDepth = if (use3d) (if (pressed) 0.7f else 2.8f) * density else 1.6f * density
        val keyAlpha = if (ak.isAccent) 245 else currentFrameKeyAlpha

        if (use3d || !theme.isDark) {
            bevelPaint.color = withAlpha(
                if (ak.isAccent) theme.accentPressedBg else if (use3d) theme.keyBevelColor else Color.parseColor("#2A0F172A"),
                if (use3d) keyAlpha else 42
            )
            canvas.drawRoundRect(
                r.left,
                r.top + bevelDepth,
                r.right,
                r.bottom + bevelDepth,
                cornerRadius,
                cornerRadius,
                bevelPaint
            )
        }
        val rawFill = when {
            ak.isAccent && pressed -> theme.accentPressedBg
            ak.isAccent -> theme.accentBg
            ak.id == ID_SPACE && (pressed || isSpaceCursorSliding) -> theme.keyPressedBg
            ak.id == ID_SPACE -> theme.keyBg
            pressed -> theme.actionPressedBg
            else -> theme.actionKeyBg
        }
        keyFillPaint.color = withAlpha(rawFill, keyAlpha)
        tempRect.set(r.left, r.top + pressDrop, r.right, r.bottom + pressDrop)
        canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, keyFillPaint)
        if (theme.isMechanical && !ak.isAccent && !pressed) {
            keyStrokePaint.color = theme.keyBorderColor
            canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, keyStrokePaint)
        }

        // 空格键左右滑移光标时的随指柔光光球轨迹
        if (ak.id == ID_SPACE && isSpaceCursorSliding && enableSmoothMotion) {
            val orbX = spaceThumbX.coerceIn(r.left + 14f * density, r.right - 14f * density)
            val orbR = r.height() * 0.44f
            shimmerPaint.color = Color.argb(
                70,
                Color.red(theme.keyBoostStroke),
                Color.green(theme.keyBoostStroke),
                Color.blue(theme.keyBoostStroke)
            )
            canvas.drawCircle(orbX, r.centerY(), orbR, shimmerPaint)
            shimmerPaint.color = Color.argb(
                140,
                Color.red(theme.keyBoostStroke),
                Color.green(theme.keyBoostStroke),
                Color.blue(theme.keyBoostStroke)
            )
            canvas.drawCircle(orbX, r.centerY(), orbR * 0.45f, shimmerPaint)
        }

        val paint = if (ak.isAccent || (isSpaceCursorSliding && ak.id == ID_SPACE)) keyBoldTextPaint else keyTextPaint
        paint.textSize = when (ak.id) {
            ID_SPACE -> 12f * density
            ID_SHIFT, ID_BACKSPACE -> 17.5f * density
            ID_ONE_HAND_EXPAND, ID_ONE_HAND_FLIP -> 12f * density
            else -> 13f * density
        }
        paint.color = when {
            ak.isAccent -> Color.WHITE
            ak.id == ID_SPACE && isSpaceCursorSliding -> theme.textBoost
            ak.id == ID_SPACE -> theme.textMuted
            else -> theme.textPrimary
        }
        val fm = paint.fontMetrics
        val ty = tempRect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(ak.label, tempRect.centerX(), ty, paint)

        if (needScale) {
            canvas.restore()
        }
    }

    private fun drawKeyPopup(canvas: Canvas, key: LetterKeyState, theme: KeyboardTheme) {
        val alphaInt = (popupAlpha * 255f).roundToInt().coerceIn(0, 255)
        val popW = maxOf(key.curWidth * 1.32f, 48f * density)
        val popH = 54f * density
        val cx = key.curCenterX.coerceIn(popW * 0.5f + 4f * density, width - popW * 0.5f - 4f * density)
        val riseOffset = (1f - popupAlpha) * 8f * density
        val bottom = (key.curTop - 7f * density + riseOffset).coerceAtLeast(popH + 3f * density)
        tempRect.set(cx - popW * 0.5f, bottom - popH, cx + popW * 0.5f, bottom)

        canvas.save()
        canvas.scale(popupScale, popupScale, tempRect.centerX(), tempRect.bottom)

        popupShadowPaint.alpha = (alphaInt * 0.22f).roundToInt()
        canvas.drawRoundRect(
            tempRect.left,
            tempRect.top + 3.5f * density,
            tempRect.right,
            tempRect.bottom + 3.5f * density,
            13f * density,
            13f * density,
            popupShadowPaint
        )

        if (popupIsSwipeSub) {
            popupPaint.color = theme.accentBg
            popupPaint.alpha = alphaInt
            canvas.drawRoundRect(tempRect, 13f * density, 13f * density, popupPaint)
            popupTextPaint.color = Color.WHITE
            popupTextPaint.alpha = alphaInt
            val fm = popupTextPaint.fontMetrics
            val ty = tempRect.centerY() + 3f * density - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(popupTextCached, tempRect.centerX(), ty, popupTextPaint)
            popupHintPaint.alpha = alphaInt
            canvas.drawText("↑ 上滑副标", tempRect.centerX(), tempRect.top + 11f * density, popupHintPaint)
        } else {
            popupPaint.color = if (theme.isDark) Color.parseColor("#1E293B") else Color.WHITE
            popupPaint.alpha = alphaInt
            canvas.drawRoundRect(tempRect, 13f * density, 13f * density, popupPaint)
            keyStrokePaint.color = theme.keyBoostStroke
            keyStrokePaint.alpha = (alphaInt * 0.85f).roundToInt()
            canvas.drawRoundRect(tempRect, 13f * density, 13f * density, keyStrokePaint)
            popupTextPaint.color = theme.textBoost
            popupTextPaint.alpha = alphaInt
            val fm = popupTextPaint.fontMetrics
            val ty = tempRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(popupTextCached, tempRect.centerX(), ty, popupTextPaint)
        }
        canvas.restore()
    }

    private fun activatePopupForKey(key: LetterKeyState, swipeSub: Boolean) {
        val text = if (swipeSub) {
            SWIPE_UP_SUBLABELS[key.letter] ?: key.letter.toString()
        } else if (isEnglishMode && isShifted) {
            key.letter.uppercaseChar().toString()
        } else {
            key.letter.toString()
        }
        val switchedMode = (popupIsSwipeSub != swipeSub)
        popupKey = key
        popupTextCached = text
        popupIsSwipeSub = swipeSub
        popupVisibleTarget = true
        if (popupAlpha < 0.2f) {
            popupScale = 0.72f
            popupScaleVel = 5.5f
        } else if (switchedMode) {
            // 上滑切换到副标时触发一次清脆脉冲弹性反馈
            popupScale = 1.14f
            popupScaleVel = 1.5f
        }
        startAnimationLoop()
    }

    private fun dismissPopupSmooth() {
        popupVisibleTarget = false
        startAnimationLoop()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handleTouchDown(x, y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                handleTouchMove(x, y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                handleTouchUp(x, y)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                stopBackspaceRepeat()
                isSpaceCursorSliding = false
                isSwipeUpSymbolActive = false
                swipeOriginLetter = null
                pressedLetter = null
                pressedActionId = null
                pressedSymbolIndex = -1
                dismissPopupSmooth()
                updateBottomLabels()
                startAnimationLoop()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleTouchDown(x: Float, y: Float) {
        stopBackspaceRepeat()
        isSpaceCursorSliding = false
        isSwipeUpSymbolActive = false
        swipeOriginLetter = null
        pressedLetter = null
        pressedActionId = null
        pressedSymbolIndex = -1

        if (oneHandMode != OneHandMode.NORMAL) {
            if (oneHandExpandKey.rect.contains(x, y)) {
                pressedActionId = ID_ONE_HAND_EXPAND
                spawnRipple(x, y, oneHandExpandKey.rect.left, oneHandExpandKey.rect.top, oneHandExpandKey.rect.right, oneHandExpandKey.rect.bottom)
                performHaptic()
                return
            }
            if (oneHandFlipKey.rect.contains(x, y)) {
                pressedActionId = ID_ONE_HAND_FLIP
                spawnRipple(x, y, oneHandFlipKey.rect.left, oneHandFlipKey.rect.top, oneHandFlipKey.rect.right, oneHandFlipKey.rect.bottom)
                performHaptic()
                return
            }
        }

        val bottomHit = actionKeys.firstOrNull { it.rect.contains(x, y) }
        if (bottomHit != null) {
            pressedActionId = bottomHit.id
            if (bottomHit.id == ID_SPACE) {
                spaceDownX = x
                spaceLastStepX = x
                spaceThumbX = x
            }
            spawnRipple(x, y, bottomHit.rect.left, bottomHit.rect.top, bottomHit.rect.right, bottomHit.rect.bottom, accent = bottomHit.isAccent)
            val role = when (bottomHit.id) {
                ID_SPACE -> KeyFeedbackManager.KeyRole.SPACE
                ID_ENTER -> KeyFeedbackManager.KeyRole.ENTER
                else -> KeyFeedbackManager.KeyRole.NORMAL
            }
            performFeedback(role)
            startAnimationLoop()
            return
        }

        if (currentLayer == KeyboardLayer.SYMBOLS) {
            val idx = symbolRects.indexOfFirst { it.second.contains(x, y) }
            if (idx >= 0) {
                pressedSymbolIndex = idx
                val r = symbolRects[idx].second
                spawnRipple(x, y, r.left, r.top, r.right, r.bottom)
                performHaptic()
                invalidate()
            }
            return
        }

        if (shiftKey.rect.contains(x, y)) {
            pressedActionId = ID_SHIFT
            spawnRipple(x, y, shiftKey.rect.left, shiftKey.rect.top, shiftKey.rect.right, shiftKey.rect.bottom)
            performHaptic()
            startAnimationLoop()
            return
        }
        if (backspaceKey.rect.contains(x, y)) {
            pressedActionId = ID_BACKSPACE
            spawnRipple(x, y, backspaceKey.rect.left, backspaceKey.rect.top, backspaceKey.rect.right, backspaceKey.rect.bottom)
            performHaptic()
            listener?.onBackspace()
            isRepeatingBackspace = true
            mainHandler.postDelayed(backspaceRepeater, 360L)
            startAnimationLoop()
            return
        }

        val resolved = layoutEngine.resolveTouch(x, y, currentProbs, userHistoryStore)
        if (resolved != null) {
            val k = resolved.key
            pressedLetter = k
            swipeOriginLetter = k
            letterDownY = y
            spawnRipple(x, y, k.curLeft, k.curTop, k.curRight, k.curBottom)
            activatePopupForKey(k, swipeSub = false)
            performHaptic()
        }
    }

    private fun handleTouchMove(x: Float, y: Float) {
        if (pressedActionId == ID_SPACE) {
            spaceThumbX = x
            val stepPx = 13f * density
            if (!isSpaceCursorSliding && abs(x - spaceDownX) >= 12f * density) {
                isSpaceCursorSliding = true
                spaceLastStepX = x
                updateBottomLabels()
                invalidate()
            }
            if (isSpaceCursorSliding) {
                val dx = x - spaceLastStepX
                val steps = (dx / stepPx).toInt()
                if (steps != 0) {
                    spaceLastStepX += steps * stepPx
                    performHaptic(light = true)
                    listener?.onMoveCursor(steps)
                }
                invalidate()
            }
            return
        }

        if (pressedActionId == ID_BACKSPACE && x < backspaceKey.rect.left - 34f * density) {
            stopBackspaceRepeat()
            pressedActionId = null
            listener?.onClearComposing()
            startAnimationLoop()
            return
        }

        if (currentLayer == KeyboardLayer.LETTERS && pressedActionId == null) {
            val origin = swipeOriginLetter
            if (origin != null && SWIPE_UP_SUBLABELS.containsKey(origin.letter)) {
                val upDist = letterDownY - y
                if (upDist >= 18f * density) {
                    if (!isSwipeUpSymbolActive) {
                        isSwipeUpSymbolActive = true
                        pressedLetter = origin
                        activatePopupForKey(origin, swipeSub = true)
                        performHaptic(light = true)
                    }
                    return
                } else if (isSwipeUpSymbolActive) {
                    isSwipeUpSymbolActive = false
                    activatePopupForKey(origin, swipeSub = false)
                }
            }

            if (!isSwipeUpSymbolActive) {
                val resolved = layoutEngine.resolveTouch(x, y, currentProbs, userHistoryStore)
                if (resolved != null && resolved.key.letter != pressedLetter?.letter) {
                    pressedLetter = resolved.key
                    activatePopupForKey(resolved.key, swipeSub = false)
                }
            }
        }
    }

    private fun handleTouchUp(x: Float, y: Float) {
        val actId = pressedActionId
        stopBackspaceRepeat()

        if (actId != null) {
            pressedActionId = null
            when (actId) {
                ID_SHIFT -> isShifted = !isShifted
                ID_BACKSPACE -> { }
                ID_SYMBOLS -> {
                    currentLayer = if (currentLayer == KeyboardLayer.LETTERS) {
                        KeyboardLayer.SYMBOLS
                    } else {
                        KeyboardLayer.LETTERS
                    }
                    if (width > 0 && height > 0) recomputeGeometry(width, height)
                    updateBottomLabels()
                }
                ID_LANG -> listener?.onToggleLanguage()
                ID_STICKER -> listener?.onOpenStickers()
                ID_SPACE -> {
                    val wasSliding = isSpaceCursorSliding
                    isSpaceCursorSliding = false
                    updateBottomLabels()
                    if (!wasSliding) listener?.onSpace()
                }
                ID_COMMA -> listener?.onSymbolPressed(if (isEnglishMode) "," else "，")
                ID_ENTER -> listener?.onEnter()
                ID_ONE_HAND_EXPAND -> {
                    oneHandMode = OneHandMode.NORMAL
                    listener?.onOneHandModeChanged(OneHandMode.NORMAL)
                }
                ID_ONE_HAND_FLIP -> {
                    val flipped = if (oneHandMode == OneHandMode.RIGHT) OneHandMode.LEFT else OneHandMode.RIGHT
                    oneHandMode = flipped
                    listener?.onOneHandModeChanged(flipped)
                }
            }
            startAnimationLoop()
            return
        }

        if (currentLayer == KeyboardLayer.SYMBOLS) {
            val idx = pressedSymbolIndex
            pressedSymbolIndex = -1
            if (idx in symbolRects.indices) {
                listener?.onSymbolPressed(symbolRects[idx].first)
            }
            invalidate()
            return
        }

        dismissPopupSmooth()

        if (isSwipeUpSymbolActive) {
            val sub = swipeOriginLetter?.let { SWIPE_UP_SUBLABELS[it.letter] }
            isSwipeUpSymbolActive = false
            swipeOriginLetter = null
            pressedLetter = null
            if (sub != null) {
                listener?.onSymbolPressed(sub)
            }
            startAnimationLoop()
            return
        }

        val resolved = layoutEngine.resolveTouch(x, y, currentProbs, userHistoryStore)
            ?: pressedLetter?.let {
                com.srf.engine.keyboard.TouchResolution(it, false, it, 0f, 0f)
            }
        swipeOriginLetter = null
        pressedLetter = null

        if (resolved != null) {
            userHistoryStore?.recordTapSample(resolved.key.letter, resolved.normDx, resolved.normDy)
            if (resolved.usedBayesianCorrection && resolved.rawVisualKey != null) {
                lastBayesianNotice =
                    "防误触纠偏: ${resolved.rawVisualKey!!.letter} → ${resolved.key.letter}"
                lastBayesianNoticeUntil = System.currentTimeMillis() + 1400L
            }
            val wasShifted = isShifted
            if (isEnglishMode && isShifted) {
                isShifted = false
            }
            listener?.onLetterPressed(resolved.key.letter, wasShifted, resolved.usedBayesianCorrection)
        }
        startAnimationLoop()
    }

    private fun stopBackspaceRepeat() {
        isRepeatingBackspace = false
        mainHandler.removeCallbacks(backspaceRepeater)
    }

    private fun performHaptic(light: Boolean = false) {
        performFeedback(if (light) KeyFeedbackManager.KeyRole.LIGHT_TICK else KeyFeedbackManager.KeyRole.NORMAL)
    }

    private fun performFeedback(role: KeyFeedbackManager.KeyRole) {
        feedbackManager?.trigger(vibrationProfile, soundProfile, soundVolumePercent, role)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun blendColor(c1: Int, c2: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val r = (Color.red(c1) * (1f - t) + Color.red(c2) * t).roundToInt()
        val g = (Color.green(c1) * (1f - t) + Color.green(c2) * t).roundToInt()
        val b = (Color.blue(c1) * (1f - t) + Color.blue(c2) * t).roundToInt()
        return Color.rgb(r, g, b)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopBackspaceRepeat()
    }

    companion object {
        private const val ID_SHIFT = "shift"
        private const val ID_BACKSPACE = "backspace"
        private const val ID_SYMBOLS = "symbols"
        private const val ID_LANG = "lang"
        private const val ID_STICKER = "sticker"
        private const val ID_SPACE = "space"
        private const val ID_COMMA = "comma"
        private const val ID_ENTER = "enter"
        private const val ID_ONE_HAND_EXPAND = "one_hand_expand"
        private const val ID_ONE_HAND_FLIP = "one_hand_flip"

        private val SWIPE_UP_SUBLABELS: Map<Char, String> = mapOf(
            'q' to "1", 'w' to "2", 'e' to "3", 'r' to "4", 't' to "5",
            'y' to "6", 'u' to "7", 'i' to "8", 'o' to "9", 'p' to "0",
            'a' to "@", 's' to "#", 'd' to "￥", 'f' to "%", 'g' to "&",
            'h' to "*", 'j' to "(", 'k' to ")", 'l' to ":",
            'z' to "!", 'x' to "?", 'c' to "“", 'v' to "”", 'b' to "/",
            'n' to "-", 'm' to "="
        )
    }
}
