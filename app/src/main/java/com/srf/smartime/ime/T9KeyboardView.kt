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
import com.srf.smartime.prefs.CustomSkinManager
import com.srf.smartime.prefs.KeyboardTheme
import com.srf.smartime.prefs.MechanicalSoundProfile
import com.srf.smartime.prefs.OneHandMode
import com.srf.smartime.prefs.VibrationProfile
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 主流旗舰九宫格（T9 9 键拼音 + 独立数字键盘）自定义 Canvas 视图：
 * - 经典 5 列结构：左侧「动态音节筛选栏 / 常用标点栏」+ 中央 3×3 超大 T9 键帽 + 右侧功能列
 * - 完整继承 7 套皮肤、自定义相册照片皮肤、3D 机械立体键帽按压下沉、鸿蒙柔光水波纹与机械轴体音效
 * - 支持空格左右滑移精准控光标、退格长按连删/左滑清空、AI 下一数字键柔和能量条高亮
 */
class T9KeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface T9ActionListener {
        fun onT9DigitPressed(digit: Char)
        fun onT9SidebarSyllableClicked(syllable: String)
        fun onT9UnlockSyllable()
        fun onT9SymbolPressed(text: String)
        fun onT9Backspace()
        fun onT9ClearComposing()
        fun onT9Space()
        fun onT9MoveCursor(delta: Int)
        fun onT9Enter()
        fun onT9SwitchToQwerty()
        fun onT9SwitchToHandwriting()
        fun onT9OneHandModeChanged(mode: OneHandMode)
    }

    private data class KeyCell(
        val id: String,
        var mainText: String,
        var subText: String = "",
        val rect: RectF = RectF(),
        val isAction: Boolean = false,
        val isAccent: Boolean = false,
        val digitIndex: Int = -1 // 0..7 for digits '2'..'9'
    )

    private class RippleSlot {
        var active = false
        var cx = 0f
        var cy = 0f
        var maxRadius = 0f
        var l = 0f
        var t = 0f
        var r = 0f
        var b = 0f
        var progress = 0f
        var color = Color.parseColor("#3B82F6")
    }

    var listener: T9ActionListener? = null
    var feedbackManager: KeyFeedbackManager? = null

    var keyboardTheme: KeyboardTheme = KeyboardTheme.LIGHT_BLUE
        set(value) {
            field = value
            rebuildBgShader()
            invalidate()
        }

    var oneHandMode: OneHandMode = OneHandMode.NORMAL
        set(value) {
            if (field != value) {
                field = value
                if (width > 0 && height > 0) recomputeGeometry(width, height)
                invalidate()
            }
        }

    var vibrationProfile: VibrationProfile = VibrationProfile.CRISP
    var soundProfile: MechanicalSoundProfile = MechanicalSoundProfile.MAHJONG_THOCK
    var soundVolumePercent: Int = 72
    var mechanicalKeycap3d: Boolean = true
    var enableSmoothMotion: Boolean = true
    var showProbGlow: Boolean = true
    var customSkinPath: String = ""
    var customSkinKeyAlphaPercent: Int = 76

    var enterLabel: String = "发送"
        set(value) {
            field = value
            invalidate()
        }

    private var isNumericMode: Boolean = false
    private var hasComposing: Boolean = false
    private var hasLockedSyllable: Boolean = false
    private var sidebarSyllables: List<String> = emptyList()
    private var sidebarScrollY: Float = 0f
    private var nextDigitProbs: FloatArray = FloatArray(8)

    private val density = resources.displayMetrics.density
    private val cornerRadius = 9f * density
    private var preferredHeightPx: Int = (248f * density).roundToInt()

    private val sidebarContainerRect = RectF()
    private val sidebarItemRects = ArrayList<Pair<String, RectF>>()
    private val gridCells = ArrayList<KeyCell>()
    private val oneHandExpandRect = RectF()
    private val oneHandFlipRect = RectF()

    private var pressedCellId: String? = null
    private var pressedSidebarIdx: Int = -1
    private var sidebarTouchDownY: Float = 0f
    private var sidebarStartScrollY: Float = 0f
    private var isSidebarDragging: Boolean = false

    private var spaceDownX: Float = 0f
    private var spaceLastStepX: Float = 0f
    private var spaceThumbX: Float = 0f
    private var isSpaceCursorSliding: Boolean = false

    private val ripplePool = Array(5) { RippleSlot() }
    private var rippleCursor = 0
    private var isAnimating = false
    private var lastFrameNs = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isRepeatingBackspace = false
    private val backspaceRepeater = object : Runnable {
        override fun run() {
            if (!isRepeatingBackspace) return
            triggerFeedback(KeyFeedbackManager.KeyRole.BACKSPACE)
            listener?.onT9Backspace()
            mainHandler.postDelayed(this, 68L)
        }
    }

    private val tempRect = RectF()
    private val clipPath = Path()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bevelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mainTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val energyPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setPreferredHeightDp(heightDp: Int) {
        val px = (heightDp * density).roundToInt()
        if (preferredHeightPx != px) {
            preferredHeightPx = px
            requestLayout()
        }
    }

    fun updateT9State(
        composingActive: Boolean,
        lockedActive: Boolean,
        syllables: List<String>,
        digitProbs: FloatArray
    ) {
        hasComposing = composingActive
        hasLockedSyllable = lockedActive
        if (sidebarSyllables != syllables) {
            sidebarSyllables = syllables
            sidebarScrollY = 0f
        }
        if (digitProbs.size == 8) {
            System.arraycopy(digitProbs, 0, nextDigitProbs, 0, 8)
        }
        rebuildDynamicLabels()
        invalidate()
    }

    fun resetNumericLayer() {
        if (isNumericMode) {
            isNumericMode = false
            rebuildDynamicLabels()
            invalidate()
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
        val padX = 5f * density
        val padTop = 6.5f * density
        val padBottom = 6f * density
        val gapX = 5f * density
        val gapY = 6f * density

        val kbLeft: Float
        val kbWidth: Float
        val totalH = h - padTop - padBottom

        when (oneHandMode) {
            OneHandMode.NORMAL -> {
                kbLeft = padX
                kbWidth = w - padX * 2f
                oneHandExpandRect.setEmpty()
                oneHandFlipRect.setEmpty()
            }
            OneHandMode.RIGHT -> {
                val sideW = w * 0.16f
                kbLeft = sideW + padX
                kbWidth = w - sideW - padX * 2f
                val midY = padTop + totalH * 0.5f
                oneHandExpandRect.set(padX, padTop + 18f * density, sideW - padX * 0.4f, midY - 6f * density)
                oneHandFlipRect.set(padX, midY + 6f * density, sideW - padX * 0.4f, h - padBottom - 18f * density)
            }
            OneHandMode.LEFT -> {
                val sideW = w * 0.16f
                kbLeft = padX
                kbWidth = w - sideW - padX * 2f
                val midY = padTop + totalH * 0.5f
                oneHandExpandRect.set(w - sideW + padX * 0.4f, padTop + 18f * density, w - padX, midY - 6f * density)
                oneHandFlipRect.set(w - sideW + padX * 0.4f, midY + 6f * density, w - padX, h - padBottom - 18f * density)
            }
        }

        val leftColW = kbWidth * 0.178f
        val rightColW = kbWidth * 0.178f
        val centerAreaW = kbWidth - leftColW - rightColW - gapX * 2f
        val centerLeft = kbLeft + leftColW + gapX
        val rightLeft = centerLeft + centerAreaW + gapX

        val rowH = (totalH - gapY * 3f) / 4f

        // 左侧音节/标点滚动栏（占据前 3 行高度）
        val sidebarH = rowH * 3f + gapY * 2f
        sidebarContainerRect.set(kbLeft, padTop, kbLeft + leftColW, padTop + sidebarH)

        gridCells.clear()

        // 中央 3×3 九宫格主按键
        val cellW = (centerAreaW - gapX * 2f) / 3f
        val t9Specs = arrayOf(
            Triple("k1", "符号", "1 / 分词"),
            Triple("k2", "ABC", "2"),
            Triple("k3", "DEF", "3"),
            Triple("k4", "GHI", "4"),
            Triple("k5", "JKL", "5"),
            Triple("k6", "MNO", "6"),
            Triple("k7", "PQRS", "7"),
            Triple("k8", "TUV", "8"),
            Triple("k9", "WXYZ", "9")
        )
        for (idx in 0 until 9) {
            val r = idx / 3
            val c = idx % 3
            val l = centerLeft + c * (cellW + gapX)
            val t = padTop + r * (rowH + gapY)
            val spec = t9Specs[idx]
            gridCells.add(
                KeyCell(
                    id = spec.first,
                    mainText = spec.second,
                    subText = spec.third,
                    rect = RectF(l, t, l + cellW, t + rowH),
                    digitIndex = if (idx >= 1) idx - 1 else -1
                )
            )
        }

        // 右侧 3 个功能键（退格 / 重输或手写 / 标点）
        val rightTops = floatArrayOf(padTop, padTop + rowH + gapY, padTop + (rowH + gapY) * 2f)
        gridCells.add(KeyCell(ID_BACKSPACE, "⌫", "", RectF(rightLeft, rightTops[0], rightLeft + rightColW, rightTops[0] + rowH), isAction = true))
        gridCells.add(KeyCell(ID_REINPUT_OR_HW, "手写", "", RectF(rightLeft, rightTops[1], rightLeft + rightColW, rightTops[1] + rowH), isAction = true))
        gridCells.add(KeyCell(ID_QUICK_PUNCT, "。", "，", RectF(rightLeft, rightTops[2], rightLeft + rightColW, rightTops[2] + rowH), isAction = true))

        // 底行 4 键：[123] [26键] [空格] [发送]
        val botTop = padTop + (rowH + gapY) * 3f
        val botBot = botTop + rowH
        gridCells.add(KeyCell(ID_NUM_TOGGLE, "123", "", RectF(kbLeft, botTop, kbLeft + leftColW, botBot), isAction = true))
        val qwertyW = cellW * 0.96f
        gridCells.add(KeyCell(ID_TO_QWERTY, "26键", "", RectF(centerLeft, botTop, centerLeft + qwertyW, botBot), isAction = true))
        gridCells.add(KeyCell(ID_SPACE, "‹ 空格 ›", "", RectF(centerLeft + qwertyW + gapX, botTop, centerLeft + centerAreaW, botBot), isAction = false))
        gridCells.add(KeyCell(ID_ENTER, enterLabel, "", RectF(rightLeft, botTop, rightLeft + rightColW, botBot), isAction = true, isAccent = true))

        rebuildDynamicLabels()
    }

    private fun rebuildDynamicLabels() {
        for (cell in gridCells) {
            when (cell.id) {
                "k1" -> {
                    cell.mainText = if (isNumericMode) "1" else if (hasComposing) "分词" else "，。"
                    cell.subText = if (isNumericMode) "" else "1"
                }
                "k2" -> { cell.mainText = if (isNumericMode) "2" else "ABC"; cell.subText = if (isNumericMode) "" else "2" }
                "k3" -> { cell.mainText = if (isNumericMode) "3" else "DEF"; cell.subText = if (isNumericMode) "" else "3" }
                "k4" -> { cell.mainText = if (isNumericMode) "4" else "GHI"; cell.subText = if (isNumericMode) "" else "4" }
                "k5" -> { cell.mainText = if (isNumericMode) "5" else "JKL"; cell.subText = if (isNumericMode) "" else "5" }
                "k6" -> { cell.mainText = if (isNumericMode) "6" else "MNO"; cell.subText = if (isNumericMode) "" else "6" }
                "k7" -> { cell.mainText = if (isNumericMode) "7" else "PQRS"; cell.subText = if (isNumericMode) "" else "7" }
                "k8" -> { cell.mainText = if (isNumericMode) "8" else "TUV"; cell.subText = if (isNumericMode) "" else "8" }
                "k9" -> { cell.mainText = if (isNumericMode) "9" else "WXYZ"; cell.subText = if (isNumericMode) "" else "9" }
                ID_REINPUT_OR_HW -> {
                    cell.mainText = when {
                        isNumericMode -> "0"
                        hasComposing -> "重输"
                        else -> "手写"
                    }
                }
                ID_QUICK_PUNCT -> {
                    cell.mainText = if (isNumericMode) "." else "，"
                    cell.subText = if (isNumericMode) "" else "。"
                }
                ID_NUM_TOGGLE -> cell.mainText = if (isNumericMode) "拼音" else "123"
                ID_SPACE -> cell.mainText = when {
                    isSpaceCursorSliding -> "‹‹ 移光标 ››"
                    isNumericMode -> "0 / 空格"
                    else -> "‹ 空格 · 9键 ›"
                }
                ID_ENTER -> cell.mainText = enterLabel
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val theme = keyboardTheme
        val hasCustomSkin = drawKeyboardBackdrop(canvas, theme)

        if (isAnimating) {
            val now = System.nanoTime()
            val dt = ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.025f)
            lastFrameNs = now
            var more = false
            for (slot in ripplePool) {
                if (!slot.active) continue
                slot.progress += dt / 0.24f
                if (slot.progress >= 1f) slot.active = false else more = true
            }
            if (more) postInvalidateOnAnimation() else isAnimating = false
        }

        val use3d = mechanicalKeycap3d || theme.isMechanical
        val keyAlpha = if (hasCustomSkin) (customSkinKeyAlphaPercent * 255 / 100).coerceIn(90, 245) else 255

        // 1. 绘制左侧音节筛选栏 / 常用符号栏
        drawSidebar(canvas, theme, use3d, keyAlpha)

        // 2. 绘制中央与右侧按键
        for (cell in gridCells) {
            val pressed = (pressedCellId == cell.id)
            drawKeyCell(canvas, cell, pressed, theme, use3d, keyAlpha)
        }

        // 3. 单手侧边按钮
        if (oneHandMode != OneHandMode.NORMAL) {
            drawSimpleActionRect(canvas, oneHandExpandRect, "全宽", pressedCellId == ID_OH_EXPAND, theme, use3d, keyAlpha)
            drawSimpleActionRect(canvas, oneHandFlipRect, "换边", pressedCellId == ID_OH_FLIP, theme, use3d, keyAlpha)
        }

        // 4. 柔光水波纹
        drawActiveRipples(canvas)
    }

    private fun drawKeyboardBackdrop(canvas: Canvas, theme: KeyboardTheme): Boolean {
        val bmp = CustomSkinManager.getWallpaperBitmap(customSkinPath)
        if (bmp != null) {
            CustomSkinManager.drawWallpaperBackground(canvas, width.toFloat(), height.toFloat(), bmp, theme.isDark)
            return true
        }
        if (bgPaint.shader == null) rebuildBgShader()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        return false
    }

    private fun drawSidebar(canvas: Canvas, theme: KeyboardTheme, use3d: Boolean, keyAlpha: Int) {
        val r = sidebarContainerRect
        if (r.isEmpty) return

        // 外框底板
        if (use3d) {
            bevelPaint.color = withAlpha(theme.keyBevelColor, keyAlpha)
            canvas.drawRoundRect(r.left, r.top + 2.5f * density, r.right, r.bottom + 2.5f * density, cornerRadius, cornerRadius, bevelPaint)
        }
        keyFillPaint.color = withAlpha(theme.actionKeyBg, keyAlpha)
        canvas.drawRoundRect(r, cornerRadius, cornerRadius, keyFillPaint)

        val items = getCurrentSidebarItems()
        sidebarItemRects.clear()
        val itemH = r.height() / 4.2f
        val maxScroll = (items.size * itemH - r.height()).coerceAtLeast(0f)
        sidebarScrollY = sidebarScrollY.coerceIn(0f, maxScroll)

        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(r, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        items.forEachIndexed { idx, label ->
            val top = r.top + idx * itemH - sidebarScrollY
            val bot = top + itemH
            if (bot < r.top || top > r.bottom) return@forEachIndexed
            val itemRect = RectF(r.left, top, r.right, bot)
            sidebarItemRects.add(label to itemRect)

            if (idx == pressedSidebarIdx) {
                keyFillPaint.color = theme.keyPressedBg
                canvas.drawRect(itemRect, keyFillPaint)
            } else if (label == LABEL_UNLOCK) {
                keyFillPaint.color = withAlpha(theme.keyBoostBg, keyAlpha)
                canvas.drawRect(itemRect, keyFillPaint)
            }

            mainTextPaint.textSize = if (label.length >= 4) 12.5f * density else 15f * density
            mainTextPaint.color = when {
                label == LABEL_UNLOCK -> theme.textBoost
                hasComposing && !isNumericMode && idx == 0 -> theme.textBoost
                else -> theme.textPrimary
            }
            val fm = mainTextPaint.fontMetrics
            val ty = itemRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(label, itemRect.centerX(), ty, mainTextPaint)

            if (idx < items.lastIndex) {
                strokePaint.color = theme.dividerColor
                canvas.drawLine(r.left + 6f * density, bot, r.right - 6f * density, bot, strokePaint)
            }
        }
        canvas.restore()
    }

    private fun getCurrentSidebarItems(): List<String> {
        if (isNumericMode) return listOf("+", "-", "*", "/", "=", "%")
        if (hasComposing && sidebarSyllables.isNotEmpty()) {
            return if (hasLockedSyllable) listOf(LABEL_UNLOCK) + sidebarSyllables else sidebarSyllables
        }
        return listOf("，", "。", "？", "！", "、", "@", "：", "…")
    }

    private fun drawKeyCell(
        canvas: Canvas,
        cell: KeyCell,
        pressed: Boolean,
        theme: KeyboardTheme,
        use3d: Boolean,
        keyAlpha: Int
    ) {
        val r = cell.rect
        if (r.isEmpty) return

        val pressDrop = if (pressed && use3d) 2.2f * density else 0f
        val bevelDepth = if (use3d) (if (pressed) 0.8f else 3.0f) * density else 1.5f * density
        val scale = if (pressed && enableSmoothMotion) 0.945f else 1f

        val prob = if (!isNumericMode && showProbGlow && cell.digitIndex in 0..7) nextDigitProbs[cell.digitIndex] else 0f
        val isBoosted = prob >= 0.22f && !pressed

        canvas.save()
        if (scale != 1f) {
            canvas.scale(scale, scale, r.centerX(), r.centerY())
        }

        // 3D 机械键帽立体底座裙边
        bevelPaint.color = when {
            cell.isAccent -> withAlpha(theme.accentPressedBg, keyAlpha)
            else -> withAlpha(theme.keyBevelColor, if (theme.isDark && !use3d) 90 else keyAlpha)
        }
        tempRect.set(r.left, r.top + bevelDepth, r.right, r.bottom + bevelDepth)
        canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, bevelPaint)

        // 键帽顶面（按下时物理下沉 pressDrop）
        tempRect.set(r.left, r.top + pressDrop, r.right, r.bottom + pressDrop)
        val fillColor = when {
            cell.isAccent && pressed -> theme.accentPressedBg
            cell.isAccent -> theme.accentBg
            pressed -> if (cell.isAction) theme.actionPressedBg else theme.keyPressedBg
            isBoosted -> theme.keyBoostBg
            cell.isAction -> theme.actionKeyBg
            else -> theme.keyBg
        }
        keyFillPaint.color = withAlpha(fillColor, if (cell.isAccent) 245 else keyAlpha)
        canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, keyFillPaint)

        // 机械边框 / 赛博霓虹边 / 预测能量条
        if (isBoosted) {
            strokePaint.color = withAlpha(theme.keyBoostStroke, 175)
            canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, strokePaint)
            val barW = tempRect.width() * (0.28f + (prob * 0.65f).coerceAtMost(0.45f))
            val barH = 2.6f * density
            energyPaint.color = theme.keyBoostStroke
            canvas.drawRoundRect(
                tempRect.centerX() - barW * 0.5f,
                tempRect.bottom - 5.5f * density,
                tempRect.centerX() + barW * 0.5f,
                tempRect.bottom - 5.5f * density + barH,
                barH * 0.5f,
                barH * 0.5f,
                energyPaint
            )
        } else if (theme.isMechanical && !cell.isAccent) {
            strokePaint.color = theme.keyBorderColor
            canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, strokePaint)
        }

        // 主文字 + 副数字标
        val hasSub = cell.subText.isNotEmpty()
        mainTextPaint.textSize = when {
            cell.id == ID_SPACE -> 12.5f * density
            cell.id == ID_BACKSPACE -> 19f * density
            cell.isAction -> 14f * density
            isNumericMode -> 20f * density
            else -> 16.5f * density
        }
        mainTextPaint.color = when {
            cell.isAccent -> Color.WHITE
            isBoosted -> theme.textBoost
            cell.id == ID_SPACE && isSpaceCursorSliding -> theme.textBoost
            else -> theme.textPrimary
        }

        val fm = mainTextPaint.fontMetrics
        if (hasSub) {
            val mainY = tempRect.centerY() + 3.5f * density - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(cell.mainText, tempRect.centerX(), mainY, mainTextPaint)
            subTextPaint.textSize = 9.5f * density
            subTextPaint.color = if (isBoosted) theme.textBoost else theme.textMuted
            canvas.drawText(cell.subText, tempRect.centerX(), tempRect.top + 11.5f * density, subTextPaint)
        } else {
            val mainY = tempRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(cell.mainText, tempRect.centerX(), mainY, mainTextPaint)
        }

        canvas.restore()
    }

    private fun drawSimpleActionRect(
        canvas: Canvas,
        r: RectF,
        label: String,
        pressed: Boolean,
        theme: KeyboardTheme,
        use3d: Boolean,
        keyAlpha: Int
    ) {
        if (r.isEmpty) return
        if (use3d) {
            bevelPaint.color = withAlpha(theme.keyBevelColor, keyAlpha)
            canvas.drawRoundRect(r.left, r.top + 2.5f * density, r.right, r.bottom + 2.5f * density, cornerRadius, cornerRadius, bevelPaint)
        }
        keyFillPaint.color = withAlpha(if (pressed) theme.actionPressedBg else theme.actionKeyBg, keyAlpha)
        canvas.drawRoundRect(r, cornerRadius, cornerRadius, keyFillPaint)
        mainTextPaint.textSize = 12f * density
        mainTextPaint.color = theme.textPrimary
        val fm = mainTextPaint.fontMetrics
        canvas.drawText(label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) * 0.5f, mainTextPaint)
    }

    private fun drawActiveRipples(canvas: Canvas) {
        if (!enableSmoothMotion) return
        for (slot in ripplePool) {
            if (!slot.active) continue
            val t = slot.progress.coerceIn(0f, 1f)
            val inv = 1f - t
            val eased = 1f - inv * inv * inv
            val rad = slot.maxRadius * (0.16f + 0.84f * eased)
            val alpha = ((1f - t) * (1f - t) * 85f).roundToInt().coerceIn(0, 95)
            if (alpha <= 1) continue
            tempRect.set(slot.l, slot.t, slot.r, slot.b)
            clipPath.reset()
            clipPath.addRoundRect(tempRect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)
            ripplePaint.color = withAlpha(slot.color, alpha)
            canvas.drawCircle(slot.cx, slot.cy, rad, ripplePaint)
            canvas.restore()
        }
    }

    private fun spawnRipple(x: Float, y: Float, r: RectF, accent: Boolean = false) {
        if (!enableSmoothMotion) return
        val slot = ripplePool[rippleCursor]
        rippleCursor = (rippleCursor + 1) % ripplePool.size
        slot.active = true
        slot.cx = x.coerceIn(r.left, r.right)
        slot.cy = y.coerceIn(r.top, r.bottom)
        slot.l = r.left
        slot.t = r.top
        slot.r = r.right
        slot.b = r.bottom
        slot.maxRadius = maxOf(r.width(), r.height()) * 1.05f
        slot.progress = 0f
        slot.color = if (accent) Color.WHITE else keyboardTheme.keyBoostStroke
        if (!isAnimating) {
            isAnimating = true
            lastFrameNs = System.nanoTime()
            postInvalidateOnAnimation()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopBackspaceRepeat()
                isSpaceCursorSliding = false
                isSidebarDragging = false
                pressedCellId = null
                pressedSidebarIdx = -1

                if (oneHandMode != OneHandMode.NORMAL) {
                    if (oneHandExpandRect.contains(x, y)) {
                        pressedCellId = ID_OH_EXPAND
                        triggerFeedback(KeyFeedbackManager.KeyRole.NORMAL)
                        invalidate()
                        return true
                    }
                    if (oneHandFlipRect.contains(x, y)) {
                        pressedCellId = ID_OH_FLIP
                        triggerFeedback(KeyFeedbackManager.KeyRole.NORMAL)
                        invalidate()
                        return true
                    }
                }

                if (sidebarContainerRect.contains(x, y)) {
                    sidebarTouchDownY = y
                    sidebarStartScrollY = sidebarScrollY
                    pressedSidebarIdx = sidebarItemRects.indexOfFirst { it.second.contains(x, y) }
                    invalidate()
                    return true
                }

                val hit = gridCells.firstOrNull { it.rect.contains(x, y) }
                if (hit != null) {
                    pressedCellId = hit.id
                    spawnRipple(x, y, hit.rect, accent = hit.isAccent)
                    when (hit.id) {
                        ID_SPACE -> {
                            spaceDownX = x
                            spaceLastStepX = x
                            spaceThumbX = x
                            triggerFeedback(KeyFeedbackManager.KeyRole.SPACE)
                        }
                        ID_ENTER -> triggerFeedback(KeyFeedbackManager.KeyRole.ENTER)
                        ID_BACKSPACE -> {
                            triggerFeedback(KeyFeedbackManager.KeyRole.BACKSPACE)
                            listener?.onT9Backspace()
                            isRepeatingBackspace = true
                            mainHandler.postDelayed(backspaceRepeater, 360L)
                        }
                        else -> triggerFeedback(KeyFeedbackManager.KeyRole.NORMAL)
                    }
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedCellId == ID_SPACE) {
                    spaceThumbX = x
                    val stepPx = 13f * density
                    if (!isSpaceCursorSliding && abs(x - spaceDownX) >= 12f * density) {
                        isSpaceCursorSliding = true
                        spaceLastStepX = x
                        rebuildDynamicLabels()
                        invalidate()
                    }
                    if (isSpaceCursorSliding) {
                        val steps = ((x - spaceLastStepX) / stepPx).toInt()
                        if (steps != 0) {
                            spaceLastStepX += steps * stepPx
                            triggerFeedback(KeyFeedbackManager.KeyRole.LIGHT_TICK)
                            listener?.onT9MoveCursor(steps)
                        }
                        invalidate()
                    }
                    return true
                }
                if (pressedCellId == ID_BACKSPACE) {
                    val bs = gridCells.firstOrNull { it.id == ID_BACKSPACE }
                    if (bs != null && x < bs.rect.left - 34f * density) {
                        stopBackspaceRepeat()
                        pressedCellId = null
                        listener?.onT9ClearComposing()
                        invalidate()
                    }
                    return true
                }
                if (pressedSidebarIdx >= 0 || isSidebarDragging) {
                    val dy = sidebarTouchDownY - y
                    if (!isSidebarDragging && abs(dy) > 8f * density) {
                        isSidebarDragging = true
                        pressedSidebarIdx = -1
                    }
                    if (isSidebarDragging) {
                        sidebarScrollY = sidebarStartScrollY + dy
                        invalidate()
                    }
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                stopBackspaceRepeat()
                if (pressedSidebarIdx in sidebarItemRects.indices && !isSidebarDragging) {
                    val label = sidebarItemRects[pressedSidebarIdx].first
                    pressedSidebarIdx = -1
                    triggerFeedback(KeyFeedbackManager.KeyRole.NORMAL)
                    when {
                        isNumericMode -> listener?.onT9SymbolPressed(label)
                        label == LABEL_UNLOCK -> listener?.onT9UnlockSyllable()
                        hasComposing && sidebarSyllables.isNotEmpty() -> listener?.onT9SidebarSyllableClicked(label)
                        else -> listener?.onT9SymbolPressed(label)
                    }
                    invalidate()
                    return true
                }
                isSidebarDragging = false
                pressedSidebarIdx = -1

                val cid = pressedCellId
                pressedCellId = null
                if (cid != null) {
                    handleCellAction(cid)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                stopBackspaceRepeat()
                pressedCellId = null
                pressedSidebarIdx = -1
                isSidebarDragging = false
                isSpaceCursorSliding = false
                rebuildDynamicLabels()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleCellAction(cid: String) {
        when (cid) {
            "k1" -> {
                if (isNumericMode) listener?.onT9SymbolPressed("1")
                else if (hasComposing) listener?.onT9Space() // 快捷确认首词分词
                else listener?.onT9SymbolPressed("，")
            }
            "k2" -> if (isNumericMode) listener?.onT9SymbolPressed("2") else listener?.onT9DigitPressed('2')
            "k3" -> if (isNumericMode) listener?.onT9SymbolPressed("3") else listener?.onT9DigitPressed('3')
            "k4" -> if (isNumericMode) listener?.onT9SymbolPressed("4") else listener?.onT9DigitPressed('4')
            "k5" -> if (isNumericMode) listener?.onT9SymbolPressed("5") else listener?.onT9DigitPressed('5')
            "k6" -> if (isNumericMode) listener?.onT9SymbolPressed("6") else listener?.onT9DigitPressed('6')
            "k7" -> if (isNumericMode) listener?.onT9SymbolPressed("7") else listener?.onT9DigitPressed('7')
            "k8" -> if (isNumericMode) listener?.onT9SymbolPressed("8") else listener?.onT9DigitPressed('8')
            "k9" -> if (isNumericMode) listener?.onT9SymbolPressed("9") else listener?.onT9DigitPressed('9')
            ID_BACKSPACE -> { }
            ID_REINPUT_OR_HW -> when {
                isNumericMode -> listener?.onT9SymbolPressed("0")
                hasComposing -> listener?.onT9ClearComposing()
                else -> listener?.onT9SwitchToHandwriting()
            }
            ID_QUICK_PUNCT -> listener?.onT9SymbolPressed(if (isNumericMode) "." else "，")
            ID_NUM_TOGGLE -> {
                isNumericMode = !isNumericMode
                sidebarScrollY = 0f
                rebuildDynamicLabels()
            }
            ID_TO_QWERTY -> listener?.onT9SwitchToQwerty()
            ID_SPACE -> {
                val wasSliding = isSpaceCursorSliding
                isSpaceCursorSliding = false
                rebuildDynamicLabels()
                if (!wasSliding) {
                    if (isNumericMode) listener?.onT9SymbolPressed(" ") else listener?.onT9Space()
                }
            }
            ID_ENTER -> listener?.onT9Enter()
            ID_OH_EXPAND -> {
                oneHandMode = OneHandMode.NORMAL
                listener?.onT9OneHandModeChanged(OneHandMode.NORMAL)
            }
            ID_OH_FLIP -> {
                val next = if (oneHandMode == OneHandMode.RIGHT) OneHandMode.LEFT else OneHandMode.RIGHT
                oneHandMode = next
                listener?.onT9OneHandModeChanged(next)
            }
        }
    }

    private fun triggerFeedback(role: KeyFeedbackManager.KeyRole) {
        feedbackManager?.trigger(vibrationProfile, soundProfile, soundVolumePercent, role)
    }

    private fun stopBackspaceRepeat() {
        isRepeatingBackspace = false
        mainHandler.removeCallbacks(backspaceRepeater)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopBackspaceRepeat()
    }

    companion object {
        private const val ID_BACKSPACE = "bs"
        private const val ID_REINPUT_OR_HW = "reinput_hw"
        private const val ID_QUICK_PUNCT = "punct"
        private const val ID_NUM_TOGGLE = "num"
        private const val ID_TO_QWERTY = "to_qwerty"
        private const val ID_SPACE = "space"
        private const val ID_ENTER = "enter"
        private const val ID_OH_EXPAND = "oh_expand"
        private const val ID_OH_FLIP = "oh_flip"
        private const val LABEL_UNLOCK = "↩ 重选"
    }
}
