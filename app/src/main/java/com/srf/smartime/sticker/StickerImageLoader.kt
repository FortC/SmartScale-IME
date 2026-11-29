package com.srf.smartime.sticker

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.srf.smartime.sticker.data.StickerItem
import java.io.File
import java.util.concurrent.Executors

/**
 * 轻量内存安全表情包加载器（零第三方图片库依赖）：
 * - 使用有界 LruCache 缓存缩略图，哪怕本地存储上万张表情包也不会 OOM。
 * - Android 9+ (API 28+) 自动使用系统原生 ImageDecoder 播放 GIF 动图；Android 8.0/8.1 自动安全回退静态首帧预览。
 */
object StickerImageLoader {

    private val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
    private val cacheKb = (maxKb / 12).coerceIn(4 * 1024, 24 * 1024)

    private val bitmapCache = object : LruCache<String, Bitmap>(cacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun loadInto(imageView: ImageView, item: StickerItem, targetPx: Int = 220) {
        val key = "${item.filePath}@$targetPx"
        imageView.tag = key

        // 静态图直接命中内存缓存（零闪烁）
        if (!item.isAnimated) {
            val cached = bitmapCache.get(key)
            if (cached != null && !cached.isRecycled) {
                imageView.setImageBitmap(cached)
                return
            }
        }

        imageView.setImageDrawable(null)
        executor.execute {
            val file = File(item.filePath)
            if (!file.exists()) return@execute

            if (item.isAnimated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val drawable: Drawable? = try {
                    val src = ImageDecoder.createSource(file)
                    ImageDecoder.decodeDrawable(src) { decoder, info, _ ->
                        val maxSide = maxOf(info.size.width, info.size.height)
                        if (maxSide > targetPx) {
                            val scale = targetPx.toFloat() / maxSide
                            decoder.setTargetSize(
                                (info.size.width * scale).toInt().coerceAtLeast(32),
                                (info.size.height * scale).toInt().coerceAtLeast(32)
                            )
                        }
                    }
                } catch (_: Throwable) {
                    null
                }
                if (drawable != null) {
                    mainHandler.post {
                        if (imageView.tag == key) {
                            imageView.setImageDrawable(drawable)
                            if (drawable is AnimatedImageDrawable) {
                                drawable.start()
                            }
                        }
                    }
                    return@execute
                }
            }

            // 静态图或 API 26-27 GIF 缩略首帧解码
            val bmp = decodeSampledBitmap(file, targetPx) ?: return@execute
            bitmapCache.put(key, bmp)
            mainHandler.post {
                if (imageView.tag == key) {
                    imageView.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun decodeSampledBitmap(file: File, reqPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > reqPx * 2 || bounds.outHeight / sample > reqPx * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    fun clearCache() {
        bitmapCache.evictAll()
    }
}
