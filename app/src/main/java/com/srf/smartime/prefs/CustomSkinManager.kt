package com.srf.smartime.prefs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/**
 * 自定义相册照片皮肤管理器（零敏感存储权限，基于 SAF OpenDocument 导入并压缩缓存在内部私有目录）。
 */
object CustomSkinManager {

    @Volatile
    private var cachedPath: String = ""

    @Volatile
    private var cachedLastModified: Long = 0L

    @Volatile
    private var cachedBitmap: Bitmap? = null

    private val srcRect = Rect()
    private val dstRect = RectF()
    private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint()

    /**
     * 从相册 URI 导入并居中缩放保存为本地壁纸皮肤（最高宽 1080px，内存极省且高清）。
     */
    fun importPhotoFromUri(context: Context, uri: Uri): String? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 1280) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            val maxDim = 1080
            val finalBmp = if (decoded.width > maxDim || decoded.height > maxDim) {
                val scale = maxDim.toFloat() / max(decoded.width, decoded.height)
                val tw = (decoded.width * scale).toInt().coerceAtLeast(1)
                val th = (decoded.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(decoded, tw, th, true)
                if (scaled !== decoded) decoded.recycle()
                scaled
            } else {
                decoded
            }

            val dir = File(context.filesDir, "custom_skins").apply { mkdirs() }
            val outFile = File(dir, "kb_wallpaper.jpg")
            FileOutputStream(outFile).use { fos ->
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 88, fos)
            }
            cachedPath = outFile.absolutePath
            cachedLastModified = outFile.lastModified()
            cachedBitmap = finalBmp
            outFile.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    fun clearCustomSkin(context: Context) {
        try {
            val outFile = File(File(context.filesDir, "custom_skins"), "kb_wallpaper.jpg")
            if (outFile.exists()) outFile.delete()
        } catch (_: Throwable) {
        }
        cachedPath = ""
        cachedLastModified = 0L
        cachedBitmap = null
    }

    fun getWallpaperBitmap(path: String): Bitmap? {
        if (path.isBlank()) return null
        val file = File(path)
        if (!file.exists()) return null
        val lm = file.lastModified()
        if (path == cachedPath && lm == cachedLastModified && cachedBitmap?.isRecycled == false) {
            return cachedBitmap
        }
        val bmp = try {
            BitmapFactory.decodeFile(path)
        } catch (_: Throwable) {
            null
        }
        cachedPath = path
        cachedLastModified = lm
        cachedBitmap = bmp
        return bmp
    }

    /**
     * 将自定义照片按 Center-Crop 绘制到键盘 Canvas，并自动叠加一层柔和暗/亮蒙版保障键帽可读性。
     */
    fun drawWallpaperBackground(
        canvas: Canvas,
        width: Float,
        height: Float,
        bmp: Bitmap,
        isDarkTheme: Boolean
    ) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f || width <= 0f || height <= 0f) return

        val viewRatio = width / height
        val bmpRatio = bw / bh
        if (bmpRatio > viewRatio) {
            val cropW = (bh * viewRatio).toInt().coerceAtLeast(1)
            val left = ((bw - cropW) * 0.5f).toInt().coerceAtLeast(0)
            srcRect.set(left, 0, left + cropW, bh.toInt())
        } else {
            val cropH = (bw / viewRatio).toInt().coerceAtLeast(1)
            val top = ((bh - cropH) * 0.5f).toInt().coerceAtLeast(0)
            srcRect.set(0, top, bw.toInt(), top + cropH)
        }
        dstRect.set(0f, 0f, width, height)
        canvas.drawBitmap(bmp, srcRect, dstRect, imgPaint)

        scrimPaint.color = if (isDarkTheme) {
            Color.argb(92, 8, 12, 24)
        } else {
            Color.argb(54, 248, 250, 252)
        }
        canvas.drawRect(0f, 0f, width, height, scrimPaint)
    }
}
