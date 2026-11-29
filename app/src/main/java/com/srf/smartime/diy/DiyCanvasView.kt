package com.srf.smartime.diy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * DIY 静态表情包交互画布：
 * - 支持相册原图 / 纯色底图
 * - 支持裁剪模式：原比例 / 1:1 方形 / 圆形头像梗图
 * - 支持多图层描边梗图文字与贴纸印章（单指拖动、双指缩放与旋转、点击切换选中、改色改字号）
 * - 支持自由手绘涂鸦与撤销栈
 * - 一键无损导出为 512px 高清 PNG 保存到本地无限制表情包库
 */
class DiyCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class CropShape(val label: String) {
        ORIGINAL("原图"),
        SQUARE("1:1方图"),
        CIRCLE("圆形")
    }

    data class OverlayLayer(
        var text: String,
        var xNorm: Float,       // 相对于画布宽高的归一化位置 [0, 1]
        var yNorm: Float,
        var scale: Float = 1.0f,
        var rotationDeg: Float = 0f,
        var textColor: Int = Color.WHITE,
        var strokeColor: Int = Color.BLACK,
        var baseSp: Float = 36f,
        val isStamp: Boolean = false
    )

    data class DoodleStroke(
        val points: ArrayList<Pair<Float, Float>>, // 归一化坐标 [0, 1]
        val color: Int,
        val widthNorm: Float
    )

    private sealed class UndoAction {
        data class AddedLayer(val layer: OverlayLayer) : UndoAction()
        data class AddedDoodle(val stroke: DoodleStroke) : UndoAction()
    }

    var onSelectionChanged: ((OverlayLayer?) -> Unit)? = null

    private var baseBitmap: Bitmap? = null
    private var canvasBgColor: Int = Color.parseColor("#FFF8DC")
    var cropShape: CropShape = CropShape.SQUARE
        set(value) {
            field = value
            invalidate()
        }

    var doodleMode: Boolean = false
        set(value) {
            field = value
            if (value) {
                selectedLayer = null
                onSelectionChanged?.invoke(null)
            }
            invalidate()
        }

    var activeBrushColor: Int = Color.parseColor("#EF4444")
    var activeBrushWidthNorm: Float = 0.015f

    private val layers = ArrayList<OverlayLayer>()
    private val doodles = ArrayList<DoodleStroke>()
    private val undoStack = ArrayList<UndoAction>()

    var selectedLayer: OverlayLayer? = null
        private set

    // 手势状态
    private var activeStroke: DoodleStroke? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isTwoFingerGesture = false
    private var initFingerDist = 1f
    private var initFingerAngle = 0f
    private var initLayerScale = 1f
    private var initLayerRotation = 0f

    // 绘图工具
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val textStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val doodlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#2563EB")
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val clipPath = Path()
    private val doodlePath = Path()
    private val contentRect = RectF()

    fun setBaseBitmap(bitmap: Bitmap?) {
        baseBitmap = bitmap
        invalidate()
    }

    fun setCanvasBackgroundColor(color: Int) {
        canvasBgColor = color
        invalidate()
    }

    fun addTextLayer(
        text: String,
        yNorm: Float = 0.84f,
        textColor: Int = Color.WHITE,
        strokeColor: Int = Color.BLACK
    ) {
        if (text.isBlank()) return
        doodleMode = false
        val layer = OverlayLayer(
            text = text.trim(),
            xNorm = 0.5f,
            yNorm = yNorm,
            textColor = textColor,
            strokeColor = strokeColor,
            baseSp = 38f,
            isStamp = false
        )
        layers.add(layer)
        undoStack.add(UndoAction.AddedLayer(layer))
        selectedLayer = layer
        onSelectionChanged?.invoke(layer)
        invalidate()
    }

    fun addStampLayer(emojiOrBadge: String) {
        doodleMode = false
        val layer = OverlayLayer(
            text = emojiOrBadge,
            xNorm = 0.5f,
            yNorm = 0.45f,
            scale = 1.2f,
            textColor = Color.BLACK,
            strokeColor = Color.TRANSPARENT,
            baseSp = 54f,
            isStamp = true
        )
        layers.add(layer)
        undoStack.add(UndoAction.AddedLayer(layer))
        selectedLayer = layer
        onSelectionChanged?.invoke(layer)
        invalidate()
    }

    fun updateSelectedLayerColor(color: Int) {
        val layer = selectedLayer ?: return
        if (!layer.isStamp) {
            layer.textColor = color
            // 若选了深色字，自动切换白色描边以保证梗图清晰度
            val lum = (Color.red(color) * 0.299 + Color.green(color) * 0.587 + Color.blue(color) * 0.114)
            layer.strokeColor = if (lum < 95) Color.WHITE else Color.BLACK
            invalidate()
        }
    }

    fun updateSelectedLayerScale(scale: Float) {
        val layer = selectedLayer ?: return
        layer.scale = scale.coerceIn(0.4f, 3.2f)
        invalidate()
    }

    fun deleteSelectedLayer(): Boolean {
        val layer = selectedLayer ?: return false
        layers.remove(layer)
        selectedLayer = layers.lastOrNull()
        onSelectionChanged?.invoke(selectedLayer)
        invalidate()
        return true
    }

    fun undo(): Boolean {
        if (undoStack.isEmpty()) return false
        when (val last = undoStack.removeAt(undoStack.lastIndex)) {
            is UndoAction.AddedLayer -> {
                layers.remove(last.layer)
                if (selectedLayer == last.layer) {
                    selectedLayer = layers.lastOrNull()
                    onSelectionChanged?.invoke(selectedLayer)
                }
            }
            is UndoAction.AddedDoodle -> {
                doodles.remove(last.stroke)
            }
        }
        invalidate()
        return true
    }

    fun clearDoodles() {
        doodles.clear()
        invalidate()
    }

    fun cycleCropShape(): CropShape {
        cropShape = when (cropShape) {
            CropShape.SQUARE -> CropShape.CIRCLE
            CropShape.CIRCLE -> CropShape.ORIGINAL
            CropShape.ORIGINAL -> CropShape.SQUARE
        }
        return cropShape
    }

    /**
     * 导出高清静态表情包（无选框引导线，保留圆形透明背景或 1:1 / 原图比例）。
     */
    fun exportToBitmap(targetMaxPx: Int = 512): Bitmap {
        val bmp = baseBitmap
        val (outW, outH) = when {
            cropShape == CropShape.SQUARE || cropShape == CropShape.CIRCLE || bmp == null -> {
                targetMaxPx to targetMaxPx
            }
            bmp.width >= bmp.height -> {
                targetMaxPx to (targetMaxPx * bmp.height.toFloat() / bmp.width).toInt().coerceAtLeast(128)
            }
            else -> {
                (targetMaxPx * bmp.width.toFloat() / bmp.height).toInt().coerceAtLeast(128) to targetMaxPx
            }
        }

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, outW.toFloat(), outH.toFloat())
        renderScene(canvas, rect, showSelectionOverlay = false)
        return out
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        computeContentRect(width.toFloat(), height.toFloat(), contentRect)
        // 画布外灰底
        canvas.drawColor(Color.parseColor("#E2E8F0"))
        renderScene(canvas, contentRect, showSelectionOverlay = true)
    }

    private fun computeContentRect(viewW: Float, viewH: Float, outRect: RectF) {
        val pad = 12f
        val availW = (viewW - pad * 2f).coerceAtLeast(1f)
        val availH = (viewH - pad * 2f).coerceAtLeast(1f)
        val bmp = baseBitmap

        val aspect = when {
            cropShape == CropShape.SQUARE || cropShape == CropShape.CIRCLE || bmp == null -> 1f
            else -> (bmp.width.toFloat() / bmp.height.coerceAtLeast(1)).coerceIn(0.45f, 2.2f)
        }

        val targetW: Float
        val targetH: Float
        if (availW / availH > aspect) {
            targetH = availH
            targetW = targetH * aspect
        } else {
            targetW = availW
            targetH = targetW / aspect
        }
        val left = (viewW - targetW) * 0.5f
        val top = (viewH - targetH) * 0.5f
        outRect.set(left, top, left + targetW, top + targetH)
    }

    private fun renderScene(canvas: Canvas, rect: RectF, showSelectionOverlay: Boolean) {
        canvas.save()
        if (cropShape == CropShape.CIRCLE) {
            clipPath.reset()
            val radius = min(rect.width(), rect.height()) * 0.5f
            clipPath.addCircle(rect.centerX(), rect.centerY(), radius, Path.Direction.CW)
            canvas.clipPath(clipPath)
        } else {
            canvas.clipRect(rect)
        }

        // 1. 纯色底或底图（居中裁切铺满）
        bgPaint.color = canvasBgColor
        canvas.drawRect(rect, bgPaint)

        baseBitmap?.let { bmp ->
            val srcAspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
            val dstAspect = rect.width() / rect.height().coerceAtLeast(1f)
            val drawRect = RectF(rect)
            if (srcAspect > dstAspect) {
                val scaledW = rect.height() * srcAspect
                val dx = (scaledW - rect.width()) * 0.5f
                drawRect.set(rect.left - dx, rect.top, rect.right + dx, rect.bottom)
            } else {
                val scaledH = rect.width() / srcAspect
                val dy = (scaledH - rect.height()) * 0.5f
                drawRect.set(rect.left, rect.top - dy, rect.right, rect.bottom + dy)
            }
            canvas.drawBitmap(bmp, null, drawRect, bitmapPaint)
        }

        // 2. 手绘涂鸦层
        for (stroke in doodles) {
            if (stroke.points.size < 2) continue
            doodlePaint.color = stroke.color
            doodlePaint.strokeWidth = stroke.widthNorm * rect.width()
            doodlePath.reset()
            val p0 = stroke.points[0]
            doodlePath.moveTo(rect.left + p0.first * rect.width(), rect.top + p0.second * rect.height())
            for (i in 1 until stroke.points.size) {
                val prev = stroke.points[i - 1]
                val cur = stroke.points[i]
                val px = rect.left + prev.first * rect.width()
                val py = rect.top + prev.second * rect.height()
                val cx = rect.left + cur.first * rect.width()
                val cy = rect.top + cur.second * rect.height()
                doodlePath.quadTo(px, py, (px + cx) * 0.5f, (py + cy) * 0.5f)
            }
            canvas.drawPath(doodlePath, doodlePaint)
        }

        // 3. 文字与贴纸图层
        val scaleUnit = rect.width() / 360f
        for (layer in layers) {
            val cx = rect.left + layer.xNorm * rect.width()
            val cy = rect.top + layer.yNorm * rect.height()
            val pxSize = layer.baseSp * layer.scale * scaleUnit

            textFillPaint.textSize = pxSize
            textFillPaint.color = layer.textColor

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(layer.rotationDeg)

            val lines = layer.text.split("\n")
            val lineHeight = pxSize * 1.18f
            val totalH = lineHeight * lines.size
            val startY = -totalH * 0.5f + pxSize * 0.85f
            var maxLineW = 0f

            lines.forEachIndexed { idx, line ->
                val y = startY + idx * lineHeight
                val w = textFillPaint.measureText(line)
                if (w > maxLineW) maxLineW = w

                if (!layer.isStamp && layer.strokeColor != Color.TRANSPARENT) {
                    textStrokePaint.textSize = pxSize
                    textStrokePaint.strokeWidth = (pxSize * 0.14f).coerceAtLeast(3f)
                    textStrokePaint.color = layer.strokeColor
                    canvas.drawText(line, 0f, y, textStrokePaint)
                }
                canvas.drawText(line, 0f, y, textFillPaint)
            }

            if (showSelectionOverlay && layer == selectedLayer) {
                val padX = pxSize * 0.35f
                val padY = pxSize * 0.22f
                canvas.drawRect(
                    -maxLineW * 0.5f - padX,
                    -totalH * 0.5f - padY,
                    maxLineW * 0.5f + padX,
                    totalH * 0.5f + padY,
                    selectionPaint
                )
            }
            canvas.restore()
        }

        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (contentRect.width() <= 1f || contentRect.height() <= 1f) return false

        // 涂鸦模式：单指直接画线
        if (doodleMode) {
            val nx = ((event.x - contentRect.left) / contentRect.width()).coerceIn(0f, 1f)
            val ny = ((event.y - contentRect.top) / contentRect.height()).coerceIn(0f, 1f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val stroke = DoodleStroke(
                        points = arrayListOf(nx to ny),
                        color = activeBrushColor,
                        widthNorm = activeBrushWidthNorm
                    )
                    activeStroke = stroke
                    doodles.add(stroke)
                    undoStack.add(UndoAction.AddedDoodle(stroke))
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    activeStroke?.points?.add(nx to ny)
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeStroke = null
                }
            }
            return true
        }

        // 图层编辑模式：点击选中 / 单指拖动 / 双指缩放旋转
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isTwoFingerGesture = false
                lastTouchX = event.x
                lastTouchY = event.y
                val hit = hitTestLayer(event.x, event.y)
                if (hit != null) {
                    selectedLayer = hit
                    // 选中图层置顶显示
                    layers.remove(hit)
                    layers.add(hit)
                    onSelectionChanged?.invoke(hit)
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2 && selectedLayer != null) {
                    isTwoFingerGesture = true
                    initFingerDist = fingerDistance(event).coerceAtLeast(10f)
                    initFingerAngle = fingerAngle(event)
                    initLayerScale = selectedLayer!!.scale
                    initLayerRotation = selectedLayer!!.rotationDeg
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val layer = selectedLayer ?: return true
                if (isTwoFingerGesture && event.pointerCount >= 2) {
                    val newDist = fingerDistance(event).coerceAtLeast(10f)
                    val newAngle = fingerAngle(event)
                    layer.scale = (initLayerScale * (newDist / initFingerDist)).coerceIn(0.4f, 3.2f)
                    layer.rotationDeg = initLayerRotation + (newAngle - initFingerAngle)
                    invalidate()
                } else if (!isTwoFingerGesture && event.pointerCount == 1) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    layer.xNorm = (layer.xNorm + dx / contentRect.width()).coerceIn(0.05f, 0.95f)
                    layer.yNorm = (layer.yNorm + dy / contentRect.height()).coerceIn(0.05f, 0.95f)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                if (event.pointerCount <= 1) {
                    isTwoFingerGesture = false
                }
            }
        }
        return true
    }

    private fun hitTestLayer(x: Float, y: Float): OverlayLayer? {
        for (i in layers.lastIndex downTo 0) {
            val l = layers[i]
            val cx = contentRect.left + l.xNorm * contentRect.width()
            val cy = contentRect.top + l.yNorm * contentRect.height()
            val radius = (72f * l.scale).coerceIn(55f, 180f)
            if (hypot((x - cx).toDouble(), (y - cy).toDouble()) <= radius) {
                return l
            }
        }
        return null
    }

    private fun fingerDistance(ev: MotionEvent): Float {
        val dx = ev.getX(0) - ev.getX(1)
        val dy = ev.getY(0) - ev.getY(1)
        return hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }

    private fun fingerAngle(ev: MotionEvent): Float {
        val dx = (ev.getX(1) - ev.getX(0)).toDouble()
        val dy = (ev.getY(1) - ev.getY(0)).toDouble()
        return Math.toDegrees(atan2(dy, dx)).toFloat()
    }
}
